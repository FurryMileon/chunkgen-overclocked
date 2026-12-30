package io.github.furrymileon.overclocked.mixin.dh;

import io.github.furrymileon.overclocked.dh.DeferredLods;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = MinecraftServer.class, priority = 1500)
abstract class BacklogServerMixin {
    @Inject(method = "tickServer", at = @At("RETURN"))
    private void chunkgen$drain(CallbackInfo ci) {
        var server = (MinecraftServer) (Object) this;
        for (var level : server.getAllLevels()) DeferredLods.get(level).tick(server);
    }

    @Inject(method = "stopServer", at = @At("HEAD"))
    private void chunkgen$stopReplay(CallbackInfo ci) {
        for (var level : ((MinecraftServer) (Object) this).getAllLevels()) DeferredLods.get(level).close();
    }
}
