package io.github.furrymileon.overclocked.mixin.chunky;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import io.github.furrymileon.overclocked.chunky.ChunkyServer;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.function.BooleanSupplier;

@Mixin(MinecraftServer.class)
abstract class ServerMixin implements ChunkyServer.Access {
    @Unique private final ChunkyServer chunkgen$chunky = new ChunkyServer();

    @Override public ChunkyServer chunkgen$chunky() { return chunkgen$chunky; }

    @Inject(method = "pollTask", at = @At("RETURN"))
    private void chunkgen$pumpIdle(CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValue()) chunkgen$chunky.pump((MinecraftServer) (Object) this, false, 0);
    }

    @WrapMethod(method = "tickServer")
    private void chunkgen$pumpTick(BooleanSupplier haveTime, Operation<Void> tick) {
        long start = System.nanoTime();
        tick.call(haveTime);
        chunkgen$chunky.pump((MinecraftServer) (Object) this, true, System.nanoTime() - start);
    }

    @Inject(method = "stopServer", at = @At("HEAD"))
    private void chunkgen$stop(CallbackInfo ci) {
        chunkgen$chunky.stop();
    }
}
