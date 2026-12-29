package io.github.furrymileon.overclocked.mixin;

import com.ishland.c2me.base.common.GlobalExecutors;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(GlobalExecutors.class)
abstract class WorkerBudgetMixin {
    @ModifyExpressionValue(method = "<clinit>", at = @At(value = "FIELD",
            target = "Lcom/ishland/c2me/base/ModuleEntryPoint;globalExecutorParallelism:J"))
    private static long chunkgen$parallelLightWorkers(long original) {
        Runtime runtime = Runtime.getRuntime();
        double memory = (runtime.maxMemory() / 0x1.0p30 - 0.5) * 3;
        return Math.max(1L, (long) Math.min(runtime.availableProcessors() * 0.875, memory));
    }
}
