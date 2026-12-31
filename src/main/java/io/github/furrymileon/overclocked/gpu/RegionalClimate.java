package io.github.furrymileon.overclocked.gpu;

import io.github.furrymileon.overclocked.Overclocked;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import org.spongepowered.asm.mixin.transformer.meta.MixinMerged;
import org.slf4j.LoggerFactory;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;

/** The region map is two dimensional. Each tree has its own worker-local tie history. */
public final class RegionalClimate {
    private static final String INJECTOR = "dev.worldgen.lithostitched.impl.worldgen.biomeinjector.internal.InjectorBiomeSource";
    private static final ResourceKey<Biome> DEFERRED = ResourceKey.create(Registries.BIOME,
            Identifier.fromNamespaceAndPath("terrablender", "deferred_placeholder"));
    static final ScopedValue<Batch> CURRENT = ScopedValue.newInstance();
    static final int STRIDE = 9;
    // This exact Fabric accessor adds a mutable registry-build flag only. Other
    // revisions or mixins that may change the resolver remain on the CPU.
    static boolean registryAccessor(String mixin) {
        return mixin.equals("net.fabricmc.fabric.mixin.biome.MultiNoiseBiomeSourceMixin")
                && Overclocked.reviewedClass(mixin, "f2b84e8ee8427bf5c41f5b76783153dc0dd6de421c54aa2a581310b806f78688");
    }

    private final BiomeSource delegate;
    private final ClimateTree[] trees;
    private final MethodHandle uniqueness, positional;
    private final Origin origin;

    // TerraBlender clones the source and parameter list in doCreateNoiseBiomes.
    // The clone has a new Area cache, but the same region factory and R-trees,
    // including their worker-local previous leaves. Never accept a different forest.
    private record Origin(VarHandle forest, VarHandle factory, Object trees, Object supplier) {
        static Origin capture(Object parameters) throws ReflectiveOperationException {
            var type = Climate.ParameterList.class;
            var access = MethodHandles.privateLookupIn(type, MethodHandles.lookup());
            var forest = access.unreflectVarHandle(type.getDeclaredField("uniqueTrees"));
            var factory = access.unreflectVarHandle(type.getDeclaredField("newUniqueness"));
            return new Origin(forest, factory, forest.get(parameters), factory.get(parameters));
        }

        boolean matches(BiomeSource source) {
            if (source.getClass() != MultiNoiseBiomeSource.class) return false;
            try {
                var parameters = ClimateTree.parameters((MultiNoiseBiomeSource) source);
                return parameters != null && forest.get(parameters) == trees && factory.get(parameters) == supplier;
            } catch (ReflectiveOperationException unavailable) {
                return false;
            }
        }
    }

    private RegionalClimate(BiomeSource delegate, ClimateTree[] trees, MethodHandle uniqueness, MethodHandle positional, Origin origin) {
        this.origin = origin;
        this.delegate = delegate;
        this.trees = trees;
        this.uniqueness = uniqueness;
        this.positional = positional;
    }

    static boolean supports(BiomeSource source) {
        if (source.getClass() == MultiNoiseBiomeSource.class) {
            boolean extended = false;
            for (Class<?> type : source.getClass().getInterfaces()) {
                if (type.getName().equals("terrablender.worldgen.IExtendedMultiNoiseBiomeSource")) extended = true;
            }
            if (!extended) return false;
        } else if (!source.getClass().getName().equals(INJECTOR) || !Overclocked.enabled("lithostitched.quart-rules")
                || !Overclocked.enabled("lithostitched.density-volumes")) return false;
        return Overclocked.enabled("terrablender.regions") && Overclocked.enabled("c2me.climate");
    }

