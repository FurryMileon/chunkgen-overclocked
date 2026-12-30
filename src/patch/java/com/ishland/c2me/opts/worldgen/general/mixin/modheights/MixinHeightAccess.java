package com.ishland.c2me.opts.worldgen.general.mixin.modheights;

import com.ishland.c2me.base.common.util.WorldgenMixins;
import io.github.furrymileon.overclocked.calls.HeightAccess;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.world.ChunkRegion;
import net.minecraft.world.chunk.ProtoChunk;
import net.minecraft.world.gen.chunk.NoiseChunkGenerator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(NoiseChunkGenerator.class)
abstract class MixinHeightAccess implements HeightAccess {
    @Unique private static final boolean c2me$stableColumn = WorldgenMixins.unmodifiedForCaching(NoiseChunkGenerator.class,
            "getHeightOnGround", "getHeightInGround", "getColumnSample");

    @Override public boolean overclocked$stableHeight(Object bounds) {
        return c2me$stableColumn && (bounds.getClass() == ChunkRegion.class || bounds.getClass() == ProtoChunk.class
                || bounds.getClass() == ServerWorld.class);
    }
}
