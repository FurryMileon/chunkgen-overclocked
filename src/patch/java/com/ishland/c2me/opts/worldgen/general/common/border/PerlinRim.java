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

package com.ishland.c2me.opts.worldgen.general.common.border;

import com.ishland.c2me.base.common.theinterface.INativePerlinSampler;
import com.ishland.c2me.base.common.theinterface.INativeSampleBuffer;
import com.ishland.c2me.base.mixin.access.ICompositeNoiseSampler;
import com.ishland.c2me.opts.worldgen.general.common.cave.PerlinLayers;
import net.minecraft.util.math.noise.NoiseSampler;
import net.minecraft.util.math.noise.SamplingRegion;
import net.minecraft.world.gen.sampler.PooledSampleBuffer;
import net.minecraft.world.gen.sampler.SampleBuffer;

public final class PerlinRim {

    private final NoiseSampler source;
    private final double xzScale, yScale;
    private final VolumeRim rim = new VolumeRim();
    private final INativePerlinSampler.Stack stack;
    private volatile INativePerlinSampler.Stack fine;

    private PerlinRim(NoiseSampler source, double xzScale, double yScale) {
        this.source = source;
        this.xzScale = xzScale;
        this.yScale = yScale;
        this.stack = PerlinLayers.prepare(((ICompositeNoiseSampler) source).getComponents(), xzScale, yScale, 49);
    }

    public static PerlinRim create(NoiseSampler source, double xzScale, double yScale) {
        if (!(Math.abs(xzScale) <= 0x1p16 && Math.abs(yScale) <= 0x1p16)) return null;
        if (PerlinLayers.stock(source) && source instanceof PerlinLayers.Stack stack) {
            PerlinLayers layers = stack.c2me$plainLayers();
            if (layers == null || layers.size() == 0) return null;
        } else if (!PerlinLayers.completeLegacy(source)) return null;
        return new PerlinRim(source, xzScale, yScale);
    }

    public int sampleCleared(NoiseSampler noise, SampleBuffer output, SamplingRegion volume,
                             double xzScale, double yScale, float amplitude) {
        if (noise != source || amplitude != 1.0f
                || Double.doubleToRawLongBits(xzScale) != Double.doubleToRawLongBits(this.xzScale)
                || Double.doubleToRawLongBits(yScale) != Double.doubleToRawLongBits(this.yScale)) return -1;
        if (stack != null && volume.minBlockY() == -64 && volume.stepBlockX() == 4 && volume.stepBlockZ() == 4
                && output.count() == volume.getVolume()
                && (output.getClass() == SampleBuffer.class || output.getClass() == PooledSampleBuffer.class)) {
            if (volume.sizeY() == 97 && volume.stepBlockY() == 4 && volume.sizeX() <= 5 && volume.sizeZ() <= 5) {
                var table = fine;
                if (table == null) fine = table = PerlinLayers.prepare(((ICompositeNoiseSampler) source).getComponents(),
                        xzScale, yScale, 97);
                sample(output, volume, table);
                return 0;
            }
            if (volume.sizeY() == 49 && volume.stepBlockY() == 8 && volume.sizeX() <= 2 && volume.sizeZ() <= 2) {
                sample(output, volume, stack);
                return 0;
            }
        }
        return rim.sample(this, output, volume, PerlinRim::sample);
    }

    private void sample(SampleBuffer output, SamplingRegion volume, boolean clipped) {
        if (clipped) output.fill(0.0f);
        sample(output, volume, stack);
    }

    private void sample(SampleBuffer output, SamplingRegion volume, INativePerlinSampler.Stack table) {
        if (table != null && output instanceof INativeSampleBuffer buffer) {
            if (table.sample(buffer.c2me$getHeapBackedMemorySegment(), volume.sizeX(), volume.sizeZ(),
                    volume.minBlockX(), volume.minBlockY(), volume.minBlockZ())) return;
            output.fill(0.0f);
        }
        source.fill(output, volume, xzScale, yScale, 1.0f);
    }
}
