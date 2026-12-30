package io.github.furrymileon.overclocked.mixin.gpu;

import io.github.furrymileon.overclocked.gpu.GpuTerrain;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = ChunkMap.class, priority = 1500)
abstract class PlayerTrackingMixin {
    @Shadow @Final private ServerLevel level;

    @Inject(method = "move", at = @At("HEAD"))
    private void chunkgen$protectBeforeMove(ServerPlayer player, CallbackInfo ci) {
        GpuTerrain.playerMoving(level, player.chunkPosition());
    }

    @Inject(method = "updatePlayerStatus", at = @At("HEAD"))
    private void chunkgen$protectBeforeTracking(ServerPlayer player, boolean tracking, CallbackInfo ci) {
        if (tracking) GpuTerrain.playerMoving(level, player.chunkPosition());
    }
}