    static RegionalClimate capture(BiomeSource source, ByteBuffer seed) {
        try {
            Object direct = source instanceof MultiNoiseBiomeSource ? source : source.getClass().getMethod("directDelegate").invoke(source);
            if (!(direct instanceof MultiNoiseBiomeSource multi) || direct.getClass() != MultiNoiseBiomeSource.class) return null;
            for (Class<?> type : new Class<?>[]{MultiNoiseBiomeSource.class, Climate.ParameterList.class}) {
                for (var method : type.getDeclaredMethods()) {
                    var merged = method.getDeclaredAnnotation(MixinMerged.class);
                    if (merged == null) continue;
                    String name = merged.mixin();
                    if (!name.startsWith("com.ishland.c2me.") && !name.startsWith("io.github.furrymileon.overclocked.mixin.c2me.")
                            && !name.equals("terrablender.mixin.MixinMultiNoiseBiomeSource") && !name.equals("terrablender.mixin.MixinParameterList")
                            && !name.equals("terrablender.mixin.MultiNoiseBiomeSourceAccess")
                            && !registryAccessor(name)
                            && !name.equals("dev.worldgen.lithostitched.mixin.common.MultiNoiseBiomeSourceAccessor")
                            && !name.equals("dev.worldgen.lithostitched.mixin.common.mnbs.MNBSMixin")
                            && !name.equals("dev.worldgen.lithostitched.mixin.common.mnbs.ParameterListAccessor")) {
                        LoggerFactory.getLogger("Chunkgen Overclocked").info("Foreign biome mixin {}", name);
                        return null;
                    }
                }
            }
            var parameters = ClimateTree.parameters(multi);
            var type = Climate.ParameterList.class;
            if (parameters == null || parameters.getClass() != type || !(boolean) type.getMethod("isInitialized").invoke(parameters)) return null;
            var lookup = MethodHandles.publicLookup();
            var uniqueness = lookup.unreflect(type.getMethod("getUniqueness", int.class, int.class, int.class)).bindTo(parameters);
            var positional = lookup.unreflect(type.getMethod("findValuePositional", Climate.TargetPoint.class,
                    int.class, int.class, int.class)).bindTo(parameters);
            var get = type.getMethod("getTree", int.class);
            var trees = new ClimateTree[(int) type.getMethod("getTreeCount").invoke(parameters)];
            for (int i = 0; i < trees.length; i++) {
                trees[i] = ClimateTree.append(get.invoke(parameters, i), null, seed);
                if (trees[i] == null) {
                    LoggerFactory.getLogger("Chunkgen Overclocked").info("Unsupported tree {} after {} nodes", i, seed.getInt(NoiseSeed.NODE_COUNT));
                    seed.putInt(NoiseSeed.NODE_COUNT, 0);
                    return null;
                }
            }
            LoggerFactory.getLogger("Chunkgen Overclocked").info("GPU regional climate: {} trees, {} nodes", trees.length, seed.getInt(NoiseSeed.NODE_COUNT));
            return new RegionalClimate(multi, trees, uniqueness, positional, Origin.capture(parameters));
        } catch (ReflectiveOperationException | SecurityException unavailable) {
            LoggerFactory.getLogger("Chunkgen Overclocked").info("Unsupported regional access", unavailable);
            seed.putInt(NoiseSeed.NODE_COUNT, 0);
            return null;
        }
    }

    public static Batch current(BiomeSource source, int x, int y, int z, int w, int h, int l) {
        if (!CURRENT.isBound()) return null;
        Batch batch = CURRENT.get();
        if (w != 4 || l != 4 || h * 4 != batch.model.height || x != batch.x || y != batch.y || z != batch.z) return null;
        var region = batch.model.regional;
        return region.delegate == source || region.origin.matches(source) ? batch : null;
    }

    public static final class Batch implements NoiseBiomeResolver {
        private final TerrainModel model;
        private final ClimateTree[] columns = new ClimateTree[16];
        final int[] data;
        private int x, y, z;
        private NoiseBiomeResolver oracle;
        boolean comparing;
        String mismatch;
        int resolved;

        Batch(TerrainModel model) {
            this.model = model;
            data = new int[model.quarts * STRIDE];
        }

