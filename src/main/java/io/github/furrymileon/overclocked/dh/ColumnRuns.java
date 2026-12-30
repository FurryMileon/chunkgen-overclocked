package io.github.furrymileon.overclocked.dh;

import com.seibel.distanthorizons.common.wrappers.block.BiomeWrapper;
import com.seibel.distanthorizons.common.wrappers.block.BlockStateWrapper;
import com.seibel.distanthorizons.common.wrappers.chunk.ChunkWrapper;
import com.seibel.distanthorizons.core.api.internal.chunkUpdating.ChunkUpdateQueueManager;
import com.seibel.distanthorizons.core.dataObjects.fullData.FullDataPointIdMap;
import com.seibel.distanthorizons.core.dataObjects.fullData.sources.FullDataSourceV2;
import com.seibel.distanthorizons.core.dataObjects.transformers.LodDataBuilder;
import com.seibel.distanthorizons.core.generation.DhLightingEngine;
import com.seibel.distanthorizons.core.util.FullDataPointUtil;
import com.seibel.distanthorizons.core.wrapperInterfaces.block.IBlockStateWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.chunk.ChunkLightStorage;
import com.seibel.distanthorizons.core.wrapperInterfaces.chunk.IChunkWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IBiomeWrapper;
import io.github.furrymileon.overclocked.Suspensions;
import net.minecraft.util.BitStorage;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.util.ZeroBitStorage;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.spongepowered.asm.mixin.transformer.meta.MixinMerged;

public final class ColumnRuns {
    static final boolean PLAIN = checkReaders();

    private ColumnRuns() {}

    private static boolean checkReaders() {
        try {
            var policy = Class.forName("com.ishland.c2me.base.common.util.OverclockedWorldgenMixins");
            if ((boolean) policy.getMethod("plainLodReads").invoke(null) && originalWrappers()) return true;
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            Suspensions.record("dh.column-runs", "cannot verify chunk readers");
            return false;
        }
        Suspensions.record("dh.column-runs", "another mod changes the chunk readers");
        return false;
    }

    private static boolean originalWrappers() {
        for (var type : new Class<?>[]{LodDataBuilder.class, ChunkWrapper.class, BlockStateWrapper.class, BiomeWrapper.class,
                FullDataSourceV2.class, FullDataPointIdMap.class, FullDataPointUtil.class, IChunkWrapper.class,
                ChunkLightStorage.class, ChunkUpdateQueueManager.class, DhLightingEngine.class}) {
            for (var method : type.getDeclaredMethods()) {
                var origin = method.getDeclaredAnnotation(MixinMerged.class);
                if (origin != null && !origin.mixin().startsWith("io.github.furrymileon.overclocked.mixin.dh.")) return false;
            }
        }
        return true;
    }

    public static int next(IChunkWrapper source, IBiomeWrapper biome, IBlockStateWrapper block, int x, int y, int z) {
        if (!PLAIN || (y & 15) == 0 || (source.getClass() != ChunkWrapper.class && source.getClass() != ReplayChunk.class)
                || !(biome instanceof BiomeWrapper currentBiome) || !(block instanceof BlockStateWrapper currentBlock)) return y;
        var chunk = ((ChunkWrapper) source).getChunk();
        if (chunk.getClass() != LevelChunk.class && (chunk.getClass() != ProtoChunk.class
                || !chunk.getPersistedStatus().isOrAfter(ChunkStatus.BIOMES))) return y;
        if ((chunk.getMinY() & 15) != 0 || y > chunk.getMaxY()) return y;
        var section = chunk.getSections()[chunk.getSectionIndex(y)];
        if (section.getClass() != LevelChunkSection.class || section.states.getClass() != PalettedContainer.class
                || !(section.getBiomes() instanceof PalettedContainer<?> biomes) || biomes.getClass() != PalettedContainer.class) return y;
        var states = section.states.data;
        var holders = biomes.data;
        var blocks = states.storage();
        var climates = holders.storage();
        if (!packed(blocks) || !packed(climates)) return y;

        // Both palettes are at block resolution in 26.4.1. No biome quart rounding.
        int index = (y & 15) << 8 | z << 4 | x;
        int biomeId = climates.get(index);
        if (holders.palette().valueFor(biomeId) != currentBiome.biome) return y;
        int stateId = blocks.get(index);
        boolean empty = section.hasOnlyAir();
        if (empty ? block != BlockStateWrapper.AIR : states.palette().valueFor(stateId) != currentBlock.blockState) return y;
        boolean oneState = empty || blocks.getBits() == 0;
        boolean oneBiome = climates.getBits() == 0;
        if (oneState && oneBiome) return y & ~15;
        // The entries skipped here do not split a run, so DH discards their light reads.
        while (index >= 256) {
            index -= 256;
            --y;
            if ((!oneState && blocks.get(index) != stateId) || (!oneBiome && climates.get(index) != biomeId)) break;
        }
        return y;
    }

    /** Preserve first-use order and DH's own equality, but intern each old ID just once per section update. */
    public static boolean compact(FullDataSourceV2 section, FullDataPointIdMap scratch) {
        if (!PLAIN) return false;
        var palette = section.mapping;
        int[] ids = new int[palette.size()];
        scratch.clear(section.getPos());
        boolean changed = false;
        for (var column : section.dataPoints) {
            long[] data = column.elements();
            for (int i = 0; i < column.size(); i++) {
                int id = FullDataPointUtil.getId(data[i]);
                if (id >= ids.length) return false; // Let DH diagnose invalid input before mutating the section.
                if (ids[id] != 0) continue;
                int compacted = scratch.addIfNotPresentAndGetId(palette.getBiomeWrapper(id), palette.getBlockStateWrapper(id));
                ids[id] = compacted + 1;
                changed |= compacted != id;
            }
        }
        palette.clear(section.getPos());
        palette.addAll(scratch);
        if (changed) {
            for (var column : section.dataPoints) {
                long[] data = column.elements();
                for (int i = 0; i < column.size(); i++) {
                    long point = data[i];
                    data[i] = FullDataPointUtil.setId(point, ids[FullDataPointUtil.getId(point)] - 1);
                }
            }
        }
        return true;
    }

    private static boolean packed(BitStorage storage) {
        return storage.getSize() == 4096 && (storage.getClass() == SimpleBitStorage.class || storage.getClass() == ZeroBitStorage.class);
    }
}
