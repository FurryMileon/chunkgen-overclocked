// SPDX-License-Identifier: LGPL-3.0-only
package io.github.furrymileon.overclocked.mixin.lux;

import ca.spottedleaf.starlight.common.light.StarLightInterface.ConcurrentLightQueue;
import ca.spottedleaf.starlight.common.light.StarLightInterface.LightQueue.ChunkTasks;
import ca.spottedleaf.starlight.common.util.CoordinateUtils;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import io.github.furrymileon.overclocked.lux.RunningQueue;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.locks.StampedLock;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(ConcurrentLightQueue.class)
abstract class ConcurrentLightQueueMixin implements RunningQueue {
    @Shadow @Final protected StampedLock tasksLock;
    @Shadow @Final protected Long2ObjectOpenHashMap<ChunkTasks> chunkTasks;
    @Unique private final Long2ObjectOpenHashMap<ChunkTasks> overclocked$running = new Long2ObjectOpenHashMap<>();

    @ModifyExpressionValue(method = "takeTask", at = @At(value = "INVOKE",
            target = "Lit/unimi/dsi/fastutil/longs/Long2ObjectOpenHashMap;remove(J)Ljava/lang/Object;"))
    private Object overclocked$running(Object removed, long key) {
        overclocked$running.put(key, (ChunkTasks) removed);
        return removed;
    }

    @Override
    public void overclocked$finished(ChunkTasks task) {
        long stamp = tasksLock.writeLock();
        try {
            overclocked$running.remove(task.chunkCoordinate, task);
        } finally {
            tasksLock.unlockWrite(stamp);
        }
    }

    @Overwrite
    public CompletableFuture<Void> getChunkSyncFuture(int x, int z) {
        long key = CoordinateUtils.getChunkKey(x, z);
        long stamp = tasksLock.readLock();
        try {
            ChunkTasks task = chunkTasks.get(key);
            if (task == null) task = overclocked$running.get(key);
            return task == null ? CompletableFuture.completedFuture(null) : task.onComplete;
        } finally {
            tasksLock.unlockRead(stamp);
        }
    }

    @Redirect(method = "lambda$queueChunkLighting$0", at = @At(value = "NEW", target = "java/util/ArrayList"))
    private static ArrayList<Runnable> overclocked$singleTask() {
        return new ArrayList<>(1);
    }
}
