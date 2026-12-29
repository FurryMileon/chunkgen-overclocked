package com.ishland.c2me.opts.dfc.mixin;

import com.ishland.c2me.opts.dfc.common.DensityBudget;
import com.ishland.c2me.opts.dfc.common.VolumeCompiler;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.gen.densityfunction.DensityFunction;
import net.minecraft.world.gen.sampler.Sampler;
import net.minecraft.world.gen.sampler.SamplerCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(SamplerCache.class)
abstract class MixinFunctionCompiler implements DensityBudget.Owner {
    @Unique private boolean c2me$compileVolumes;

    @Override
    public void c2me$enableVolumeCompiler() {
        c2me$compileVolumes = true;
    }

    @WrapOperation(method = {"compile", "prepareCache"}, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/gen/densityfunction/DensityFunction;compile(Lnet/minecraft/world/gen/densityfunction/DensityFunction$CompileContext;)Lnet/minecraft/world/gen/sampler/Sampler;"))
    private Sampler c2me$compileVolume(DensityFunction function, DensityFunction.CompileContext context,
                                       Operation<Sampler> original) {
        Sampler sampler = original.call(function, context);
        return c2me$compileVolumes ? VolumeCompiler.compile((SamplerCache) (Object) this, sampler) : sampler;
    }
}
