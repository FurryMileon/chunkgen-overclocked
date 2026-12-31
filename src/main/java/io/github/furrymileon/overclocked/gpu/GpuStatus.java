package io.github.furrymileon.overclocked.gpu;

import io.github.furrymileon.overclocked.Overclocked;
import net.minecraft.world.level.levelgen.RandomState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.IdentityHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;

public final class GpuStatus {
    private static final Logger LOG = LoggerFactory.getLogger("Chunkgen Overclocked");
    private static final AtomicBoolean UNIDENTIFIED_FAILURE = new AtomicBoolean();
    private static final LongAdder COMPLETED = new LongAdder();
    private static final LongAdder NOISE = new LongAdder();
    private static final LongAdder ZOOM = new LongAdder();
    private static final LongAdder FALLBACK = new LongAdder();
    private static final LongAdder MATCHES = new LongAdder();
    private static final LongAdder MISMATCHES = new LongAdder();
    private record Device(String name, long deviceBytes, long stagingBytes) {}
    private static final IdentityHashMap<RandomState, Device> DEVICES = new IdentityHashMap<>();
    private static String lastDevice;
    private static volatile String issue;
    private static volatile GpuValidation lastValidation;

    private GpuStatus() {}

    public static boolean check() { return Overclocked.gpuCheck(); }
    public static int vendor() { return Overclocked.gpuVendor(); }

    static synchronized void ready(RandomState random, String deviceName, long deviceBytes, long stagingBytes,
                                   GpuValidation validation) {
        DEVICES.put(random, new Device(deviceName, deviceBytes, stagingBytes));
        lastDevice = deviceName;
        lastValidation = validation;
        issue = null;
    }

    static synchronized void released(RandomState random) { DEVICES.remove(random); }

    private static synchronized String hardware() {
        if (DEVICES.isEmpty()) return lastDevice == null ? "none selected" : lastDevice + " (idle)";
        long deviceBytes = 0, stagingBytes = 0;
        String name = null;
        for (Device device : DEVICES.values()) {
            name = device.name;
            deviceBytes += device.deviceBytes;
            stagingBytes += device.stagingBytes;
        }
        return name + " (device " + deviceBytes + " B, staging " + stagingBytes + " B)";
    }

    static void unavailable(String reason) { issue = reason; }

    static void disable(GpuValidation validation, String reason) {
        issue = reason;
        if (validation == null ? UNIDENTIFIED_FAILURE.compareAndSet(false, true) : validation.reject(reason)) {
            LOG.info("Using CPU terrain instead of Vulkan ({}): {}", Overclocked.gpuMode(), reason);
        }
    }

    static void noise() { NOISE.increment(); }
    static void zoom() { ZOOM.increment(); }
    public static void completed(int chunks) { COMPLETED.add(chunks); }
    public static void fallback(int chunks) { FALLBACK.add(chunks); }

    static void compared(GpuValidation validation, GpuSnapshot.Kind kind, String difference) {
        if (difference == null) {
            MATCHES.increment();
            if (!check()) validation.matched(kind);
        } else {
            MISMATCHES.increment();
            disable(validation, "self-check mismatch: " + difference);
        }
    }

    public static String describe(boolean enabled) {
        String failure = issue;
        var validation = lastValidation;
        if (failure == null && validation != null) failure = validation.failure();
        String hardware = hardware();
        int requested = vendor();
        String mode = !enabled ? "off" : failure != null ? "CPU fallback" : check() ? "check" : "accelerate";
        long mismatches = MISMATCHES.sum();
        return " — vendor/device: " + hardware +
                (requested == 0 ? "" : " (requested vendor 0x" + Integer.toHexString(requested) + ")") +
                ", mode: " + mode + ", GPU accepted chunks: " + COMPLETED.sum() + ", CPU fallback chunks: " + FALLBACK.sum() +
                ", compared: " + (MATCHES.sum() + mismatches) + ", mismatches: " + mismatches +
                ", noise: " + NOISE.sum() + ", zoom: " + ZOOM.sum() + ", setting: " + Overclocked.gpuMode() +
                (enabled && Overclocked.gpuPlayersRequested() && !Overclocked.gpuWithPlayers()
                        ? " (online unavailable; empty server only)" : "") +
                (failure != null ? ", CPU fallback: " + failure : validation == null ? "" :
                        validation.checking() ? ", self-check pending" : ", self-check passed");
    }
}
