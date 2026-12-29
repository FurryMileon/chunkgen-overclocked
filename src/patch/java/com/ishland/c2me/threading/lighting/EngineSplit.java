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

package com.ishland.c2me.threading.lighting;

import com.google.common.util.concurrent.ThreadFactoryBuilder;
import com.ishland.c2me.threading.lighting.own.OwnLight;
import net.minecraft.world.chunk.ChunkProvider;
import net.minecraft.world.chunk.light.ChunkLightProvider;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public final class EngineSplit {
    private static final int WORTH_SPLITTING = 256;
    private static final int HANDOVER = 64;

    public interface Engine {
        int c2me$pendingEntries();

        int c2me$compute();

        void c2me$publish();

        ChunkProvider c2me$chunks();

        void c2me$adopt(OwnLight own);

        void c2me$release();

        boolean c2me$wrapsVertically();
    }

    private final ExecutorService thread;
    private final Executor executor;
    private List<Runnable> handover;
    private CompletableFuture<Void> handedOver;

    public EngineSplit(String threadName) {
        this.thread = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>(),
                new ThreadFactoryBuilder().setPriority(Thread.NORM_PRIORITY - 1).setDaemon(true)
                        .setNameFormat(threadName).build());
        this.executor = task -> {
            try {
                this.thread.execute(task);
            } catch (RejectedExecutionException closed) {
                task.run();
            }
        };
    }

    public void begin() {
        this.handover = new ArrayList<>(HANDOVER);
        this.handedOver = CompletableFuture.completedFuture(null);
    }

    public void handOver(Runnable blockCall) {
        this.handover.add(blockCall);
        if (this.handover.size() == HANDOVER) this.flush();
    }

    private void flush() {
        if (this.handover.isEmpty()) return;
        final List<Runnable> calls = this.handover;
        this.handover = new ArrayList<>(HANDOVER);
        this.handedOver = this.handedOver.thenRunAsync(() -> calls.forEach(Runnable::run), this.executor);
    }

    public void end() {
        if (this.handover == null) return;
        try {
            this.flush();
            await(this.handedOver);
        } finally {
            this.handover = null;
            this.handedOver = null;
        }
    }

    private static <T> T await(CompletableFuture<T> result) {
        try {
            return result.join();
        } catch (CompletionException failure) {
            throw sneaky(failure.getCause() != null ? failure.getCause() : failure);
        }
    }

    public int run(ChunkLightProvider<?, ?> blockProvider, ChunkLightProvider<?, ?> skyProvider) {
        final Engine block = (Engine) blockProvider;
        final Engine sky = (Engine) skyProvider;
        final CompletableFuture<Integer> blockResult;
        if (this.handover != null) {
            this.flush();
            blockResult = this.handedOver.thenApplyAsync(_ -> block.c2me$compute(), this.executor);
        } else {
            if (!LightPaths.SPLIT || block.c2me$pendingEntries() < WORTH_SPLITTING
                    || sky.c2me$pendingEntries() < WORTH_SPLITTING) {
                return -1;
            }
            blockResult = CompletableFuture.supplyAsync(block::c2me$compute, this.executor);
        }

        int count;
        try {
            count = sky.c2me$compute();
        } catch (Throwable failure) {
            try {
                blockResult.join();
            } catch (Throwable alsoFailed) {
                if (failure != alsoFailed) failure.addSuppressed(alsoFailed);
            }
            throw failure;
        }
        count += await(blockResult);
        block.c2me$publish();
        sky.c2me$publish();
        return count;
    }

    public void close() {
        this.thread.shutdown();
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> RuntimeException sneaky(Throwable failure) throws T {
        throw (T) failure;
    }
}
