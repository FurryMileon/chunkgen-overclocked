package io.github.furrymileon.overclocked.gpu;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.world.level.ChunkPos;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.List;

/** Share pure top-surface samples without generating speculative terrain or holding a tile for missing neighbours. */
final class GridRectangles {
    static final int GROUP_SIZE = 128;
    static final int MAX_GROUPS = 5; // ceil(27 * 19 / 128) per isolated chunk
    static final int MAX_WORDS = 2 + 4 * MAX_GROUPS;
    private final Long2IntOpenHashMap tiles;
    private final Rectangle[] rectangles;
    private final int[] tile;
    int groups, count, points;

    GridRectangles(int capacity) {
        tiles = new Long2IntOpenHashMap(capacity);
        tiles.defaultReturnValue(-1);
        tile = new int[capacity];
        rectangles = new Rectangle[capacity];
        for (int i = 0; i < capacity; i++) rectangles[i] = new Rectangle();
    }

    private static final class Rectangle {
        int x, z, maxX, maxZ, chunks, base, width;
    }

    int write(MemorySegment meta, List<GpuSnapshot> inputs) {
        tiles.clear();
        groups = count = points = 0;
        int n = inputs.size(), used = 0;
        for (int i = 0; i < n; i++) {
            var input = inputs.get(i);
            long key = ChunkPos.pack(Math.floorDiv(input.x, Pregeneration.EDGE), Math.floorDiv(input.z, Pregeneration.EDGE));
            int id = tiles.putIfAbsent(key, used);
            if (id == -1) {
                id = used++;
                var r = rectangles[id];
                r.chunks = 0;
                r.x = r.maxX = input.x;
                r.z = r.maxZ = input.z;
            }
            tile[i] = id;
            var r = rectangles[id];
            r.chunks++;
            r.x = Math.min(r.x, input.x);
            r.maxX = Math.max(r.maxX, input.x);
            r.z = Math.min(r.z, input.z);
            r.maxZ = Math.max(r.maxZ, input.z);
        }
        for (int i = 0; i < used; i++) {
            var r = rectangles[i];
            r.width = 27 + 4 * (r.maxX - r.x);
            int height = 19 + 4 * (r.maxZ - r.z);
            // An isolated diagonal pair can cost more than two independent grids.
            r.base = r.width * height <= r.chunks * 27 * 19 ? grid(meta, n, r.x, r.z, r.width, height) : -1;
        }
        for (int i = 0; i < n; i++) {
            var input = inputs.get(i);
            var r = rectangles[tile[i]];
            int base = r.base < 0 ? grid(meta, n, input.x, input.z, 27, 19)
                    : r.base + 4 * (input.x - r.x + r.width * (input.z - r.z));
            meta.setAtIndex(ValueLayout.JAVA_INT, 6L * n + 2L * i, base);
            meta.setAtIndex(ValueLayout.JAVA_INT, 6L * n + 2L * i + 1, r.base < 0 ? 27 : r.width);
        }
        return 8 * n + groups * 4;
    }

    private int grid(MemorySegment meta, int n, int x, int z, int width, int height) {
        int first = groups;
        int size = width * height;
        count++;
        points += size;
        for (int j = 0; j < size; j += GROUP_SIZE) {
            int p = 8 * n + 4 * groups++;
            meta.setAtIndex(ValueLayout.JAVA_INT, p, x);
            meta.setAtIndex(ValueLayout.JAVA_INT, p + 1, z);
            meta.setAtIndex(ValueLayout.JAVA_INT, p + 2, width | (height << 16));
            meta.setAtIndex(ValueLayout.JAVA_INT, p + 3, j);
        }
        return first * GROUP_SIZE;
    }
}
