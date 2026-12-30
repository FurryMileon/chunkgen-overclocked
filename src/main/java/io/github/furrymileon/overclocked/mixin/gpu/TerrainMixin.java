package io.github.furrymileon.overclocked.mixin.gpu;

import io.github.furrymileon.overclocked.Overclocked;
import io.github.furrymileon.overclocked.gpu.GpuStatus;
import io.github.furrymileon.overclocked.gpu.GpuTerrain;
import net.minecraft.core.Holder;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.context.ContextMap;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.ChunkTerrainBuilder;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Set;
import java.util.concurrent.CompletableFuture;

@Mixin(NoiseBasedChunkGenerator.class)
abstract class TerrainMixin {
    @Shadow protected abstract NoiseChunk createNoiseChunk(RandomState state, DensityVolume volume, ContextMap fields);
    @Shadow protected abstract CarvingMask generateCarvingMask(ChunkAccess chunk, Blender blender, RandomState state,
            WorldGenRegion region, NoiseBiomeResolver resolver, LevelHeightAccessor level, VerticalAnchor.Context anchors);

    @Inject(method = "buildTerrain(Lnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/world/level/levelgen/blending/Blender;Lnet/minecraft/world/level/levelgen/RandomState;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/server/level/WorldGenRegion;Ljava/util/Set;)Ljava/util/concurrent/CompletableFuture;",
            at = @At("HEAD"), cancellable = true)
    private void chunkgen$submit(ChunkAccess chunk, Blender blender, RandomState random, StructureManager structures,
                                 WorldGenRegion region, Set<Holder<Biome>> biomes,
                                 CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        var generator = (NoiseBasedChunkGenerator) (Object) this;
        if (!GpuTerrain.active() || !(chunk instanceof ProtoChunk proto)) return;
        // DH's StepTerrain discards the returned future. Never let its feature pass
        // start before publication, or submit asynchronously for an unreviewed region.
        boolean distant = region.getClass() != WorldGenRegion.class
                && region.getClass().getName().startsWith("com.seibel.distanthorizons.");
        if (distant && !Overclocked.enabled("dh.column-runs")) return;
        try (var ticket = GpuTerrain.claim(generator, random, proto, blender)) {
            if (ticket == null) {
                GpuStatus.fallback(1);
                return;
            }
            var settings = generator.generatorSettings().value();
            var pos = proto.getPos();
            var beard = Beardifier.forStructuresInChunk(structures, pos);
            var fields = ContextMap.builder().set(Beardifier.CONTEXT_KEY, beard).build();
            var context = SamplerContext.builder().setUserFields(fields).build();
            var climate = settings.noiseRouter().createClimateSampler(random.samplersWithContext(context));
            var resolver = generator.getBiomeSource().createResolver(climate);
            var mask = generateCarvingMask(proto, blender, random, region, resolver,
                    proto.getHeightAccessorForGeneration(), random.verticalAnchors());
            var result = ticket.submit(beard, mask, () -> {
                var volume = new DensityVolume(16, proto.getHeight(), 16, pos.getMinBlockX(), proto.getMinY(), pos.getMinBlockZ());
                try (var noise = createNoiseChunk(random, volume, fields)) {
                    var builder = new ChunkTerrainBuilder(random, noise.cachingSamplers(), noise.volumeWithBlocks(),
                            settings.materialRule().value(), proto, biomes);
                    builder.fillChunk(proto, noise, mask);
                }
                return proto;
            });
            if (distant) result.join();
            cir.setReturnValue(result);
        }
    }
}
