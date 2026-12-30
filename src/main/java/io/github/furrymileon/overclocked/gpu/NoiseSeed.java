package io.github.furrymileon.overclocked.gpu;

import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.LegacyRandomSource.LegacyPositionalRandomFactory;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource.XoroshiroPositionalRandomFactory;
import net.minecraft.world.level.levelgen.material.MaterialSystem;
import net.minecraft.world.level.levelgen.synth.BlendedNoise;
import net.minecraft.world.level.levelgen.synth.GradientNoise;
import net.minecraft.world.level.levelgen.synth.Noise;
import net.minecraft.world.level.levelgen.synth.NoiseStack;
import net.minecraft.world.level.levelgen.synth.PerlinNoise;
import net.minecraft.world.level.levelgen.synth.SimplexNoise;
import net.minecraft.world.level.levelgen.synth.SmearedPerlinNoise;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

public final class NoiseSeed {
    private static final int MAX_LAYERS = 4096;
    static final int MAX_STACKS = 256;
    static final int MAX_SITES = 128;
    private static final int MAX_SITE_LAYERS = 512;
    static final int MAX_BIOMES = 256;
    static final int MAX_BLOCKS = 128;
    private static final int RANDOM_COUNT = 16;
    private static final int GRADIENT_START = 3;
    static final int MAX_GRADIENTS = RANDOM_COUNT - GRADIENT_START;
    private static final int CLAY_COUNT = 192;
    private static final int SQUARE_COUNT = 8192;
    private static final int FROZEN_LAYERS = 3;
    private static final int Y_ROWS = 97;
    private static final int PERM_SIZE = 256;
    private static final int OCTAVE_STRIDE = 32;
    private static final int LAYER_STRIDE = 16;
    private static final int SITE_STRIDE = 12;
    private static final int SETUP_STRIDE = 48;
    private static final int AXIS_STRIDE = 12;

    // Scalar layout of seed.h / terrain.comp binding 0.
    private static final int OFFSETS = 0;
    private static final int PERMS = OFFSETS + MAX_LAYERS * OCTAVE_STRIDE;
    private static final int LAYERS = PERMS + MAX_LAYERS * PERM_SIZE;
    private static final int STACKS = LAYERS + MAX_LAYERS * LAYER_STRIDE;
    private static final int SITES = STACKS + MAX_STACKS * 8;
    private static final int SETUP = SITES + MAX_SITES * SITE_STRIDE;
    private static final int Y_AXIS = SETUP + MAX_SITE_LAYERS * SETUP_STRIDE;
    static final int KNOTS = Y_AXIS + Y_ROWS * MAX_SITE_LAYERS * AXIS_STRIDE;
    private static final int RANDOMS = KNOTS + 1024 * 24;
    private static final int CLAY = RANDOMS + RANDOM_COUNT * 16;
    private static final int ZOOM = CLAY + CLAY_COUNT * 4;
    private static final int SQUARES = ZOOM + 8;
    private static final int NEAR_SQUARES = SQUARES + SQUARE_COUNT * 8;
    private static final int TEMPERATURE = NEAR_SQUARES + SQUARE_COUNT * 4;
    private static final int FROZEN = TEMPERATURE + MAX_BIOMES * 4;
    private static final int AMPLITUDES = FROZEN + MAX_BIOMES * 4;
    private static final int SIMPLEX = AMPLITUDES + FROZEN_LAYERS * 4;
    static final int HIGH_MASKS = SIMPLEX + 5 * PERM_SIZE;
    private static final int SITE_COUNT = HIGH_MASKS + 3 * Long.BYTES;
    static final int END_PERMUTATION = SIMPLEX + 4 * PERM_SIZE;
    static final int NODE_COUNT = SITE_COUNT + Integer.BYTES;
    static final int TREE_OFFSET = NODE_COUNT + Integer.BYTES;

    private static final Identifier AQUIFER = Identifier.withDefaultNamespace("aquifer");
    private static final Identifier ORE = Identifier.withDefaultNamespace("ore");
    private static final double WRAP_PERIOD = 0x1.0p25;
    private static final double WRAP_HALF = Math.nextDown(WRAP_PERIOD * 0.5);

