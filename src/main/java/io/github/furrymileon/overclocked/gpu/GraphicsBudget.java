package io.github.furrymileon.overclocked.gpu;

import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.Locale;
import java.util.function.IntPredicate;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

final class GraphicsBudget {
    private static final int SHARED_BATCH = 16;
    private static final long SAMPLE_NS = 250_000_000, SAMPLE_US = 1_000_000;
    private static final int MAX_PROCESSES = 256, PROCESS_BYTES = 24, SAMPLE_BYTES = 32;
    private static final long SLOW_NS = 12_000_000;
    private static final long RECOVER_NS = 300_000_000;
    // One idle reading between two busy ones is a gap in the driver's samples.
    private static final long HOLD_NS = 2_000_000_000;

    private static final int NOT_FOUND = 6;
    private static final boolean SIMULATE_UNKNOWN = Boolean.getBoolean("chunkgen.gpu.simulateUnknownLoad");

    private long nextCheck;
    private volatile long until;
    private volatile boolean shared;
    private Load load;
    private long busyUntil;
    private int late;

    /** An unknown load counts as a game while someone may be playing on this card. */
    void sample(long now, Probe probe, boolean playing) {
        if (load == null || now - nextCheck >= 0) {
            var seen = probe.load();
            if (seen == Load.BUSY) busyUntil = now + HOLD_NS;
            if (seen != Load.IDLE || load != Load.BUSY || now - busyUntil >= 0) load = seen;
            nextCheck = now + SAMPLE_NS;
        }
        boolean busy = load == Load.BUSY || load == Load.UNKNOWN && playing;
        if (shared == busy) return;
        shared = busy;
        if (!busy) { late = 0; until = 0; }
    }

    int limit(int capacity) { return shared ? Math.min(SHARED_BATCH, capacity) : capacity; }

    boolean shared() { return shared; }

    boolean cooling() {
        long deadline = until;
        return deadline != 0 && System.nanoTime() - deadline < 0;
    }

    boolean cooling(long now) {
        long deadline = until;
        return deadline != 0 && now - deadline < 0;
    }

    void completed(long now, long elapsed, boolean sharedAtSubmit) {
        if (!shared || !sharedAtSubmit || elapsed <= SLOW_NS) { late = 0; return; }
        if (++late >= 2) { until = now + RECOVER_NS; late = 0; }
    }

    enum Load { IDLE, BUSY, UNKNOWN }

    interface Probe extends AutoCloseable {
        Probe UNKNOWN = () -> Load.UNKNOWN;
        Load load();
        @Override default void close() {}
    }

