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

package com.ishland.c2me.opts.worldgen.vanilla.mixin.surface;

import com.ishland.c2me.base.common.theinterface.INativePerlinSampler;
import com.ishland.c2me.base.common.theinterface.INativeSampleBuffer;
import com.ishland.c2me.opts.worldgen.general.common.cave.PerlinLayers;
import com.ishland.c2me.opts.worldgen.vanilla.common.surface.SurfaceRuleProgram;
import com.ishland.c2me.opts.worldgen.vanilla.common.surface.ScalarSurfaceTests;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.util.math.noise.NoiseSampler;
import net.minecraft.util.math.noise.SamplingRegion;
import net.minecraft.world.gen.sampler.SampleBuffer;
import net.minecraft.world.gen.surfacebuilder.MaterialRuleContext;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(targets = "net.minecraft.world.gen.surfacebuilder.MaterialRuleContext$2")
public abstract class MixinCaveBandNoise implements ScalarSurfaceTests.TileSource {
    @Shadow @Final private MaterialRuleContext field_1_6338;
    @Shadow @Final private NoiseSampler field_1_6339;
    @Unique private NoiseSampler c2me$source;
    @Unique private SampleBuffer[] c2me$tiles;
    @Unique private SamplingRegion[] c2me$regions;
    @Unique private INativePerlinSampler.Stack c2me$axis;

    @Override public MaterialRuleContext c2me$tileContext() {
        return c2me$prepareTiles(field_1_6339) ? field_1_6338 : null;
    }

    @Unique
    private boolean c2me$prepareTiles(NoiseSampler source) {
        if (source == c2me$source) return true;
        if (c2me$source != null || !INativeSampleBuffer.class.isAssignableFrom(SampleBuffer.class)
                || !PerlinLayers.stock(source) || !(source instanceof PerlinLayers.Stack stack)
                || stack.c2me$plainLayers() == null || !SurfaceRuleProgram.unmodified(getClass())) return false;
        c2me$tiles = new SampleBuffer[8];
        c2me$regions = new SamplingRegion[8];
        c2me$axis = stack.c2me$plainLayers().tiles();
        c2me$source = source;
        return true;
    }

    @Override public SampleBuffer c2me$tile(SamplingRegion region) {
        int slot = region.minBlockY() >> 4 & 7;
        SamplingRegion old = c2me$regions[slot];
        if (old != null && old.minBlockX() == region.minBlockX() && old.minBlockY() == region.minBlockY()
                && old.minBlockZ() == region.minBlockZ()) return c2me$tiles[slot];
        SampleBuffer tile = c2me$tiles[slot];
        if (tile == null) c2me$tiles[slot] = tile = SampleBuffer.withCount(128);
        c2me$regions[slot] = null;
        tile.fill(0.0f);
        if (c2me$axis == null || !c2me$axis.sample(((INativeSampleBuffer) tile).c2me$getHeapBackedMemorySegment(),
                1, 8, region.minBlockX(), region.minBlockY(), region.minBlockZ())) {
            if (c2me$axis != null) tile.fill(0.0f);
            c2me$source.fill(tile, region, 1.0, 1.0, 1.0f);
        }
        c2me$regions[slot] = region;
        return tile;
    }

    @WrapOperation(method = "getAsDouble", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/util/math/noise/NoiseSampler;sample(DDD)F"), require = 0, expect = 0)
    private float c2me$sampleBand(NoiseSampler source, double x, double y, double z, Operation<Float> original) {
        if (!c2me$prepareTiles(source)) return original.call(source, x, y, z);
        int blockX = (int) x, blockY = (int) y, blockZ = (int) z;
        int slot = (blockY >> 4) & 7;
        SamplingRegion region = c2me$regions[slot];
        SampleBuffer tile = c2me$tiles[slot];
        if (region == null || region.minBlockX() != blockX || region.minBlockY() != (blockY & ~15)
                || region.minBlockZ() != (blockZ & ~7)) {
            tile = c2me$tile(new SamplingRegion(1, 16, 8, blockX, blockY & ~15, blockZ & ~7));
        }
        return tile.get((blockZ & 7) * 16 + (blockY & 15));
    }
}