    private NoiseSeed() {}

    public record Site(int stack, double xs, double ys) {}

    public static int fill(ByteBuffer out, RandomState state, Noise[] noises, BlendedNoise blended, Site[] sites,
                           Identifier[] gradients, List<BlockState> palette, List<Holder<Biome>> biomes,
                           int minY, int height, int yStride, boolean legacy) {
        if (out == null || out.isReadOnly() || out.limit() < SITE_COUNT + Integer.BYTES) {
            throw new IllegalArgumentException("Seed buffer must be writable through byte " + (SITE_COUNT + Integer.BYTES - 1));
        }
        if (state == null || noises == null || sites == null || gradients == null || palette == null || biomes == null) {
            throw new IllegalArgumentException("Missing seed input");
        }
        if (noises.length > MAX_STACKS || sites.length > MAX_SITES || gradients.length > MAX_GRADIENTS
                || palette.size() > MAX_BLOCKS || biomes.size() > MAX_BIOMES) {
            throw new IllegalArgumentException("Seed table capacity exceeded");
        }
        if (height <= 0 || yStride <= 0 || height % yStride != 0 || height / yStride >= Y_ROWS
                || (long) minY + height > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Unsupported seed Y lattice");
        }
        if (SharedConstants.DEBUG_ENABLE_FARLANDS) {
            throw new IllegalArgumentException("The terrain shader requires wrapped noise coordinates");
        }

        var writer = new Writer(out.duplicate().order(ByteOrder.LITTLE_ENDIAN), minY, yStride, height / yStride + 1, legacy);
        var random = (PositionalRandomFactory) writer.access.stateRandom.get(state);
        writer.writeRandom(0, random);
        writer.writeRandom(1, state.getOrCreateRandomFactory(AQUIFER));
        writer.writeRandom(2, state.getOrCreateRandomFactory(ORE));
        for (int i = 0; i < gradients.length; i++) {
            if (gradients[i] == null) throw new IllegalArgumentException("Missing gradient identifier at " + i);
            writer.writeRandom(GRADIENT_START + i, state.getOrCreateRandomFactory(gradients[i]));
        }
        writer.clear(RANDOMS + (GRADIENT_START + gradients.length) * 16, CLAY);

        int n = noises.length;
        var stacks = new Stack[n + (blended == null ? 0 : 3)];
        for (int i = 0; i < n; i++) {
            var stack = writer.appendStack(noises[i], false);
            stacks[i] = stack;
            writer.out.putInt(STACKS + i * 8, stack.first).putInt(STACKS + i * 8 + 4, stack.layers.length);
        }
        if (blended != null) {
            var fbm = blended.createFbmSet(legacy ? new LegacyRandomSource(state.seed()) : random.fromHashOf(BlendedNoise.NOISE_SEED));
            stacks[n + 1] = writer.appendStack(fbm.minLimitNoise(), true);
            stacks[n + 2] = writer.appendStack(fbm.maxLimitNoise(), true);
            stacks[n] = writer.appendStack(fbm.mainNoise(), true);
        }
        writer.clear(OFFSETS + writer.layerCount * OCTAVE_STRIDE, PERMS);
        writer.clear(PERMS + writer.layerCount * PERM_SIZE, LAYERS);
        writer.clear(LAYERS + writer.layerCount * LAYER_STRIDE, STACKS);
        writer.clear(STACKS + n * 8, SITES);
        int siteCount = writer.writeSites(sites, stacks, n);
        writer.writeClay(state.materialSystem(), palette);
        writer.writeZoom(BiomeManager.obfuscateSeed(state.seed()));
        writer.writeBiomes(biomes);
        writer.out.putInt(SITE_COUNT, siteCount);
        return siteCount;
    }

    private record Stack(int first, Object[] layers) {}

    private static final class Writer {
        private final ByteBuffer out;
        private final Access access = new Access();
        private final int minY;
        private final int yStride;
        private final int rows;
        private final boolean legacy;
        private int layerCount;

