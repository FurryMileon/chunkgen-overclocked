package io.github.furrymileon.overclocked.mixin.dh;

import io.github.furrymileon.overclocked.dh.DeferredLods;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(ServerLevel.class)
abstract class BacklogLevelMixin implements DeferredLods.Access {
    @Unique private DeferredLods chunkgen$backlog;

    @Override public synchronized DeferredLods chunkgen$lods() {
        if (chunkgen$backlog == null) chunkgen$backlog = new DeferredLods((ServerLevel) (Object) this);
        return chunkgen$backlog;
    }
}
