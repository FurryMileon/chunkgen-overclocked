// SPDX-License-Identifier: LGPL-3.0-only
package io.github.furrymileon.overclocked.mixin.lux;

import ca.spottedleaf.starlight.common.light.StarLightInterface;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(StarLightInterface.class)
abstract class LightLocksMixin {
    @ModifyArg(method = "schedulePropagation0", index = 4, at = @At(value = "INVOKE",
            target = "Lca/spottedleaf/starlight/common/thread/SchedulingUtil;scheduleTask(ILjava/lang/Runnable;III)V"))
    private int overclocked$writeRadius(int radius) {
        return 1;
    }
}
