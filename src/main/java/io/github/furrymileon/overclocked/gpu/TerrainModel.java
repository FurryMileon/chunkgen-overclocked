package io.github.furrymileon.overclocked.gpu;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.Noises;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.synth.BlendedNoise;
import net.minecraft.world.level.levelgen.synth.Noise;
import net.minecraft.world.level.levelgen.synth.NormalNoise;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

final class TerrainModel {
    static final String[] STAGES = {"biome_columns", "search", "chain", "zoom", "axes", "columns", "corners",
            "grid", "skip", "cells", "fill", "heights", "material", "pack"};
    static final int PUSH_WORDS = 28;
    private static final int TREE_OFFSET = NoiseSeed.TREE_OFFSET;
    final ByteBuffer seed;
    final RegionalClimate regional;
    final RandomState random;
    final NoiseGeneratorSettings settings;
    final VerticalAnchor.Context anchors;
    final int minY, height, blocks, quarts, packedBytes;
    final List<Holder<Biome>> biomes;
    final List<BlockState> palette = new ArrayList<>();
    final ClimateTree tree;
    final DensityBackend density;
    final SurfaceBackend surface;
    final int siteCount;
    final int[] push = new int[PUSH_WORDS];
    boolean needsEmptyBeard;
    boolean namespaced;
    final byte[][] code;
    private final Map<Holder<Biome>, Integer> biomeIds = new HashMap<>();
    private final List<ResourceKey<NormalNoise>> keys = new ArrayList<>();
    private final List<Identifier> gradients = new ArrayList<>();
    private final List<NoiseSeed.Site> sites = new ArrayList<>();
    private BlendedNoise blend;

