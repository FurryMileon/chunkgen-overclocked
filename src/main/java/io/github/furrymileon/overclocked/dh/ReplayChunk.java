package io.github.furrymileon.overclocked.dh;

import com.seibel.distanthorizons.common.wrappers.block.BiomeWrapper;
import com.seibel.distanthorizons.common.wrappers.block.BlockStateWrapper;
import com.seibel.distanthorizons.common.wrappers.chunk.ChunkWrapper;
import com.seibel.distanthorizons.core.pos.blockPos.DhBlockPos;
import com.seibel.distanthorizons.core.wrapperInterfaces.block.IBlockStateWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.misc.IMutableBlockPosWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IBiomeWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.ILevelWrapper;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

import java.util.ArrayList;

/** Immutable disk sections, one private conversion cursor per center or lighting halo. */
final class ReplayChunk extends ChunkWrapper {
    private final ILevelWrapper level;
    private final LevelChunkSection[] sections;
    private final int bottom;
    private final ReplayChunk source;
    private final int dx, dz;
    private BiomeWrapper lastBiome;
    private BlockStateWrapper lastBlock;

    ReplayChunk(LevelChunk chunk, ILevelWrapper level) {
        this(chunk, level, null, 0, 0);
    }

    private ReplayChunk(LevelChunk chunk, ILevelWrapper level, ReplayChunk source, int dx, int dz) {
        super(chunk, level);
        this.level = level;
        this.sections = chunk.getSections();
        this.bottom = chunk.getMinY();
        this.source = source;
        this.dx = dx;
        this.dz = dz;
        setBlockLightStorage(new LodLighting.Scratch(bottom, chunk.getMaxY() + 1));
    }

    ReplayChunk neighbor(int dx, int dz) {
        return new ReplayChunk((LevelChunk) getChunk(), level, this, dx, dz);
    }

    @Override public ArrayList<DhBlockPos> getWorldBlockLightPosList() {
        // Only DH's immutable input list is shared, never a light layer or a cursor.
        return source == null ? super.getWorldBlockLightPosList() : source.getWorldBlockLightPosList();
    }

    @Override public int getDhBlockLight(int x, int y, int z) {
        int light = super.getDhBlockLight(x, y, z);
        if (source == null) return light;
        // DH subtracts at least one at every face. No level <= this Manhattan distance
        // can deliver positive light to the center. The halo is discarded after the bake.
        int distance = (dx == 0 ? 0 : dx < 0 ? 16 - x : x + 1) + (dz == 0 ? 0 : dz < 0 ? 16 - z : z + 1);
        return Math.max(light, Math.min(15, distance));
    }

    @Override public IBiomeWrapper getBiome(int x, int y, int z) {
        var holder = getChunk().getBiome(x, y, z);
        if (lastBiome == null || lastBiome.biome != holder) lastBiome = BiomeWrapper.getBiomeWrapper(holder, level);
        return lastBiome;
    }

    @Override public IBlockStateWrapper getBlockState(int x, int y, int z, IMutableBlockPosWrapper pos, IBlockStateWrapper guess) {
        return getBlockState(x, y, z);
    }

    @Override public IBlockStateWrapper getBlockState(int x, int y, int z) {
        int index = (y - bottom) >>> 4;
        if (index >= sections.length || sections[index].hasOnlyAir()) return BlockStateWrapper.AIR;
        var state = sections[index].getBlockState(x, y & 15, z);
        if (lastBlock == null || lastBlock.blockState != state) lastBlock = BlockStateWrapper.fromBlockState(state, level);
        return lastBlock;
    }
}
