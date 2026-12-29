// SPDX-License-Identifier: LGPL-3.0-only
package io.github.furrymileon.overclocked.mixin.lux;

import ca.spottedleaf.starlight.common.blockstate.ExtendedAbstractBlockState;
import ca.spottedleaf.starlight.common.light.BlockStarLightEngine;
import ca.spottedleaf.starlight.common.light.StarLightEngine;
import io.github.furrymileon.overclocked.lux.LightPalette;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(BlockStarLightEngine.class)
abstract class BlockSourcesMixin extends StarLightEngine {
    protected BlockSourcesMixin(boolean sky, Level world) {
        super(sky, world);
    }

    @Redirect(method = "lightChunk", at = @At(value = "INVOKE",
            target = "Lca/spottedleaf/starlight/common/light/BlockStarLightEngine;getSources(Lnet/minecraft/world/level/chunk/LightChunkGetter;Lnet/minecraft/world/level/chunk/ChunkAccess;)Ljava/util/List;"))
    private List<BlockPos> overclocked$queueDuringScan(BlockStarLightEngine self, LightChunkGetter source, ChunkAccess chunk) {
        overclocked$queueSources(chunk);
        return List.of();
    }

    @Unique
    private boolean overclocked$queuePackedSources(final LevelChunkSection section, final int offX, final int offY, final int offZ) {
        final PalettedContainer.Data<BlockState> data = LightPalette.plainData(section);
        if (data == null) return false;
        final int emittingIds = LightPalette.emittingIds(data.palette());
        if (emittingIds < 0) return false;

        final long low = 0x7777777777777777L;
        final long[] words = data.storage().getRaw();
        for (int row = 0; row < words.length; ++row) {
            long matches = 0;
            for (int ids = emittingIds; ids != 0; ids &= ids - 1) {
                final long diff = words[row] ^ (Integer.numberOfTrailingZeros(ids) * 0x1111111111111111L);
                matches |= ~(diff | ((diff & low) + low)) & ~low;
            }
            for (; matches != 0; matches &= matches - 1) {
                this.overclocked$queueSource(offX | (Long.numberOfTrailingZeros(matches) >>> 2), offY | (row >>> 4), offZ | (row & 15));
            }
        }
        return true;
    }

    @Unique
    private void overclocked$queueSources(final ChunkAccess chunk) {
        final int offX = chunk.getPos().x() << 4;
        final int offZ = chunk.getPos().z() << 4;

        final LevelChunkSection[] sections = chunk.getSections();
        for (int sectionY = this.minSection; sectionY <= this.maxSection; ++sectionY) {
            final LevelChunkSection section = sections[sectionY - this.minSection];
            if (section == null || section.hasOnlyAir()) {
                continue;
            }
            if (!section.maybeHas(state -> state.getLightEmission() > 0)) {
                continue;
            }
            final PalettedContainer<BlockState> states = section.states;
            final int offY = sectionY << 4;

            if (LightPalette.PLAIN_BLOCK_READS && this.overclocked$queuePackedSources(section, offX, offY, offZ)) {
                continue;
            }
            for (int index = 0; index < 4096; ++index) {
                if (states.get(index).getLightEmission() > 0) {
                    this.overclocked$queueSource(offX | (index & 15), offY | (index >>> 8), offZ | ((index >>> 4) & 15));
                }
            }
        }
    }

    @Unique
    private void overclocked$queueSource(final int x, final int y, final int z) {
        final BlockState blockState = this.getBlockState(x, y, z);
        final int emittedLight = blockState.getLightEmission() & this.emittedLightMask;

        if (emittedLight <= this.getLightLevel(x, y, z)) {
            return;
        }

        this.appendToIncreaseQueue(
                ((x + (z << 6) + (y << (6 + 6)) + this.coordinateOffset) & ((1L << (6 + 6 + 16)) - 1))
                        | (emittedLight & 0xFL) << (6 + 6 + 16)
                        | (((long)ALL_DIRECTIONS_BITSET) << (6 + 6 + 16 + 4))
                        | (((ExtendedAbstractBlockState)blockState).scalablelux$isConditionallyFullOpaque() ? FLAG_HAS_SIDED_TRANSPARENT_BLOCKS : 0)
        );

        this.setLightLevel(x, y, z, emittedLight);
    }
}