    TerrainModel(NoiseBasedChunkGenerator generator, RandomState state, List<Holder<Biome>> biomes) {
        this.biomes = List.copyOf(biomes);
        for (int i = 0; i < biomes.size(); i++) biomeIds.put(biomes.get(i), i);
        random = state;
        anchors = state.verticalAnchors();
        settings = generator.generatorSettings().value();
        minY = settings.noiseSettings().minY();
        height = settings.noiseSettings().height();
        if (biomes.isEmpty() || biomes.size() > NoiseSeed.MAX_BIOMES || (height & 31) != 0 || height < 32 || height > 384
                || (minY & 15) != 0 || anchors.minY() != minY || anchors.height() != height)
            throw new IllegalArgumentException("unsupported biome palette or height: " + biomes.size() + " biomes, " + minY + " + " + height);
        if (settings.aquifers().isPresent() && (height != 384 || minY != -64 || settings.seaLevel() != 63
                || settings.useLegacyRandomSource() || settings.defaultFluid() != Blocks.WATER.defaultBlockState()))
            throw new IllegalArgumentException("unsupported aquifer geometry");
        blocks = height * 256;
        quarts = height * 4;
        packedBytes = quarts + 1024 + height / 16 * 2224 * 4;
        for (var block : List.of(Blocks.AIR, Blocks.STONE, Blocks.WATER, Blocks.LAVA, Blocks.TERRACOTTA,
                Blocks.DYED_TERRACOTTA.white(), Blocks.DYED_TERRACOTTA.orange(), Blocks.DYED_TERRACOTTA.yellow(),
                Blocks.DYED_TERRACOTTA.brown(), Blocks.DYED_TERRACOTTA.red(), Blocks.DYED_TERRACOTTA.lightGray(),
                Blocks.PACKED_ICE, Blocks.SNOW_BLOCK)) block(block.defaultBlockState());
        int fluid = block(settings.defaultFluid());
        for (var key : List.of(Noises.SURFACE, Noises.SURFACE_SECONDARY, Noises.CLAY_BANDS_OFFSET,
                Noises.BADLANDS_SURFACE, Noises.BADLANDS_PILLAR, Noises.BADLANDS_PILLAR_ROOF,
                Noises.ICEBERG_SURFACE, Noises.ICEBERG_PILLAR, Noises.ICEBERG_PILLAR_ROOF)) noise(key);
        var source = generator.getBiomeSource();
        boolean regionalSource = RegionalClimate.supports(source);
        seed = ByteBuffer.allocate(TREE_OFFSET + (regionalSource ? 4 : 1) * ClimateTree.MAX_NODES * 64)
                .order(ByteOrder.LITTLE_ENDIAN);
        regional = regionalSource ? RegionalClimate.capture(source, seed) : null;
        tree = regionalSource ? null : ClimateTree.capture(source, this.biomes, seed);
        surface = new SurfaceBackend(this);
        density = new DensityBackend(this, surface.ores());
        int xs = density.xzStride(), ys = density.yStride();
        if (xs < 1 || xs > 16 || (xs & (xs - 1)) != 0 || ys < 1 || (ys & (ys - 1)) != 0
                || ((minY | height) & (ys - 1)) != 0 || density.channels() > 16 || density.columns() > 16)
            throw new IllegalArgumentException("unsupported interpolation lattice");
        if (settings.useLegacyRandomSource() && !surface.ores().isEmpty())
            throw new IllegalArgumentException("legacy ore RNG");
        code = new byte[STAGES.length][];
        for (int i = 0; i < code.length; i++) {
            String stage = STAGES[i];
            if (stage.equals("material") && surface.table != null) stage = "material_table";
            if (stage.equals("search") && regional != null) stage = "search_regions";
            String path = "/gpu/" + stage + ".spv";
            try (var resource = TerrainModel.class.getResourceAsStream(path)) {
                if (resource == null) throw new IllegalStateException("missing shader library " + path);
                var module = new Spirv(resource.readAllBytes());
                density.emit(module);
                surface.emit(module);
                code[i] = module.finish();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        Noise[] noises = new Noise[keys.size()];
        for (int i = 0; i < keys.size(); i++) noises[i] = stack(keys.get(i));
        siteCount = NoiseSeed.fill(seed, state, noises, blend, sites.toArray(NoiseSeed.Site[]::new),
                gradients.toArray(Identifier[]::new), palette, this.biomes, minY, height, ys, settings.useLegacyRandomSource());
        EndHeight.fill(seed, state.seed());
        seed.limit(TREE_OFFSET + seed.getInt(TREE_OFFSET - 4) * 64);
        push[5] = minY;
        push[6] = height;
        push[7] = settings.seaLevel();
        push[8] = density.channels();
        push[9] = density.columns();
        push[10] = xs;
        push[11] = ys;
        push[12] = density.topStride();
        push[13] = density.topBottom();
        push[14] = settings.aquifers().isPresent() ? 1 : 0;
        push[15] = settings.useLegacyRandomSource() ? 1 : 0;
        push[16] = fluid;
        push[17] = index(Biomes.ERODED_BADLANDS);
        push[18] = index(Biomes.FROZEN_OCEAN);
        push[19] = index(Biomes.DEEP_FROZEN_OCEAN);
        push[20] = palette.indexOf(Blocks.DIRT.defaultBlockState());
        mask(21, Heightmap.Types.OCEAN_FLOOR_WG.isOpaque());
        mask(23, s -> !s.getFluidState().isEmpty());
        mask(25, s -> s.is(BlockTags.UNCARVABLE));
        push[27] = density.tallChannels();
    }

    private void mask(int word, Predicate<BlockState> test) {
        long high = 0;
        for (int id = 0; id < palette.size(); id++) {
            if (!test.test(palette.get(id))) continue;
            if (id < 64) push[word + (id >>> 5)] |= 1 << (id & 31);
            else high |= 1L << (id - 64);
        }
        seed.putLong(NoiseSeed.HIGH_MASKS + (word - 21) * Integer.BYTES, high);
    }

    private int index(ResourceKey<Biome> biome) {
        for (int i = 0; i < biomes.size(); i++) if (biomes.get(i).is(biome)) return i;
        return -1;
    }

    int biome(Holder<Biome> holder) {
        return biomeIds.getOrDefault(holder, -1);
    }

    int block(BlockState state) { return intern(palette, state, NoiseSeed.MAX_BLOCKS); }
    int noise(ResourceKey<NormalNoise> key) { return intern(keys, key, NoiseSeed.MAX_STACKS); }
    int gradient(Identifier id) { return intern(gradients, id, NoiseSeed.MAX_GRADIENTS); }
    int axisSite(int stack, double xs, double ys) { return intern(sites, new NoiseSeed.Site(stack, xs, ys), NoiseSeed.MAX_SITES); }

    void blended(BlendedNoise decoded) {
        if (blend != null && !blend.equals(decoded)) throw new IllegalArgumentException("multiple blended stacks");
        blend = decoded;
    }

    private static <T> int intern(List<T> list, T key, int limit) {
        int id = list.indexOf(key);
        if (id >= 0) return id;
        if (list.size() >= limit) throw new IllegalArgumentException("terrain table full: " + key);
        list.add(key);
        return list.size() - 1;
    }

    @SuppressWarnings("unchecked")
    private Noise stack(ResourceKey<NormalNoise> key) {
        if (key != Noises.TEMPERATURE_NETHER && key != Noises.VEGETATION_NETHER) return random.getOrCreateNoise(key);
        try {
            var field = RandomState.class.getDeclaredField("noises");
            field.setAccessible(true);
            var lookup = (HolderGetter<NormalNoise>) field.get(random);
            var rng = new LegacyRandomSource(random.seed() + (key == Noises.TEMPERATURE_NETHER ? 0 : 1));
            return lookup.getOrThrow(key).value().createForLegacyNetherBiome(rng);
        } catch (ReflectiveOperationException e) {
            throw new IllegalArgumentException("cannot read Nether biome noises", e);
        }
    }
}
