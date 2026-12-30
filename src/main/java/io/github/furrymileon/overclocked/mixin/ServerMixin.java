package io.github.furrymileon.overclocked.mixin;

import io.github.furrymileon.overclocked.Suspensions;
import io.github.furrymileon.overclocked.Overclocked;
import io.github.furrymileon.overclocked.gpu.GpuTerrain;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MinecraftServer.class)
abstract class ServerMixin {
    @Inject(method = "runServer", at = @At(value = "INVOKE", target = "Lnet/minecraft/util/Util;getNanos()J", ordinal = 0))
    private void chunkgen$preflight(CallbackInfo ci) {
        Suspensions.preflight();
    }

    @Inject(method = "stopServer", at = @At("RETURN"))
    private void chunkgen$closeTerrain(CallbackInfo ci) {
        if (Overclocked.enabled("gpu.terrain")) GpuTerrain.close();
    }

    @Inject(method = {"tickServer", "stopServer"}, at = @At("RETURN"))
    private void chunkgen$reportNewSuspensions(CallbackInfo ci) {
        Suspensions.flush();
    }
}
