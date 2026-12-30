package io.github.furrymileon.overclocked.mixin.chunky;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import io.github.furrymileon.overclocked.chunky.ChunkyServer;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.config.PrepareSpawnTask;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.Consumer;

@Mixin(PrepareSpawnTask.class)
abstract class SpawnPreparationMixin {
    @Shadow @Final private MinecraftServer server;

    @WrapMethod(method = "start")
    private void chunkgen$begin(Consumer<Packet<?>> send, Operation<Void> start) {
        chunkgen$update(true);
        boolean started = false;
        try {
            start.call(send);
            started = true;
        } finally {
            if (!started) chunkgen$update(false);
        }
    }

    @WrapMethod(method = "spawnPlayer")
    private ServerPlayer chunkgen$spawned(Connection connection, CommonListenerCookie cookie, Operation<ServerPlayer> spawn) {
        try {
            return spawn.call(connection, cookie);
        } finally {
            chunkgen$update(false);
        }
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void chunkgen$closed(CallbackInfo info) { chunkgen$update(false); }

    @Unique
    private void chunkgen$update(boolean preparing) {
        PrepareSpawnTask attempt = (PrepareSpawnTask) (Object) this;
        var chunky = ((ChunkyServer.Access) server).chunkgen$chunky();
        if (server.isSameThread()) chunky.spawnPreparation(attempt, preparing);
        else server.execute(() -> chunky.spawnPreparation(attempt, preparing));
    }
}
