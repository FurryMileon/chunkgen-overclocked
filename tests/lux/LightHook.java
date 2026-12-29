package lighttest.mixin;

import java.io.IOException;
import java.util.function.BooleanSupplier;
import lighttest.LightProbe;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MinecraftServer.class)
abstract class LightHook {
    @Inject(method = "tickChildren", at = @At("RETURN"))
    private void lighttest$step(BooleanSupplier running, CallbackInfo ci) throws IOException {
        LightProbe.tick((MinecraftServer) (Object) this);
    }

    @Inject(method = "stopServer", at = @At("HEAD"))
    private void lighttest$stop(CallbackInfo ci) {
        LightProbe.stop();
    }
}

@Mixin(ServerLevel.class)
abstract class UnloadHook {
    @Inject(method = "unload", at = @At("RETURN"))
    private void lighttest$unloaded(LevelChunk chunk, CallbackInfo ci) {
        LightProbe.unloaded(chunk);
    }
}
