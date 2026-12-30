package io.github.furrymileon.overclocked.mixin.chunky;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.furrymileon.overclocked.chunky.ChunkyAdmission;
import io.github.furrymileon.overclocked.chunky.ChunkyCheckpoint;
import org.popcraft.chunky.GenerationTask;
import org.popcraft.chunky.iterator.ChunkIterator;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Function;

@Mixin(value = GenerationTask.class, remap = false)
abstract class GenerationTaskMixin implements ChunkyCheckpoint.Owner {
    @Shadow private boolean continued;
    @Shadow private volatile boolean stopped;
    @Shadow public abstract void stop(boolean cancelled);
    @Unique private volatile ChunkyAdmission chunkgen$admission;
    @Unique private ChunkyAdmission.Entry chunkgen$entry;

    @Override public ChunkyCheckpoint chunkgen$checkpoint() {
        var admission = chunkgen$admission;
        return admission == null ? null : admission.checkpoint();
    }

    @WrapMethod(method = "run")
    private void chunkgen$run(Operation<Void> stock) {
        var admission = ChunkyAdmission.open((GenerationTask) (Object) this, continued);
        if (admission == null) {
            stock.call();
            return;
        }
        chunkgen$admission = admission;
        try {
            if (!stopped) admission.start();
            else admission.stop(((GenerationTask) (Object) this).isCancelled());
            stock.call();
        } finally {
            if (!admission.fullyEnumerated() && !stopped) stop(false);
            admission.close();
        }
    }

    @Inject(method = "stop", at = @At("RETURN"))
    private void chunkgen$stop(boolean cancelled, CallbackInfo ci) {
        var admission = chunkgen$admission;
        if (admission != null) admission.stop(cancelled);
    }

    @WrapOperation(method = "run", at = @At(value = "INVOKE", target = "Lorg/popcraft/chunky/util/MaxWorkingCount;get()I"))
    private int chunkgen$workingCount(Operation<Integer> stock) {
        int count = stock.call();
        return chunkgen$admission == null ? count : chunkgen$admission.permits(count);
    }

    @WrapOperation(method = "run", at = @At(value = "INVOKE", target = "Lorg/popcraft/chunky/iterator/ChunkIterator;hasNext()Z"))
    private boolean chunkgen$hasNext(ChunkIterator iterator, Operation<Boolean> stock) {
        return chunkgen$admission == null ? stock.call(iterator) : chunkgen$admission.hasNext(iterator);
    }

    @WrapOperation(method = "run", at = @At(value = "INVOKE", target = "Lorg/popcraft/chunky/iterator/ChunkIterator;next()Ljava/lang/Object;"))
    private Object chunkgen$next(ChunkIterator iterator, Operation<Object> stock) {
        if (chunkgen$admission == null) return stock.call(iterator);
        chunkgen$entry = chunkgen$admission.next();
        return chunkgen$entry.coordinate;
    }

    @WrapOperation(method = "run", at = @At(value = "INVOKE", target = "Lorg/popcraft/chunky/GenerationTask;update(IIZ)V"))
    private void chunkgen$skip(GenerationTask task, int x, int z, boolean generated, Operation<Void> stock) {
        stock.call(task, x, z, generated);
        if (chunkgen$admission != null) chunkgen$admission.completed(chunkgen$entry);
    }

    @WrapOperation(method = "run", at = @At(value = "INVOKE", target = "Ljava/util/concurrent/CompletableFuture;thenCompose(Ljava/util/function/Function;)Ljava/util/concurrent/CompletableFuture;", ordinal = 1))
    private CompletableFuture<Void> chunkgen$enqueue(CompletableFuture<Boolean> status, Function<?, ?> generate,
                                                     Operation<CompletableFuture<Void>> stock) {
        return chunkgen$admission == null ? stock.call(status, generate) : chunkgen$admission.enqueue(chunkgen$entry, status);
    }

    @WrapOperation(method = "run", at = @At(value = "INVOKE", target = "Ljava/util/concurrent/CompletableFuture;whenComplete(Ljava/util/function/BiConsumer;)Ljava/util/concurrent/CompletableFuture;"))
    private CompletableFuture<Void> chunkgen$complete(CompletableFuture<Void> future, BiConsumer<Void, Throwable> callback,
                                                       Operation<CompletableFuture<Void>> stock) {
        var admission = chunkgen$admission;
        if (admission == null) return stock.call(future, callback);
        var entry = chunkgen$entry;
        return future.whenComplete((value, failure) -> {
            if (failure != null) {
                LoggerFactory.getLogger("Chunkgen Overclocked").warn("Pausing Chunky after a chunk load failed at {}", entry.coordinate, failure);
                stop(false);
            }
            callback.accept(value, failure);
            if (failure == null) admission.completed(entry);
        });
    }
}
