// SPDX-License-Identifier: LGPL-3.0-only
package io.github.furrymileon.overclocked.mixin.lux;

import ca.spottedleaf.starlight.common.light.StarLightInterface.LightQueue.ChunkTasks;
import io.github.furrymileon.overclocked.lux.TicketClaim;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(ChunkTasks.class)
abstract class TicketClaimMixin implements TicketClaim {
    @Unique private boolean overclocked$claimed;

    @Override
    public synchronized boolean overclocked$claimTicket() {
        if (overclocked$claimed) return false;
        overclocked$claimed = true;
        return true;
    }
}
