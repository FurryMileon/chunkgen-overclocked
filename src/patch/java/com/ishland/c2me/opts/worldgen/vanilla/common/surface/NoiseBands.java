package com.ishland.c2me.opts.worldgen.vanilla.common.surface;

import net.minecraft.block.BlockState;
import net.minecraft.util.math.noise.SamplingRegion;
import net.minecraft.world.gen.sampler.SampleBuffer;
import net.minecraft.world.gen.surfacebuilder.BlockStateRule;
import net.minecraft.world.gen.surfacebuilder.MaterialRuleContext;

final class NoiseBands implements BlockStateRule {
    private final MaterialRuleContext context;
    private final ScalarSurfaceTests.TileSource[] sources;
    private final double[] min, max;
    private final BlockState[] states;
    private final Tile[] tiles = new Tile[8];

    NoiseBands(MaterialRuleContext context, int size) {
        this.context = context;
        sources = new ScalarSurfaceTests.TileSource[size];
        states = new BlockState[size + 1];
        min = new double[size];
        max = new double[size];
    }

    void set(int i, ScalarSurfaceTests.NoiseRange test, BlockState state) {
        sources[i] = (ScalarSurfaceTests.TileSource) test.noise();
        min[i] = test.min();
        max[i] = test.max();
        states[i + 1] = state;
    }

    boolean boundTo(MaterialRuleContext context) { return this.context == context; }

    private static final class Tile {
        final int[] hits = new int[128];
        int x, y, z;
        boolean ready;
    }

    private Tile tile(int y) {
        int x = context.getBlockX(), z = context.getBlockZ() & ~7;
        int slot = y >> 4 & 7;
        Tile tile = tiles[slot];
        if (tile == null) tiles[slot] = tile = new Tile();
        int bottom = y & ~15;
        if (tile.ready && tile.x == x && tile.y == bottom && tile.z == z) return tile;
        tile.ready = false;
        var region = new SamplingRegion(1, 16, 8, x, bottom, z);
        int[] hits = tile.hits;
        for (int i = 0; i < sources.length; i++) {
            SampleBuffer values = sources[i].c2me$tile(region);
            float[] data = values.getElems();
            double low = min[i], high = max[i];
            for (int j = 0; j < hits.length; j++) {
                double value = data[j];
                int bit = value >= low && value <= high ? 1 << i : 0;
                hits[j] = i == 0 ? bit : hits[j] | bit;
            }
        }
        tile.x = x;
        tile.y = bottom;
        tile.z = z;
        tile.ready = true;
        return tile;
    }

    private int index(int y) { return (context.getBlockZ() & 7) * 16 + (y & 15); }

    int uniformBottom(int bottom, int top) {
        int[] hits = tile(top).hits;
        int at = index(top);
        int first = Integer.lowestOneBit(hits[at]);
        bottom = Math.max(bottom, top & ~15);
        while (top > bottom && Integer.lowestOneBit(hits[--at]) == first) top--;
        return top;
    }

    BlockState at(int y) {
        int bits = tile(y).hits[index(y)];
        return states[bits == 0 ? 0 : Integer.numberOfTrailingZeros(bits) + 1];
    }

    @Override public BlockState tryApply(int x, int y, int z) { return at(context.getBlockY()); }
}
