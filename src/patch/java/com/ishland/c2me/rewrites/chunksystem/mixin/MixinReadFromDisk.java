// SPDX-License-Identifier: LGPL-3.0-only
package com.ishland.c2me.rewrites.chunksystem.mixin;

import com.ishland.c2me.rewrites.chunksystem.common.LightWork;
import com.ishland.c2me.rewrites.chunksystem.common.statuses.ReadFromDisk;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.world.ServerLightingProvider;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.concurrent.CompletableFuture;

@Mixin(value = ReadFromDisk.class, priority = 500)
abstract class MixinReadFromDisk {
    @WrapOperation(method = "syncWithLightEngine", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/server/world/ServerLightingProvider;enqueue(II)Ljava/util/concurrent/CompletableFuture;"))
    private CompletableFuture<?> overclocked$waitForLight(ServerLightingProvider engine, int x, int z,
                                                         Operation<CompletableFuture<?>> original) {
        return LightWork.VANILLA ? LightWork.barrier(engine, x, z) : original.call(engine, x, z);
    }
}
