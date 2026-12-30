package io.github.furrymileon.overclocked.mixin.betterend;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.nbt.CompoundTag;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;

import java.util.concurrent.ConcurrentHashMap;

@Pseudo
@Mixin(targets = "de.ambertation.wunderlib.state.impl.WorldConfigImpl", remap = false)
abstract class WorldConfigMixin {
    @Unique private static final Object chunkgen$saveLock = new Object();

    @WrapMethod(method = "saveFile")
    private static void chunkgen$save(@Coerce Object mod, Operation<Void> original) {
        synchronized (chunkgen$saveLock) {
            original.call(mod);
        }
    }

    @WrapMethod(method = "getCompoundTag")
    private static CompoundTag chunkgen$get(@Coerce Object mod, String path, Operation<CompoundTag> original) {
        if (!path.equals("pillars")) return original.call(mod, path);
        synchronized (chunkgen$saveLock) {
            return original.call(mod, path);
        }
    }

    @ModifyExpressionValue(method = "getCompoundTag", at = @At(value = "INVOKE", target =
            "Lde/ambertation/wunderlib/state/impl/WorldConfigImpl;getRootTag(Lde/ambertation/wunderlib/core/api/ModCore;)Lnet/minecraft/nbt/CompoundTag;"))
    private static CompoundTag chunkgen$concurrentPillars(CompoundTag root, @Local(argsOnly = true) String path) {
        if (path.equals("pillars")) {
            CompoundTag pillars = root.getCompound("pillars").orElse(null);
            if (pillars == null) {
                root.put("pillars", CompoundTagAccess.chunkgen$create(new ConcurrentHashMap<>()));
            } else {
                var entries = ((CompoundTagAccess) (Object) pillars).chunkgen$tags();
                if (!(entries instanceof ConcurrentHashMap)) {
                    root.put("pillars", CompoundTagAccess.chunkgen$create(new ConcurrentHashMap<>(entries)));
                }
            }
        }
        return root;
    }
}