        boolean prepare(int chunkX, int chunkZ) {
            x = chunkX * 4;
            z = chunkZ * 4;
            y = model.minY >> 2;
            resolved = 0;
            mismatch = null;
            var region = model.regional;
            try {
                for (int col = 0; col < 16; col++) {
                    int id = (int) region.uniqueness.invokeExact(x + (col & 3), y, z + (col >>> 2));
                    if (id < 0 || id >= region.trees.length) return false;
                    columns[col] = region.trees[id];
                }
            } catch (RuntimeException | Error failure) {
                throw failure;
            } catch (Throwable failure) {
                throw new IllegalStateException("TerraBlender region lookup failed", failure);
            }
            return true;
        }

        int root(int col) { return columns[col].root; }

        boolean valid() {
            for (int i = 0; i < model.quarts; i++) {
                ClimateTree tree = columns[i & 15];
                if (!tree.valid((data[i * STRIDE + 6] & Integer.MAX_VALUE) - tree.root)) return false;
            }
            return true;
        }

        public boolean comparing() { return comparing; }

        /** A scalar target can differ from the volume used by the underlying
         * MultiNoise source. Check the latter even on deferred and tied leaves. */
        public void verifyVolume(Climate.Sampler sampler) {
            var volume = new DensityVolume(4, model.height / 4, 4, x * 4, y * 4, z * 4, 4, 4, 4);
            var channels = new DensitySampler.Bound[]{sampler.temperature(), sampler.humidity(),
                    sampler.continentalness(), sampler.erosion(), sampler.depth(), sampler.weirdness()};
            var buffer = DensityBuffer.createUnpooled(model.quarts);
            for (int axis = 0; axis < channels.length; axis++) {
                channels[axis].sampleVolume(buffer, volume);
                for (int i = 0; i < model.quarts; i++) {
                    float sample = buffer.get(volume.indexUnchecked(i & 3, i >>> 4, (i >>> 2) & 3));
                    if (Climate.quantizeCoord(sample) != data[i * STRIDE + axis]) {
                        mismatch = "climate volume at " + x + "," + y + "," + z + " quart " + i + " axis " + axis;
                        return;
                    }
                }
            }
        }

        public NoiseBiomeResolver bind(NoiseBiomeResolver oracle) {
            this.oracle = oracle;
            return this;
        }

        private int at(int qx, int qy, int qz) {
            return STRIDE * ((qy - y) * 16 + (qz - z) * 4 + qx - x);
        }

        private Climate.TargetPoint target(int at) {
            return new Climate.TargetPoint(data[at], data[at+1], data[at+2], data[at+3], data[at+4], data[at+5]);
        }

        public Climate.TargetPoint sample(Climate.Sampler sampler, int qx, int qy, int qz) {
            int at = at(qx, qy, qz);
            if (data[at+6] < 0) return sampler.sample(qx, qy, qz);
            var point = target(at);
            if (oracle == null) return point;
            var expected = sampler.sample(qx, qy, qz);
            if (mismatch == null && !expected.equals(point)) mismatch = "scalar climate at " + qx + "," + qy + "," + qz;
            return expected;
        }

        @Override public Holder<Biome> getNoiseBiome(int qx, int qy, int qz) {
            int at = at(qx, qy, qz);
            var tree = columns[(qz - z) * 4 + qx - x];
            int node = tree.winner(data, at, model.seed);
            var value = tree.value(node);
            resolved++;
            if (oracle != null) {
                var expected = oracle.getNoiseBiome(qx, qy, qz);
                if (mismatch == null && (tree.candidate() != node || (!value.is(DEFERRED) && expected != value)))
                    mismatch = "regional climate leaf at " + qx + "," + qy + "," + qz;
                return expected;
            }
            if (!value.is(DEFERRED)) {
                tree.advance(node);
                return value;
            }
            // Let the mod advance both trees when it delegates to the default region.
            try {
                @SuppressWarnings("unchecked") var result = (Holder<Biome>) (Object) model.regional.positional.invokeExact(target(at), qx, qy, qz);
                return result;
            } catch (RuntimeException | Error failure) {
                throw failure;
            } catch (Throwable failure) {
                throw new IllegalStateException("TerraBlender deferred lookup failed", failure);
            }
        }
    }
}
