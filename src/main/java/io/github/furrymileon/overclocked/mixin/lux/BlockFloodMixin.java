// SPDX-License-Identifier: LGPL-3.0-only
package io.github.furrymileon.overclocked.mixin.lux;

import ca.spottedleaf.starlight.common.light.BlockStarLightEngine;
import ca.spottedleaf.starlight.common.light.StarLightEngine;
import io.github.furrymileon.overclocked.lux.InitialLight;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(BlockStarLightEngine.class)
abstract class BlockFloodMixin extends StarLightEngine {
    @Unique private InitialLight overclocked$light;

    protected BlockFloodMixin(boolean sky, Level world) {
        super(sky, world);
    }

    @Inject(method = "lightChunk", at = @At(value = "INVOKE", ordinal = 0,
            target = "Lca/spottedleaf/starlight/common/light/BlockStarLightEngine;performLightIncrease(Lnet/minecraft/world/level/chunk/LightChunkGetter;)V"))
    private void overclocked$spreadDenseSources(CallbackInfo ci) {
        if (isClientSide || increaseQueueInitialLength < 64) return;
        if (overclocked$light == null) overclocked$light = new InitialLight(nibbleCache.length);
        overclocked$light.propagateBlock((InitialEngine) this);
    }
}
