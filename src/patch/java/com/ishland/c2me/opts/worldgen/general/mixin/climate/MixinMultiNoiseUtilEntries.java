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

package com.ishland.c2me.opts.worldgen.general.mixin.climate;

import com.ishland.c2me.opts.worldgen.general.common.climate.ChunkClimate;
import com.ishland.c2me.opts.worldgen.general.common.climate.ClimateTreeAccess;
import com.llamalad7.mixinextras.expression.Definition;
import com.llamalad7.mixinextras.expression.Expression;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.world.biome.source.util.MultiNoiseUtil;
import net.minecraft.world.biome.source.util.MultiNoiseUtil.NodeDistanceFunction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = MultiNoiseUtil.Entries.class, priority = 1100)
public abstract class MixinMultiNoiseUtilEntries<T> {

    @Definition(id = "distance", method = "Lnet/minecraft/world/biome/source/util/MultiNoiseUtil$SearchTree$TreeNode;getSquaredDistance([J)J")
    @Expression("::distance")
    @ModifyExpressionValue(method = "getValue(Lnet/minecraft/world/biome/source/util/MultiNoiseUtil$NoiseValuePoint;)Ljava/lang/Object;",
            at = @At("MIXINEXTRAS:EXPRESSION"), order = Integer.MAX_VALUE, require = 1)
    private NodeDistanceFunction<T> c2me$markDefaultMetric(NodeDistanceFunction<T> metric) {
        return ((Object) this).getClass() == MultiNoiseUtil.Entries.class ? ClimateTreeAccess.defaultMetric() : metric;
    }

    @Definition(id = "distance", method = "Lnet/minecraft/world/biome/source/util/MultiNoiseUtil$SearchTree$TreeNode;getSquaredDistance([J)J")
    @Expression("::distance")
    @ModifyExpressionValue(method = "findValuePositional(Lnet/minecraft/world/level/biome/Climate$TargetPoint;III)Ljava/lang/Object;",
            at = @At("MIXINEXTRAS:EXPRESSION"), order = Integer.MAX_VALUE, require = 0, remap = false)
    private NodeDistanceFunction<T> c2me$markRegionalMetric(NodeDistanceFunction<T> metric) {
        return ChunkClimate.POSITIONAL && ((Object) this).getClass() == MultiNoiseUtil.Entries.class
                ? ClimateTreeAccess.defaultMetric() : metric;
    }
}
