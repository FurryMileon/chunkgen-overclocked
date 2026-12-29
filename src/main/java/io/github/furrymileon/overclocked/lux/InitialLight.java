// SPDX-License-Identifier: LGPL-3.0-only
package io.github.furrymileon.overclocked.lux;

import ca.spottedleaf.starlight.common.blockstate.ExtendedAbstractBlockState;
import ca.spottedleaf.starlight.common.light.SWMRNibbleArray;
import io.github.furrymileon.overclocked.mixin.lux.FloodNibble;
import io.github.furrymileon.overclocked.mixin.lux.InitialEngine;
import io.github.furrymileon.overclocked.mixin.lux.InitialSky;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.Arrays;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;

public final class InitialLight {
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final Direction[] DIRECTIONS = {
            Direction.EAST, Direction.WEST, Direction.SOUTH, Direction.NORTH, Direction.UP, Direction.DOWN
    };
    private static final long WEST = 0x0001000100010001L;
    private static final long EAST = WEST << 15;
    private static final long LOW_BITS = 0x1111111111111111L;
    private static final VarHandle LONGS = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);
    private static final boolean PLAIN_SKY_READS = LightPalette.PLAIN_SKY_READS
            && AIR.getClass() == BlockState.class;

    private final long[] current;
    private final long[] next;
    private final long[] open;
    private final int[][] emitters = new int[16][];
    private final int[] sizes = new int[16];

    public InitialLight(int cacheLength) {
        final int words = cacheLength / 25 * 64;
        this.current = new long[words];
        this.next = new long[words];
        this.open = new long[words];
    }

    private static long[] airFirstWords(LevelChunkSection section) {
        final var data = LightPalette.plainData(section);
        return data != null && data.palette().valueFor(0) == AIR
                ? data.storage().getRaw() : null;
    }

    private static long occupied(long row) {
        final long pairs = row | row >>> 1;
        return Long.compress(pairs | pairs >>> 2, LOW_BITS);
    }

    private static long occupied(long[] rows, int first) {
        final long a = rows[first], b = rows[first + 1], c = rows[first + 2], d = rows[first + 3];
        if ((a | b | c | d) == 0) return 0;
        return occupied(a) | occupied(b) << 16 | occupied(c) << 32 | occupied(d) << 48;
    }

    public boolean scanSky(InitialEngine engine, int chunkX, int highest, int chunkZ) {
        if (((ExtendedAbstractBlockState)AIR).scalablelux$isConditionallyFullOpaque()
                || AIR.getLightDampening() != 0) return false;
        final int top = (highest + 1 + engine.overclocked$offsetY()) << 6;
        final SWMRNibbleArray above = engine.overclocked$nibble(chunkX, highest + 1, chunkZ);
        final boolean[] empty = engine.overclocked$empty(chunkX, chunkZ);
        if (above == null || !above.isInitialisedUpdating() || empty == null || empty[highest - engine.overclocked$bottomSection()]) {
            return false;
        }

        final long[] seeds = this.current;
        Arrays.fill(seeds, 0L);
        Arrays.fill(this.sizes, 0);
        ((InitialSky) engine).overclocked$checkNull(chunkX, highest + 1, chunkZ, false);
        Arrays.fill(seeds, top, top + 4, -1L);
        int low = top;
        sections:
        for (int sy = highest; sy >= engine.overclocked$bottomLight(); --sy) {
            ((InitialSky) engine).overclocked$checkNull(chunkX, sy, chunkZ, false);
            final SWMRNibbleArray nibble = engine.overclocked$nibble(chunkX, sy, chunkZ);
            if (nibble == null || nibble.isInitialisedUpdating()) return false;
            final LevelChunkSection section = engine.overclocked$section(chunkX, sy, chunkZ);
            final boolean air = section == null || section.hasOnlyAir();
            final long[] rows = PLAIN_SKY_READS && !air ? airFirstWords(section) : null;
            for (int y = 15; y >= 0; --y) {
                long active = 0;
                for (int group = 0; group < 4; ++group) {
                    final int word = low - 4 + group;
                    long bits = seeds[word + 4];
                    if (bits != 0 && !air) {
                        final long candidates = rows == null ? bits : bits & occupied(rows, (word & 63) << 2);
                        for (long left = candidates; left != 0; left &= left - 1) {
                            final int bit = Long.numberOfTrailingZeros(left);
                            final BlockState state = section.getBlockState(bit & 15, y, (group << 2) | (bit >>> 4));
                            if (((ExtendedAbstractBlockState)state).scalablelux$isConditionallyFullOpaque()) {
                                return false;
                            }
                            if (state.getLightDampening() > 0) bits &= ~(1L << bit);
                        }
                    }
                    if (bits == 0) continue;
                    active |= bits;
                    seeds[word] = bits;
                    write(nibble, word & 63, bits, 15);
                }
                if (active == 0) break sections;
                low -= 4;
            }
        }
        final int below = (low >>> 6) - engine.overclocked$offsetY() - 1;
        final SWMRNibbleArray lower = engine.overclocked$nibble(chunkX, below, chunkZ);
        if (lower != null && lower.isInitialisedUpdating()) return false;
        this.spread(engine, low, top + 3);
        return true;
    }

    public void propagateBlock(InitialEngine engine) {
        final int count = engine.overclocked$length();
        for (int i = 0; i < count; ++i) {
            if (engine.overclocked$queue()[i] < 0L) return;
        }
        final long[] front = this.current;
        Arrays.fill(front, 0L);
        int low = front.length, high = 0;
        Arrays.fill(this.sizes, 0);
        for (int i = 0; i < count; ++i) {
            final long source = engine.overclocked$queue()[i];
            final int level = (int)source >>> 28;
            final int x = ((int)source & 63) - 24;
            final int z = ((int)source >>> 6 & 63) - 24;
            final int w = ((int)source >>> 12 & 65535) * 4 + (z >>> 2);
            final int position = (w << 6) | ((z & 3) << 4) | x;
            if (level == 15) {
                front[w] |= 1L << position;
            } else if (level > 1) {
                final int n = this.sizes[level]++;
                int[] list = this.emitters[level];
                if (list == null) list = this.emitters[level] = new int[16];
                if (n == list.length) list = this.emitters[level] = Arrays.copyOf(list, n * 2);
                list[n] = position;
            }
            low = Math.min(low, w);
            high = Math.max(high, w);
        }
        engine.overclocked$length(0);
        this.spread(engine, low, high);
    }

    private void spread(InitialEngine engine, int low, int high) {
        long[] front = this.current, back = this.next;
        final int first = Math.max(64, low - 14 * 4 & ~3);
        final int last = Math.min(front.length - 65, (high + (engine.overclocked$sky() ? 0 : 14 * 4)) | 3);
        Arrays.fill(back, first - 4, last + 5, 0L);
        for (int w = first; w <= last; ++w) this.open[w] = ~front[w];
        for (int level = 15; level > 1; --level) {
            for (int i = 0; i < this.sizes[level]; ++i) {
                final int position = this.emitters[level][i];
                if (engine.overclocked$nibbles()[(position >>> 12) * 25 + 12].getUpdating(position & 4095) > level) continue;
                final int w = position >>> 6;
                front[w] |= 1L << position;
                this.open[w] &= ~(1L << position);
                low = Math.min(low, w);
                high = Math.max(high, w);
            }
            if (low > high) continue;
            int newLow = front.length, newHigh = 0;
            for (int w = Math.max(first, low - 4); w <= Math.min(last, high + 4); ++w) {
                final long bits = front[w];
                if (bits != 0) spreadOut(engine, w, bits, level);
                long incoming = bits << 1 & ~WEST | bits >>> 1 & ~EAST | bits << 16 | bits >>> 16;
                if ((w & 3) != 0) incoming |= front[w - 1] >>> 48;
                if ((w & 3) != 3) incoming |= front[w + 1] << 48;
                if (level != 15 || !engine.overclocked$sky()) incoming |= front[w - 4];
                incoming |= front[w + 4];
                incoming &= this.open[w];
                final long reached = incoming == 0 ? 0 : this.enter(engine, front, w, incoming, level);
                back[w] = reached;
                if (reached == 0) continue;
                newLow = Math.min(newLow, w);
                newHigh = w;
                write(engine.overclocked$nibbles()[(w >>> 6) * 25 + 12], w & 63, reached, level - 1);
            }
            Arrays.fill(front, low, high + 1, 0L);
            final long[] swap = front;
            front = back;
            back = swap;
            low = newLow;
            high = newHigh;
        }
    }

    private long enter(InitialEngine engine, long[] front, int word, long incoming, int level) {
        final int section = (word >>> 6) * 25 + 12;
        if (engine.overclocked$nibbles()[section] == null) {
            this.open[word] = 0;
            return 0;
        }
        this.open[word] ^= incoming;
        for (long left = incoming; left != 0; left &= left - 1) {
            final int position = (word << 6) | Long.numberOfTrailingZeros(left);
            final BlockState state = engine.overclocked$state(section, position & 4095);
            if (state != null) {
                final int opacity = state.getLightDampening();
                if (opacity <= 1 && !((ExtendedAbstractBlockState)state).scalablelux$isConditionallyFullOpaque()) continue;
                if (opacity < 15) {
                    this.open[word] |= 1L << position;
                    defer(engine, front, position, level);
                }
            }
            incoming &= ~(1L << position);
        }
        return incoming;
    }

    private static void defer(InitialEngine engine, long[] front, int target, int level) {
        for (int index = 0; index < DIRECTIONS.length; index++) {
            Direction direction = DIRECTIONS[index];
            if (engine.overclocked$sky() && level == 15 && direction.getStepY() > 0) continue;
            final int x = (target & 15) - direction.getStepX();
            final int z = (target >>> 4 & 15) - direction.getStepZ();
            if (((x | z) & ~15) != 0) continue;
            final int y = (target >>> 8) - direction.getStepY();
            final int from = x | z << 4 | y << 8;
            if ((front[from >>> 6] & (1L << from)) != 0) {
                offer(engine, x, y, z, level, 1 << index);
            }
        }
    }

    private static void write(SWMRNibbleArray nibble, int word, long bits, int level) {
        FloodNibble writer = (FloodNibble) (Object) nibble;
        writer.overclocked$detach();
        final byte[] bytes = writer.overclocked$writableBytes();
        for (int offset = word << 5; bits != 0; bits >>>= 16, offset += 8) {
            final long lanes = Long.expand(bits, LOW_BITS);
            LONGS.set(bytes, offset, (long)LONGS.get(bytes, offset) & ~(lanes * 15) | lanes * level);
        }
    }

    private static void spreadOut(InitialEngine engine, int word, long bits, int level) {
        final int row = (word & 3) << 2;
        final long zFace = row == 0 ? 0xffffL : row == 12 ? 0xffffL << 48 : 0L;
        final int section = (word >>> 6) * 25 + 12;
        for (long edge = bits & (WEST | EAST | zFace); edge != 0; edge &= edge - 1) {
            final int b = Long.numberOfTrailingZeros(edge);
            final int x = b & 15, z = row | (b >>> 4), y = word >>> 2;
            int directions = 0;
            if (x == 0 || x == 15) {
                final SWMRNibbleArray target = engine.overclocked$nibbles()[section + (x == 0 ? -1 : 1)];
                if (target != null && target.getUpdating(x ^ 15, y, z) < level - 1) directions |= x == 0 ? 2 : 1;
            }
            if (z == 0 || z == 15) {
                final SWMRNibbleArray target = engine.overclocked$nibbles()[section + (z == 0 ? -5 : 5)];
                if (target != null && target.getUpdating(x, y, z ^ 15) < level - 1) directions |= z == 0 ? 8 : 4;
            }
            if (directions != 0) offer(engine, x, y, z, level, directions);
        }
    }

    private static void offer(InitialEngine engine, int x, int y, int z, int level, int directions) {
        engine.overclocked$offer(x + 24 | (z + 24) << 6 | y << 12 | (long)level << 28 | (long)directions << 32);
    }
}
