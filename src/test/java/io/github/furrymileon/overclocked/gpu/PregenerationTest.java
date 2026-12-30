package io.github.furrymileon.overclocked.gpu;

import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.Test;

import java.util.BitSet;

import static org.junit.jupiter.api.Assertions.*;

class PregenerationTest {
    @Test void onlineScopeOnlyAcceptsChunkyTicketsAndKeepsNearbyPlayersOnCpu() {
        try (var area = new Pregeneration.Scope(null, 4096, -4096, 32, 32, true, 2)) {
            assertFalse(area.covers(4100, -4092));
            area.tickets(new long[]{ChunkPos.pack(4100, -4092)});
            assertTrue(area.covers(4102, -4094));
            assertFalse(area.covers(4103, -4092));
            assertTrue(area.covers(4100, -4092));
            area.protectPlayer(0, 0);
            assertTrue(area.covers(4100, -4092));
            area.pressure(true);
            assertFalse(area.covers(4100, -4092));
            area.pressure(false);
            assertTrue(area.covers(4100, -4092));
            assertTrue(area.near(4095, -4096, 32));
            assertFalse(area.near(4063, -4096, 32));
            area.protectPlayer(4096, -4096);
            assertFalse(area.covers(4100, -4092));
        }
    }

    @Test void clipsBothEdgesAndNeverCrossesTheCohortBoundary() {
        for (int width : new int[]{1, 15, 16, 17, 100}) {
            for (int height : new int[]{1, 16, 31, 250}) {
                var seen = new BitSet(width * height);
                try (var area = new Pregeneration(null, -19, -34, width, height)) {
                    int i = 0;
                    for (int z = 0; z < height; z += 16) {
                        for (int x = 0; x < width; x += 16) {
                            int n = Math.min(16, height - z) * Math.min(16, width - x);
                            for (int j = 0; j < n; j++) {
                                var pos = area.apply(i++);
                                int dx = pos.x() + 19, dz = pos.z() + 34;
                                assertTrue(dx >= x && dx < Math.min(x + 16, width));
                                assertTrue(dz >= z && dz < Math.min(z + 16, height));
                                assertFalse(seen.get(dz * width + dx));
                                seen.set(dz * width + dx);
                            }
                        }
                    }
                    assertEquals(width * height, seen.cardinality());
                    assertThrows(IndexOutOfBoundsException.class, () -> area.apply(width * height));
                }
            }
        }
    }
}
