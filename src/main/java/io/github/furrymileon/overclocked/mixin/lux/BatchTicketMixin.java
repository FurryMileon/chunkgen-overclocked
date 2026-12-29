// SPDX-License-Identifier: LGPL-3.0-only
package io.github.furrymileon.overclocked.mixin.lux;

import ca.spottedleaf.starlight.common.light.vanillainterface.ThreadedLevelLightEngineVanillaInterface;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import io.github.furrymileon.overclocked.lux.TicketClaim;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ThreadedLevelLightEngineVanillaInterface.class)
abstract class BatchTicketMixin {
    @ModifyExpressionValue(method = "scalablelux$queueTaskForSection", at = @At(value = "INVOKE",
            target = "Ljava/util/function/Supplier;get()Ljava/lang/Object;", ordinal = 1))
    private Object overclocked$claimBatch(Object batch) {
        return batch != null && ((TicketClaim) batch).overclocked$claimTicket() ? batch : null;
    }
}
