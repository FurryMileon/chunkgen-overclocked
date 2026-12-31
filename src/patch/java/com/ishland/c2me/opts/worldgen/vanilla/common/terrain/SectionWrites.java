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

package com.ishland.c2me.opts.worldgen.vanilla.common.terrain;

import com.ishland.c2me.base.common.util.WorldgenMixins;
import io.github.furrymileon.overclocked.Overclocked;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.world.chunk.ChunkSection;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

public final class SectionWrites {
    private SectionWrites() {}

    private record Tracking(MethodHandle flags, MethodHandle listener, MethodHandle counts, int randomMask) {}
    private static final Tracking TRACKING = tracking();
    // It hands the section to its own code, so bytecode alone cannot show that it changes no blocks.
    private static final String WATCHER = "dev.tr7zw.entityculling.mixin.LevelChunkSectionMixin";
    /** Another mod follows the writes, so filled sections are recounted for it. */
    public static final boolean WATCHED = WorldgenMixins.watchesSections(WATCHER);
    public static final boolean SUPPORTED = WorldgenMixins.unmodifiedExcept(SectionWrites::trusted,
            ChunkSection.class, "setBlockState")
            & (!WATCHED || WorldgenMixins.unmodifiedExcept(SectionWrites::trusted, ChunkSection.class, "calculateCounts"));

    private static boolean trusted(String name) {
        return counterMixin(name) || WATCHED && name.equals(WATCHER)
                || name.equals("io.github.furrymileon.overclocked.mixin.gpu.SectionCountsMixin");
    }

    private static boolean counterMixin(String name) {
        return TRACKING != null && switch (name) {
            case "com.axalotl.fabrolia.common.mixin.lithium.FabroliaLithiumCrowdSectionMixin",
                 "net.caffeinemc.mods.lithium.mixin.world.chunk_ticking.random_block_ticking.LevelChunkSectionMixin",
                 "net.caffeinemc.mods.lithium.mixin.util.block_tracking.LevelChunkSectionMixin",
                 "net.caffeinemc.mods.lithium.mixin.util.section_data_storage.LevelChunkSectionMixin" -> true;
            default -> false;
        };
    }

    private static Tracking tracking() {
        if (!FabricLoader.getInstance().isModLoaded("lithium")) return null;
        try {
            var lookup = MethodHandles.publicLookup();
            var flags = lookup.findVirtual(BlockState.class, "lithium$getAllFlags", MethodType.methodType(int.class));
            var data = ChunkSection.class.getMethod("lithium$getSectionData");
            var type = data.getReturnType();
            if (!type.getName().equals("net.caffeinemc.mods.lithium.common.world.section.LithiumSectionData$SectionData")
                    || !WorldgenMixins.unmodifiedIncludingAdditions(type)) return null;
            var listener = MethodHandles.filterReturnValue(lookup.unreflect(data),
                    lookup.unreflect(type.getMethod("getChangeListener")));
            listener = listener.asType(MethodType.methodType(Object.class, ChunkSection.class));
            if (!Overclocked.enabled("lithium.terrain-counts")) return new Tracking(flags, listener, null, -1);
            var counts = MethodHandles.privateLookupIn(type, MethodHandles.lookup())
                    .findGetter(type, "countsByFlag", short[].class);
            var tracked = Class.forName("net.caffeinemc.mods.lithium.common.block.BlockStateFlags");
            var random = tracked.getField("RANDOM_TICKING").get(null);
            int bit = (int) random.getClass().getMethod("getIndex").invoke(random);
            return new Tracking(flags, listener, MethodHandles.filterReturnValue(lookup.unreflect(data), counts), 1 << bit);
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            return null;
        }
    }

    public static boolean sameFlags(BlockState before, BlockState after) {
        if (TRACKING == null) return true;
        try {
            return (int) TRACKING.flags.invokeExact(before) == (int) TRACKING.flags.invokeExact(after);
        } catch (Throwable failure) {
            throw new IllegalStateException("Cannot read Lithium block flags", failure);
        }
    }

    public static int replacingAir(BlockState state) {
        if (TRACKING == null) return 0;
        if (TRACKING.counts == null) return sameFlags(Blocks.AIR.getDefaultState(), state) ? 0 : -1;
        try {
            int changed = (int) TRACKING.flags.invokeExact(Blocks.AIR.getDefaultState()) ^ (int) TRACKING.flags.invokeExact(state);
            return (changed & TRACKING.randomMask) == 0 ? changed : -1;
        } catch (Throwable failure) {
            throw new IllegalStateException("Cannot compare Lithium terrain flags", failure);
        }
    }

    public static void countSpan(ChunkSection section, int changed, int length) {
        try {
            short[] counts = (short[]) TRACKING.counts.invokeExact(section);
            if (counts == null) return;
            int air = (int) TRACKING.flags.invokeExact(Blocks.AIR.getDefaultState());
            while (changed != 0) {
                int bit = Integer.numberOfTrailingZeros(changed);
                if (bit >= counts.length) break;
                counts[bit] += (air & (1 << bit)) == 0 ? length : -length;
                changed &= changed - 1;
            }
        } catch (Throwable failure) {
            throw new IllegalStateException("Cannot update Lithium terrain counters", failure);
        }
    }

    public static boolean unobserved(ChunkSection section) {
        if (TRACKING == null) return true;
        try {
            return (Object) TRACKING.listener.invokeExact(section) == null;
        } catch (Throwable failure) {
            throw new IllegalStateException("Cannot read Lithium section listener", failure);
        }
    }
}
