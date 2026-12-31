package io.github.furrymileon.overclocked.gpu;

import it.unimi.dsi.fastutil.shorts.ShortList;
import net.minecraft.core.Holder;
import net.minecraft.util.Mth;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.NoiseBiomeChunk;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.level.levelgen.Heightmap;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.IntStream;

public final class PackedTerrain {
    private static final Strategy<BlockState> STATES = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
    private static final int COLUMNS = 256;
    private static final int SECTION_SIZE = 4096;
    private static final int QUARTS_PER_SECTION = 64;
    private static final int PALETTE_ENTRIES = 128;
    private static final int PALETTE_DATA_WORD = 130;
    private static final int BIOME_WORD = 960;
    private static final int MARK_WORD = 2096;
    private static final int MARK_WORDS = SECTION_SIZE / Integer.SIZE;
    private static final int SECTION_WORDS = MARK_WORD + MARK_WORDS;

    private static final int ZOOM_WORDS = MARK_WORD - BIOME_WORD;
    private static final int COUNT_WORD = 65;
    private static final ThreadLocal<Counts> IMPORT = new ThreadLocal<>();
    private record Counts(PalettedContainer<BlockState> states, List<BlockState> entries, ByteBuffer words, int offset) {}

    static int zoomBytes(int height) { return (height / 16) * ZOOM_WORDS * Integer.BYTES; }
    static int terrainBytes(int height, boolean check) {
        return (COLUMNS + (height / 16) * (check ? SECTION_WORDS : BIOME_WORD + MARK_WORDS)) * Integer.BYTES;
    }

    private final boolean live;
    private final ByteBuffer words;
    private final List<Holder<Biome>> biomes;
    private final int minY;
    private final int height;
    private final int heightOffset;
    private final Section[] sections;

    /** The slice and biome ID table must stay unchanged while this view is in use. */
    public PackedTerrain(ByteBuffer words, List<BlockState> blocks, List<Holder<Biome>> biomes, int minY, int height) {
        this(words, blocks, biomes, minY, height, null, true, true);
    }

    PackedTerrain(GpuSnapshot snapshot, TerrainModel model, boolean compare) {
        this(snapshot.bytes(), model.palette, model.biomes, model.minY, model.height, snapshot.kind, GpuStatus.check(), compare);
    }

    private PackedTerrain(ByteBuffer words, List<BlockState> blocks, List<Holder<Biome>> biomes,
                          int minY, int height, GpuSnapshot.Kind kind, boolean extended, boolean strict) {
        if (height <= 0 || ((minY | height) & 15) != 0 || minY < Short.MIN_VALUE
                || (long) minY + height > Short.MAX_VALUE) {
            throw new IllegalArgumentException("Unsupported packed terrain bounds: minY=" + minY + ", height=" + height);
        }
        int sectionCount = height / 16;
        live = kind != null;
        boolean zoom = kind == GpuSnapshot.Kind.ZOOM;
        int heightOffset = live ? 0 : sectionCount * QUARTS_PER_SECTION;
        int stride = zoom ? ZOOM_WORDS : extended ? SECTION_WORDS : BIOME_WORD + MARK_WORDS;
        int columns = zoom ? 0 : COLUMNS;
        int bytes = heightOffset + (columns + sectionCount * stride) * Integer.BYTES;
        if (words.remaining() != bytes) {
            throw new IllegalArgumentException("Packed terrain has " + words.remaining() + " bytes, expected " + bytes);
        }
        this.words = words.slice().order(ByteOrder.LITTLE_ENDIAN);
        this.biomes = biomes;
        this.minY = minY;
        this.height = height;
        this.heightOffset = heightOffset;
        this.sections = new Section[sectionCount];

        for (int i = 0; i < heightOffset; i++) {
            int id = Byte.toUnsignedInt(this.words.get(i));
            if (id >= biomes.size() || biomes.get(id) == null) {
                throw new IllegalArgumentException("Invalid noise biome ID " + id + " at quart " + i);
            }
        }
        for (int i = 0; i < columns; i++) {
            int word = this.words.getInt(heightOffset + i * Integer.BYTES);
            int surface = (short) word;
            int floor = (short) (word >>> Short.SIZE);
            if (floor < minY || floor > surface || surface > minY + height) {
                throw new IllegalArgumentException("Invalid first-available heights at column " + i
                        + ": surface=" + surface + ", floor=" + floor);
            }
        }
        for (int i = 0; i < sectionCount; i++) {
            int offset = heightOffset + (columns + i * stride) * Integer.BYTES;
            int biomeOffset = zoom ? offset : offset + BIOME_WORD * Integer.BYTES;
            sections[i] = new Section(
                    zoom ? null : readPalette(offset, BIOME_WORD, 4, blocks, i, "block", strict),
                    zoom || extended ? readPalette(biomeOffset, ZOOM_WORDS, 1, biomes, i, "biome", strict) : null,
                    offset + (stride - MARK_WORDS) * Integer.BYTES);
            if (live && !zoom) validateCounts(sections[i].blocks(), i, strict);
        }
    }

