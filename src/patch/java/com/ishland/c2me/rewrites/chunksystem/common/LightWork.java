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

package com.ishland.c2me.rewrites.chunksystem.common;

import com.ishland.c2me.base.common.util.WorldgenMixins;
import com.ishland.c2me.rewrites.chunksystem.common.ducks.ILightWorkProvider;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.world.ChunkLevelType;
import net.minecraft.server.world.ChunkLevels;
import net.minecraft.server.world.ChunkTaskScheduler;
import net.minecraft.server.world.LevelPrioritizedQueue;
import net.minecraft.server.world.ServerLightingProvider;

import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CompletableFuture;

public final class LightWork {

    public static final boolean VANILLA = !FabricLoader.getInstance().isModLoaded("scalablelux")
            && WorldgenMixins.unmodified(ServerLightingProvider.class, ChunkTaskScheduler.class, LevelPrioritizedQueue.class);
    private static final int MAX_LEVEL = ChunkLevels.getLevelFromType(ChunkLevelType.FULL);
    private static final CompletableFuture<Void> IDLE = CompletableFuture.completedFuture(null);

    public static final class Epoch {
        private final CompletableFuture<Void> done = new CompletableFuture<>();
        private int pending;
    }

    public static final class Task implements Runnable {
        private final Runnable task;
        private final Epoch epoch;
        private final List<Epoch> ran;
        private boolean counted;

        public Task(Runnable task, Epoch epoch, List<Epoch> ran) {
            this.task = task;
            this.epoch = epoch;
            this.ran = ran;
        }

        @Override
        public void run() {
            this.task.run();
            if (!this.counted) {
                this.counted = true;
                this.ran.add(this.epoch);
            }
        }
    }

    private final ArrayDeque<Epoch> closed = new ArrayDeque<>();
    private Epoch current = new Epoch();

    public static int queueLevel(int level) {
        return Math.min(level, MAX_LEVEL);
    }

    public static CompletableFuture<?> barrier(ServerLightingProvider lighting, int chunkX, int chunkZ) {
        return VANILLA ? ((ILightWorkProvider) lighting).c2me$lightWork().finished() : lighting.enqueue(chunkX, chunkZ);
    }

    public synchronized Epoch submitted() {
        this.current.pending++;
        return this.current;
    }

    synchronized CompletableFuture<Void> finished() {
        if (this.current.pending != 0) {
            this.closed.add(this.current);
            this.current = new Epoch();
        }
        return this.closed.isEmpty() ? IDLE : this.closed.getLast().done;
    }

    public void ran(List<Epoch> tasks) {
        ArrayDeque<Epoch> done = null;
        synchronized (this) {
            for (Epoch epoch : tasks) {
                epoch.pending--;
            }
            while (!this.closed.isEmpty() && this.closed.getFirst().pending == 0) {
                if (done == null) done = new ArrayDeque<>();
                done.add(this.closed.removeFirst());
            }
        }
        if (done != null) {
            for (Epoch epoch : done) {
                epoch.done.complete(null);
            }
        }
    }
}
