// SPDX-License-Identifier: LGPL-3.0-only
package io.github.furrymileon.overclocked.mixin.lux;

import ca.spottedleaf.starlight.common.light.StarLightEngine;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.world.level.chunk.LightChunkGetter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(StarLightEngine.class)
abstract class EngineCleanupMixin {
    @Shadow protected int increaseQueueInitialLength;
    @Shadow protected int decreaseQueueInitialLength;
    @Shadow protected abstract void destroyCaches();

    @WrapMethod(method = "setupCaches")
    private void overclocked$guardSetup(LightChunkGetter source, int x, int y, int z, boolean relaxed,
                                        boolean outerRing, Operation<Void> original) {
        try {
            original.call(source, x, y, z, relaxed, outerRing);
        } catch (RuntimeException | Error failure) {
            destroyCaches();
            throw failure;
        }
    }

    @Inject(method = "destroyCaches", at = @At("HEAD"))
    private void overclocked$clearQueues(CallbackInfo ci) {
        increaseQueueInitialLength = decreaseQueueInitialLength = 0;
    }
}
