// SPDX-License-Identifier: LGPL-3.0-only
package io.github.furrymileon.overclocked.mixin.lux;

import ca.spottedleaf.starlight.common.light.SkyStarLightEngine;
import java.util.Arrays;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SkyStarLightEngine.class)
abstract class SkyCleanupMixin {
    @Shadow @Final protected int[] heightMapBlockChange;

    @Inject(method = "propagateBlockChanges", at = @At("HEAD"))
    private void overclocked$clearPartialColumns(CallbackInfo ci) {
        Arrays.fill(heightMapBlockChange, Integer.MIN_VALUE);
    }
}