    public boolean matchesNoiseBiomes(ProtoChunk chunk) {
        if (!matchesBounds(chunk)) return false;
        NoiseBiomeChunk noise = chunk.getNoiseBiomeChunk();
        if (noise == null) return false;
        int minSection = chunk.getMinSectionY();
        for (int i = 0; i < sections.length; i++) {
            var section = noise.getSection(minSection + i);
            if (section == null) return false;
            int offset = i * QUARTS_PER_SECTION;
            for (int j = 0; j < QUARTS_PER_SECTION; j++) {
                if (!noiseBiome(offset + j).equals(section.get(j & 3, j >>> 4, (j >>> 2) & 3))) return false;
            }
        }
        return true;
    }

    public boolean matchesBiomes(ProtoChunk chunk) {
        if (!matchesBounds(chunk)) return false;
        for (int i = 0; i < sections.length; i++) {
            if (sections[i].biomes().firstDifference(words, chunk.getSection(i).getBiomes()) >= 0) return false;
        }
        return true;
    }

    public String difference(ProtoChunk chunk) {
        if (!matchesBounds(chunk)) return boundsDifference(chunk);
        for (int i = 0; i < sections.length; i++) {
            var expected = sections[i].blocks();
            var actual = chunk.getSection(i).getStates();
            int index = expected.firstDifference(words, actual);
            if (index >= 0) {
                return "block " + position(i, index) + ": packed=" + expected.get(words, index)
                        + ", chunk=" + actual.get(x(index), y(index), z(index));
            }
        }
        String surface = heightDifference(chunk, Heightmap.Types.WORLD_SURFACE_WG, 0);
        if (surface != null) return surface;
        String floor = heightDifference(chunk, Heightmap.Types.OCEAN_FLOOR_WG, Short.SIZE);
        if (floor != null) return floor;
        ShortList[] marks = chunk.getPostProcessing();
        for (int i = 0; i < sections.length; i++) {
            String diff = markDifference(i, marks[i]);
            if (diff != null) return diff;
        }
        return null;
    }

    private void validateCounts(Palette<BlockState> palette, int section, boolean strict) {
        int offset = palette.data - (PALETTE_DATA_WORD - COUNT_WORD) * Integer.BYTES;
        int count = palette.entries.size(), total = 0;
        if (count > 64) throw badPalette(section, "block", "histogram overflow");
        int[] actual = strict ? new int[count] : null;
        if (strict) {
            for (int i = 0; i < SECTION_SIZE; i++) {
                int entry = palette.width == 0 ? 0 : (int) (words.getLong(palette.data + i / palette.perWord * 8)
                        >>> (i % palette.perWord * palette.width)) & palette.mask;
                actual[entry]++;
            }
        }
        for (int i = 0; i < count; i++) {
            int n = words.getInt(offset + i * Integer.BYTES);
            if (n <= 0 || n > SECTION_SIZE || (strict && n != actual[i])) throw badPalette(section, "block", "bad histogram");
            total += n;
        }
        if (total != SECTION_SIZE) throw badPalette(section, "block", "incomplete histogram");
    }

    public static boolean replayCounts(PalettedContainer<BlockState> states, PalettedContainer.CountConsumer<BlockState> counter) {
        Counts counts = IMPORT.get();
        if (counts == null || counts.states != states) return false;
        for (int i = 0; i < counts.entries.size(); i++) {
            counter.accept(counts.entries.get(i), counts.words.getInt(counts.offset + i * Integer.BYTES));
        }
        return true;
    }

