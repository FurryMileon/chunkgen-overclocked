package io.github.furrymileon.overclocked.gpu;

import io.github.furrymileon.overclocked.Overclocked;
import net.minecraft.world.level.levelgen.RandomState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;

public final class GpuStatus {
    private static final Logger LOG = LoggerFactory.getLogger("Chunkgen Overclocked");
    private static final AtomicReference<String> FAILURE = new AtomicReference<>();
    private static final LongAdder COMPLETED = new LongAdder();
    private static final LongAdder NOISE = new LongAdder();
    private static final LongAdder ZOOM = new LongAdder();
    private static final LongAdder FALLBACK = new LongAdder();
    private static final LongAdder MATCHES = new LongAdder();
    private static final LongAdder MISMATCHES = new LongAdder();
    private record Device(String name, long deviceBytes, long stagingBytes) {}
    private static final IdentityHashMap<RandomState, Device> DEVICES = new IdentityHashMap<>();
    private static String lastDevice;

    private GpuStatus() {}

    public static boolean check() {
        return Overclocked.gpuCheck();
    }

    public static int vendor() {
        return Overclocked.gpuVendor();
    }

    public static boolean failed() {
        return FAILURE.get() != null;
    }

    static synchronized void ready(RandomState random, String deviceName, long deviceBytes, long stagingBytes) {
        DEVICES.put(random, new Device(deviceName, deviceBytes, stagingBytes));
        lastDevice = deviceName;
    }

    static synchronized void released(RandomState random) {
        DEVICES.remove(random);
    }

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

    public static void disable(String reason) {
        if (FAILURE.compareAndSet(null, Objects.requireNonNull(reason))) {
            LOG.warn("GPU terrain permanently disabled: {}", reason);
        }
    }

    static void noise() { NOISE.increment(); }
    static void zoom() { ZOOM.increment(); }

    public static void completed(int chunks) {
        COMPLETED.add(chunks);
    }

    public static void fallback(int chunks) {
        FALLBACK.add(chunks);
    }

    public static void compared(String difference) {
        if (difference == null) {
            MATCHES.increment();
        } else {
            MISMATCHES.increment();
            disable("terrain mismatch: " + difference);
        }
    }

    public static String describe(boolean enabled) {
        String failure = FAILURE.get();
        String hardware = hardware();
        int requested = vendor();
        String mode = failure != null ? "CPU fallback" : !enabled ? "off" : check() ? "check" : "accelerate";
        long mismatches = MISMATCHES.sum();
        return " — vendor/device: " + hardware +
                (requested == 0 ? "" : " (requested vendor 0x" + Integer.toHexString(requested) + ")") +
                ", mode: " + mode + ", GPU accepted chunks: " + COMPLETED.sum() + ", CPU fallback chunks: " + FALLBACK.sum() +
                ", compared: " + (MATCHES.sum() + mismatches) + ", mismatches: " + mismatches +
                ", noise: " + NOISE.sum() + ", zoom: " + ZOOM.sum() + ", setting: " + Overclocked.gpuMode() +
                (enabled && Overclocked.gpuMode().equals("with-players") && !Overclocked.gpuWithPlayers()
                        ? " (online unavailable; empty server only)" : "") +
                (failure == null ? "" : ", permanently disabled: " + failure);
    }
}
