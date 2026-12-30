package io.github.furrymileon.overclocked.calls;

import it.unimi.dsi.fastutil.HashCommon;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

public final class GenerationCalls {
    private static final ScopedValue<GenerationCalls> CURRENT = ScopedValue.newInstance();
    private final Thread owner = Thread.currentThread();
    private Column[] columns;
    private int columnVictims;

    private record Column(ChunkGenerator generator, LevelHeightAccessor bounds, RandomState random, Object settings,
                          Heightmap.Types type, int x, int z, int height) {}

    private GenerationCalls() {}

    public static <T> T inChunk(ScopedValue.CallableOp<T, RuntimeException> task) {
        return ScopedValue.where(CURRENT, new GenerationCalls()).call(task);
    }

    private static ChunkAccess chunk(Object level, BlockPos pos, boolean biome) {
        if (level.getClass() != WorldGenRegion.class || !(level instanceof RegionAccess access)
                || pos.getClass() != BlockPos.class && pos.getClass() != BlockPos.MutableBlockPos.class) return null;
        return (ChunkAccess) access.overclocked$lookup(pos.getX() >> 4, pos.getZ() >> 4, biome);
    }

    public static BlockState block(BlockGetter level, BlockPos pos) {
        var chunk = chunk(level, pos, false);
        return chunk == null ? level.getBlockState(pos) : chunk.getBlockState(pos);
    }

    public static FluidState fluid(BlockGetter level, BlockPos pos) {
        var chunk = chunk(level, pos, false);
        return chunk == null ? level.getFluidState(pos) : chunk.getFluidState(pos);
    }

    public static Holder<Biome> biome(BiomeResolver level, BlockPos pos) {
        var chunk = chunk(level, pos, true);
        return chunk == null ? level.getBiome(pos) : chunk.getBiome(pos.getX(), pos.getY(), pos.getZ());
    }

    public static boolean empty(BlockState state, BlockGetter level, BlockPos pos) {
        VoxelShape shape = state.getCollisionShape(level, pos);
        return (Object) state instanceof ShapeTable table ? table.overclocked$empty(shape) : shape.isEmpty();
    }

    public static boolean empty(VoxelShape shape) {
        return shape == Shapes.empty() || shape != Shapes.block() && shape.isEmpty();
    }

    public static boolean full(VoxelShape shape) {
        return shape == Shapes.block() || shape != Shapes.empty() && Block.isShapeFullBlock(shape);
    }

    public static boolean full(BlockState state, BlockGetter level, BlockPos pos) {
        return (Object) state instanceof ShapeTable table && !state.getBlock().hasDynamicShape()
                ? table.overclocked$full(level, pos) : state.isCollisionShapeFullBlock(level, pos);
    }

    public static int free(ChunkGenerator generator, int x, int z, Heightmap.Types type,
                           LevelHeightAccessor bounds, RandomState random) {
        var scope = CURRENT.isBound() ? CURRENT.get() : null;
        if (scope == null || scope.owner != Thread.currentThread() || !(generator instanceof NoiseBasedChunkGenerator noise)
                || !(generator instanceof HeightAccess access) || !access.overclocked$stableHeight(bounds))
            return generator.getFirstFreeHeight(x, z, type, bounds, random);
        var settings = noise.generatorSettings().value();
        if (scope.columns == null) scope.columns = new Column[64];
        int first = ((int) HashCommon.murmurHash3(ChunkPos.pack(x, z)) & 15) << 2;
        for (int slot = first; slot < first + 4; slot++) {
            var old = scope.columns[slot];
            if (old == null) break;
            if (old.x == x && old.z == z && old.type == type && old.generator == generator
                    && old.settings == settings && old.random == random && old.bounds == bounds) return old.height;
        }
        int height = generator.getFirstFreeHeight(x, z, type, bounds, random);
        // The sixteen two-bit FIFO cursors fit in one word; a hit modifies no state.
        int shift = first >>> 1;
        int victim = (scope.columnVictims >>> shift) & 3;
        scope.columns[first + victim] = new Column(generator, bounds, random, settings, type, x, z, height);
        scope.columnVictims = (scope.columnVictims & ~(3 << shift)) | (((victim + 1) & 3) << shift);
        return height;
    }

    public static int occupied(ChunkGenerator generator, int x, int z, Heightmap.Types type,
                               LevelHeightAccessor bounds, RandomState random) {
        if (generator instanceof HeightAccess access && access.overclocked$stableHeight(bounds))
            return free(generator, x, z, type, bounds, random) - 1;
        return generator.getFirstOccupiedHeight(x, z, type, bounds, random);
    }
}