    public void installTerrain(ProtoChunk chunk) {
        requireBounds(chunk);
        LevelChunkSection[] target = chunk.getSections();
        var ready = target.clone();
        for (int i = 0; i < sections.length; i++) {
            var section = target[i];
            var packed = sections[i].blocks();
            if (packed.sameUniformValue(section.getStates())) continue;
            var states = packed.unpack(words, section.getStates(), STATES);
            if (!live || packed.width == 0) {
                ready[i] = new LevelChunkSection(states, section.getBiomes());
            } else {
                int offset = packed.data - (PALETTE_DATA_WORD - COUNT_WORD) * Integer.BYTES;
                IMPORT.set(new Counts(states, packed.entries, words, offset));
                try {
                    ready[i] = new LevelChunkSection(states, section.getBiomes());
                } finally {
                    IMPORT.remove();
                }
            }
        }
        System.arraycopy(ready, 0, target, 0, ready.length);
        chunk.setHeightmap(Heightmap.Types.WORLD_SURFACE_WG, rawHeightmap(0));
        chunk.setHeightmap(Heightmap.Types.OCEAN_FLOOR_WG, rawHeightmap(Short.SIZE));
        installMarks(chunk.getPostProcessing());
    }

    public void installBiomes(ProtoChunk chunk) {
        requireBounds(chunk);
        chunk.fillBiomes(new BiomeResolver() {
            @Override
            public Holder<Biome> getBiome(int x, int y, int z) {
                return sections[(y - minY) >>> 4].biomes().get(words, (x & 15) | ((z & 15) << 4) | ((y & 15) << 8));
            }

            @Override
            public PalettedContainer<Holder<Biome>> fillSection(PalettedContainerRO<Holder<Biome>> previous,
                                                               int x, int y, int z) {
                var packed = sections[(y - minY) >>> 4].biomes();
                if (live) return packed.unpack(words, previous, ((PalettedContainer<Holder<Biome>>) previous).strategy);
                return packed.recreate(words, previous);
            }
        });
    }

    public void installNoiseBiomes(ProtoChunk chunk, PalettedContainerFactory factory) {
        requireBounds(chunk);
        NoiseBiomeChunk noise = new NoiseBiomeChunk(chunk, chunk.getPos(), factory);
        int minQuartY = minY >> 2;
        noise.fillSections(factory, (x, y, z) -> noiseBiome((x & 3) | ((z & 3) << 2) | ((y - minQuartY) << 4)), chunk);
        chunk.setNoiseBiomeChunk(noise);
    }

    private Holder<Biome> noiseBiome(int index) {
        return biomes.get(Byte.toUnsignedInt(words.get(index)));
    }

    private boolean matchesBounds(ProtoChunk chunk) {
        return chunk.getMinY() == minY && chunk.getHeight() == height && chunk.getSections().length == sections.length;
    }

    private String boundsDifference(ProtoChunk chunk) {
        return "chunk bounds: packed minY=" + minY + ", height=" + height + ", sections=" + sections.length
                + "; chunk minY=" + chunk.getMinY() + ", height=" + chunk.getHeight()
                + ", sections=" + chunk.getSections().length;
    }

    private void requireBounds(ProtoChunk chunk) {
        if (!matchesBounds(chunk)) throw new IllegalArgumentException(boundsDifference(chunk));
    }

