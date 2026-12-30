package io.github.furrymileon.overclocked.mixin.gpu;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.furrymileon.overclocked.gpu.GpuStatus;
import io.github.furrymileon.overclocked.gpu.GpuTerrain;
import io.github.furrymileon.overclocked.gpu.RegionalClimate;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.CachedChunkBiomeResolver;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.concurrent.CompletableFuture;

@Mixin(ChunkGenerator.class)
abstract class NoiseBiomesMixin {
    @Shadow protected abstract void doCreateNoiseBiomes(Blender blender, RandomState state, ProtoChunk chunk,
                                                         PalettedContainerFactory factory);

    // TerraBlender can be the generator's direct source, not just a delegate of
    // Lithostitched. Only the source captured by this exact chunk's scope matches.
    @WrapOperation(method = "doCreateNoiseBiomes", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/biome/BiomeSource;createResolverForChunk(Lnet/minecraft/world/level/biome/Climate$Sampler;IIIIII)Lnet/minecraft/world/level/biome/NoiseBiomeResolver;"))
    private NoiseBiomeResolver chunkgen$regional(BiomeSource source, Climate.Sampler sampler, int x, int y, int z,
                                                 int w, int h, int l, Operation<NoiseBiomeResolver> original) {
        var batch = RegionalClimate.current(source, x, y, z, w, h, l);
        if (batch == null) return original.call(source, sampler, x, y, z, w, h, l);
        if (!GpuStatus.check()) return batch.bind(null);
        var resolver = original.call(source, sampler, x, y, z, w, h, l);
        batch.verifyVolume(sampler);
        return batch.bind(resolver);
    }

    @Inject(method = "createNoiseBiomes", at = @At("HEAD"), cancellable = true)
    private void chunkgen$noise(RandomState state, Blender blender, ProtoChunk chunk, PalettedContainerFactory factory,
                                CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        if (!GpuTerrain.active() || !((Object) this instanceof NoiseBasedChunkGenerator generator) || !blender.isEmpty()) return;
        var result = GpuTerrain.noise(generator, state, chunk, factory, () -> {
            doCreateNoiseBiomes(blender, state, chunk, factory);
            return chunk;
        });
        if (result != null) cir.setReturnValue(result);
    }

    @Inject(method = "createBiomes", at = @At("HEAD"), cancellable = true)
    private void chunkgen$zoom(NoiseBiomeResolver resolver, RandomState state, ChunkAccess chunk,
                               CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        if (!GpuTerrain.active() || !((Object) this instanceof NoiseBasedChunkGenerator generator) || !(chunk instanceof ProtoChunk proto)) return;
        var result = GpuTerrain.zoom(generator, state, proto, resolver, () -> {
            chunk.fillBiomes(new CachedChunkBiomeResolver(chunk, resolver, BiomeManager.obfuscateSeed(state.seed())));
            return chunk;
        });
        if (result != null) cir.setReturnValue(result);
    }
}
