package io.github.furrymileon.overclocked.mixin.dh;

import com.seibel.distanthorizons.common.wrappers.world.ServerLevelWrapper;
import com.seibel.distanthorizons.core.api.internal.chunkUpdating.ChunkUpdateQueueManager;
import com.seibel.distanthorizons.core.level.IDhLevel;
import com.seibel.distanthorizons.core.wrapperInterfaces.chunk.IChunkWrapper;
import io.github.furrymileon.overclocked.dh.DeferredLods;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.core.api.internal.SharedApi", remap = false)
abstract class DeferMixin {
    @Inject(method = "queueChunkUpdate", at = @At("HEAD"), cancellable = true)
    private static void chunkgen$defer(ChunkUpdateQueueManager queue, IChunkWrapper chunk, IDhLevel dh, CallbackInfo ci) {
        if (dh.getLevelWrapper() instanceof ServerLevelWrapper world) {
            var pos = chunk.getChunkPos();
            var lods = DeferredLods.get(world.getLevel());
            lods.queue(queue);
            if (lods.defer(pos.getX(), pos.getZ())) ci.cancel();
        }
    }
}
