// SPDX-License-Identifier: LGPL-3.0-only
package io.github.furrymileon.overclocked.mixin.lux;

import ca.spottedleaf.starlight.common.light.SWMRNibbleArray;
import ca.spottedleaf.starlight.common.light.StarLightEngine;
import ca.spottedleaf.starlight.common.util.WorldUtil;
import java.util.Arrays;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.LightChunkGetter;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(StarLightEngine.class)
abstract class EmptyPlanesMixin {
    @Shadow @Final protected int minSection;
    @Shadow @Final protected int maxSection;
    @Shadow @Final protected int minLightSection;
    @Shadow @Final protected int maxLightSection;
    @Shadow protected int chunkOffsetX;
    @Shadow protected int chunkOffsetY;
    @Shadow protected int chunkOffsetZ;
    @Shadow @Final protected boolean isClientSide;
    @Shadow @Final protected boolean skylightPropagator;
    @Shadow @Final protected SWMRNibbleArray[] nibbleCache;
    @Shadow @Final protected boolean[] notifyUpdateCache;
    @Shadow protected abstract void setChunkSectionInCache(int x, int y, int z, LevelChunkSection section);
    @Shadow protected abstract void setEmptinessMapCache(int x, int z, boolean[] empty);
    @Shadow protected abstract boolean[] getEmptinessMap(int x, int z);
    @Shadow protected abstract LevelChunkSection getChunkSection(int x, int y, int z);
    @Shadow protected abstract ChunkAccess getChunkInCache(int x, int z);
    @Shadow protected abstract void setNibbleNull(int x, int y, int z);
    @Shadow protected abstract void initNibble(int x, int y, int z, boolean extrude, boolean initRemoved);
    @Unique private boolean[] overclocked$nonEmptyNearby;

    @ModifyConstant(method = "<init>", constant = @Constant(intValue = 25, ordinal = 4))
    private int overclocked$notificationColumns(int columns) {
        return isClientSide ? columns : 1;
    }

    @Inject(method = "<init>", at = @At("RETURN"))
    private void overclocked$preparePlanes(CallbackInfo ci) {
        overclocked$nonEmptyNearby = isClientSide ? new boolean[maxSection - minSection + 5] : notifyUpdateCache;
    }

    @Overwrite
    protected final void setBlocksForChunkInCache(final int chunkX, final int chunkZ, final LevelChunkSection[] sections) {
        for (int cy = this.minSection; cy <= this.maxSection; ++cy) {
            this.setChunkSectionInCache(chunkX, cy, chunkZ, sections == null ? null : sections[cy - this.minSection]);
        }
    }

    @Overwrite
    protected final void updateVisible(final LightChunkGetter lightAccess) {
        for (int index = 0, max = this.nibbleCache.length; index < max; ++index) {
            final SWMRNibbleArray nibble = this.nibbleCache[index];
            final boolean notify = this.isClientSide && this.notifyUpdateCache[index];
            if (!notify && (nibble == null || !nibble.isDirty())) {
                continue;
            }

            final int chunkX = (index % 5) - this.chunkOffsetX;
            final int chunkZ = ((index / 5) % 5) - this.chunkOffsetZ;
            final int ySections = this.maxSection - this.minSection + 1;
            final int chunkY = ((index / (5*5)) % (ySections + 2 + 2)) - this.chunkOffsetY;
            if ((nibble != null && nibble.updateVisible()) || notify) {
                lightAccess.onLightUpdate(this.skylightPropagator ? LightLayer.SKY : LightLayer.BLOCK, SectionPos.of(chunkX, chunkY, chunkZ));
            }
        }
    }

    @Overwrite
    protected final boolean[] handleEmptySectionChanges(final LightChunkGetter lightAccess, final ChunkAccess chunk,
                                                        final Boolean[] emptinessChanges, final boolean unlit) {
        final Level world = (Level)lightAccess.getLevel();
        final int chunkX = chunk.getPos().x();
        final int chunkZ = chunk.getPos().z();

        boolean[] chunkEmptinessMap = this.getEmptinessMap(chunkX, chunkZ);
        boolean[] ret = null;
        final boolean needsInit = unlit || chunkEmptinessMap == null;
        if (needsInit) {
            this.setEmptinessMapCache(chunkX, chunkZ, ret = chunkEmptinessMap = new boolean[WorldUtil.getTotalSections(world)]);
        }

        for (int sectionIndex = (emptinessChanges.length - 1); sectionIndex >= 0; --sectionIndex) {
            Boolean valueBoxed = emptinessChanges[sectionIndex];
            if (valueBoxed == null) {
                if (!needsInit) {
                    continue;
                }
                final LevelChunkSection section = this.getChunkSection(chunkX, sectionIndex + this.minSection, chunkZ);
                emptinessChanges[sectionIndex] = valueBoxed = section == null || section.hasOnlyAir() ? Boolean.TRUE : Boolean.FALSE;
            }
            chunkEmptinessMap[sectionIndex] = valueBoxed.booleanValue();
        }

        for (int sectionIndex = (emptinessChanges.length - 1); sectionIndex >= 0; --sectionIndex) {
            final Boolean valueBoxed = emptinessChanges[sectionIndex];
            final int sectionY = sectionIndex + this.minSection;
            if (valueBoxed == null) {
                continue;
            }

            final boolean empty = valueBoxed.booleanValue();

            if (empty) {
                continue;
            }

            for (int dz = -1; dz <= 1; ++dz) {
                for (int dx = -1; dx <= 1; ++dx) {
                    final boolean extrude = (dx | dz) != 0 || !unlit;
                    for (int dy = 1; dy >= -1; --dy) {
                        this.initNibble(dx + chunkX, dy + sectionY, dz + chunkZ, extrude, false);
                    }
                }
            }
        }

        for (int dz = -1; dz <= 1; ++dz) {
            for (int dx = -1; dx <= 1; ++dx) {
                if (this.getChunkInCache(chunkX + dx, chunkZ + dz) == null) {
                    continue;
                }
                final boolean[] nearby = this.overclocked$nonEmptyNearby;
                Arrays.fill(nearby, false);
                boolean neighboursLoaded = true;
                for (int dz2 = -1; dz2 <= 1; ++dz2) {
                    for (int dx2 = -1; dx2 <= 1; ++dx2) {
                        final int x = chunkX + dx + dx2, z = chunkZ + dz + dz2;
                        final boolean[] map = this.getEmptinessMap(x, z);
                        if (map != null) {
                            for (int i = 0; i < map.length; ++i) {
                                nearby[i + 2] |= !map[i];
                            }
                        } else {
                            neighboursLoaded = false;
                            if (this.getChunkInCache(x, z) == null) continue;
                            for (int y = this.minSection; y <= this.maxSection; ++y) {
                                final LevelChunkSection section = this.getChunkSection(x, y, z);
                                nearby[y - this.minSection + 2] |= section != null && !section.hasOnlyAir();
                            }
                        }
                    }
                }

                for (int sectionY = this.maxLightSection; sectionY >= this.minLightSection; --sectionY) {
                    final int index = sectionY - this.minSection + 2;
                    final boolean allEmpty = !(nearby[index - 1] | nearby[index] | nearby[index + 1]);
                    if (allEmpty & neighboursLoaded) {

                        this.setNibbleNull(dx + chunkX, sectionY, dz + chunkZ);
                    } else if (!allEmpty) {
                        final boolean extrude = (dx | dz) != 0 || !unlit;
                        this.initNibble(dx + chunkX, sectionY, dz + chunkZ, extrude, false);
                    }
                }
            }
        }

        return ret;
    }
}
