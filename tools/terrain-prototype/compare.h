#pragma once
#include <algorithm>
#include <bit>
#include <cinttypes>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <limits>

struct Comparison {
private:
    static constexpr int Columns = 256, SectionBlocks = 16 * Columns;
    static constexpr int QuartWords = Quarts / 4, SectionStart = QuartWords + Columns;
    static constexpr int BiomeStart = 960, MarkStart = 2096, SectionWords = MarkStart + SectionBlocks / 32;
    static constexpr int PaletteEntries = 128, DataStart = 130;
    static constexpr uint64_t InvalidId = UINT64_MAX;
    static_assert(Blocks % SectionBlocks == 0 && SectionStart + Blocks / SectionBlocks * SectionWords == Words);

    struct Chunk {
        int x, z;
        std::size_t number;
        bool bad = false;
    };

    enum class Format { Id, Density, Height, Packing };

    struct Tally {
        std::size_t count = 0, affectedChunks = 0, lastChunk = 0;
        int x = 0, z = 0, index = 0, section = -1;
        uint64_t actual = 0, expected = 0;
        const char* reason = nullptr;

        void add(Chunk& chunk, int i, uint64_t got, uint64_t want, std::size_t amount = 1,
                 const char* why = nullptr, int sy = -1) {
            if (count == 0) {
                x = chunk.x;
                z = chunk.z;
                index = i;
                section = sy;
                actual = got;
                expected = want;
                reason = why;
            }
            count += amount;
            if (lastChunk != chunk.number) {
                lastChunk = chunk.number;
                ++affectedChunks;
            }
            chunk.bad = true;
        }

        void print(const char* name, Format format = Format::Id) const {
            std::printf("%s=%zu affected_chunks=%zu", name, count, affectedChunks);
            if (count != 0) {
                std::printf(" first chunk=(%d,%d)", x, z);
                if (format == Format::Packing) {
                    std::printf(" section=%d %s index=%d actual=0x%" PRIx64 " expected=0x%" PRIx64,
                                section, reason, index, actual, expected);
                } else {
                    std::printf(" index=%d", index);
                    if (format == Format::Density) {
                        auto got = static_cast<uint32_t>(actual), want = static_cast<uint32_t>(expected);
                        constexpr int digits = std::numeric_limits<float>::max_digits10;
                        std::printf(" gpu=0x%08" PRIx32 " (%.*g) oracle=0x%08" PRIx32 " (%.*g)",
                                    got, digits, double(std::bit_cast<float>(got)),
                                    want, digits, double(std::bit_cast<float>(want)));
                    } else if (format == Format::Height) {
                        std::printf(" gpu=%d oracle=%d", int(static_cast<int16_t>(actual)),
                                    int(static_cast<int16_t>(expected)));
                    } else if (actual == InvalidId) {
                        std::printf(" gpu=undecodable oracle=%" PRIu64, expected);
                    } else {
                        std::printf(" gpu=%" PRIu64 " oracle=%" PRIu64, actual, expected);
                    }
                }
            }
            std::putchar('\n');
        }
    };

    std::size_t chunks = 0, badChunks = 0;
    Tally quartsDiff, densityDiff, aquiferDiff, biomesDiff, blocksDiff, surfaceDiff, oceanDiff, marksDiff;
    Tally blockPacking, biomePacking;

    static uint32_t read32(const uint8_t* p) {
        if constexpr (std::endian::native == std::endian::little) {
            uint32_t word;
            std::memcpy(&word, p, sizeof word);
            return word;
        } else {
            return uint32_t(p[0]) | (uint32_t(p[1]) << 8) | (uint32_t(p[2]) << 16) | (uint32_t(p[3]) << 24);
        }
    }

    static uint32_t read16(const uint8_t* p) {
        return uint32_t(p[0]) | (uint32_t(p[1]) << 8);
    }

    static void compareBytes(Chunk& chunk, Tally& diff, int i, uint32_t got, const uint8_t* want) {
        if (got == read32(want)) return;
        for (int j = 0; j < 4; ++j, got >>= 8) {
            if ((got & 255u) != want[j]) diff.add(chunk, i + j, got & 255u, want[j]);
        }
    }

