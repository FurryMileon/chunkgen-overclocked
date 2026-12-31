package io.github.furrymileon.overclocked.gpu;

import org.junit.jupiter.api.Test;

import java.lang.foreign.Arena;
import java.util.HexFormat;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import static io.github.furrymileon.overclocked.gpu.GraphicsBudget.Load.*;
import static org.junit.jupiter.api.Assertions.*;

class GraphicsBudgetTest {
    @Test void measuredContentionNeedsLateSharedBatchesBeforeBackoff() {
        var budget = new GraphicsBudget();
        long start = 1_000_000_000L;
        budget.sample(start, GraphicsBudget.Probe.UNKNOWN, false);
        assertEquals(192, budget.limit(192));
        start += 250_000_000;
        budget.sample(start, () -> BUSY, false);
        assertEquals(16, budget.limit(192));
        assertEquals(8, budget.limit(8));
        budget.completed(start + 20_000_000, 20_000_000, false);
        budget.completed(start + 40_000_000, 20_000_000, false);
        budget.completed(start + 40_000_000, 4_000_000, true);
        assertFalse(budget.cooling(start + 40_000_000));
        budget.completed(start + 60_000_000, 20_000_000, true);
        budget.completed(start + 80_000_000, 20_000_000, true);
        assertTrue(budget.cooling(start + 81_000_000));
        budget.sample(start + 250_000_000, () -> IDLE, true);
        assertEquals(16, budget.limit(192));
        budget.sample(start + 2_000_000_000, () -> IDLE, true);
        assertEquals(192, budget.limit(192));
        assertFalse(budget.cooling(start + 85_000_000));
    }

    @Test void aVerifiedIdleAdapterRetainsBulkDispatch() {
        var budget = new GraphicsBudget();
        budget.sample(-1_000_000_000L, () -> IDLE, true);
        assertEquals(192, budget.limit(192));
        assertFalse(budget.shared());
        budget.completed(-975_000_000L, 25_000_000, false);
        budget.completed(-950_000_000L, 25_000_000, false);
        assertFalse(budget.cooling(-945_000_000L));
        budget.sample(-450_000_000L, () -> BUSY, false);
        assertTrue(budget.shared());
        assertEquals(16, budget.limit(192));
    }

    @Test void unknownLoadCountsAsAGameOnlyWhileSomeoneMayBePlaying() {
        var budget = new GraphicsBudget();
        long now = 0;
        budget.sample(now, GraphicsBudget.Probe.UNKNOWN, false);
        assertEquals(192, budget.limit(192));
        // A player joins before the next poll.
        budget.sample(now + 1, GraphicsBudget.Probe.UNKNOWN, true);
        assertEquals(16, budget.limit(192));
        budget.sample(now += 250_000_000, () -> IDLE, true);
        assertEquals(192, budget.limit(192));
        // The driver stops answering during a run.
        budget.sample(now += 250_000_000, GraphicsBudget.Probe.UNKNOWN, true);
        assertEquals(16, budget.limit(192));
        budget.sample(now + 1, GraphicsBudget.Probe.UNKNOWN, false);
        assertEquals(192, budget.limit(192));
    }

    @Test void onlyFreshLoadFromAProcessOnThisGraphicsDeviceCapsBatches() {
        try (var arena = Arena.ofConfined()) {
            var processes = arena.allocate(24, 8);
            var samples = arena.allocate(96, 8);
            long now = 4_000_000;
            processes.set(JAVA_INT, 0, 21);
            samples.set(JAVA_INT, 0, 21);
            samples.set(JAVA_LONG, 8, now - 2_000_000);
            samples.set(JAVA_INT, 16, 90);
            samples.set(JAVA_INT, 32, 21);
            samples.set(JAVA_LONG, 40, now - 100_000);
            samples.set(JAVA_INT, 48, 0);
            samples.set(JAVA_INT, 64, 22);
            samples.set(JAVA_LONG, 72, now - 10_000);
            samples.set(JAVA_INT, 80, 94);
            assertFalse(GraphicsBudget.rendering(processes, 1, samples, 3, now, pid -> pid == 21));
            samples.set(JAVA_INT, 52, 1);
            assertFalse(GraphicsBudget.rendering(processes, 1, samples, 3, now, pid -> pid == 22));
            assertTrue(GraphicsBudget.rendering(processes, 1, samples, 3, now, pid -> pid == 21));
            assertFalse(GraphicsBudget.rendering(processes, 1, samples, 3, now + 1_000_001, pid -> pid == 21));
        }
    }

    @Test void identifiesAGameRatherThanTheDesktopOrDedicatedServer() {
        assertFalse(GraphicsBudget.isGame("/usr/bin/kwin_wayland", new String[0]));
        assertFalse(GraphicsBudget.isGame("/usr/bin/java", new String[]{"net.fabricmc.loader.impl.launch.knot.KnotServer"}));
        assertTrue(GraphicsBudget.isGame("/usr/bin/java", new String[]{"net.fabricmc.loader.impl.launch.knot.KnotClient"}));
        assertTrue(GraphicsBudget.isGame("C:\\Java\\bin\\javaw.exe", new String[]{"org.prismlauncher.EntryPoint"}));
        assertTrue(GraphicsBudget.isGame("C:\\Java\\bin\\javaw.exe", null));
        assertFalse(GraphicsBudget.isGame("C:\\Windows\\System32\\dwm.exe", null));
        assertTrue(GraphicsBudget.isGame("/games/steamapps/common/Example/launch", null));
    }

    @Test void formatsVulkanDeviceIdentityWithoutReorderingBytes() {
        assertEquals("GPU-00112233-4455-6677-8899-aabbccddeeff", GraphicsBudget.nvidiaUuid(
                HexFormat.of().parseHex("00112233445566778899aabbccddeeff")));
    }
}
