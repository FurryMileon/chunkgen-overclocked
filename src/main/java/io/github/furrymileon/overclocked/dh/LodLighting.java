package io.github.furrymileon.overclocked.dh;

import com.seibel.distanthorizons.common.wrappers.chunk.ChunkWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.chunk.ChunkLightStorage;
import com.seibel.distanthorizons.core.wrapperInterfaces.chunk.IChunkWrapper;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Continuation;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.blockscan.BlockScanUtils;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.ProtoChunk;

import java.util.function.BiConsumer;
import java.util.function.Predicate;

public final class LodLighting {
    private static final Predicate<BlockState> EMITTER = state -> state.getLightEmission() != 0;

    private LodLighting() {}

    public static void sources(ChunkAccess chunk, BiConsumer<BlockPos, BlockState> emit) {
        if (!ColumnRuns.PLAIN || (chunk.getClass() != LevelChunk.class && chunk.getClass() != ProtoChunk.class)) {
            chunk.findBlockLightSources(emit);
            return;
        }
        int x = chunk.getPos().getMinBlockX(), z = chunk.getPos().getMinBlockZ();
        int y = chunk.getMinSectionY() << 4;
        var pos = new BlockPos.MutableBlockPos();
        for (var section : chunk.getSections()) {
            if (section.maybeHas(EMITTER) && !scan(section, x, y, z, pos, emit)) {
                BlockScanUtils.findBlocksInSection(section, new BlockPos(x, y, z), 0, 0, 0, 15, 15, 15, EMITTER,
                        (at, state) -> { emit.accept(at, state); return Continuation.CONTINUE; });
            }
            y += 16;
        }
    }

    private static boolean scan(LevelChunkSection section, int x, int y, int z, BlockPos.MutableBlockPos pos,
                                BiConsumer<BlockPos, BlockState> emit) {
        if (section.getClass() != LevelChunkSection.class || section.states.getClass() != PalettedContainer.class) return false;
        var data = section.states.data;
        var storage = data.storage();
        if (storage.getClass() != SimpleBitStorage.class || storage.getSize() != 4096 || storage.getBits() > 6) return false;
        var palette = data.palette();
        long emitting = 0;
        for (int id = 0; id < palette.getSize(); id++) {
            var state = palette.valueFor(id);
            if (state.getClass() != BlockState.class) return false;
            if (EMITTER.test(state)) emitting |= 1L << id;
        }
        // The order matters: DH includes the ordered list of emitters in its chunk hash.
        int bits = storage.getBits(), count = 64 / bits, mask = (1 << bits) - 1;
        int base = 0;
        for (long word : storage.getRaw()) {
            if (word != 0 || (emitting & 1) != 0) {
                for (int i = base, limit = Math.min(base + count, 4096); i < limit; i++, word >>>= bits) {
                    int id = (int) word & mask;
                    if ((emitting & (1L << id)) == 0) continue;
                    pos.set(x + (i & 15), y + (i >>> 8), z + (i >>> 4 & 15));
                    emit.accept(pos, palette.valueFor(id));
                }
            }
            base += count;
        }
        return true;
    }

    public static IChunkWrapper neighbor(IChunkWrapper copy) {
        if (ColumnRuns.PLAIN && copy != null && copy.getClass() == ChunkWrapper.class) {
            var wrapper = (ChunkWrapper) copy;
            wrapper.setBlockLightStorage(new Scratch(wrapper.getInclusiveMinBuildHeight(), wrapper.getExclusiveMaxBuildHeight()));
        }
        return copy;
    }

    // Only the fresh copies returned to one queued update. Never installed on the center,
    // a cached wrapper or the shared wrappers used by DH's distant generation batches.
    static final class Scratch extends ChunkLightStorage {
        private DataLayer[] layers;

        Scratch(int min, int max) {
            super(min, max, 0, 0);
        }

        @Override public int get(int x, int y, int z) {
            if (layers == null || y < minY || y >= maxY) return 0;
            var layer = layers[(y - minY) >>> 4];
            return layer == null ? 0 : layer.get(x & 15, y & 15, z & 15);
        }

        @Override public void set(int x, int y, int z, int value) {
            if (y < minY || y >= maxY) return;
            if (layers == null) layers = new DataLayer[(maxY - minY + 15) >>> 4];
            int index = (y - minY) >>> 4;
            var layer = layers[index];
            if (layer == null) layers[index] = layer = new DataLayer();
            layer.set(x & 15, y & 15, z & 15, value);
        }

        @Override public boolean isEmpty() { return layers == null; }

        @Override public void clear() {
            if (layers != null) for (var layer : layers) if (layer != null) layer.fill(0);
        }
    }
}
