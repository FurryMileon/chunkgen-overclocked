package io.github.furrymileon.overclocked.mixin.gpu;

import io.github.furrymileon.overclocked.gpu.GpuTerrain;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PlayerList.class)
abstract class PlayerArrivalMixin {
    @Inject(method = "placeNewPlayer", at = @At("HEAD"))
    private void chunkgen$endPregeneration(CallbackInfo ci) {
        GpuTerrain.playerArriving();
    }
}
