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

package com.ishland.c2me.base.common.util;

public interface ContentVersion {
    int NOTHING = -2;
    int EVERYWHERE = -1;

    void c2me$beginWrite();

    void c2me$endWrite(int changed);

    int c2me$version();

    boolean c2me$isUnchanged(int version);

    default void c2me$expectHarmlessFill() {
    }

    int c2me$writes();
}