    private <T> Palette<T> readPalette(int offset, int slots, int minWidth, List<T> ids, int section, String kind, boolean strict) {
        int header = words.getInt(offset);
        int count = header & 0xFFFF;
        int width = header >>> Short.SIZE;
        if (count == 0 || count > PALETTE_ENTRIES) {
            throw badPalette(section, kind, "entry count " + count);
        }
        int expectedWidth = count == 1 ? 0 : Math.max(minWidth, Mth.ceillog2(count));
        if (width != expectedWidth) {
            throw badPalette(section, kind, "width " + width + ", expected " + expectedWidth);
        }
        int perWord = width == 0 ? SECTION_SIZE : Long.SIZE / width;
        int dataWords = width == 0 ? 0 : (SECTION_SIZE + perWord - 1) / perWord;
        if (PALETTE_DATA_WORD + dataWords * 2 > slots) {
            throw badPalette(section, kind, "data needs " + dataWords * 2 + " words");
        }
        int previous = -1;
        List<T> values = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int id = words.getInt(offset + (1 + i) * Integer.BYTES);
            if (id < 0 || id >= ids.size() || ids.get(id) == null) {
                throw badPalette(section, kind, "invalid ID " + Integer.toUnsignedString(id) + " at entry " + i);
            }
            if (id <= previous) throw badPalette(section, kind, "unordered ID " + id + " at entry " + i);
            values.add(ids.get(id));
            previous = id;
        }
        int data = offset + PALETTE_DATA_WORD * Integer.BYTES;
        int mask = (1 << width) - 1;
        if (width != 0 && !strict) {
            // Set each lane's top bit before subtracting its low bits: no borrow
            // crosses a lane. Compare high bits separately, including partial tails.
            int top = 1 << (width - 1);
            long lanes = -1L >>> (64 - width * perWord);
            long ones = Long.divideUnsigned(lanes, mask);
            long high = ones * top;
            long limit = high | (ones * ((count - 1) & (top - 1)));
            long low = lanes ^ high;
            long invalid = 0;
            for (int i = 0; i < dataWords; i++) {
                long bits = words.getLong(data + i * Long.BYTES);
                long over = ~(limit - (bits & low));
                invalid |= (count <= top ? bits | over : bits & over) & high;
                invalid |= bits & ~lanes;
            }
            int tail = SECTION_SIZE % perWord;
            if (tail != 0) invalid |= words.getLong(data + (dataWords - 1) * Long.BYTES) >>> (tail * width);
            if (invalid != 0) throw badPalette(section, kind, "index or padding out of bounds");
        } else if (width != 0) {
            long usedLow = 0;
            long usedHigh = 0;
            for (int i = 0, address = data; i < SECTION_SIZE; address += Long.BYTES) {
                int end = Math.min(i + perWord, SECTION_SIZE);
                long bits = words.getLong(address);
                for (; i < end && bits != 0; i++, bits >>>= width) {
                    int entry = (int) bits & mask;
                    if (entry >= count) throw badPalette(section, kind, "entry " + entry + " at block " + i);
                    if (entry < Long.SIZE) usedLow |= 1L << entry;
                    else usedHigh |= 1L << (entry - Long.SIZE);
                }
                if (bits != 0) throw badPalette(section, kind, "nonzero padding at block " + i);
                if (i < end) usedLow |= 1;
                i = end;
            }
            if (Long.bitCount(usedLow) + Long.bitCount(usedHigh) != count) {
                throw badPalette(section, kind, "unused palette entries");
            }
        }
        return new Palette<>(values, width, perWord, mask, data);
    }

    private static IllegalArgumentException badPalette(int section, String kind, String detail) {
        return new IllegalArgumentException("Invalid " + kind + " palette in section " + section + ": " + detail);
    }

    private int firstAvailable(int column, int shift) {
        return (short) (words.getInt(heightOffset + column * Integer.BYTES) >>> shift);
    }

    private long[] rawHeightmap(int shift) {
        var storage = new SimpleBitStorage(Mth.ceillog2(height + 1), COLUMNS);
        for (int i = 0; i < COLUMNS; i++) storage.set(i, firstAvailable(i, shift) - minY);
        return storage.getRaw();
    }

    private String heightDifference(ProtoChunk chunk, Heightmap.Types type, int shift) {
        if (!chunk.hasPrimedHeightmap(type)) return "missing heightmap " + type;
        var actual = chunk.getHeightmap(type);
        for (int i = 0; i < COLUMNS; i++) {
            int expected = firstAvailable(i, shift);
            int got = actual.getFirstAvailable(x(i), z(i));
            if (expected != got) {
                return type + " at local (" + x(i) + ", " + z(i) + "): packed=" + expected + ", chunk=" + got;
            }
        }
        return null;
    }

    private void installMarks(ShortList[] target) {
        int[] columns = null;
        for (int section = 0; section < sections.length; section++) {
            int offset = sections[section].marksOffset();
            boolean marked = false;
            for (int i = 0; i < MARK_WORDS; i++) {
                int bits = words.getInt(offset + i * Integer.BYTES);
                if (bits == 0) continue;
                if (columns == null) columns = new int[COLUMNS];
                marked = true;
                while (bits != 0) {
                    int index = i * Integer.SIZE + Integer.numberOfTrailingZeros(bits);
                    columns[(x(index) << 4) | z(index)] |= 1 << y(index);
                    bits &= bits - 1;
                }
            }
            if (!marked) continue;
            ShortList marks = ChunkAccess.getOrCreateOffsetList(target, section);
            for (int i = 0; i < COLUMNS; i++) {
                int ys = columns[i];
                columns[i] = 0;
                int xz = (i >>> 4) | ((i & 15) << 8);
                while (ys != 0) {
                    int y = Integer.highestOneBit(ys);
                    marks.add((short) (xz | (Integer.numberOfTrailingZeros(y) << 4)));
                    ys ^= y;
                }
            }
        }
    }

    private String markDifference(int section, ShortList actual) {
        int offset = sections[section].marksOffset();
        int count = actual == null ? 0 : actual.size();
        int previousOrder = -1;
        for (int i = 0; i < count; i++) {
            int pos = Short.toUnsignedInt(actual.getShort(i));
            if (pos >= SECTION_SIZE) return "invalid postprocessing offset " + pos + " in section " + section;
            int x = pos & 15;
            int y = (pos >>> 4) & 15;
            int z = pos >>> 8;
            int index = x | (z << 4) | (y << 8);
            int bits = words.getInt(offset + (index / Integer.SIZE) * Integer.BYTES);
            if ((bits & (1 << (index % Integer.SIZE))) == 0) return "unexpected postprocessing mark at " + position(section, index);
            int order = (x << 8) | (z << 4) | (15 - y);
            if (order <= previousOrder) return "out-of-order or duplicate postprocessing mark at " + position(section, index);
            previousOrder = order;
        }
        int expected = 0;
        for (int i = 0; i < MARK_WORDS; i++) expected += Integer.bitCount(words.getInt(offset + i * Integer.BYTES));
        return expected == count ? null : "postprocessing marks in section " + section + ": packed=" + expected + ", chunk=" + count;
    }

    private String position(int section, int index) {
        return "(local x=" + x(index) + ", y=" + (minY + section * 16 + y(index)) + ", local z=" + z(index) + ')';
    }

    private static int x(int index) { return index & 15; }
    private static int y(int index) { return index >>> 8; }
    private static int z(int index) { return (index >>> 4) & 15; }

    private record Section(Palette<BlockState> blocks, Palette<Holder<Biome>> biomes, int marksOffset) {}

    private record Palette<T>(List<T> entries, int width, int perWord, int mask, int data) {
        T get(ByteBuffer words, int index) {
            if (width == 0) return entries.getFirst();
            long bits = words.getLong(data + (index / perWord) * Long.BYTES);
            return entries.get((int) (bits >>> ((index % perWord) * width)) & mask);
        }

        boolean sameUniformValue(PalettedContainerRO<T> actual) {
            return width == 0 && actual.bitsPerEntry() == 0 && Objects.equals(entries.getFirst(), actual.get(0, 0, 0));
        }

        int firstDifference(ByteBuffer words, PalettedContainerRO<T> actual) {
            if (width == 0 && actual.bitsPerEntry() == 0) return sameUniformValue(actual) ? -1 : 0;
            for (int i = 0, offset = data; i < SECTION_SIZE; offset += Long.BYTES) {
                long bits = width == 0 ? 0 : words.getLong(offset);
                int end = Math.min(i + perWord, SECTION_SIZE);
                for (; i < end; i++, bits >>>= width) {
                    if (!Objects.equals(entries.get((int) bits & mask), actual.get(x(i), y(i), z(i)))) return i;
                }
            }
            return -1;
        }

        PalettedContainer<T> unpack(ByteBuffer words, PalettedContainerRO<T> previous, Strategy<T> strategy) {
            if (width == 0) return previous.recreate(entries.getFirst(), 0);
            int count = (SECTION_SIZE + perWord - 1) / perWord;
            var stream = IntStream.range(0, count).mapToLong(j -> words.getLong(data + j * Long.BYTES));
            var encoded = new PalettedContainerRO.PackedData<>(entries, Optional.of(stream), width);
            return PalettedContainer.unpack(strategy, encoded).getOrThrow();
        }

        PalettedContainer<T> recreate(ByteBuffer words, PalettedContainerRO<T> previous) {
            var result = previous.recreate(entries.getFirst(), width);
            if (width == 0) return result;
            for (int i = 0, offset = data; i < SECTION_SIZE; offset += Long.BYTES) {
                long bits = words.getLong(offset);
                int end = Math.min(i + perWord, SECTION_SIZE);
                for (; i < end && bits != 0; i++, bits >>>= width) {
                    int entry = (int) bits & mask;
                    if (entry != 0) result.setUnchecked(x(i), y(i), z(i), entries.get(entry));
                }
                i = end;
            }
            return result;
        }
    }
}
