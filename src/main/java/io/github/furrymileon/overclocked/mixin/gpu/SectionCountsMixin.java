package io.github.furrymileon.overclocked.mixin.gpu;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.furrymileon.overclocked.gpu.PackedTerrain;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(LevelChunkSection.class)
abstract class SectionCountsMixin {
    // Keep the game's counter and every constructor/recount hook. Only the histogram source changes.
    @WrapOperation(method = "recalcBlockCounts", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/chunk/PalettedContainer;count(Lnet/minecraft/world/level/chunk/PalettedContainer$CountConsumer;)V"), require = 0)
    private void chunkgen$count(PalettedContainer<BlockState> states, PalettedContainer.CountConsumer<BlockState> counter,
                                Operation<Void> original) {
        if (!PackedTerrain.replayCounts(states, counter)) original.call(states, counter);
    }
}
