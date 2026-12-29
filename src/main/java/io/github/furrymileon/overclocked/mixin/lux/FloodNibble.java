// SPDX-License-Identifier: LGPL-3.0-only
package io.github.furrymileon.overclocked.mixin.lux;

import ca.spottedleaf.starlight.common.light.SWMRNibbleArray;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(SWMRNibbleArray.class)
public interface FloodNibble {
    @Invoker("swapUpdatingAndMarkDirty") void overclocked$detach();
    @Accessor("storageUpdating") byte[] overclocked$writableBytes();
}
