package io.github.furrymileon.overclocked.chunky;

import org.popcraft.chunky.GenerationTask;
import org.popcraft.chunky.platform.FabricWorld;
import org.popcraft.chunky.util.TaskLoader;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Properties;

public final class ChunkyCheckpoint {
    public interface Owner { ChunkyCheckpoint chunkgen$checkpoint(); }
    public interface Writer { void chunkgen$writeTask(String world, Properties props); }

    private final ChunkyAdmission admission;
    private final TaskLoader loader;
    private final String world;
    private volatile long durable;
    volatile boolean explicitCancel;
    private Properties metadata;

    static ChunkyCheckpoint start(ChunkyAdmission admission, boolean continued) {
        var history = ChunkyServer.of(admission.level.getServer()).checkpoints;
        return history.compute(admission.level, (level, prior) -> new ChunkyCheckpoint(admission,
                continued && prior != null ? Math.min(prior.durable, admission.prefix()) : admission.prefix()));
    }

    private ChunkyCheckpoint(ChunkyAdmission admission, long durable) {
        this.admission = admission;
        loader = admission.taskLoader();
        world = admission.level.dimension().identifier().toString();
        this.durable = durable;
    }

    public static void forget(GenerationTask task) {
        if (task.isCancelled() && task.getSelection().world() instanceof FabricWorld fabric) {
            var level = fabric.getWorld();
            ChunkyServer.of(level.getServer()).checkpoints.remove(level);
        }
    }

    public long prefix() { return admission.prefix(); }

    public Properties forDisk(Properties memory) {
        metadata = (Properties) memory.clone(); // TaskLoader holds its monitor for both the memory and disk snapshots.
        return durableCopy();
    }

    private Properties durableCopy() {
        var disk = (Properties) metadata.clone();
        disk.setProperty("chunks", Long.toString(durable));
        if (!explicitCancel && (!admission.fullyEnumerated() || durable < prefix()))
            disk.setProperty("cancelled", "false");
        return disk;
    }

    void saved(long prefix) {
        synchronized (loader) {
            if (prefix <= durable || !current()) return;
            durable = prefix;
            if (metadata != null) ((Writer) loader).chunkgen$writeTask(world, durableCopy());
        }
    }

    public boolean current() {
        return ChunkyServer.of(admission.level.getServer()).checkpoints.get(admission.level) == this;
    }

    public static Path atomicWrite(Path path, byte[] bytes, OpenOption[] options) throws IOException {
        // Chunky's scheduler can interrupt a task as it writes its final pause checkpoint.
        boolean interrupted = Thread.interrupted();
        try {
            var temp = Files.createTempFile(path.getParent(), ".chunky-", ".pending");
            try {
                Files.write(temp, bytes, options);
                try (var file = FileChannel.open(temp, StandardOpenOption.WRITE)) { file.force(true); }
                var result = Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                try (var dir = FileChannel.open(path.getParent(), StandardOpenOption.READ)) { dir.force(true); }
                return result;
            } finally {
                Files.deleteIfExists(temp);
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
