package io.github.furrymileon.overclocked.mixin.chunky;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.furrymileon.overclocked.chunky.ChunkyCheckpoint;
import org.popcraft.chunky.GenerationTask;
import org.popcraft.chunky.util.TaskLoader;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import java.io.IOException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.util.Properties;

@Mixin(value = TaskLoader.class, remap = false)
abstract class TaskLoaderMixin implements ChunkyCheckpoint.Writer {
    @Override @Invoker("writeTask")
    public abstract void chunkgen$writeTask(String world, Properties props);

    @ModifyVariable(method = "saveTask(Lorg/popcraft/chunky/GenerationTask;JJ)V", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private long chunkgen$prefix(long count, GenerationTask task, long savedCount, long time) {
        var checkpoint = ((ChunkyCheckpoint.Owner) task).chunkgen$checkpoint();
        return checkpoint == null ? count : Math.min(count, checkpoint.prefix());
    }

    @WrapOperation(method = "saveTask(Lorg/popcraft/chunky/GenerationTask;JJ)V", at = @At(value = "INVOKE",
            target = "Lorg/popcraft/chunky/util/TaskLoader;writeTask(Ljava/lang/String;Ljava/util/Properties;)V"))
    private void chunkgen$persist(TaskLoader loader, String world, Properties memory, Operation<Void> write,
                                  GenerationTask task, long count, long time) {
        var checkpoint = ((ChunkyCheckpoint.Owner) task).chunkgen$checkpoint();
        if (checkpoint == null) {
            ChunkyCheckpoint.forget(task);
            write.call(loader, world, memory);
        } else if (checkpoint.current()) write.call(loader, world, checkpoint.forDisk(memory));
    }

    @WrapOperation(method = "writeTask", at = @At(value = "INVOKE", target = "Ljava/nio/file/Files;write(Ljava/nio/file/Path;[B[Ljava/nio/file/OpenOption;)Ljava/nio/file/Path;"))
    private Path chunkgen$atomicWrite(Path path, byte[] bytes, OpenOption[] options, Operation<Path> write) throws IOException {
        return ChunkyCheckpoint.atomicWrite(path, bytes, options);
    }
}
