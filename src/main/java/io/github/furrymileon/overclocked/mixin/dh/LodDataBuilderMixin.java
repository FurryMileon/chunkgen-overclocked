package io.github.furrymileon.overclocked.mixin.dh;

import com.llamalad7.mixinextras.sugar.Local;
import com.seibel.distanthorizons.core.wrapperInterfaces.block.IBlockStateWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.chunk.IChunkWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IBiomeWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.ILevelWrapper;
import io.github.furrymileon.overclocked.dh.ColumnRuns;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.core.dataObjects.transformers.LodDataBuilder", remap = false)
abstract class LodDataBuilderMixin {
    // At the descending loop test the current biome and block already include event overrides.
    // Leave the final cell in the loop: its condition is already on the operand stack.
    @ModifyVariable(method = "createFromChunk", index = 30, at = @At(value = "JUMP", opcode = Opcodes.IF_ICMPLT), allow = 1)
    private static int chunkgen$skipInterior(int y, ILevelWrapper level, IChunkWrapper chunk,
            @Local(index = 15) int bottom, @Local(index = 19) int x, @Local(index = 20) int z,
            @Local(index = 25) IBiomeWrapper biome, @Local(index = 26) IBlockStateWrapper block,
            @Local(index = 32) boolean single) {
        return single || y <= bottom ? y : ColumnRuns.next(chunk, biome, block, x, y, z);
    }
}
