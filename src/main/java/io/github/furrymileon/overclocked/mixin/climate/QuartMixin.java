package io.github.furrymileon.overclocked.mixin.climate;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import io.github.furrymileon.overclocked.climate.QuartPoints;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "dev.worldgen.lithostitched.impl.worldgen.biomeinjector.internal.InjectorBiomeSource", remap = false)
abstract class QuartMixin {
    @ModifyExpressionValue(method = "createResolverForChunk", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/biome/BiomeSource;createResolverForChunk(Lnet/minecraft/world/level/biome/Climate$Sampler;IIIIII)Lnet/minecraft/world/level/biome/NoiseBiomeResolver;"))
    private NoiseBiomeResolver overclocked$bounded(NoiseBiomeResolver original, Climate.Sampler sampler,
            int x, int y, int z, int w, int h, int l) {
        return w == 4 && l == 4 && h > 0 && h <= 1024 ? new QuartPoints(original, sampler, x, y, z, w, h, l) : original;
    }

    @WrapOperation(method = "getNoiseBiome", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/biome/Climate$Sampler;sample(III)Lnet/minecraft/world/level/biome/Climate$TargetPoint;"))
    private Climate.TargetPoint overclocked$quart(Climate.Sampler sampler, int x, int y, int z,
            Operation<Climate.TargetPoint> original, @Local(argsOnly = true) NoiseBiomeResolver resolver) {
        return resolver instanceof QuartPoints points ? points.sample(sampler, x, y, z) : original.call(sampler, x, y, z);
    }
}