        private Writer(ByteBuffer out, int minY, int yStride, int rows, boolean legacy) {
            this.out = out;
            this.minY = minY;
            this.yStride = yStride;
            this.rows = rows;
            this.legacy = legacy;
        }

        private Stack appendStack(Noise noise, boolean smeared) {
            Object[] layers = access.layers(noise);
            if (layers.length > MAX_LAYERS - layerCount) {
                throw new IllegalArgumentException("Seed layer capacity exceeded");
            }
            int first = layerCount;
            Class<?> expected = smeared ? SmearedPerlinNoise.class : PerlinNoise.class;
            for (Object layer : layers) {
                var octave = access.layerNoise.get(layer);
                if (octave == null || octave.getClass() != expected) {
                    throw new IllegalArgumentException("Unsupported Perlin layer: " + octave);
                }
                double frequency = (double) access.frequency.get(layer);
                float amplitude = (float) access.amplitude.get(layer);
                if (!Double.isFinite(frequency) || !Float.isFinite(amplitude)) {
                    throw new IllegalArgumentException("Non-finite noise layer coefficient");
                }
                int offset = OFFSETS + layerCount * OCTAVE_STRIDE;
                out.putDouble(offset, (double) access.offsetX.get(octave));
                out.putDouble(offset + 8, (double) access.offsetY.get(octave));
                out.putDouble(offset + 16, (double) access.offsetZ.get(octave));
                out.putLong(offset + 24, 0);
                writePermutation(PERMS + layerCount * PERM_SIZE, octave);
                int at = LAYERS + layerCount * LAYER_STRIDE;
                out.putDouble(at, frequency).putFloat(at + 8, amplitude).putInt(at + 12, layerCount);
                layerCount++;
            }
            return new Stack(first, layers);
        }

        private int writeSites(Site[] sites, Stack[] stacks, int noiseCount) {
            int siteCount = 0;
            int minimumStack = noiseCount == stacks.length ? 0 : -3;
            for (int i = 0; i < sites.length; i++) {
                Site site = sites[i];
                if (site == null || site.stack < minimumStack || site.stack >= noiseCount
                        || !Double.isFinite(site.xs) || !Double.isFinite(site.ys)) {
                    throw new IllegalArgumentException("Invalid noise site at " + i);
                }
                boolean smeared = site.stack < 0;
                Stack stack = stacks[smeared ? noiseCount - 1 - site.stack : site.stack];
                if (stack.layers.length > MAX_SITE_LAYERS - siteCount) {
                    throw new IllegalArgumentException("Seed site layer capacity exceeded");
                }
                int at = SITES + i * SITE_STRIDE;
                out.putInt(at, stack.first).putInt(at + 4, stack.layers.length).putInt(at + 8, siteCount);
                for (int j = 0; j < stack.layers.length; j++) {
                    int layer = stack.first + j;
                    double frequency = out.getDouble(LAYERS + layer * LAYER_STRIDE);
                    double xs = site.xs * frequency;
                    double ys = site.ys * frequency;
                    double smear = smeared ? (double) access.smear.get(access.layerNoise.get(stack.layers[j])) : 0.0;
                    if (!Double.isFinite(xs) || !Double.isFinite(ys) || (smeared && !(smear > 0 && Double.isFinite(smear)))) {
                        throw new IllegalArgumentException("Unsupported noise site scale at " + i);
                    }
                    int from = OFFSETS + layer * OCTAVE_STRIDE;
                    int to = SETUP + siteCount++ * SETUP_STRIDE;
                    out.putDouble(to, xs).putDouble(to + 8, ys)
                            .putDouble(to + 16, out.getDouble(from)).putDouble(to + 24, out.getDouble(from + 8))
                            .putDouble(to + 32, out.getDouble(from + 16)).putDouble(to + 40, smear);
                }
            }
            for (int j = 0; j < siteCount; j++) {
                int at = SETUP + j * SETUP_STRIDE;
                writeYAxes(siteCount, j, out.getDouble(at + 8), out.getDouble(at + 24), out.getDouble(at + 40));
            }
            clear(SITES + sites.length * SITE_STRIDE, SETUP);
            clear(SETUP + siteCount * SETUP_STRIDE, Y_AXIS);
            clear(Y_AXIS + rows * siteCount * AXIS_STRIDE, KNOTS);
            return siteCount;
        }

