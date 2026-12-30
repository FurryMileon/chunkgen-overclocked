/*
 * SPDX-License-Identifier: LGPL-3.0-only
 *
 * This file is a part of Concurrent Chunk Management Engine,
 * a mod designed to improve the chunk performance of Minecraft.
 *
 * Copyright (c) 2021-2026 ishland
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as
 * published by the Free Software Foundation, version 3 only.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.ishland.c2me.rewrites.chunksystem.mixin;

import com.ishland.c2me.base.common.util.WorldgenMixins;
import com.ishland.c2me.base.mixin.access.IThreadedAnvilChunkStorage;
import com.ishland.c2me.rewrites.chunksystem.common.Config;
import com.ishland.c2me.rewrites.chunksystem.common.NewChunkHolderVanillaInterface;
import com.ishland.c2me.rewrites.chunksystem.common.statuses.ServerAccessible;
import com.ishland.flowsched.scheduler.ItemHolder;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.furrymileon.overclocked.OperationHooks;
import net.minecraft.server.world.ChunkHolder;
import net.minecraft.server.world.ServerChunkLoadingManager;
import net.minecraft.server.world.ServerChunkManager;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerChunkManager.class)
public abstract class MixinServerChunkManager {

    @Shadow @Final private Thread serverThread;

    @Shadow @Final public ServerChunkLoadingManager chunkLoadingManager;

    @Unique
    private boolean c2me$useFullIndex;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void c2me$checkFullIndex(CallbackInfo ci) {
        c2me$useFullIndex = !Config.delayFullChunkEvents && !io.github.furrymileon.overclocked.PatchOptions.syncEntityManager
                && ((Object) this).getClass() == ServerChunkManager.class && chunkLoadingManager.getClass() == ServerChunkLoadingManager.class
                && WorldgenMixins.forwardsLocalOperation("full-holder-lookup", "c2me.scheduler",
                        ServerChunkManager.class, "getWorldChunk:getChunkNow")
                && WorldgenMixins.unmodified(ServerChunkManager.class, "getChunkHolder")
                && WorldgenMixins.unmodified(ServerChunkLoadingManager.class, "getChunkHolder", "getCurrentChunkHolder")
                && WorldgenMixins.unmodified(ServerAccessible.class, NewChunkHolderVanillaInterface.class, ItemHolder.class);
    }

    @OperationHooks.Boundary(value = "full-holder-lookup", local = true)
    @WrapOperation(method = "getWorldChunk(II)Lnet/minecraft/world/chunk/WorldChunk;", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/server/world/ServerChunkManager;getChunkHolder(J)Lnet/minecraft/server/world/ChunkHolder;"))
    private ChunkHolder c2me$findFullHolder(ServerChunkManager manager, long pos, Operation<ChunkHolder> original) {
        if (c2me$useFullIndex && Thread.currentThread() == serverThread) {
            return ((IThreadedAnvilChunkStorage) chunkLoadingManager).getCurrentChunkHolders().get(pos);
        }
        return original.call(manager, pos);
    }
}
