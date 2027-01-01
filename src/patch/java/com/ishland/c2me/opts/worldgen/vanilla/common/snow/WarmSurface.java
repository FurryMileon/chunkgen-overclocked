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

package com.ishland.c2me.opts.worldgen.vanilla.common.snow;

import com.ishland.c2me.base.common.util.ReviewedMixin;
import com.ishland.c2me.base.common.util.WorldgenMixins;
import com.ishland.c2me.opts.worldgen.general.common.region.FeatureReads;
import com.ishland.c2me.opts.worldgen.general.common.region.RegionView;
import com.ishland.c2me.opts.worldgen.general.common.region.SectionData;
import com.ishland.c2me.opts.worldgen.general.mixin.region.BlockPaletteAccess;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.collection.EmptyPaletteStorage;
import net.minecraft.util.collection.PackedIntegerArray;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.noise.CompositeNoiseSampler;
import net.minecraft.util.math.noise.LatticedNoiseSampler;
import net.minecraft.util.math.noise.NoiseSampler;
import net.minecraft.util.math.noise.SimplexNoiseSampler;
import net.minecraft.world.ChunkRegion;
import net.minecraft.world.Heightmap;
import net.minecraft.world.StructureWorldAccess;
import net.minecraft.world.biome.Biome;
import net.minecraft.world.chunk.BiMapPalette;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.PaletteProvider;
import net.minecraft.world.chunk.PalettedContainer;
import net.minecraft.world.chunk.ProtoChunk;
import net.minecraft.world.chunk.SingularPalette;
import net.minecraft.world.gen.feature.FreezeTopLayerFeature;

import java.util.function.BooleanSupplier;

public final class WarmSurface {
    private WarmSurface() {}

    private static final String SNOW_HOOK = "snownee.snow.mixin.SnowAndFreezeFeatureMixin";
    private static final java.lang.invoke.VarHandle IGNORE_TEMPERATURE = snowOverride();

    private static java.lang.invoke.VarHandle snowOverride() {
        if (!WorldgenMixins.applied(FreezeTopLayerFeature.class, SNOW_HOOK)
                || !ReviewedMixin.matches(SNOW_HOOK, "1af7bbaed8a25b3b19d2b6717db799a274c1dad9ad14db9ec8c7fd1000210cc2")
                || !ReviewedMixin.matches("snownee.snow.Hooks", "61ffe816eb1bc2d8d07455d18c92c8e015c5d54216c7579a826710c311069897")) return null;
        try {
            var config = Class.forName("snownee.snow.SnowCommonConfig");
            return java.lang.invoke.MethodHandles.publicLookup().findStaticVarHandle(
                    config, "worldGenSnowAndFreezeEverywhere", boolean.class);
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            return null;
        }
    }

    private static final boolean POSITIONAL_PRECIPITATION =
            WorldgenMixins.hasForeignQuery(Biome.class, "getPrecipitation", "c2me.snow");

    private static final boolean PLAIN = FeatureReads.PLAIN
            && WorldgenMixins.unmodifiedExcept(name -> IGNORE_TEMPERATURE != null && name.equals(SNOW_HOOK),
                    FreezeTopLayerFeature.class, "generate")
            & WorldgenMixins.unmodified(ChunkRegion.class, "getTopY", "getBiome", "getSeaLevel")
            & WorldgenMixins.unmodified(ServerWorld.class, "getSeaLevel")
            & WorldgenMixins.unmodified(ProtoChunk.class, "getBiome", "sampleHeightmap", "hasHeightmap", "getOrPopulateHeightmap")
            & WorldgenMixins.unmodified(ChunkSection.class, "getBiome", "getBiomeContainer")
            & WorldgenMixins.unmodified(Heightmap.class, "get", "toIndex")
            & WorldgenMixins.unmodifiedWhileIdle(Biome.class, "canSetIce")
            & WorldgenMixins.unmodified(Biome.class, "canSetSnow", "doesNotSnow", "getTemperature",
                    "computeTemperature", "hasPrecipitation", "isCold", "<clinit>")
            & WorldgenMixins.unmodified(Biome.TemperatureModifier.class, Biome.TemperatureModifier.NONE.getClass(),
                    Biome.TemperatureModifier.FROZEN.getClass(), NoiseSampler.class, SimplexNoiseSampler.class,
                    LatticedNoiseSampler.class, CompositeNoiseSampler.class)
            & (Biome.TemperatureModifier.values().length == 2);
    private static final BooleanSupplier OTHER_BIOMES = WorldgenMixins.activity(Biome.class);