        private void writeYAxes(int siteCount, int site, double scale, double offset, double smear) {
            for (int row = 0; row < rows; row++) {
                double y = (minY + row * yStride) * scale;
                double v = wrap(y) + offset;
                if (!(v >= Integer.MIN_VALUE && v < (double) Integer.MAX_VALUE + 1)) {
                    throw new IllegalArgumentException("Noise Y lattice coordinate overflow");
                }
                int cell = Mth.floor(v);
                double relative = v - cell;
                float weight = Mth.smoothstep((float) relative);
                if (smear != 0.0) {
                    double limit = y >= 0.0 && y < relative ? y : relative;
                    double step = limit / smear + 1.0e-7f;
                    if (!(step < (double) Integer.MAX_VALUE + 1)) {
                        throw new IllegalArgumentException("Noise Y smear overflow");
                    }
                    relative -= Mth.floor(step) * smear;
                }
                int at = Y_AXIS + (row * siteCount + site) * AXIS_STRIDE;
                out.putInt(at, cell).putFloat(at + 4, (float) relative).putFloat(at + 8, weight);
            }
        }

        private void writeRandom(int slot, PositionalRandomFactory factory) {
            Class<?> expected = legacy ? LegacyPositionalRandomFactory.class : XoroshiroPositionalRandomFactory.class;
            if (factory == null || factory.getClass() != expected) {
                throw new IllegalArgumentException("The terrain shader requires " + expected.getSimpleName());
            }
            int at = RANDOMS + slot * 16;
            if (legacy) {
                out.putLong(at, (long) access.legacySeed.get(factory)).putLong(at + 8, 0);
            } else {
                out.putLong(at, (long) access.seedLo.get(factory)).putLong(at + 8, (long) access.seedHi.get(factory));
            }
        }

        private void writeClay(MaterialSystem material, List<BlockState> palette) {
            var bands = (BlockState[]) access.clay.get(material);
            if (bands.length != CLAY_COUNT) throw new IllegalArgumentException("Unsupported clay band count");
            for (int i = 0; i < bands.length; i++) {
                int block = palette.indexOf(bands[i]);
                if (block < 0) throw new IllegalArgumentException("Missing clay band state in palette: " + bands[i]);
                out.putInt(CLAY + i * 4, block);
            }
        }

        private void writeZoom(long seed) {
            out.putLong(ZOOM, seed);
            for (int i = 0; i < SQUARE_COUNT; i++) {
                double bias = ((i >> 10) & 3) * 0.25 - (i >= 4096 ? 1.0 : 0.0);
                double v = bias + ((i & 1023) / 1024.0 - 0.5) * 0.9;
                double square = v * v;
                out.putDouble(SQUARES + i * 8, square).putFloat(NEAR_SQUARES + i * 4, (float) square);
            }
        }

