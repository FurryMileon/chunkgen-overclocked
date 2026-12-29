// SPDX-License-Identifier: LGPL-3.0-only
package io.github.furrymileon.overclocked.mixin.lux;

import ca.spottedleaf.starlight.common.light.StarLightInterface.LightQueue.ChunkTasks;
import ca.spottedleaf.starlight.common.light.StarLightInterface.SimpleLightQueue;
import ca.spottedleaf.starlight.common.util.CoordinateUtils;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import io.github.furrymileon.overclocked.lux.RunningQueue;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(SimpleLightQueue.class)
abstract class SimpleLightQueueMixin implements RunningQueue {
    @Shadow @Final protected Long2ObjectLinkedOpenHashMap<ChunkTasks> chunkTasks;
    @Unique private ChunkTasks overclocked$running;

    @ModifyExpressionValue(method = "removeFirstTask", at = @At(value = "INVOKE",
            target = "Lit/unimi/dsi/fastutil/longs/Long2ObjectLinkedOpenHashMap;removeFirst()Ljava/lang/Object;"))
    private Object overclocked$running(Object removed) {
        return overclocked$running = (ChunkTasks) removed;
    }

    @Override
    public synchronized void overclocked$finished(ChunkTasks task) {
        if (task == overclocked$running) overclocked$running = null;
    }

    @Overwrite
    public synchronized CompletableFuture<Void> getChunkSyncFuture(int x, int z) {
        long key = CoordinateUtils.getChunkKey(x, z);
        ChunkTasks task = chunkTasks.get(key);
        if (task == null && overclocked$running != null && overclocked$running.chunkCoordinate == key) {
            task = overclocked$running;
        }
        return task == null ? CompletableFuture.completedFuture(null) : task.onComplete;
    }

    @Redirect(method = "queueChunkLighting", at = @At(value = "NEW", target = "java/util/ArrayList"))
    private ArrayList<Runnable> overclocked$singleTask() {
        return new ArrayList<>(1);
    }
}
