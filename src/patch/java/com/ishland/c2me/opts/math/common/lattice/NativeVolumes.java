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

package com.ishland.c2me.opts.math.common.lattice;

import com.ishland.c2me.base.common.density.VolumeBuffers;
import com.ishland.c2me.base.common.theinterface.INativePerlinSampler;
import com.ishland.c2me.base.common.theinterface.INativeSampleBuffer;
import net.minecraft.util.math.noise.SamplingRegion;
import net.minecraft.world.gen.sampler.SampleBuffer;

public final class NativeVolumes {
    private NativeVolumes() {}

    public static boolean add(Object sampler, SampleBuffer out, SamplingRegion v, double xz, double y,
                              double ox, double oy, double oz, float amplitude, SmearCheck legacy, double smear) {
        if (!(sampler instanceof INativePerlinSampler source) || !(out instanceof INativeSampleBuffer buffer)
                || v.getVolume() < 4 || out.count() != v.getVolume()
                || !Float.isFinite(amplitude) || !VolumeBuffers.validLayout(v)) return false;

        if (legacy != null && !legacy.sameSmear(v, y, oy, smear)) return false;
        source.c2me$addNativePerlinArea(ox, oy, oz, buffer.c2me$getHeapBackedMemorySegment(),
                v.sizeX(), v.sizeY(), v.sizeZ(), v.minBlockX(), v.minBlockY(), v.minBlockZ(),
                v.stepBlockX(), v.stepBlockY(), v.stepBlockZ(), xz, y, amplitude, legacy != null, smear);
        return true;
    }

    public static final class SmearCheck {
        private record Proof(double scale, double offset, double smear, boolean compatible) {}
        private volatile Proof proof;

        boolean sameSmear(SamplingRegion v, double scale, double offset, double smear) {
            if (!(smear >= 0x1p-30 && Double.isFinite(smear))) return false;
            if (smear >= 2.0) return true;
            if (v.minBlockY() != -64 || v.stepBlockY() != 8 || v.sizeY() != 49)
                return checkRows(v, scale, offset, smear);
            Proof cached = proof;
            if (cached == null) {
                boolean compatible = checkRows(v, scale, offset, smear);
                proof = new Proof(scale, offset, smear, compatible);
                return compatible;
            }
            if (Double.doubleToRawLongBits(scale) == Double.doubleToRawLongBits(cached.scale)
                    && Double.doubleToRawLongBits(offset) == Double.doubleToRawLongBits(cached.offset)
                    && Double.doubleToRawLongBits(smear) == Double.doubleToRawLongBits(cached.smear))
                return cached.compatible;
            return checkRows(v, scale, offset, smear);
        }
    }

    private static boolean checkRows(SamplingRegion v, double scale, double offset, double smear) {
        for (int i = 0; i < v.sizeY(); ++i) {
            double y = v.translateY(i) * scale;
            double py = (y - Math.floor(y * 0x1p-25 + 0.5) * 0x1p25) + offset;
            double f = py - Math.floor(py);
            double ratio = (y >= 0.0 && y < f ? y : f) / smear;
            if ((int) (ratio + 1e-7) != (int) (ratio + 1e-7f)) return false;
        }
        return true;
    }
}
