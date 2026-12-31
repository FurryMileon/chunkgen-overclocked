package io.github.furrymileon.overclocked.gpu;

import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.Test;

import java.util.BitSet;

import static org.junit.jupiter.api.Assertions.*;

class PregenerationTest {
    @Test void leavesOnlyPlayerSurroundingsToTheCpu() {
        try (var area = new Pregeneration.Scope(null, -200, -200, 401, 401, true, true)) {
            area.protect(new long[]{ChunkPos.pack(0, 0), ChunkPos.pack(150, -150)}, 44);
            assertFalse(area.surrounded());
            assertFalse(area.covers(0, 0));
            assertFalse(area.covers(44, -44));
            assertTrue(area.covers(45, 0));
            assertFalse(area.covers(150, -106));
            assertTrue(area.covers(-150, 150));
            assertTrue(area.covers(-216, 0));
            assertFalse(area.covers(-217, 0));
            area.arrived(-150, 150);
            assertFalse(area.covers(-150, 150));
            assertFalse(area.covers(0, 0));
            area.protect(new long[0], 44);
            assertTrue(area.covers(0, 0));
        }
    }

    @Test void skipsTheCardWhenOnePlayerSurroundsTheWholeArea() {
        try (var area = new Pregeneration.Scope(null, -8, -8, 17, 17, true, true)) {
            area.protect(new long[]{ChunkPos.pack(300, 0)}, 44);
            assertFalse(area.surrounded());
            area.protect(new long[]{ChunkPos.pack(300, 0), ChunkPos.pack(5, 5)}, 44);
            assertTrue(area.surrounded());
            area.protect(new long[]{ChunkPos.pack(21, 0)}, 44);
            assertFalse(area.surrounded());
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