    public static boolean canSkip(StructureWorldAccess level, BlockPos origin) {
        if (IGNORE_TEMPERATURE != null && (boolean) IGNORE_TEMPERATURE.get()) return false;
        if (!PLAIN || POSITIONAL_PRECIPITATION || OTHER_BIOMES.getAsBoolean()
                || level.getClass() != ChunkRegion.class || !(level instanceof RegionView view)
                || (origin.getClass() != BlockPos.class && origin.getClass() != BlockPos.Mutable.class)
                || ((origin.getX() | origin.getZ()) & 15) != 0) return false;
        ChunkRegion world = (ChunkRegion) level;
        int cx = origin.getX() >> 4, cz = origin.getZ() >> 4;
        if (world.getCenterPos().x() != cx || world.getCenterPos().z() != cz) return false;
        ProtoChunk chunk = view.c2me$featureChunk(cx, cz);
        if (chunk == null || !chunk.hasHeightmap(Heightmap.Type.MOTION_BLOCKING)) return false;
        Heightmap heights = chunk.getOrPopulateHeightmap(Heightmap.Type.MOTION_BLOCKING);
        if (heights.getClass() != Heightmap.class) return false;
        int sea = world.getSeaLevel();
        int bottom = chunk.getBottomY(), top = chunk.getTopYInclusive();
        int low = top, high = bottom;
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int y = heights.get(x, z);
                low = Math.min(low, y);
                high = Math.max(high, y);
            }
        }
        if (low < bottom || high > top || low > sea + 17) return false;
        for (int i = chunk.getSectionIndex(low), last = chunk.getSectionIndex(high); i <= last; i++) {
            if (!warm(chunk.getSection(i))) return false;
        }
        if (high > sea + 17) {
            BlockPos.Mutable cursor = new BlockPos.Mutable();
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    int y = heights.get(x, z);
                    if (y <= sea + 17) continue;
                    cursor.set(origin.getX() + x, y, origin.getZ() + z);
                    Biome biome = world.getBiome(cursor).value();
                    if (!biome.doesNotSnow(cursor, sea) || !biome.doesNotSnow(cursor.setY(y - 1), sea)) return false;
                }
            }
        }
        return true;
    }

    private static boolean warm(ChunkSection section) {
        if (section.getClass() != ChunkSection.class || !(section.getBiomeContainer() instanceof PalettedContainer<?> biomes)) return false;
        var data = SectionData.snapshot(biomes);
        if (data == null) return false;
        var strategy = ((BlockPaletteAccess) biomes).c2me$blockStrategy();
        if (strategy.getClass().getNestHost() != PaletteProvider.class || strategy.getSideLength() != 16) return false;
        var palette = data.palette();
        var type = palette.getClass();
        if (!(type == SingularPalette.class && data.storage().getClass() == EmptyPaletteStorage.class
                || (SectionData.local(palette) || type == BiMapPalette.class) && data.storage().getClass() == PackedIntegerArray.class)) {
            return false;
        }
        for (int i = 0, size = palette.getSize(); i < size; i++) {
            if (!(palette.get(i) instanceof RegistryEntry<?> entry)
                    || entry.getClass() != RegistryEntry.Reference.class && entry.getClass() != RegistryEntry.Direct.class
                    || !entry.hasKeyAndValue() || !(entry.value() instanceof Biome biome)) return false;
            if (!(biome.getTemperature() >= 0.15F)) return false;
        }
        return true;
    }
}
