package io.github.furrymileon.overclocked.mixin;

import io.github.furrymileon.overclocked.calls.ShapeTable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(BlockState.class)
abstract class StateShapes implements ShapeTable {
    @Unique private volatile VoxelShape overclocked$empty;
    @Unique private volatile VoxelShape overclocked$solid;
    @Unique private volatile byte overclocked$full;

    @Override public boolean overclocked$full(BlockGetter world, BlockPos pos) {
        byte value = overclocked$full;
        if (value == 0) {
            value = (byte) (((BlockState) (Object) this).isCollisionShapeFullBlock(world, pos) ? 1 : 2);
            overclocked$full = value;
        }
        return value == 1;
    }

    @Override public boolean overclocked$empty(VoxelShape shape) {
        if (shape == overclocked$empty) return true;
        if (shape == overclocked$solid) return false;
        boolean empty = shape.isEmpty();
        if (shape == Shapes.empty() || shape == Shapes.block() || shape.getClass() == Shapes.block().getClass()) {
            if (empty) overclocked$empty = shape;
            else overclocked$solid = shape;
        }
        return empty;
    }
}
