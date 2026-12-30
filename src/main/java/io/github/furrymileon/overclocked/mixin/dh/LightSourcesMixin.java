package io.github.furrymileon.overclocked.mixin.dh;

import io.github.furrymileon.overclocked.dh.LodLighting;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.function.BiConsumer;

@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.common.wrappers.chunk.ChunkWrapper", remap = false)
abstract class LightSourcesMixin {
    @Redirect(method = "getWorldBlockLightPosList", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/chunk/ChunkAccess;findBlockLightSources(Ljava/util/function/BiConsumer;)V"))
    private void chunkgen$emitters(ChunkAccess chunk, BiConsumer<BlockPos, BlockState> emit) {
        LodLighting.sources(chunk, emit);
    }
}
