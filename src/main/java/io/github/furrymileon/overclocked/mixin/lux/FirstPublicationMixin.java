// SPDX-License-Identifier: LGPL-3.0-only
package io.github.furrymileon.overclocked.mixin.lux;

import ca.spottedleaf.starlight.common.light.SWMRNibbleArray;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SWMRNibbleArray.class)
abstract class FirstPublicationMixin {
    @Shadow protected byte[] storageUpdating;
    @Shadow protected volatile byte[] storageVisible;

    @Inject(method = "updateVisible", at = @At(value = "FIELD", opcode = Opcodes.GETFIELD, ordinal = 0,
            target = "Lca/spottedleaf/starlight/common/light/SWMRNibbleArray;storageVisible:[B"))
    private void overclocked$adoptBuffer(CallbackInfoReturnable<Boolean> cir) {
        if (storageVisible == null) storageVisible = storageUpdating;
    }
}
