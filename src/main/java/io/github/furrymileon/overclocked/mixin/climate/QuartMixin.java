package io.github.furrymileon.overclocked.mixin.climate;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import io.github.furrymileon.overclocked.climate.QuartPoints;
import io.github.furrymileon.overclocked.gpu.GpuStatus;
import io.github.furrymileon.overclocked.gpu.RegionalClimate;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "dev.worldgen.lithostitched.impl.worldgen.biomeinjector.internal.InjectorBiomeSource", remap = false)
abstract class QuartMixin {
    @WrapOperation(method = "createResolverForChunk", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/biome/BiomeSource;createResolverForChunk(Lnet/minecraft/world/level/biome/Climate$Sampler;IIIIII)Lnet/minecraft/world/level/biome/NoiseBiomeResolver;"))
    private NoiseBiomeResolver overclocked$bounded(BiomeSource source, Climate.Sampler sampler,
            int x, int y, int z, int w, int h, int l, Operation<NoiseBiomeResolver> call) {
        var batch = RegionalClimate.current(source, x, y, z, w, h, l);
        if (batch != null && !GpuStatus.check()) return batch.bind(null);
        var original = call.call(source, sampler, x, y, z, w, h, l);
        if (batch != null) {
            batch.verifyVolume(sampler);
            return batch.bind(original);
        }
        return w == 4 && l == 4 && h > 0 && h <= 1024 ? new QuartPoints(original, sampler, x, y, z, w, h, l) : original;
    }

    @WrapOperation(method = "getNoiseBiome", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/biome/Climate$Sampler;sample(III)Lnet/minecraft/world/level/biome/Climate$TargetPoint;"))
    private Climate.TargetPoint overclocked$quart(Climate.Sampler sampler, int x, int y, int z,
            Operation<Climate.TargetPoint> original, @Local(argsOnly = true) NoiseBiomeResolver resolver) {
        if (resolver instanceof RegionalClimate.Batch batch) return batch.sample(sampler, x, y, z);
        return resolver instanceof QuartPoints points ? points.sample(sampler, x, y, z) : original.call(sampler, x, y, z);
    }
}
