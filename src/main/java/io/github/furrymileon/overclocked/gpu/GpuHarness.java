package io.github.furrymileon.overclocked.gpu;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

final class GpuHarness implements AutoCloseable {
    private static final int SEED = 0, QUARTS = 6, ZOOMED = 9, RESULT = 11, DEBUG = 12, RULES = 15;
    private static final int BIOME_COLUMNS = 25, GRID = 27 * 19, CELLS = 315;
    private static final int CLIMATE_CHUNKS = 9, CLIMATE_CENTER = 4;
    private static final long FENCE_TIMEOUT_NS = 2_000_000_000L;
    private static final ValueLayout.OfInt WORD = ValueLayout.JAVA_INT.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfFloat FLOAT = ValueLayout.JAVA_FLOAT.withOrder(ByteOrder.LITTLE_ENDIAN);

    final TerrainModel model;
    final VulkanDevice device;
    final VulkanDevice.Program pipeline;
    final GridRectangles grid;
    private final int[] transfers, reads, groups = new int[TerrainModel.STAGES.length];
    private final int[] push, terrainWork;
    private final int capacity;
    private final Slot[] slots;

    private static final class Slot {
        boolean seeded;
        boolean ready;
        int chunks;
    }

    GpuHarness(int vendor, NoiseBasedChunkGenerator generator, RandomState state, List<Holder<Biome>> biomes) {
        this(vendor, generator, state, biomes, 1, 1);
    }

    GpuHarness(int vendor, NoiseBasedChunkGenerator generator, RandomState state, List<Holder<Biome>> biomes,
               int capacity, int slots) {
        this(vendor, generator, state, biomes, capacity, slots, false, false, null);
    }

