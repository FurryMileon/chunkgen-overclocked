// SPDX-License-Identifier: LGPL-3.0-only
package io.github.furrymileon.overclocked.mixin.lux;

import ca.spottedleaf.starlight.common.light.SWMRNibbleArray;
import ca.spottedleaf.starlight.common.light.SWMRNibbleArray.SaveState;
import java.util.Arrays;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(SWMRNibbleArray.class)
abstract class SnapshotMixin {
    @Shadow protected volatile byte[] storageVisible;
    @Shadow protected volatile int stateVisible;
    @Shadow public abstract boolean isNullNibbleVisible();
    @Shadow public abstract boolean isUninitialisedVisible();
    @Shadow public abstract boolean isInitialisedVisible();
    @Unique private static final byte[] OVERCLOCKED_ZERO = new byte[SWMRNibbleArray.ARRAY_SIZE];
    @Unique private static final SaveState OVERCLOCKED_EMPTY = new SaveState(null, 1);

    @Overwrite
    public SaveState getSaveState(boolean copy) {
        synchronized (this) {
            if (isNullNibbleVisible()) return null;
            if (isUninitialisedVisible()) return OVERCLOCKED_EMPTY;
            byte[] data = storageVisible;
            if (Arrays.equals(data, OVERCLOCKED_ZERO)) return isInitialisedVisible() ? OVERCLOCKED_EMPTY : null;
            return new SaveState(copy ? data.clone() : data, stateVisible);
        }
    }
}
