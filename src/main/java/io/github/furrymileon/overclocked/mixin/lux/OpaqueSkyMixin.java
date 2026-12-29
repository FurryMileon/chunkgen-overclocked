// SPDX-License-Identifier: LGPL-3.0-only
package io.github.furrymileon.overclocked.mixin.lux;

import ca.spottedleaf.starlight.common.light.SkyStarLightEngine;
import com.llamalad7.mixinextras.sugar.Local;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SkyStarLightEngine.class)
abstract class OpaqueSkyMixin {
    @Inject(method = "calculateLightValue", cancellable = true, at = @At(value = "INVOKE",
            target = "Lca/spottedleaf/starlight/common/blockstate/ExtendedAbstractBlockState;scalablelux$isConditionallyFullOpaque()Z",
            ordinal = 0))
    private void overclocked$opaqueSky(CallbackInfoReturnable<Integer> cir, @Local(name = "opacity") int opacity) {
        if (opacity >= 15) cir.setReturnValue(0);
    }
}