    GpuHarness(int vendor, NoiseBasedChunkGenerator generator, RandomState state, List<Holder<Biome>> biomes,
               int capacity, int slots, boolean plainClimate, boolean bulk, java.util.function.Consumer<GpuValidation> check) {
        if (capacity <= 0 || slots <= 0) throw new IllegalArgumentException("Invalid Vulkan terrain capacity or slots");
        this.capacity = capacity;
        grid = new GridRectangles(capacity);
        this.slots = new Slot[slots];
        for (int i = 0; i < slots; i++) this.slots[i] = new Slot();
        model = new TerrainModel(generator, state, biomes);
        var rules = model.surface.table;
        push = model.push.clone();
        int side = 16 / push[10] + 1;
        int columns = side * side;
        int corners = columns * (model.height / push[11] + 1);
        int axes = 2 * side * model.siteCount;
        boolean aquifers = push[14] != 0;
        terrainWork = new int[]{aquifers ? BIOME_COLUMNS : 0, 0, 0, 0, axes,
                push[9] == 0 ? 0 : columns, push[8] == 0 ? 0 : corners,
                GRID, aquifers ? 1 : 0, aquifers ? CELLS : 0, model.blocks, 256, 256};

        int[] sizes = {model.seed.limit(), batchBytes(columns * Math.max(1, push[9]) * 4),
                batchBytes(Math.max(1, axes) * 12), batchBytes(corners * Math.max(1, push[8]) * 4),
                batchBytes(GridRectangles.GROUP_SIZE * GridRectangles.MAX_GROUPS * 8), Math.max(CLIMATE_CHUNKS, capacity) * model.quarts * 40,
                Math.max(CLIMATE_CHUNKS * model.quarts, batchBytes(GpuSnapshot.borderBytes(model.height))), batchBytes(CELLS * 16),
                batchBytes(model.blocks), batchBytes(model.blocks), batchBytes(257 * 4), batchBytes(model.packedBytes),
                batchBytes((8 + GridRectangles.MAX_WORDS + model.height / 16 * GpuSnapshot.MAX_PALETTE_WORDS + model.blocks) * 4 + model.blocks / 8),
                Math.max(CLIMATE_CHUNKS * 16, batchBytes(BIOME_COLUMNS)) * 6 * 4, batchBytes(model.blocks)};
        if (rules != null) {
            sizes = Arrays.copyOf(sizes, RULES + 1);
            sizes[RULES] = rules.remaining();
        }
        transfers = new int[sizes.length];
        reads = new int[sizes.length];
        transfers[SEED] = sizes[SEED];
        transfers[QUARTS] = sizes[QUARTS];
        transfers[ZOOMED] = sizes[ZOOMED];
        transfers[DEBUG] = sizes[DEBUG];
        if (rules != null) transfers[RULES] = sizes[RULES];
        // DEBUG carries full masks and beard volumes upstream, but only flags,
        // climate leaves and first-point tie data ever travel back to the host.
        reads[DEBUG] = Math.max(2 * CLIMATE_CHUNKS, 14 * capacity) * Integer.BYTES;
        reads[QUARTS] = Math.max(CLIMATE_CHUNKS, capacity) * model.quarts;
        reads[RESULT] = sizes[RESULT];
        long deviceBytes = 0;
        for (int size : sizes) deviceBytes += (long) size * slots;
        int bindings = sizes.length;
        int active = 0;
        for (int stage = 0; stage < terrainWork.length; stage++) {
            if (terrainWork[stage] != 0) active |= 1 << stage;
        }
        int stages = active;
        device = VulkanDevice.open(vendor, deviceBytes, adapter -> {
            var cache = adapter.cache(model.code, rules, bindings, push.length * 4);
            if (check != null) {
                int required = 1 << GpuSnapshot.Kind.TERRAIN.ordinal() | 1 << GpuSnapshot.Kind.ZOOM.ordinal();
                if (model.regional != null || plainClimate && model.tree != null && !model.namespaced) {
                    required |= 1 << GpuSnapshot.Kind.NOISE.ordinal();
                }
                var version = net.fabricmc.loader.api.FabricLoader.getInstance().getModContainer("chunkgen_overclocked")
                        .orElseThrow().getMetadata().getVersion().getFriendlyString();
                var validation = GpuValidation.open(cache.validation(adapter.deviceUuid(), adapter.driverUuid(), version,
                        stages, bulk, required), required);
                check.accept(validation);
                if (validation.failure() != null) throw new io.github.furrymileon.overclocked.gpu.vk.Vk.Unavailable(
                        "remembered self-check failure on " + adapter.name() + ": " + validation.failure());
            }
            return cache;
        });
        try {
            pipeline = device.create(model.code, rules, sizes, push.length * 4, slots, transfers, reads);
        } catch (RuntimeException | Error failure) {
            try {
                device.close();
            } catch (RuntimeException | Error cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private int batchBytes(int stride) {
        return Math.multiplyExact(capacity, stride);
    }

    private MemorySegment start(int index, int x, int z, int width, int mode) {
        var meta = pipeline.upload(index, DEBUG);
        Slot slot = slots[index];
        slot.ready = false;
        slot.chunks = 0;
        Arrays.fill(groups, 0);
        Arrays.fill(transfers, 0);
        Arrays.fill(reads, 0);
        push[0] = x;
        push[1] = z;
        push[2] = width;
        push[3] = 1;
        push[4] = mode;
        if (!slot.seeded) {
            transfers[SEED] = model.seed.limit();
            pipeline.upload(index, SEED).copyFrom(MemorySegment.ofBuffer(model.seed));
            if (model.surface.table != null) {
                transfers[RULES] = model.surface.table.remaining();
                pipeline.upload(index, RULES).copyFrom(MemorySegment.ofBuffer(model.surface.table));
            }
        }
        return meta;
    }

    private void dispatch(int index) {
        pipeline.submit(index, push, groups, transfers, reads);
        slots[index].seeded = true;
    }

    record Noise(byte[] ids, int candidate) {}

    Noise search(int x, int z, int candidate) {
        if (model.tree == null) return null;
        var meta = start(0, x, z, 1, 0);
        for (int i = 0; i < CLIMATE_CHUNKS; i++) {
            meta.setAtIndex(WORD, i, i == CLIMATE_CENTER ? candidate : -1);
            meta.setAtIndex(WORD, CLIMATE_CHUNKS + i, 0);
        }
        groups[0] = ceilGroups(CLIMATE_CHUNKS * 16);
        groups[1] = ceilGroups(CLIMATE_CHUNKS * model.quarts / 8);
        groups[2] = ceilGroups(CLIMATE_CHUNKS);
        transfers[DEBUG] = reads[DEBUG] = 2 * CLIMATE_CHUNKS * 4;
        reads[QUARTS] = (CLIMATE_CENTER + 1) * model.quarts;
        dispatch(0);
        awaitOrThrow();
        var result = pipeline.download(0, DEBUG);
        if (result.getAtIndex(WORD, CLIMATE_CHUNKS + CLIMATE_CENTER) != 0) return null;
        var ids = pipeline.download(0, QUARTS).asSlice((long) CLIMATE_CENTER * model.quarts, model.quarts)
                .toArray(ValueLayout.JAVA_BYTE);
        for (byte id : ids) if (Byte.toUnsignedInt(id) >= model.biomes.size()) throw new IllegalStateException("invalid GPU biome id");
        return new Noise(ids, result.getAtIndex(WORD, CLIMATE_CENTER));
    }

    byte[] noise(ProtoChunk chunk) {
        if (model.tree == null) return null;
        var result = search(chunk.getPos().x(), chunk.getPos().z(), model.tree.candidate());
        if (result == null) return null;
        model.tree.advance(result.candidate);
        return result.ids;
    }

    record Input(int x, int z, byte[] quarts, byte[] biomes, float[] beard, int[] mask) {}

    static Input capture(TerrainModel model, ProtoChunk chunk, Beardifier beard, CarvingMask carving) {
        if (model.minY != chunk.getMinY() || model.height != chunk.getHeight()) return null;
        if (model.needsEmptyBeard && beard != Beardifier.EMPTY) return null;
        int x = chunk.getPos().x(), z = chunk.getPos().z();
        var noise = chunk.getNoiseBiomeChunk();
        if (noise == null) return null;
        byte[] quarts = new byte[model.quarts], biomes = new byte[model.blocks];
        for (int sy = 0, sections = model.height / 16; sy < sections; sy++) {
            var section = noise.getSection((model.minY >> 4) + sy);
            if (section == null || !copyBiomes(model, section, quarts, sy * 64, 2)
                    || !copyBiomes(model, chunk.getSection(sy).getBiomes(), biomes, sy * 4096, 4)) return null;
        }
        float[] contribution = null;
        if (beard != Beardifier.EMPTY) {
            var buffer = DensityBuffer.createUnpooled(model.blocks);
            beard.sampleVolume(SamplerContext.EMPTY_UNCACHED, buffer, new DensityVolume(16, model.height, 16, 16*x, model.minY, 16*z));
            contribution = buffer.asArrayUnsafe();
        }
        int[] mask = null;
        if (carving != null && !carving.isEmpty()) {
            int firstY = Math.max(carving.minY(), model.minY);
            int lastY = Math.min(carving.maxY(), model.minY + model.height - 1);
            if (firstY <= lastY) {
                for (int col = 0; col < 256; col++) {
                    var column = carving.getColumn(col >> 4, col & 15);
                    int base = col * model.height - model.minY;
                    for (int y = firstY; y <= lastY; y++) {
                        if (!column.isCarved(y)) continue;
                        if (mask == null) mask = new int[model.blocks / 32];
                        int bit = base + y;
                        mask[bit >>> 5] |= 1 << (bit & 31);
                    }
                }
            }
        }
        return new Input(x, z, quarts, biomes, contribution, mask);
    }

    private static boolean copyBiomes(TerrainModel model, PalettedContainerRO<Holder<Biome>> section,
                                      byte[] target, int offset, int axisBits) {
        var current = section.get(0, 0, 0);
        int id = model.biome(current);
        if (id < 0) return false;
        int size = 1 << (axisBits * 3);
        if (section.bitsPerEntry() == 0) {
            Arrays.fill(target, offset, offset + size, (byte) id);
            return true;
        }
        var previous = current;
        int previousId = id;
        int axisMask = (1 << axisBits) - 1, planeBits = 2 * axisBits;
        target[offset] = (byte) id;
        for (int i = 1; i < size; i++) {
            var biome = section.get(i & axisMask, i >> planeBits, (i >> axisBits) & axisMask);
            if (biome != current) {
                int nextId = biome == previous ? previousId : model.biome(biome);
                if (nextId < 0) return false;
                previous = current;
                previousId = id;
                current = biome;
                id = nextId;
            }
            target[offset + i] = (byte) id;
        }
        return true;
    }

    PackedTerrain generate(ProtoChunk chunk, Beardifier beard, CarvingMask carving) {
        var input = capture(model, chunk, beard, carving);
        return input == null ? null : generate(input);
    }

    PackedTerrain generate(Input input) {
        submit(0, List.of(input));
        awaitOrThrow();
        return result(0, 0);
    }

    void submit(int slot, List<Input> inputs) {
        int n = inputs.size();
        if (n == 0 || n > capacity) throw new IllegalArgumentException("Invalid Vulkan terrain batch size: " + n);
        var meta = start(slot, 0, 0, n, 2);
        var quarts = pipeline.upload(slot, QUARTS);
        var zoomed = pipeline.upload(slot, ZOOMED);
        meta.asSlice(0, n * 4L).fill((byte) 0);
        int payload = 5 * n;
        int i = 0;
        for (Input input : inputs) {
            meta.setAtIndex(WORD, 3L * n + i, input.x);
            meta.setAtIndex(WORD, 4L * n + i, input.z);

            int beardOffset = 0, maskOffset = 0;
            if (input.beard != null && input.beard.length != 0) {
                beardOffset = payload;
                MemorySegment.copy(input.beard, 0, meta, FLOAT, payload * 4L, model.blocks);
                payload += model.blocks;
            }
            if (input.mask != null && input.mask.length != 0) {
                maskOffset = payload;
                int maskWords = model.blocks / Integer.SIZE;
                MemorySegment.copy(input.mask, 0, meta, WORD, payload * 4L, maskWords);
                payload += maskWords;
            }
            meta.setAtIndex(WORD, n + i, beardOffset);
            meta.setAtIndex(WORD, 2L * n + i, maskOffset);
            MemorySegment.copy(input.quarts, 0, quarts, ValueLayout.JAVA_BYTE, (long) i * model.quarts, model.quarts);
            MemorySegment.copy(input.biomes, 0, zoomed, ValueLayout.JAVA_BYTE, (long) i * model.blocks, model.blocks);
            i++;
        }

        transfers[DEBUG] = payload * 4;
        transfers[QUARTS] = n * model.quarts;
        transfers[ZOOMED] = n * model.blocks;
        for (int stage = 0; stage < terrainWork.length; stage++) groups[stage] = ceilGroups(n * terrainWork[stage]);
        groups[13] = n * (model.height / 16);
        reads[DEBUG] = n * 4;
        reads[RESULT] = n * model.packedBytes;
        dispatch(slot);
        slots[slot].chunks = n;
    }

    void dispatchBatch(int slot, List<GpuSnapshot> inputs, boolean bulk) {
        int n = inputs.size();
        var kind = inputs.getFirst().kind;
        int mode = switch (kind) {
            case NOISE -> 3;
            case ZOOM -> 4;
            case TERRAIN -> GpuStatus.check() ? 6 : 5;
        };
        boolean rectangles = bulk && kind == GpuSnapshot.Kind.TERRAIN;
        var meta = start(slot, rectangles ? 1 : 0, 0, n, mode);
        meta.asSlice(0, n * 2L * Integer.BYTES).fill((byte) 0);
        int payload = (kind == GpuSnapshot.Kind.TERRAIN ? 6 : 5) * n;
        grid.count = grid.points = 0;
        if (rectangles) payload = grid.write(meta, inputs);
        for (int i = 0; i < n; i++) {
            var input = inputs.get(i);
            meta.setAtIndex(WORD, 3L * n + i, input.x);
            meta.setAtIndex(WORD, 4L * n + i, input.z);
            if (input.regional != null) {
                for (int col = 0; col < 16; col++) meta.setAtIndex(WORD, payload++, input.regional.root(col));
            } else if (kind == GpuSnapshot.Kind.ZOOM) {
                int bytes = input.border.length;
                MemorySegment.copy(input.border, 0, pipeline.upload(slot, QUARTS), ValueLayout.JAVA_BYTE, (long) i * bytes, bytes);
            } else if (kind == GpuSnapshot.Kind.TERRAIN) {
                meta.setAtIndex(WORD, 5L * n + i, payload);
                payload = input.uploadPalettes(meta, payload);
                if (input.beard != null) {
                    meta.setAtIndex(WORD, n + i, payload);
                    MemorySegment.copy(input.beard.asArrayUnsafe(), 0, meta, FLOAT, payload * 4L, model.blocks);
                    payload += model.blocks;
                }
                int maskOffset = 0;
                if (input.mask != null) {
                    maskOffset = payload;
                    meta.setAtIndex(WORD, payload++, input.maskBottom);
                    meta.setAtIndex(WORD, payload++, input.maskHeight);
                    int bytes = model.blocks / 8;
                    long copied = input.mask.length * 8L;
                    MemorySegment.copy(input.mask, 0, meta, ValueLayout.JAVA_LONG_UNALIGNED, payload * 4L, input.mask.length);
                    meta.asSlice(payload * 4L + copied, bytes - copied).fill((byte) 0);
                    payload += bytes / 4;
                }
                meta.setAtIndex(WORD, 2L * n + i, maskOffset);
            }
        }
        transfers[DEBUG] = payload * Integer.BYTES;
        if (kind == GpuSnapshot.Kind.NOISE) {
            groups[0] = ceilGroups(n * 16);
            groups[1] = ceilGroups(n * model.quarts / 8);
            if (model.regional != null) {
                reads[DEBUG] = 2 * n * Integer.BYTES;
                reads[RESULT] = n * model.quarts * RegionalClimate.STRIDE * Integer.BYTES;
            } else {
                groups[2] = ceilGroups(n);
                reads[DEBUG] = 14 * n * Integer.BYTES;
                reads[QUARTS] = n * model.quarts;
            }
        } else {
            if (kind == GpuSnapshot.Kind.ZOOM) transfers[QUARTS] = n * inputs.getFirst().border.length;
            else for (int s = 0; s < terrainWork.length; s++) groups[s] = ceilGroups(n * terrainWork[s]);
            groups[3] = ceilGroups(n * model.blocks);
            if (rectangles) groups[7] = grid.groups;
            groups[13] = n * (model.height / 16);
            reads[DEBUG] = n * Integer.BYTES;
            reads[RESULT] = n * inputs.getFirst().result.length;
        }
        dispatch(slot);
        slots[slot].chunks = n;
    }

    boolean readBatch(int slot, int index, GpuSnapshot input) {
        var flags = pipeline.download(slot, DEBUG);
        boolean noise = input.kind == GpuSnapshot.Kind.NOISE;
        int n = slots[slot].chunks;
        if (flags.getAtIndex(WORD, (noise ? n : 0) + index) != 0) return false;
        if (input.regional != null) {
            int[] data = input.regional.data;
            MemorySegment.copy(pipeline.download(slot, RESULT), WORD, (long) index * data.length * Integer.BYTES, data, 0, data.length);
            return true;
        }
        if (noise) {
            input.lastLeaf = flags.getAtIndex(WORD, index);
            MemorySegment.copy(flags, WORD, (5L * n + 9L * index) * Integer.BYTES, input.first, 0, 9);
        }
        int bytes = input.result.length;
        MemorySegment.copy(pipeline.download(slot, noise ? QUARTS : RESULT), ValueLayout.JAVA_BYTE,
                (long) index * bytes, input.result, 0, bytes);
        return true;
    }

    boolean await(int slot, long timeoutNs) {
        return slots[slot].ready = pipeline.await(slot, timeoutNs);
    }

    private void awaitOrThrow() {
        if (!await(0, FENCE_TIMEOUT_NS)) throw new IllegalStateException("Vulkan terrain fence timeout");
    }

    byte[] readback(int slot, int index) {
        var flags = pipeline.download(slot, DEBUG);
        Slot state = slots[slot];
        if (!state.ready) throw new IllegalStateException("Vulkan terrain result requires a completed fence");
        Objects.checkIndex(index, state.chunks);
        if (flags.getAtIndex(WORD, index) != 0) return null;
        return pipeline.download(slot, RESULT).asSlice((long) index * model.packedBytes, model.packedBytes)
                .toArray(ValueLayout.JAVA_BYTE);
    }

    PackedTerrain result(int slot, int index) {
        var bytes = readback(slot, index);
        return bytes == null ? null : new PackedTerrain(ByteBuffer.wrap(bytes), model.palette, model.biomes,
                model.minY, model.height);
    }

    private static int ceilGroups(int n) { return (n + 127) / 128; }

    @Override public void close() { device.close(); }
}
