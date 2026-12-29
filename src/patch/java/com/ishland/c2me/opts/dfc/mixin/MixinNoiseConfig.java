package com.ishland.c2me.opts.dfc.mixin;

import com.ishland.c2me.opts.dfc.common.DensityBudget;
import io.github.furrymileon.overclocked.C2meSettings;
import net.minecraft.world.gen.noise.NoiseConfig;
import net.minecraft.world.gen.noise.NoiseRouter;
import net.minecraft.world.gen.sampler.SamplerCache;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = NoiseConfig.class, priority = 900)
abstract class MixinNoiseConfig {
    @Shadow @Final private NoiseRouter noiseRouter;
    @Shadow @Final private SamplerCache cache;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void c2me$selectCompiler(CallbackInfo ci) {
        if (C2meSettings.compileAllDimensions() || DensityBudget.worthwhile(noiseRouter.finalDensity())) {
            ((DensityBudget.Owner) cache).c2me$enableVolumeCompiler();
        }
    }
}
