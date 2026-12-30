package io.github.furrymileon.overclocked.gpu;

import net.minecraft.core.Holder;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/** A worker exclusively owns this storage until offer; the owner hands it back after the fence. */
final class GpuSnapshot {
    enum Kind { NOISE, ZOOM, TERRAIN }
    static final int MAX_PALETTE_WORDS = 2 + 128 + 2 * ((4096 + 8) / 9);
    final Kind kind;
    final byte[] result;
    final byte[] border;
    final int[] first;
    final RegionalClimate.Batch regional;
    private int[] palettes;
    int paletteWords;
    int x, z, lastLeaf, maskBottom, maskHeight;
    long[] mask;
    DensityBuffer beard;

    GpuSnapshot(Kind kind, TerrainModel model) {
        this.kind = kind;
        regional = kind == Kind.NOISE && model.regional != null ? new RegionalClimate.Batch(model) : null;
        result = regional == null ? new byte[switch (kind) {
            case NOISE -> model.quarts;
            case ZOOM -> PackedTerrain.zoomBytes(model.height);
            case TERRAIN -> PackedTerrain.terrainBytes(model.height, GpuStatus.check());
        }] : null;
        first = kind == Kind.NOISE && regional == null ? new int[9] : null;
        border = kind == Kind.ZOOM ? new byte[borderBytes(model.height)] : null;
        if (kind == Kind.TERRAIN) palettes = new int[1024];
    }

    static int borderBytes(int height) { return 36 * (height / 4 + 2); }

    // Use the game's resolver: the halo can include previously saved chunks with no noise data.
    boolean border(TerrainModel model, NoiseBiomeResolver resolver) {
        int i = 0;
        for (int dx = -1; dx <= 4; dx++) {
            for (int dz = -1; dz <= 4; dz++) {
                for (int y = (model.minY >> 2) - 1; y <= (model.minY + model.height) >> 2; y++) {
                    int id = model.biome(resolver.getNoiseBiome(x * 4 + dx, y, z * 4 + dz));
                    if (id < 0) return false;
                    border[i++] = (byte) id;
                }
            }
        }
        return true;
    }

    boolean capture(TerrainModel model, ProtoChunk chunk, Beardifier source, CarvingMask carving) {
        if (model.needsEmptyBeard && source != Beardifier.EMPTY) return false;
        // Copy each local palette once and transfer its bit storage unchanged. Do not assume
        // that our zoom produced it, or that it hasn't been replaced since publication.
        int sections = model.height / 16, next = sections;
        for (int sy = 0; sy < sections; sy++) {
            var biomes = chunk.getSection(sy).getBiomes();
            if (biomes.getClass() != PalettedContainer.class) return false;
            var data = ((PalettedContainer<Holder<Biome>>) biomes).data;
            var storage = data.storage();
            int width = storage.getBits(), count = data.palette().getSize();
            if (width > 7 || count < 1 || count > 1 << width || storage.getSize() != 4096
                    || (width > 0 && storage.getClass() != SimpleBitStorage.class)) return false;
            long[] raw = storage.getRaw();
            int end = next + 1 + count + 2 * raw.length;
            if (end > palettes.length) palettes = Arrays.copyOf(palettes, Math.max(end, palettes.length * 2));
            palettes[sy] = next;
            palettes[next++] = count | (width << 16);
            for (int id = 0; id < count; id++) {
                int value = model.biome(data.palette().valueFor(id));
                if (value < 0) return false;
                palettes[next++] = value;
            }
            if (raw.length != 0) MemorySegment.copy(raw, 0, MemorySegment.ofArray(palettes),
                    ValueLayout.JAVA_LONG_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN), next * 4L, raw.length);
            next = end;
        }
        paletteWords = next;
        if (carving != null && !carving.isEmpty()) {
            maskBottom = carving.minY();
            maskHeight = carving.maxY() - maskBottom + 1;
            if (carving.getClass() != CarvingMask.class || maskHeight < 1 || maskHeight > model.height) return false;
            mask = carving.mask.toLongArray();
            if (mask.length > model.blocks / 64) return false;
        }
        if (source != Beardifier.EMPTY) {
            beard.fill(0);
            source.sampleVolume(SamplerContext.EMPTY_UNCACHED, beard,
                    new DensityVolume(16, model.height, 16, 16 * x, model.minY, 16 * z));
        }
        return true;
    }

    int uploadPalettes(MemorySegment meta, int offset) {
        MemorySegment.copy(palettes, 0, meta, ValueLayout.JAVA_INT, offset * 4L, paletteWords);
        return offset + paletteWords;
    }

    boolean canPublishNoise(TerrainModel model) {
        if (!model.tree.valid(lastLeaf) || !model.tree.valid(first[6])) throw new IllegalArgumentException("invalid climate leaf");
        for (byte id : result) if (Byte.toUnsignedInt(id) >= model.biomes.size()) throw new IllegalArgumentException("invalid noise biome");
        return model.tree.acceptsFirst(first, model.seed);
    }

    ByteBuffer bytes() { return ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN); }
}
