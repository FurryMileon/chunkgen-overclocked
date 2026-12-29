// SPDX-License-Identifier: LGPL-3.0-only
package io.github.furrymileon.overclocked.mixin.lux;

import ca.spottedleaf.starlight.common.light.SWMRNibbleArray;
import ca.spottedleaf.starlight.common.light.StarLightEngine;
import io.github.furrymileon.overclocked.lux.LightPalette;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(StarLightEngine.class)
abstract class DarkEdgesMixin {
    @Shadow @Final protected static BlockState AIR_BLOCK_STATE;
    @Shadow @Final protected boolean skylightPropagator;
    @Shadow @Final protected int[] chunkCheckDelayedUpdatesCenter;
    @Shadow @Final protected int[] chunkCheckDelayedUpdatesNeighbour;
    @Shadow protected abstract SWMRNibbleArray getNibbleFromCache(int x, int y, int z);
    @Shadow protected abstract LevelChunkSection getChunkSection(int x, int y, int z);
    @Shadow protected abstract int getLightLevel(int x, int y, int z);
    @Shadow protected abstract int calculateLightValue(LightChunkGetter source, int x, int y, int z, int expect);
    @Shadow protected abstract void checkBlock(LightChunkGetter source, int x, int y, int z);

    @Unique
    private static final VarHandle OVERCLOCKED_LONGS = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);

    @Unique
    private static int overclocked$litStrip(final SWMRNibbleArray nibble, final int y, final int dx, final int dz) {
        if (nibble == null) return 0;
        final byte[] data = ((EdgeNibble) (Object) nibble).overclocked$updatingBytes();
        if (data == null) return 0;
        final int base = (y & 15) << 7;
        if (dx == 0) {
            final int start = dz > 0 ? base + 14 * 8 : base;
            final long pair = (long)OVERCLOCKED_LONGS.get(data, start) | (long)OVERCLOCKED_LONGS.get(data, start + 8);
            final long low = 0x7777777777777777L;
            return (int)Long.compress(pair | ((pair & low) + low), ~low);
        }
        final int start = dx > 0 ? base + 7 : base;
        int lit = 0;
        for (int i = 0; i < 16; ++i) {
            if (data[start + i * 8] != 0) lit |= 1 << i;
        }
        return lit;
    }

    @Unique
    private boolean overclocked$touchesLight(final int x, final int y, final int z, final int dx, final int dz) {
        return this.getLightLevel(x, y, z) > 1 || this.getLightLevel(x + dx, y, z + dz) > 1;
    }

    @Unique
    private static int overclocked$edgeEmitters(final LevelChunkSection section, final PalettedContainer.Data<BlockState> data) {
        return data == null || section.hasOnlyAir() ? -1 : LightPalette.emittingIds(data.palette());
    }

    @Unique
    private static boolean overclocked$emits(final LevelChunkSection section, final int index,
                                 final PalettedContainer.Data<BlockState> data, final int emitters) {
        if (emitters >= 0) {
            return emitters != 0 && (emitters & (1 << data.storage().get(index))) != 0;
        }
        final BlockState state = section == null || section.hasOnlyAir() ? AIR_BLOCK_STATE
                : section.getBlockState(index & 15, index >>> 8, (index >>> 4) & 15);
        return (state.getLightEmission() & 15) != 0;
    }

    @Overwrite
    protected void checkChunkEdge(final LightChunkGetter lightAccess, final ChunkAccess chunk,
                                  final int chunkX, final int chunkY, final int chunkZ) {
        final SWMRNibbleArray currNibble = this.getNibbleFromCache(chunkX, chunkY, chunkZ);
        if (currNibble == null) {
            return;
        }

        for (int direction = 0; direction < 4; direction++) {
            final int sign = 1 - ((direction & 1) << 1);
            final int neighbourOffX = direction < 2 ? sign : 0;
            final int neighbourOffZ = direction < 2 ? 0 : sign;
            final int nx = chunkX + neighbourOffX, nz = chunkZ + neighbourOffZ;
            final SWMRNibbleArray neighbourNibble = this.getNibbleFromCache(nx, chunkY, nz);
            if (neighbourNibble == null || (!currNibble.isInitialisedUpdating() && !neighbourNibble.isInitialisedUpdating())) {
                continue;
            }
            final int incX = direction < 2 ? 0 : 1, incZ = 1 - incX;
            final int startX = (chunkX << 4) | (neighbourOffX > 0 ? 15 : 0);
            final int startZ = (chunkZ << 4) | (neighbourOffZ > 0 ? 15 : 0);
            final LevelChunkSection centerSection = this.getChunkSection(chunkX, chunkY, chunkZ);
            final LevelChunkSection neighbourSection = this.getChunkSection(nx, chunkY, nz);
            final boolean plain = !this.skylightPropagator && LightPalette.PLAIN_BLOCK_READS;
            final PalettedContainer.Data<BlockState> centerData = plain ? LightPalette.plainData(centerSection) : null;
            final PalettedContainer.Data<BlockState> neighbourData = plain ? LightPalette.plainData(neighbourSection) : null;
            final int centerEmitters = overclocked$edgeEmitters(centerSection, centerData);
            final int neighbourEmitters = overclocked$edgeEmitters(neighbourSection, neighbourData);
            final boolean noEmitters = this.skylightPropagator || (centerEmitters | neighbourEmitters) == 0;
            int below = overclocked$litStrip(this.getNibbleFromCache(chunkX, chunkY - 1, chunkZ), 15, neighbourOffX, neighbourOffZ)
                    | overclocked$litStrip(this.getNibbleFromCache(nx, chunkY - 1, nz), 15, -neighbourOffX, -neighbourOffZ);
            int row = overclocked$litStrip(currNibble, 0, neighbourOffX, neighbourOffZ)
                    | overclocked$litStrip(neighbourNibble, 0, -neighbourOffX, -neighbourOffZ);
            int centerDelayedChecks = 0;
            int neighbourDelayedChecks = 0;
            for (int currY = chunkY << 4, maxY = currY | 15; currY <= maxY; ++currY) {
                final int above = overclocked$litStrip(currY == maxY ? this.getNibbleFromCache(chunkX, chunkY + 1, chunkZ) : currNibble, currY + 1, neighbourOffX, neighbourOffZ)
                        | overclocked$litStrip(currY == maxY ? this.getNibbleFromCache(nx, chunkY + 1, nz) : neighbourNibble, currY + 1, -neighbourOffX, -neighbourOffZ);
                int active = below | row | above | (row << 1) | (row >>> 1);
                if (this.overclocked$touchesLight(startX - incX, currY, startZ - incZ, neighbourOffX, neighbourOffZ)) active |= 1;
                if (this.overclocked$touchesLight(startX + 16 * incX, currY, startZ + 16 * incZ, neighbourOffX, neighbourOffZ)) active |= 1 << 15;
                below = row;
                row = above;
                if (noEmitters && active == 0) continue;
                for (int i = 0, currX = startX, currZ = startZ; i < 16; ++i, currX += incX, currZ += incZ) {
                    final int neighbourX = currX + neighbourOffX;
                    final int neighbourZ = currZ + neighbourOffZ;

                    final int currentIndex = (currX & 15) |
                            ((currZ & 15)) << 4 |
                            ((currY & 15) << 8);
                    final int neighbourIndex =
                            (neighbourX & 15) |
                            ((neighbourZ & 15)) << 4 |
                            ((currY & 15) << 8);

                    if ((active & (1 << i)) == 0) {
                        if (!noEmitters) {
                            if (overclocked$emits(centerSection, currentIndex, centerData, centerEmitters)) {
                                this.chunkCheckDelayedUpdatesCenter[centerDelayedChecks++] = currentIndex;
                            }
                            if (overclocked$emits(neighbourSection, neighbourIndex, neighbourData, neighbourEmitters)) {
                                this.chunkCheckDelayedUpdatesNeighbour[neighbourDelayedChecks++] = neighbourIndex;
                            }
                        }
                        continue;
                    }
                    final int currentLevel = currNibble.getUpdating(currentIndex);
                    final int neighbourLevel = neighbourNibble.getUpdating(neighbourIndex);

                    if (this.calculateLightValue(lightAccess, currX, currY, currZ, currentLevel) != currentLevel) {
                        this.chunkCheckDelayedUpdatesCenter[centerDelayedChecks++] = currentIndex;
                    }

                    if (this.calculateLightValue(lightAccess, neighbourX, currY, neighbourZ, neighbourLevel) != neighbourLevel) {
                        this.chunkCheckDelayedUpdatesNeighbour[neighbourDelayedChecks++] = neighbourIndex;
                    }
                }
            }

            final int currentChunkOffX = chunkX << 4;
            final int currentChunkOffZ = chunkZ << 4;
            final int neighbourChunkOffX = (chunkX + neighbourOffX) << 4;
            final int neighbourChunkOffZ = (chunkZ + neighbourOffZ) << 4;
            final int chunkOffY = chunkY << 4;
            for (int i = 0, len = Math.max(centerDelayedChecks, neighbourDelayedChecks); i < len; ++i) {
                if (i < centerDelayedChecks) {
                    final int value = this.chunkCheckDelayedUpdatesCenter[i];
                    this.checkBlock(lightAccess, currentChunkOffX | (value & 15),
                            chunkOffY | (value >>> 8),
                            currentChunkOffZ | ((value >>> 4) & 0xF));
                }
                if (i < neighbourDelayedChecks) {
                    final int value = this.chunkCheckDelayedUpdatesNeighbour[i];
                    this.checkBlock(lightAccess, neighbourChunkOffX | (value & 15),
                            chunkOffY | (value >>> 8),
                            neighbourChunkOffZ | ((value >>> 4) & 0xF));
                }
            }
        }
    }
}
