// SPDX-License-Identifier: LGPL-3.0-only
package io.github.furrymileon.overclocked.mixin.lux;

import ca.spottedleaf.starlight.common.light.SWMRNibbleArray;
import ca.spottedleaf.starlight.common.light.StarLightEngine;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(StarLightEngine.class)
public interface InitialEngine {
    @Accessor("nibbleCache") SWMRNibbleArray[] overclocked$nibbles();
    @Accessor("chunkOffsetY") int overclocked$offsetY();
    @Accessor("minSection") int overclocked$bottomSection();
    @Accessor("minLightSection") int overclocked$bottomLight();
    @Accessor("skylightPropagator") boolean overclocked$sky();
    @Accessor("increaseQueue") long[] overclocked$queue();
    @Accessor("increaseQueueInitialLength") int overclocked$length();
    @Accessor("increaseQueueInitialLength") void overclocked$length(int length);
    @Invoker("getNibbleFromCache") SWMRNibbleArray overclocked$nibble(int x, int y, int z);
    @Invoker("getEmptinessMap") boolean[] overclocked$empty(int x, int z);
    @Invoker("getChunkSection") LevelChunkSection overclocked$section(int x, int y, int z);
    @Invoker("getBlockState") BlockState overclocked$state(int section, int index);
    @Invoker("appendToIncreaseQueue") void overclocked$offer(long value);
}