        private void writeBiomes(List<Holder<Biome>> biomes) {
            int i = 0;
            for (var holder : biomes) {
                if (holder == null || !holder.isBound()) throw new IllegalArgumentException("Unbound biome at " + i);
                var biome = holder.value();
                var modifier = (Biome.TemperatureModifier) access.temperatureModifier.get(access.climate.get(biome));
                int frozen = switch (modifier) {
                    case NONE -> 0;
                    case FROZEN -> 1;
                    case null, default -> throw new IllegalArgumentException("Unsupported biome temperature modifier at " + i);
                };
                float temperature = biome.getBaseTemperature();
                if (!Float.isFinite(temperature)) throw new IllegalArgumentException("Non-finite biome temperature at " + i);
                out.putFloat(TEMPERATURE + i * 4, temperature).putInt(FROZEN + i * 4, frozen);
                i++;
            }
            clear(TEMPERATURE + i * 4, FROZEN);
            clear(FROZEN + i * 4, AMPLITUDES);

            Object[] layers = access.layers(Biome.FROZEN_TEMPERATURE_NOISE);
            if (layers.length != FROZEN_LAYERS) throw new IllegalArgumentException("Unsupported frozen biome noise layer count");
            for (i = 0; i < FROZEN_LAYERS; i++) {
                double frequency = (double) access.frequency.get(layers[i]);
                float amplitude = (float) access.amplitude.get(layers[i]);
                if (frequency != Math.scalb(1.0, -i) || !Float.isFinite(amplitude)) {
                    throw new IllegalArgumentException("Unsupported frozen biome noise layer coefficients");
                }
                out.putFloat(AMPLITUDES + i * 4, amplitude);
                writeSimplex(i, access.layerNoise.get(layers[i]));
            }
            writeSimplex(FROZEN_LAYERS, Biome.BIOME_INFO_NOISE);
            clear(SIMPLEX + (FROZEN_LAYERS + 1) * PERM_SIZE, SITE_COUNT);
        }

        private void writeSimplex(int index, Object noise) {
            if (noise == null || noise.getClass() != SimplexNoise.class
                    || (double) access.offsetX.get(noise) != 0 || (double) access.offsetY.get(noise) != 0) {
                throw new IllegalArgumentException("Unsupported biome simplex noise at " + index);
            }
            writePermutation(SIMPLEX + index * PERM_SIZE, noise);
        }

        private void writePermutation(int at, Object noise) {
            var perms = (byte[]) access.perms.get(noise);
            if (perms.length != PERM_SIZE) throw new IllegalArgumentException("Unsupported noise permutation size");
            out.put(at, perms, 0, PERM_SIZE);
        }

        private void clear(int from, int to) {
            for (; from <= to - Long.BYTES; from += Long.BYTES) out.putLong(from, 0);
            for (; from < to; from++) out.put(from, (byte) 0);
        }
    }

    private static double wrap(double v) {
        return v >= -WRAP_HALF && v < WRAP_HALF ? v : v - Math.floor(v / WRAP_PERIOD + 0.5) * WRAP_PERIOD;
    }

    private static final class Access {
        private final VarHandle stateRandom = field(RandomState.class, "random");
        private final VarHandle legacySeed = field(LegacyPositionalRandomFactory.class, "seed");
        private final VarHandle seedLo = field(XoroshiroPositionalRandomFactory.class, "seedLo");
        private final VarHandle seedHi = field(XoroshiroPositionalRandomFactory.class, "seedHi");
        private final VarHandle clay = field(MaterialSystem.class, "clayBands");
        private final VarHandle layers = field(NoiseStack.class, "layers");
        private final Class<?> layer = layers.varType().getComponentType();
        private final VarHandle layerNoise = field(layer, "noise");
        private final VarHandle frequency = field(layer, "frequency");
        private final VarHandle amplitude = field(layer, "amplitude");
        private final VarHandle offsetX = field(GradientNoise.class, "offsetX");
        private final VarHandle offsetY = field(GradientNoise.class, "offsetY");
        private final VarHandle offsetZ = field(GradientNoise.class, "offsetZ");
        private final VarHandle perms = field(GradientNoise.class, "perms");
        private final VarHandle smear = field(SmearedPerlinNoise.class, "fudgeYScale");
        private final VarHandle climate = field(Biome.class, "climateSettings");
        private final VarHandle temperatureModifier = field(climate.varType(), "temperatureModifier");

        private Object[] layers(Noise noise) {
            if (!(noise instanceof NoiseStack)) throw new IllegalArgumentException("Unsupported noise stack: " + noise);
            return (Object[]) layers.get(noise);
        }

        private static VarHandle field(Class<?> owner, String name) {
            try {
                return MethodHandles.privateLookupIn(owner, MethodHandles.lookup()).unreflectVarHandle(owner.getDeclaredField(name));
            } catch (ReflectiveOperationException | SecurityException e) {
                throw new IllegalArgumentException("Cannot access noise seed field " + owner.getName() + '.' + name, e);
            }
        }
    }
}
