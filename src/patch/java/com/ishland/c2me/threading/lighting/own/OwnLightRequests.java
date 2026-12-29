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
 */

package com.ishland.c2me.threading.lighting.own;

import net.minecraft.util.math.ChunkPos;

import java.util.concurrent.atomic.AtomicInteger;

public final class OwnLightRequests {
    private static final int LIMIT = 1024;

    private final AtomicInteger waiting = new AtomicInteger();
    private OwnLight current;

    public boolean reserve() {
        if (this.waiting.incrementAndGet() <= LIMIT) return true;
        this.waiting.decrementAndGet();
        return false;
    }

    public void unreserve() {
        this.waiting.decrementAndGet();
    }

    public Runnable carry(OwnLight own, Runnable task) {
        return new Runnable() {
            private OwnLight carried = own;

            @Override
            public void run() {
                OwnLightRequests.this.current = this.carried;
                try {
                    task.run();
                } finally {
                    OwnLightRequests.this.current = null;
                }
                if (this.carried != null) {
                    this.carried = null;
                    OwnLightRequests.this.waiting.getAndDecrement();
                }
            }
        };
    }

    public OwnLight take(ChunkPos pos) {
        final OwnLight own = this.current;
        if (own == null || !own.pos().equals(pos)) return null;
        this.current = null;
        return own;
    }
}
