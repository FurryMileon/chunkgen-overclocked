package io.github.furrymileon.overclocked.gpu;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ConcurrentHashMap;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

final class GpuValidation {
    static final int WITNESSES = 4;
    private static final ConcurrentHashMap<Path, GpuValidation> OPEN = new ConcurrentHashMap<>();
    private final Path pass, reject;
    private final int required;
    private final int[] witnesses = new int[GpuSnapshot.Kind.values().length];
    private int verified;
    private volatile boolean passed;
    private volatile String failure;

    static GpuValidation open(Path file, int required) {
        return OPEN.computeIfAbsent(file.toAbsolutePath().normalize(), path -> new GpuValidation(path, required));
    }

    GpuValidation(Path pass, int required) {
        this.pass = pass;
        this.required = required;
        reject = pass.resolveSibling(pass.getFileName() + ".rejected");
        failure = read(reject);
        passed = failure == null && "passed".equals(read(pass));
    }

    boolean checking() { return !passed; }
    String failure() { return failure; }

    synchronized void matched(GpuSnapshot.Kind kind) {
        int stage = kind.ordinal(), bit = 1 << stage;
        if (passed || failure != null || (required & bit) == 0 || (verified & bit) != 0) return;
        if (++witnesses[stage] == WITNESSES) {
            verified |= bit;
            if (verified == required) {
                remember(pass, "passed");
                passed = true;
            }
        }
    }

    synchronized boolean reject(String reason) {
        if (failure != null) return false;
        String line = reason.replace('\n', ' ').replace('\r', ' ');
        failure = line.substring(0, Math.min(512, line.length()));
        remember(reject, failure);
        return true;
    }

    private static String read(Path path) {
        try {
            return Files.size(path) > 2048 ? null : Files.readString(path);
        } catch (IOException | SecurityException unavailable) {
            return null;
        }
    }

    private static void remember(Path path, String contents) {
        try {
            var directory = Files.createDirectories(path.getParent());
            var pending = Files.createTempFile(directory, "validation-", ".part");
            try {
                Files.writeString(pending, contents);
                Files.move(pending, path, ATOMIC_MOVE, REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(pending);
            }
        } catch (IOException | SecurityException unavailable) {
            // The in-memory result still applies. An unwritable cache requires a new check next start.
        }
    }
}