    static void comparePalette(Chunk& chunk, int sy, const uint32_t* words, const uint8_t* oracle,
                               int slots, unsigned minWidth, Tally& diff, Tally& packing) {
        const int start = sy * SectionBlocks;
        const unsigned count = words[0] & 65535u, width = words[0] >> 16;
        const auto error = [&](const char* reason, int index, uint64_t got, uint64_t want) {
            packing.add(chunk, index, got, want, 1, reason, sy);
        };
        const bool validCount = count > 0 && count <= PaletteEntries;
        constexpr unsigned MaxWidth = std::bit_width(unsigned(PaletteEntries - 1));
        if (validCount) {
            const unsigned expectedWidth = count == 1 ? 0 : std::max(minWidth, unsigned(std::bit_width(count - 1)));
            if (width != expectedWidth) error("width", 0, width, expectedWidth);
            for (unsigned i = 0; i < count; ++i) {
                const uint32_t id = words[i + 1];
                if (id >= PaletteEntries) error("palette_id", i, id, PaletteEntries - 1);
                if (i > 0 && id <= words[i]) error("palette_order", i, id, uint64_t(words[i]) + 1);
            }
        } else {
            error("palette_count", 0, count, count == 0 ? 1 : PaletteEntries);
            if (width > MaxWidth) error("width", 0, width, MaxWidth);
        }

        const int perWord = width > 0 && width <= MaxWidth ? 64 / int(width) : 0;
        const int dataWords = perWord ? 2 * ((SectionBlocks + perWord - 1) / perWord) : 0;
        if (dataWords > slots - DataStart) error("data_words", 0, dataWords, slots - DataStart);
        if (!validCount || width > MaxWidth || dataWords > slots - DataStart) {
            diff.add(chunk, start, InvalidId, oracle[0], SectionBlocks);
            return;
        }

        if (width == 0) {
            const uint32_t id = words[1];
            if (id >= PaletteEntries) {
                diff.add(chunk, start, InvalidId, oracle[0], SectionBlocks);
            } else {
                const uint32_t repeated = id * 0x01010101u;
                for (int i = 0; i < SectionBlocks; i += 4) compareBytes(chunk, diff, start + i, repeated, oracle + i);
            }
            for (unsigned i = 1; i < count; ++i) error("unused_palette_index", i, 0, 1);
            return;
        }

        bool used[PaletteEntries]{};
        const uint32_t mask = (1u << width) - 1;
        const uint32_t* data = words + DataStart;
        // Slots outside the written data words are not initialized by the pack shader.
        for (int i = 0; i < SectionBlocks; data += 2) {
            const int first = i, end = std::min(i + perWord, SectionBlocks);
            uint64_t bits = uint64_t(data[0]) | (uint64_t(data[1]) << 32);
            for (; i < end; ++i, bits >>= width) {
                const unsigned index = static_cast<unsigned>(bits) & mask;
                if (index >= count) {
                    error("palette_index", i, index, count - 1);
                    diff.add(chunk, start + i, InvalidId, oracle[i]);
                } else {
                    used[index] = true;
                    const uint32_t id = words[index + 1];
                    if (id != oracle[i] || id >= PaletteEntries) {
                        diff.add(chunk, start + i, id < PaletteEntries ? id : InvalidId, oracle[i]);
                    }
                }
            }
            if (bits != 0) error("padding", first, bits, 0);
        }
        for (unsigned i = 0; i < count; ++i) if (!used[i]) error("unused_palette_index", i, 0, 1);
    }

public:
    static constexpr std::size_t Stride = Quarts + std::size_t(Blocks) * 7 + Columns * 4 + Blocks / 8;

    void add(const uint32_t* packed, const uint32_t* density, const uint32_t* aquifer,
             const uint8_t* oracle, int cx, int cz) {
        Chunk chunk{cx, cz, ++chunks};
        const uint8_t* oracleDensity = oracle + Quarts;
        const uint8_t* oracleAquifer = oracleDensity + 4 * Blocks;
        const uint8_t* oracleBiomes = oracleAquifer + Blocks;
        const uint8_t* oracleBlocks = oracleBiomes + Blocks;
        const uint8_t* oracleSurface = oracleBlocks + Blocks;
        const uint8_t* oracleOcean = oracleSurface + 2 * Columns;
        const uint8_t* oracleMarks = oracleOcean + 2 * Columns;

        for (int i = 0; i < QuartWords; ++i) compareBytes(chunk, quartsDiff, 4 * i, packed[i], oracle + 4 * i);
        if (std::endian::native != std::endian::little || std::memcmp(density, oracleDensity, 4 * Blocks) != 0) {
            for (int i = 0; i < Blocks; ++i) {
                const uint32_t expected = read32(oracleDensity + 4 * i);
                if (density[i] != expected) densityDiff.add(chunk, i, density[i], expected);
            }
        }
        for (int i = 0; i < Blocks; ++i) {
            if (aquifer[i] != oracleAquifer[i]) aquiferDiff.add(chunk, i, aquifer[i], oracleAquifer[i]);
        }
        for (int i = 0; i < Columns; ++i) {
            const uint32_t word = packed[QuartWords + i];
            const uint32_t surface = word & 65535u, ocean = word >> 16;
            const uint32_t wantSurface = read16(oracleSurface + 2 * i), wantOcean = read16(oracleOcean + 2 * i);
            if (surface != wantSurface) surfaceDiff.add(chunk, i, surface, wantSurface);
            if (ocean != wantOcean) oceanDiff.add(chunk, i, ocean, wantOcean);
        }
        for (int sy = 0; sy < Blocks / SectionBlocks; ++sy) {
            const int start = sy * SectionBlocks;
            const uint32_t* section = packed + SectionStart + sy * SectionWords;
            comparePalette(chunk, sy, section, oracleBlocks + start, BiomeStart, 4, blocksDiff, blockPacking);
            comparePalette(chunk, sy, section + BiomeStart, oracleBiomes + start, MarkStart - BiomeStart, 1, biomesDiff, biomePacking);
            for (int i = 0; i < SectionBlocks / 32; ++i) {
                const uint32_t got = section[MarkStart + i], expected = read32(oracleMarks + start / 8 + 4 * i);
                const uint32_t changed = got ^ expected;
                if (changed != 0) {
                    const int bit = std::countr_zero(changed);
                    marksDiff.add(chunk, start + i * 32 + bit, (got >> bit) & 1u, (expected >> bit) & 1u, std::popcount(changed));
                }
            }
        }
        badChunks += chunk.bad;
    }

    bool report() const {
        std::printf("chunks=%zu matching_chunks=%zu mismatching_chunks=%zu\n", chunks, chunks - badChunks, badChunks);
        quartsDiff.print("quart_biome_mismatches");
        densityDiff.print("density_mismatches", Format::Density);
        aquiferDiff.print("aquifer_mismatches");
        biomesDiff.print("zoomed_biome_mismatches");
        blocksDiff.print("block_mismatches");
        surfaceDiff.print("surface_height_mismatches", Format::Height);
        oceanDiff.print("ocean_floor_height_mismatches", Format::Height);
        marksDiff.print("mark_mismatches");
        blockPacking.print("block_packing_errors", Format::Packing);
        biomePacking.print("biome_packing_errors", Format::Packing);
        return badChunks == 0;
    }
};
