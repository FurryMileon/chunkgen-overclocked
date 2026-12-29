package com.ishland.c2me.opts.dfc.mixin;

import com.ishland.c2me.opts.dfc.common.VolumeCompiler;
import com.ishland.c2me.opts.dfc.common.gen.GenDumper;
import com.ishland.c2me.opts.dfc.common.gen.jvm.BytecodeGen;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = BytecodeGen.Context.class, remap = false)
abstract class MixinCompilerContext {
    @Shadow @Final private String simpleClassName;

    @WrapOperation(method = "finish", at = @At(value = "INVOKE", target =
            "Lcom/ishland/c2me/opts/dfc/common/gen/jvm/BytecodeGen$Context;defineClass(Ljava/lang/String;[B)Ljava/lang/Class;"))
    private Class<?> c2me$shareDefinition(String name, byte[] bytes, Operation<Class<?>> define) {
        return VolumeCompiler.defining(this) ? VolumeCompiler.share(name, bytes, define) : define.call(name, bytes);
    }

    @Inject(method = "dump", at = @At("HEAD"), cancellable = true)
    private void c2me$skipDotExport(byte[] bytes, CallbackInfo ci) {
        if (VolumeCompiler.defining(this)) {
            if (Boolean.getBoolean("chunkgen.dumpDensity")) GenDumper.dumpClass(simpleClassName, bytes);
            ci.cancel();
        }
    }
}
