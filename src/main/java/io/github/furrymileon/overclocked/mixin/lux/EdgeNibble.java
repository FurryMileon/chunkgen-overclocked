// SPDX-License-Identifier: LGPL-3.0-only
package io.github.furrymileon.overclocked.mixin.lux;

import ca.spottedleaf.starlight.common.light.SWMRNibbleArray;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(SWMRNibbleArray.class)
public interface EdgeNibble {
    @Accessor("storageUpdating") byte[] overclocked$updatingBytes();
}