    static Probe open(int vendor, byte[] uuid) {
        if (vendor != 0x10de || SIMULATE_UNKNOWN) return Probe.UNKNOWN;
        Arena arena = Arena.ofConfined();
        MethodHandle shutdown = null;
        try {
            boolean windows = System.getProperty("os.name").startsWith("Windows");
            String library = windows ? "nvml.dll" : "libnvidia-ml.so.1";
            var nvml = SymbolLookup.libraryLookup(library, arena);
            var start = function(nvml, "nvmlInit_v2", FunctionDescriptor.of(JAVA_INT));
            var stop = function(nvml, "nvmlShutdown", FunctionDescriptor.of(JAVA_INT));
            var lookup = function(nvml, "nvmlDeviceGetHandleByUUID", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
            var graphics = function(nvml, "nvmlDeviceGetGraphicsRunningProcesses_v3",
                    FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS));
            var usage = function(nvml, "nvmlDeviceGetProcessUtilization",
                    FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, JAVA_LONG));
            if ((int) start.invokeExact() != 0) { arena.close(); return Probe.UNKNOWN; }
            shutdown = stop;
            var out = arena.allocate(ADDRESS);
            if ((int) lookup.invokeExact(arena.allocateFrom(nvidiaUuid(uuid)), out) != 0) {
                int status = (int) stop.invokeExact();
                arena.close();
                return Probe.UNKNOWN;
            }
            var device = out.get(ADDRESS, 0);
            var count = arena.allocate(JAVA_INT);
            var processes = arena.allocate((long) MAX_PROCESSES * PROCESS_BYTES, 8);
            var samples = arena.allocate((long) MAX_PROCESSES * SAMPLE_BYTES, 8);
            return new Probe() {
                public Load load() {
                    try {
                        count.set(JAVA_INT, 0, MAX_PROCESSES);
                        if ((int) graphics.invokeExact(device, count, processes) != 0) return Load.UNKNOWN;
                        int n = count.get(JAVA_INT, 0);
                        if (n == 0) return Load.IDLE;
                        long now = System.currentTimeMillis() * 1000;
                        count.set(JAVA_INT, 0, MAX_PROCESSES);
                        int status = (int) usage.invokeExact(device, samples, count, now - SAMPLE_US);
                        // No samples means no work on Linux. Windows drivers may not report them at all.
                        if (status == NOT_FOUND && !windows) return Load.IDLE;
                        if (status != 0) return Load.UNKNOWN;
                        return rendering(processes, n, samples, count.get(JAVA_INT, 0), now, GraphicsBudget::isGame)
                                ? Load.BUSY : Load.IDLE;
                    } catch (Throwable unavailable) { return Load.UNKNOWN; }
                }
                @Override public void close() {
                    try { int status = (int) stop.invokeExact(); }
                    catch (Throwable ignored) { }
                    finally { arena.close(); }
                }
            };
        } catch (Throwable unavailable) {
            try { if (shutdown != null) { int status = (int) shutdown.invokeExact(); } }
            catch (Throwable ignored) { }
            finally { arena.close(); }
            return Probe.UNKNOWN;
        }
    }

    static boolean rendering(MemorySegment processes, int n, MemorySegment samples, int count, long now, IntPredicate game) {
        for (int p = 0; p < n; p++) {
            int pid = processes.get(JAVA_INT, (long) p * PROCESS_BYTES);
            long latest = now - SAMPLE_US, match = -1;
            for (int i = 0; i < count; i++) {
                long row = (long) i * SAMPLE_BYTES;
                if (samples.get(JAVA_INT, row) != pid) continue;
                long stamp = samples.get(JAVA_LONG, row + 8);
                if (stamp >= latest && stamp <= now) {
                    latest = stamp;
                    match = row;
                }
            }
            if (match < 0) continue;
            int sm = samples.get(JAVA_INT, match + 16), memory = samples.get(JAVA_INT, match + 20);
            if ((sm > 0 && sm <= 100 || memory > 0 && memory <= 100) && game.test(pid)) return true;
        }
        return false;
    }

    private static boolean isGame(int pid) {
        long id = Integer.toUnsignedLong(pid);
        if (id == ProcessHandle.current().pid()) return FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT;
        var process = ProcessHandle.of(id);
        if (process.isEmpty()) return false;
        var info = process.get().info();
        String command = info.command().orElse("");
        String[] arguments = info.arguments().orElse(null);
        if (arguments == null && javaExecutable(command)) {
            try {
                // ProcessHandle drops the argument array when the Linux command line exceeds one page.
                arguments = Files.readString(Path.of("/proc", Integer.toUnsignedString(pid), "cmdline"),
                        StandardCharsets.ISO_8859_1).split("\0");
            } catch (IOException unavailable) {
                arguments = info.commandLine().map(line -> line.split(" +")).orElse(null);
            }
        }
        return isGame(command, arguments);
    }

    static boolean isGame(String command, String[] arguments) {
        if (command.replace('\\', '/').toLowerCase(Locale.ROOT).contains("/steamapps/common/")) return true;
        if (!javaExecutable(command)) return false;
        // Windows hides the arguments of other processes. Java that loads the card is most likely Minecraft.
        if (arguments == null) return true;
        for (String argument : arguments) {
            switch (argument) {
                case "net.fabricmc.loader.impl.launch.knot.KnotClient", "net.minecraft.client.main.Main",
                     "org.prismlauncher.EntryPoint", "org.multimc.EntryPoint", "forgeclient", "neoforgeclient" -> { return true; }
            }
        }
        return false;
    }

    private static boolean javaExecutable(String command) {
        int slash = Math.max(command.lastIndexOf('/'), command.lastIndexOf('\\'));
        return switch (command.substring(slash + 1).toLowerCase(Locale.ROOT)) {
            case "java", "java.exe", "javaw.exe" -> true;
            default -> false;
        };
    }

    static String nvidiaUuid(byte[] bytes) {
        var hex = HexFormat.of();
        return "GPU-" + hex.formatHex(bytes, 0, 4) + '-' + hex.formatHex(bytes, 4, 6) + '-'
                + hex.formatHex(bytes, 6, 8) + '-' + hex.formatHex(bytes, 8, 10) + '-' + hex.formatHex(bytes, 10, 16);
    }

    private static MethodHandle function(SymbolLookup lookup, String name, FunctionDescriptor type) {
        return Linker.nativeLinker().downcallHandle(lookup.find(name).orElseThrow(), type);
    }
}
