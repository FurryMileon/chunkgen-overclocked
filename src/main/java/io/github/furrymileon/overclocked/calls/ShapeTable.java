package io.github.furrymileon.overclocked.calls;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.phys.shapes.VoxelShape;

public interface ShapeTable {
    boolean overclocked$empty(VoxelShape shape);
    boolean overclocked$full(BlockGetter world, BlockPos pos);
}
