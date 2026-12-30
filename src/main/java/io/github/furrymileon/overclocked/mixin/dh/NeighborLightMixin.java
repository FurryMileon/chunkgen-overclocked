package io.github.furrymileon.overclocked.mixin.dh;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.seibel.distanthorizons.core.api.internal.chunkUpdating.ChunkPosQueue;
import com.seibel.distanthorizons.core.wrapperInterfaces.chunk.IChunkWrapper;
import io.github.furrymileon.overclocked.dh.LodLighting;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.concurrent.locks.LockSupport;

@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.core.api.internal.chunkUpdating.ChunkUpdateQueueManager", remap = false)
abstract class NeighborLightMixin {
    @Shadow @Final public ChunkPosQueue preUpdateQueue;
    @Unique private volatile Thread chunkgen$dispatcher;

    @Inject(method = "runQueueingLoop", at = @At("HEAD"))
    private void chunkgen$rememberDispatcher(CallbackInfo ci) {
        chunkgen$dispatcher = Thread.currentThread();
    }

    // Only DH's private queue thread, after a debounce, missing executor or full pool.
    // A new pre-update is noticed within one poll; shutdownNow interrupts the park.
    @Inject(method = "tryDispatchReadyChunkUpdate", at = {
            @At(value = "RETURN", ordinal = 1), @At(value = "RETURN", ordinal = 2),
            @At(value = "RETURN", ordinal = 3)}, require = 3, allow = 3)
    private void chunkgen$backOffWhenFull(CallbackInfo ci) {
        if (Thread.currentThread() == chunkgen$dispatcher && preUpdateQueue.isEmpty()) {
            LockSupport.parkNanos(this, 200_000L);
        }
    }

    @ModifyExpressionValue(method = "tryGetNeighborChunkListForChunk", at = @At(value = "INVOKE", target =
            "Lcom/seibel/distanthorizons/core/api/internal/chunkUpdating/ChunkUpdateQueueManager;tryGetChunk(Lcom/seibel/distanthorizons/core/pos/DhChunkPos;)Lcom/seibel/distanthorizons/core/wrapperInterfaces/chunk/IChunkWrapper;"))
    private IChunkWrapper chunkgen$neighborLight(IChunkWrapper copy) {
        return LodLighting.neighbor(copy);
    }
}
