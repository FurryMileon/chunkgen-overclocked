package io.github.furrymileon.overclocked.mixin.chunky;

import io.github.furrymileon.overclocked.chunky.ChunkyServer;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PlayerList.class)
abstract class PlayerArrivalMixin {
    @Inject(method = "placeNewPlayer", at = @At("HEAD"))
    private void chunkgen$prioritizePlayer(CallbackInfo ci) {
        var server = ((PlayerList) (Object) this).getServer();
        ((ChunkyServer.Access) server).chunkgen$chunky().arriving(server);
    }
}
