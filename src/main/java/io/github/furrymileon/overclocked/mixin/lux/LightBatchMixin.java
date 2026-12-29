// SPDX-License-Identifier: LGPL-3.0-only
package io.github.furrymileon.overclocked.mixin.lux;

import ca.spottedleaf.starlight.common.light.BlockStarLightEngine;
import ca.spottedleaf.starlight.common.light.SkyStarLightEngine;
import ca.spottedleaf.starlight.common.light.StarLightInterface;
import ca.spottedleaf.starlight.common.light.StarLightInterface.ConcurrentLightQueue;
import ca.spottedleaf.starlight.common.light.StarLightInterface.LightQueue;
import ca.spottedleaf.starlight.common.light.StarLightInterface.LightQueue.ChunkTasks;
import ca.spottedleaf.starlight.common.util.CoordinateUtils;
import com.mojang.logging.LogUtils;
import io.github.furrymileon.overclocked.lux.RunningQueue;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LightChunkGetter;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(StarLightInterface.class)
abstract class LightBatchMixin {
    @Shadow @Final protected LightQueue lightQueue;
    @Shadow @Final protected LightChunkGetter lightAccess;
    @Shadow @Final protected boolean isClientSide;
    @Shadow protected abstract SkyStarLightEngine getSkyLightEngine();
    @Shadow protected abstract BlockStarLightEngine getBlockLightEngine();
    @Shadow protected abstract void releaseSkyLightEngine(SkyStarLightEngine engine);
    @Shadow protected abstract void releaseBlockLightEngine(BlockStarLightEngine engine);

    @Overwrite
    private void lambda$schedulePropagation0$0(ConcurrentLightQueue queue, long key, ThreadedLevelLightEngine engine) {
        ChunkTasks task = queue.takeTask(key);
        try {
            if (task.changedPositions.isEmpty() && task.changedSectionSet == null
                    && task.queuedEdgeChecksSky == null && task.queuedEdgeChecksBlock == null) {
                handleUpdateInternal(task, null, null);
            } else {
                SkyStarLightEngine sky = getSkyLightEngine();
                BlockStarLightEngine block = getBlockLightEngine();
                try {
                    handleUpdateInternal(task, sky, block);
                } finally {
                    releaseSkyLightEngine(sky);
                    releaseBlockLightEngine(block);
                }
            }
        } finally {
            engine.tryScheduleUpdate();
        }
    }

    @Overwrite
    private void handleUpdateInternal(ChunkTasks task, SkyStarLightEngine sky, BlockStarLightEngine block) {
        int x = CoordinateUtils.getChunkX(task.chunkCoordinate);
        int z = CoordinateUtils.getChunkZ(task.chunkCoordinate);
        try {
            if (task.lightTasks != null) {
                for (Runnable run : task.lightTasks) {
                    try {
                        run.run();
                    } catch (RuntimeException failure) {
                        LogUtils.getLogger().error("Light task failed at {}, {}", x, z, failure);
                    }
                }
            }
            if (!task.changedPositions.isEmpty() || task.changedSectionSet != null) {
                if (sky != null) sky.blocksChangedInChunk(lightAccess, x, z, task.changedPositions, task.changedSectionSet);
                if (block != null) block.blocksChangedInChunk(lightAccess, x, z, task.changedPositions, task.changedSectionSet);
            }
            if (sky != null && task.queuedEdgeChecksSky != null) sky.checkChunkEdges(lightAccess, x, z, task.queuedEdgeChecksSky);
            if (block != null && task.queuedEdgeChecksBlock != null) block.checkChunkEdges(lightAccess, x, z, task.queuedEdgeChecksBlock);
        } catch (RuntimeException | Error failure) {
            if (!isClientSide) {
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        ChunkAccess chunk = (ChunkAccess) lightAccess.getChunkForLighting(x + dx, z + dz);
                        if (chunk != null && chunk.isLightCorrect()) chunk.setLightCorrect(false);
                    }
                }
            }
            throw failure;
        } finally {
            task.onComplete.complete(null);
            ((RunningQueue) (Object) lightQueue).overclocked$finished(task);
        }
    }
}
