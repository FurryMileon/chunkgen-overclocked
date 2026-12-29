// SPDX-License-Identifier: LGPL-3.0-only
package io.github.furrymileon.overclocked.mixin.lux;

import ca.spottedleaf.starlight.common.chunk.ExtendedChunk;
import ca.spottedleaf.starlight.common.integration.v0.ChunkSystemHooks;
import ca.spottedleaf.starlight.common.light.SWMRNibbleArray;
import ca.spottedleaf.starlight.common.util.SaveUtil;
import ca.spottedleaf.starlight.common.util.WorldUtil;
import java.util.ListIterator;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Unique;

@Mixin(SaveUtil.class)
abstract class SaveLayersMixin {
    @Overwrite
    private static void prepareSaveVanillaLightHookReal(final ServerLevel serverLevel, final ChunkAccess chunk, final SerializableChunkData data) {
        final boolean copy = !ChunkSystemHooks.avoidLightCopy();
        final SWMRNibbleArray[] block = ((ExtendedChunk)chunk).scalablelux$getBlockNibbles();
        final SWMRNibbleArray[] sky = ((ExtendedChunk)chunk).scalablelux$getSkyNibbles();
        final int minSection = WorldUtil.getMinLightSection(serverLevel);

        final ListIterator<SerializableChunkData.SectionData> iterator = data.sectionData().listIterator();
        while (iterator.hasNext()) {
            final SerializableChunkData.SectionData section = iterator.next();
            final int index = section.y() - minSection;
            final DataLayer blockLight = overclocked$saveLayer(block[index], copy);
            final DataLayer skyLight = overclocked$saveLayer(sky[index], copy);
            if (blockLight != section.blockLight() || skyLight != section.skyLight()) {
                iterator.set(new SerializableChunkData.SectionData(section.y(), section.chunkSection(), blockLight, skyLight));
            }
        }
    }

    @Unique
    private static DataLayer overclocked$saveLayer(final SWMRNibbleArray nibble, final boolean copy) {
        final SWMRNibbleArray.SaveState saved = nibble.getSaveState(copy);
        return saved == null || saved.data == null ? null : new DataLayer(saved.data);
    }
}
