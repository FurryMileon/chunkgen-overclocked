package io.github.furrymileon.overclocked.mixin.chunky;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import io.github.furrymileon.overclocked.chunky.ChunkyServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.ProgressListener;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(ServerLevel.class)
abstract class WorldSaveMixin {
    @WrapMethod(method = "save")
    private void chunkgen$checkpoint(ProgressListener listener, boolean flush, boolean skip, Operation<Void> stock) {
        ServerLevel level = (ServerLevel) (Object) this;
        var commit = flush && !skip ? ((ChunkyServer.Access) level.getServer()).chunkgen$chunky().afterSave(level) : null;
        stock.call(listener, flush, skip);
        if (commit != null) commit.run();
    }
}
