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

package com.ishland.c2me.opts.worldgen.general.common.climate;

import com.ishland.c2me.base.common.util.WorldgenMixins;
import com.ishland.c2me.base.mixin.access.IMultiNoiseUtilEntries;
import net.minecraft.world.biome.source.MultiNoiseBiomeSource;
import net.minecraft.world.biome.source.util.MultiNoiseUtil;
import net.minecraft.world.biome.source.util.MultiNoiseUtil.NoiseValuePoint;
import net.minecraft.world.biome.source.util.MultiNoiseUtil.SearchTree.TreeLeafNode;
import org.jetbrains.annotations.Nullable;

public interface ChunkClimate<T> {
    boolean PLAIN_TREE = WorldgenMixins.unmodifiedExcept(ChunkClimate::knownMixin, NoiseValuePoint.class,
            MultiNoiseUtil.SearchTree.class, MultiNoiseUtil.SearchTree.TreeNode.class,
            MultiNoiseUtil.SearchTree.TreeLeafNode.class, MultiNoiseUtil.SearchTree.TreeBranchNode.class,
            MultiNoiseUtil.ParameterRange.class);
    boolean POSITIONAL = PositionalClimate.active();
    boolean PLAIN = PLAIN_TREE && WorldgenMixins.withForeignHooks(ChunkClimate::knownMixin, "c2me.climate",
            MultiNoiseBiomeSource.class, "getBoundedBiomeSupplier")
            && WorldgenMixins.unmodifiedExcept(ChunkClimate::knownMixin,
            MultiNoiseBiomeSource.class, "method_1_10039", "getBiomeAtPoint", "getBiomeEntries")
            && WorldgenMixins.unmodified(MultiNoiseUtil.class, "toLong")
            && WorldgenMixins.unmodifiedExcept(ChunkClimate::knownMixin, MultiNoiseUtil.Entries.class, "get", "getValue");

    private static boolean knownMixin(String name) {
        return switch (name) {
            case PositionalClimate.SOURCE, PositionalClimate.PARAMETERS -> POSITIONAL;
            case "com.ishland.c2me.opts.worldgen.general.mixin.climate.MixinMultiNoiseBiomeSource",
                 "com.ishland.c2me.opts.worldgen.general.mixin.climate.MixinMultiNoiseUtilEntries",
                 "com.ishland.c2me.opts.worldgen.general.mixin.climate.MixinMultiNoiseUtilSearchTree",
                 "com.ishland.c2me.base.mixin.access.IMultiNoiseBiomeSource",
                 "com.ishland.c2me.base.mixin.access.IMultiNoiseUtilEntries",
                 "com.ishland.c2me.base.mixin.access.IMultiNoiseUtilSearchTree" -> true;
            default -> false;
        };
    }

    @Nullable TreeLeafNode<T> c2me$findClimate(long t, long h, long c, long e, long depth, long w, int column);

    @SuppressWarnings("unchecked")
    static <T> T find(MultiNoiseUtil.Entries<T> entries, long t, long h, long c, long e, long depth, long w, int column) {
        if (entries.getClass() == MultiNoiseUtil.Entries.class) {
            var tree = ((IMultiNoiseUtilEntries<T>) (Object) entries).getTree();
            if (tree.getClass() == MultiNoiseUtil.SearchTree.class) {
                var winner = ((ChunkClimate<T>) (Object) tree).c2me$findClimate(t, h, c, e, depth, w, column);
                if (winner != null) return ClimateTreeAccess.value(winner);
            }
        }
        return entries.get(new NoiseValuePoint(t, h, c, e, depth, w));
    }
}
