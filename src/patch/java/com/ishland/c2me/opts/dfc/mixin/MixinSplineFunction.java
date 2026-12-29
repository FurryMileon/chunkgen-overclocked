package com.ishland.c2me.opts.dfc.mixin;

import com.ishland.c2me.opts.dfc.common.CurveKernel;
import net.minecraft.world.gen.densityfunction.DensityFunction;
import net.minecraft.world.gen.densityfunction.SplineDensityFunction;
import net.minecraft.world.gen.sampler.Sampler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SplineDensityFunction.class)
abstract class MixinSplineFunction {
    @Inject(method = "compile", at = @At("HEAD"), cancellable = true)
    private void c2me$bindCurve(DensityFunction.CompileContext context, CallbackInfoReturnable<Sampler> result) {
        Sampler sampler = CurveKernel.bind(((SplineDensityFunction) (Object) this).spline(), context);
        if (sampler != null) result.setReturnValue(sampler);
    }
}
