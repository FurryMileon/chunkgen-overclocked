package com.ishland.c2me.opts.worldgen.general.mixin.regionnoise;

import com.ishland.c2me.opts.worldgen.general.common.cave.PerlinLayers;
import com.ishland.c2me.opts.worldgen.general.common.regionnoise.NoisePlane;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.util.math.noise.NoiseSampler;
import net.minecraft.world.gen.densityfunction.NoiseDensityFunction;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(NoiseDensityFunction.XzShiftedSampler.class)
abstract class MixinClimatePlanes {
    @Shadow @Final private double yScale;
    @Unique private final ThreadLocal<NoisePlane> c2me$plane = ThreadLocal.withInitial(NoisePlane::new);

    @WrapOperation(method = "sample", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/util/math/noise/NoiseSampler;sample(DDD)F"))
    private float c2me$column(NoiseSampler noise, double x, double y, double z, Operation<Float> sample,
                              @Local(argsOnly = true, ordinal = 0) int bx, @Local(argsOnly = true, ordinal = 2) int bz) {
        if (yScale != 0 || !PerlinLayers.stock(noise) || !(noise instanceof PerlinLayers.Stack stack)
                || stack.c2me$plainLayers() == null) return sample.call(noise, x, y, z);
        int slot = (bx & 12) | (bz >>> 2 & 3);
        return c2me$plane.get().sample(slot, noise, x, y, z, sample);
    }
}
