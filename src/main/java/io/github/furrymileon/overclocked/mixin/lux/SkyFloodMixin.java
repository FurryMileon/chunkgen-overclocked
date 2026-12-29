// SPDX-License-Identifier: LGPL-3.0-only
package io.github.furrymileon.overclocked.mixin.lux;

import ca.spottedleaf.starlight.common.light.SWMRNibbleArray;
import ca.spottedleaf.starlight.common.light.SkyStarLightEngine;
import ca.spottedleaf.starlight.common.light.StarLightEngine;
import io.github.furrymileon.overclocked.lux.InitialLight;
import java.util.Arrays;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.LightChunkGetter;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(SkyStarLightEngine.class)
abstract class SkyFloodMixin extends StarLightEngine {
    @Shadow @Final protected boolean[] nullPropagationCheckCache;
    @Shadow protected abstract void rewriteNibbleCacheForSkylight(ChunkAccess chunk);
    @Shadow protected abstract boolean checkNullSection(int x, int y, int z, boolean extrude);
    @Shadow protected abstract int tryPropagateSkylight(BlockGetter world, int x, int y, int z, boolean delay, boolean decrease);
    @Unique private InitialLight overclocked$light;

    protected SkyFloodMixin(boolean sky, Level world) {
        super(sky, world);
    }

    @Overwrite
    @Override
    protected void lightChunk(LightChunkGetter source, ChunkAccess chunk, boolean checkEdges) {
        rewriteNibbleCacheForSkylight(chunk);
        Arrays.fill(nullPropagationCheckCache, false);
        BlockGetter world = source.getLevel();
        int x = chunk.getPos().x(), z = chunk.getPos().z();
        LevelChunkSection[] sections = chunk.getSections();
        int highest = maxSection;
        while (highest >= minLightSection) {
            LevelChunkSection section = highest < minSection ? null : sections[highest - minSection];
            if (section != null && !section.hasOnlyAir()) break;
            checkNullSection(x, highest, z, false);
            overclocked$offerFullSky(x, highest, z);
            highest--;
        }
        if (highest >= minSection && (!checkEdges || isClientSide || !overclocked$scanSky(x, highest, z))) {
            for (int dz = 0; dz < 16; dz++) {
                for (int dx = 0; dx < 16; dx++) {
                    tryPropagateSkylight(world, (x << 4) | dx, (highest + 1) << 4, (z << 4) | dz, false, false);
                }
            }
        }
        if (checkEdges) performLightIncrease(source);
        for (int y = highest; y >= minLightSection; --y) checkNullSection(x, y, z, false);
        if (checkEdges) {
            super.checkChunkEdges(source, chunk, minLightSection, highest);
        } else {
            propagateNeighbourLevels(source, chunk, minLightSection, highest);
            performLightIncrease(source);
        }
    }

    @Unique
    private boolean overclocked$scanSky(int x, int highest, int z) {
        if (overclocked$light == null) overclocked$light = new InitialLight(nibbleCache.length);
        return overclocked$light.scanSky((InitialEngine) this, x, highest, z);
    }

    @Unique
    private void overclocked$offerFullSky(int x, int y, int z) {
        for (AxisDirection direction : ONLY_HORIZONTAL_DIRECTIONS) {
            SWMRNibbleArray neighbour = getNibbleFromCache(x + direction.x, y, z + direction.z);
            if (neighbour == null) continue;
            int startX = (x << 4) | (direction.x > 0 ? 15 : 0);
            int startZ = (z << 4) | (direction.z > 0 ? 15 : 0);
            int incX = direction.x == 0 ? 1 : 0, incZ = 1 - incX;
            long offer = 15L << 28 | 1L << (32 + direction.ordinal());
            for (int by = y << 4; by < (y + 1) << 4; by++) {
                for (int i = 0, bx = startX, bz = startZ; i < 16; i++, bx += incX, bz += incZ) {
                    if (neighbour.getUpdating(bx + direction.x, by, bz + direction.z) >= 14) continue;
                    int index = bx + (bz << 6) + (by << 12) + coordinateOffset;
                    appendToIncreaseQueue((index & 0xfffffffL) | offer);
                }
            }
        }
    }
}
