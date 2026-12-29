// SPDX-License-Identifier: LGPL-3.0-only
package io.github.furrymileon.overclocked.mixin.lux;

import ca.spottedleaf.starlight.common.integration.v0.ChunkSystemHooks;
import io.github.furrymileon.overclocked.lux.ReaderPolicy;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(value = ChunkSystemHooks.class, priority = 900)
abstract class ReaderPolicyMixin implements ReaderPolicy {
    private static boolean canScanBlockSources() {
        return false;
    }

    private static boolean canScanSkySources() {
        return false;
    }

    @Override
    public boolean overclocked$plainBlocks() {
        return canScanBlockSources();
    }

    @Override
    public boolean overclocked$plainSky() {
        return canScanSkySources();
    }
}
