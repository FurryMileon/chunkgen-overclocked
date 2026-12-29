// SPDX-License-Identifier: LGPL-3.0-only
package io.github.furrymileon.overclocked.lux;

import ca.spottedleaf.starlight.common.integration.v0.ChunkSystemHooks;
import io.github.furrymileon.overclocked.Overclocked;
import io.github.furrymileon.overclocked.mixin.lux.PaletteStrategy;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.LinearPalette;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;

public final class LightPalette {
    public static final boolean PLAIN_BLOCK_READS;
    public static final boolean PLAIN_SKY_READS;

    static {
        ReaderPolicy policy = Overclocked.enabled("lux.packed-readers") ? (ReaderPolicy) new ChunkSystemHooks() : null;
        PLAIN_BLOCK_READS = policy != null && policy.overclocked$plainBlocks();
        PLAIN_SKY_READS = policy != null && policy.overclocked$plainSky();
    }

    private LightPalette() {}

    public static PalettedContainer.Data<BlockState> plainData(final LevelChunkSection section) {
        if (section == null || section.getClass() != LevelChunkSection.class) return null;
        final PalettedContainer<BlockState> states = section.states;
        if (states.getClass() != PalettedContainer.class) return null;
        final Strategy<?> strategy = ((PaletteStrategy) states).overclocked$strategy();
        if (strategy.getClass().getNestHost() != Strategy.class || strategy.countPerAxis() != 16
                || strategy.globalMap() != Block.BLOCK_STATE_REGISTRY) return null;
        final PalettedContainer.Data<BlockState> data = states.data;
        if (data.palette().getClass() != LinearPalette.class || !(data.storage() instanceof SimpleBitStorage storage)
                || storage.getClass() != SimpleBitStorage.class || storage.getBits() != 4 || storage.getSize() != 4096) {
            return null;
        }
        return data;
    }

    public static int emittingIds(final Palette<BlockState> palette) {
        int emittingIds = 0;
        for (int id = 0, len = palette.getSize(); id < len; ++id) {
            final BlockState state = palette.valueFor(id);
            if (state.getClass() != BlockState.class) return -1;
            final int emission = state.getLightEmission();
            if ((emission & 15) != emission) return -1;
            if (emission != 0) emittingIds |= 1 << id;
        }
        return emittingIds;
    }
}
