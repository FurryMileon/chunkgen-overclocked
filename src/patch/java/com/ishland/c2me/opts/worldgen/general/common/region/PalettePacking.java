/*
 * SPDX-License-Identifier: LGPL-3.0-only
 *
 * This file is a part of Concurrent Chunk Management Engine,
 * a mod designed to improve the chunk performance of Minecraft.
 *
 * Copyright (c) 2021-2026 ishland
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as
 * published by the Free Software Foundation, version 3 only.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.ishland.c2me.opts.worldgen.general.common.region;

import com.ishland.c2me.base.common.NibblePacker;
import com.ishland.c2me.base.common.util.WorldgenMixins;
import com.ishland.c2me.opts.worldgen.general.mixin.palette.PaletteProviderAccess;
import com.ishland.c2me.opts.worldgen.general.mixin.region.BlockPaletteAccess;
import net.minecraft.util.collection.EmptyPaletteStorage;
import net.minecraft.util.collection.Int2ObjectBiMap;
import net.minecraft.util.collection.PackedIntegerArray;
import net.minecraft.util.collection.PaletteStorage;
import net.minecraft.world.chunk.ArrayPalette;
import net.minecraft.world.chunk.BiMapPalette;
import net.minecraft.world.chunk.Palette;
import net.minecraft.world.chunk.PaletteProvider;
import net.minecraft.world.chunk.PalettedContainer;
import net.minecraft.world.chunk.SingularPalette;
import org.jetbrains.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class PalettePacking {
    private PalettePacking() {}

    private static final String LITHIUM = "net.caffeinemc.mods.lithium.mixin.chunk.serialization.PalettedContainerMixin";
    private static final String FABROLIA = "com.axalotl.fabrolia.common.mixin.world.PalettedContainerLockMixin";
    private static final boolean ORIGINAL = !WorldgenMixins.applied(PalettedContainer.class, LITHIUM);
    private static final ReadLock READ_LOCK = ReadLock.find();
    private static final boolean PLAIN = WorldgenMixins.unmodifiedExcept(
            name -> name.equals(LITHIUM) || (name.equals(FABROLIA) && READ_LOCK != null),
            PalettedContainer.class, "serialize")
            & WorldgenMixins.unmodified(PalettedContainer.class, "repack", "lock", "unlock")
            & WorldgenMixins.unmodified(PalettedContainer.Data.class, "storage", "palette")
            & WorldgenMixins.unmodified(PaletteProvider.class, EmptyPaletteStorage.class,
            PackedIntegerArray.class, ArrayPalette.class, BiMapPalette.class, Int2ObjectBiMap.class,
            SingularPalette.class, PaletteStorage.class, Palette.class);

    private record ReadLock(MethodHandle acquire, MethodHandle release) {
        static ReadLock find() {
            if (!WorldgenMixins.applied(PalettedContainer.class, FABROLIA)) return null;
            try {
                var lookup = MethodHandles.publicLookup();
                var type = MethodType.methodType(void.class);
                return new ReadLock(lookup.findVirtual(PalettedContainer.class, "fabrolia$readLock", type),
                        lookup.findVirtual(PalettedContainer.class, "fabrolia$readUnlock", type));
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                return null;
            }
        }

        static void invoke(MethodHandle operation, PalettedContainer<?> container) {
            try {
                operation.invokeExact(container);
            } catch (Throwable failure) {
                throw new IllegalStateException("Fabrolia palette lock failed", failure);
            }
        }
    }

    private static final int MAX_IDS = 64;

    public record DiskPalette<T>(List<T> entries, long @Nullable [] words, int bits) {}

    public static <T> @Nullable DiskPalette<T> pack(PalettedContainer<T> container, PaletteProvider<T> provider) {
        return ORIGINAL ? forNbt(container, provider) : null;
    }

    static <T> @Nullable DiskPalette<T> forNbt(PalettedContainer<T> container, PaletteProvider<T> provider) {
        if (!PLAIN || container.getClass() != PalettedContainer.class) return null;
        if (READ_LOCK != null) ReadLock.invoke(READ_LOCK.acquire(), container);
        try {
            container.lock();
            try {
                @SuppressWarnings("unchecked")
                PalettedContainer.Data<T> data = (PalettedContainer.Data<T>) ((BlockPaletteAccess) container).c2me$blockData();
                return pack(data.storage(), data.palette(), provider);
            } finally {
                container.unlock();
            }
        } finally {
            if (READ_LOCK != null) ReadLock.invoke(READ_LOCK.release(), container);
        }
    }

    private static <T> @Nullable DiskPalette<T> pack(PaletteStorage storage, Palette<T> palette,
                                                   PaletteProvider<T> provider) {
        int count = provider.getSize();
        if (storage.getSize() != count) return null;
        if (storage.getClass() == EmptyPaletteStorage.class) {
            if (palette.getClass() != SingularPalette.class) return null;
            List<T> single = new ArrayList<>(1);
            single.add(palette.get(0));
            return new DiskPalette<>(single, null, 0);
        }
        if (storage.getClass() != PackedIntegerArray.class
                || (!SectionData.local(palette) && palette.getClass() != BiMapPalette.class)) return null;
        int bits = storage.getElementBits();
        if (bits < 1 || bits > 8) return null;
        long[] source = storage.getData();
        List<T> entries = new ArrayList<>();
        long[] stored = remap(source, bits, count, palette, entries);
        if (stored == null) return null;

        var type = ((PaletteProviderAccess) provider).c2me$typeFromSize(entries.size());
        int diskBits = type.bitsInStorage();
        if (diskBits == 0) return new DiskPalette<>(entries, null, 0);
        if (!ORIGINAL && palette.getClass() == SectionData.LITHIUM_HASH
                && entries.size() == palette.getSize() && diskBits == bits && !type.shouldRepack()) {
            for (int i = 0; i < entries.size(); i++) entries.set(i, palette.get(i));
            System.arraycopy(source, 0, stored, 0, stored.length);
        }
        if (diskBits != bits) stored = repack(stored, bits, diskBits, count);
        return new DiskPalette<>(entries, stored, diskBits);
    }

    static <T> long @Nullable [] remap(long[] source, int bits, int count, Palette<T> palette, List<T> entries) {
        int perWord = 64 / bits;
        int words = (count + perWord - 1) / perWord;
        int size = palette.getSize();
        if (source.length != words || size <= 0 || size > Math.min(1 << bits, MAX_IDS)) return null;
        if (bits == 4 && count == 4096) {
            NibblePacker packer = NibblePacker.provider;
            if (packer != null) {
                byte[] order = new byte[16];
                long[] stored = new long[words];
                int used = packer.pack(source, stored, order);
                for (int i = 0; i < used; i++) {
                    int id = order[i];
                    if (id >= size) return null;
                    if (indexOfSame(entries, palette.get(id)) != i) {
                        entries.clear();
                        break;
                    }
                }
                if (entries.size() == used) return stored;
            }
        }
        long low = Long.divideUnsigned(-1L >>> (64 - perWord * bits), (1L << bits) - 1);
        long high = low << (bits - 1);
        long full = -1L >>> (64 - perWord * bits);
        long tail = -1L >>> (64 - (count - (words - 1) * perWord) * bits);
        if (size < 1 << bits && hasLaneAtLeast(source, size, bits, low, high, tail)) return null;

        int[] uses = new int[size];
        int used = 0;
        for (int id = 0; id < size; id++) {
            long wanted = id * low;
            for (int w = 0; w < words; w++) {
                long equal = zeroLanes(source[w] ^ wanted, high);
                if (w == words - 1) equal &= tail;
                if (equal != 0L) {
                    int position = w * perWord + Long.numberOfTrailingZeros(equal) / bits;
                    uses[used++] = position << 9 | id;
                    break;
                }
            }
        }
        Arrays.sort(uses, 0, used);

        long[] stored = new long[words];
        for (int w = 0; w < words; w++) {
            stored[w] = source[w] & full;
        }
        for (int i = 0; i < used; i++) {
            int id = uses[i] & 511;
            int index = indexOfSame(entries, palette.get(id));
            if (index == id) continue;
            flip(source, stored, (uses[i] >>> 9) / perWord, id * low, (id ^ index) * low, high, bits - 1);
        }
        stored[words - 1] &= tail;
        return stored;
    }

    private static void flip(long[] source, long[] stored, int from, long wanted, long change, long high, int top) {
        for (int w = from; w < source.length; w++) {
            long equal = zeroLanes(source[w] ^ wanted, high);
            stored[w] ^= ((equal << 1) - (equal >>> top)) & change;
        }
    }

    private static long zeroLanes(long word, long high) {
        return ~(((word & ~high) + ~high) | word) & high;
    }

    private static boolean hasLaneAtLeast(long[] source, int bound, int bits, long low, long high, long tail) {
        long add = ((1L << bits) - bound) * low;
        long carried = 0L;
        for (int w = 0; w < source.length; w++) {
            long word = source[w];
            long sum = (word & ~high) + (add & ~high);
            long carry = ((word & add) | ((word | add) & sum)) & high;
            carried |= w == source.length - 1 ? carry & tail : carry;
        }
        return carried != 0L;
    }

    private static <T> int indexOfSame(List<T> entries, T value) {
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i) == value) return i;
        }
        entries.add(value);
        return entries.size() - 1;
    }

    private static long[] repack(long[] source, int fromBits, int toBits, int count) {
        int fromPerWord = 64 / fromBits, mask = (1 << fromBits) - 1;
        long[] result = new long[(count + 64 / toBits - 1) / (64 / toBits)];
        long packed = 0L;
        int shift = 0, out = 0;
        for (long word : source) {
            for (int i = Math.min(fromPerWord, count); i > 0; i--, word >>>= fromBits) {
                packed |= (word & mask) << shift;
                shift += toBits;
                if (shift > 64 - toBits) {
                    result[out++] = packed;
                    packed = 0L;
                    shift = 0;
                }
            }
            count -= fromPerWord;
        }
        if (shift != 0) result[out] = packed;
        return result;
    }
}
