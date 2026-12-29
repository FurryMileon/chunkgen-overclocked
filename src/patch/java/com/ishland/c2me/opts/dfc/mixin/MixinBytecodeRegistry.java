package com.ishland.c2me.opts.dfc.mixin;

import com.ishland.c2me.opts.dfc.common.VolumeInput;
import com.ishland.c2me.opts.dfc.common.gen.jvm.BytecodeGenRegistry;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = BytecodeGenRegistry.class, remap = false)
abstract class MixinBytecodeRegistry {
    @Inject(method = "<clinit>", at = @At("RETURN"))
    private static void c2me$registerVolumeInput(CallbackInfo ci) {
        BytecodeGenRegistry.REGISTRY.registerExactMatch(VolumeInput.class, new VolumeInput.Emitter());
    }
}
