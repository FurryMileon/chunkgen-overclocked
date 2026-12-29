package io.github.furrymileon.overclocked.mixin.climate;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.furrymileon.overclocked.climate.ResolverVolumes;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensitySamplerSet;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;

import java.util.Map;

@Pseudo
@Mixin(targets = "dev.worldgen.lithostitched.impl.worldgen.biomeinjector.internal.InjectorBiomeSource", remap = false)
abstract class ResolverVolumesMixin {
    @ModifyExpressionValue(method = "createResolverForChunk", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/levelgen/RandomState;samplersWithContext(Lnet/minecraft/world/level/levelgen/densityfunction/SamplerContext;)Lnet/minecraft/world/level/levelgen/densityfunction/DensitySamplerSet;"))
    private DensitySamplerSet overclocked$bind(DensitySamplerSet samplers) {
        return new ResolverVolumes(samplers);
    }

    @WrapOperation(method = "lambda$createResolverForChunk$0", at = @At(value = "INVOKE", target =
            "Ldev/worldgen/lithostitched/impl/worldgen/biomeinjector/internal/InjectorBiomeSource;getDensitiesInChunk(Lnet/minecraft/world/level/levelgen/densityfunction/DensitySamplerSet;Lnet/minecraft/world/level/levelgen/densityfunction/DensityVolume;)Ljava/util/Map;"))
    private Map<DensityFunction, ?> overclocked$sample(@Coerce Object source, DensitySamplerSet samplers,
            DensityVolume volume, Operation<Map<DensityFunction, ?>> sample) {
        if (!(samplers instanceof ResolverVolumes cached)) return sample.call(source, samplers, volume);
        Map<DensityFunction, ?> result = cached.get(volume);
        if (result == null) {
            result = sample.call(source, samplers, volume);
            cached.bind(volume, result);
        }
        return result;
    }
}
