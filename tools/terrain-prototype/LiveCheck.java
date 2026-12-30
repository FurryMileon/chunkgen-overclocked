package io.github.furrymileon.overclocked.gpu;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.IdMapper;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagLoader;
import net.minecraft.util.context.ContextMap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.CachedChunkBiomeResolver;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.NoiseBiomeChunk;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.ChunkTerrainBuilder;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.pools.JigsawJunction;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;

public final class LiveCheck {
    private static final String USAGE = """
            Usage: LiveCheck <vendor-id> <seed,x,z[,width[,depth]]> [<seed,x,z[,width[,depth]]> ...]
            Vendor ID is decimal or 0x-prefixed hex (0 selects automatically).
            x and z are chunk coordinates; width defaults to 1, depth to width.
            Each area is checked in vanilla Overworld, Nether, and End.
            """;
    private static final Set<Heightmap.Types> HEIGHTMAPS = Set.of(
            Heightmap.Types.WORLD_SURFACE_WG, Heightmap.Types.OCEAN_FLOOR_WG);

    private final List<Holder<Biome>> biomes;
    private final PalettedContainerFactory factory;
    private final Method createNoiseBiomes = method(ChunkGenerator.class, "doCreateNoiseBiomes",
            Blender.class, RandomState.class, ProtoChunk.class, PalettedContainerFactory.class);
    private final Method createNoiseChunk = method(NoiseBasedChunkGenerator.class, "createNoiseChunk",
            RandomState.class, DensityVolume.class, ContextMap.class);
    private final List<Field> counts = List.of(field(LevelChunkSection.class, "nonEmptyBlockCount"),
            field(LevelChunkSection.class, "fluidCount"), field(LevelChunkSection.class, "tickingBlockCount"),
            field(LevelChunkSection.class, "tickingFluidCount"));

    private LiveCheck(HolderLookup.Provider lookup) throws ReflectiveOperationException {
        var registry = lookup.lookupOrThrow(Registries.BIOME);
        biomes = registry.listElements().<Holder<Biome>>map(holder -> holder).toList();
        var ids = new IdMapper<Holder<Biome>>();
        biomes.forEach(ids::add);
        factory = new PalettedContainerFactory(Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY),
                Blocks.AIR.defaultBlockState(), null, registry.getOrThrow(Biomes.PLAINS),
                Strategy.createForNoiseBiomes(ids), null, Strategy.createForBiomes(ids), null);
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals("--help")) {
            System.out.print(USAGE);
            return;
        }
        if (args.length < 2) throw new IllegalArgumentException(USAGE);
        int vendor = Integer.decode(args[0]);
        var areas = new Area[args.length - 1];
        for (int i = 0; i < areas.length; i++) areas[i] = Area.parse(args[i + 1]);

        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        if (!SharedConstants.getCurrentVersion().name().equals("26.4.1")) {
            throw new IllegalStateException("LiveCheck requires the vanilla 26.4.1 server jar");
        }
        loadTags();
        var lookup = VanillaRegistries.createWorldLookup();
        var dimensions = WorldPresets.createNormalWorldDimensions(lookup);
        var check = new LiveCheck(lookup);
        for (var area : areas) {
            for (var dimension : List.of(LevelStem.OVERWORLD, LevelStem.NETHER, LevelStem.END)) {
                var generator = (NoiseBasedChunkGenerator) dimensions.get(dimension).orElseThrow().generator();
                var noiseSettings = generator.generatorSettings().value().noiseSettings();
                // Nether and End have a different stored height from their generator height.
                var level = LevelHeightAccessor.create(noiseSettings.minY(), noiseSettings.height());
                var state = RandomState.createForGenerator(lookup.lookupOrThrow(Registries.NOISE),
                        area.seed(), generator, level);
                check.run(vendor, dimension, area, generator, state, level);
            }
        }
    }

    private void run(int vendor, ResourceKey<LevelStem> dimension, Area area, NoiseBasedChunkGenerator generator,
                     RandomState state, LevelHeightAccessor level) throws Exception {
        String label = dimension.identifier() + " seed=" + area.seed();
        int stride = Math.addExact(area.width(), 2);
        var halo = new NoiseBiomeChunk[Math.multiplyExact(stride, Math.addExact(area.depth(), 2))];
        ThreadLocal<?> candidate = climateCandidate(generator);
        long zoomSeed = BiomeManager.obfuscateSeed(area.seed());
        int checked = 0;
        try (var gpu = new GpuHarness(vendor, generator, state, biomes, 4, 3)) {
            var snapshots = new ArrayList<Snapshot>();
            fillAndCheckHalo(gpu, generator, state, level, area, stride, label, candidate, halo);
            NoiseBiomeResolver adjacent = (x, y, z) -> halo[((z >> 2) - area.z() + 1) * stride
                    + (x >> 2) - area.x() + 1].getNoiseBiome(x, y, z);
            var empty = new CarvingMask(level.getMinY(), level.getMaxY());
            for (int z = 0; z < area.depth(); z++) {
                for (int x = 0; x < area.width(); x++) {
                    var pos = new ChunkPos(area.x() + x, area.z() + z);
                    var raw = halo[(z + 1) * stride + x + 1];
                    var plain = newChunk(pos, level);
                    var zoomed = new CachedChunkBiomeResolver(plain, adjacent, zoomSeed);
                    prepareBiomes(plain, raw, zoomed);
                    String where = label + " chunk=" + pos;
                    checkTerrain(where + " baseline", gpu, generator, state, plain, zoomed, Beardifier.EMPTY, empty);
                    if (snapshots.size() < 8) snapshots.add(snapshot(gpu, plain, Beardifier.EMPTY, empty));
                    checked++;
                    if (x == 0 && z == 0) {
                        var carving = carvingAroundSurface(plain);
                        var carved = newChunk(pos, level);
                        prepareBiomes(carved, raw, zoomed);
                        checkTerrain(where + " carved", gpu, generator, state, carved, zoomed, Beardifier.EMPTY, carving);
                        snapshots.add(snapshot(gpu, carved, Beardifier.EMPTY, carving));
                        checked++;
                        if (dimension.equals(LevelStem.OVERWORLD)) {
                            var structured = newChunk(pos, level);
                            prepareBiomes(structured, raw, zoomed);
                            var beard = structureBeard(plain);
                            checkTerrain(where + " structure and carving", gpu, generator, state, structured, zoomed, beard, carving);
                            snapshots.add(snapshot(gpu, structured, beard, carving));
                            checked++;
                        }
                    }
                }
            }
            checkFlights(gpu, snapshots, label);
        }
        System.out.printf("%s: %d terrain cases, two interleaved 3-slot passes, %s, base=(%d,%d) size=%dx%d%n", label, checked,
                candidate == null ? "CPU-only noise biomes" : halo.length + " raw-noise comparisons",
                area.x(), area.z(), area.width(), area.depth());
    }

    private record Snapshot(ProtoChunk expected, GpuHarness.Input input) {}

    private static Snapshot snapshot(GpuHarness gpu, ProtoChunk chunk, Beardifier beard, CarvingMask mask) {
        return new Snapshot(chunk, GpuHarness.capture(gpu.model, chunk, beard, mask));
    }

    private static void checkFlights(GpuHarness gpu, List<Snapshot> cases, String label) {
        for (int pass = 0; pass < 2; pass++) {
            int[][] batches = {{0, 1, 2, 3}, {3, 2, 1}, {4, 7}};
            for (int slot = 0; slot < batches.length; slot++) {
                var inputs = new ArrayList<GpuHarness.Input>();
                for (int i : batches[slot]) inputs.add(cases.get((i + pass) % cases.size()).input());
                gpu.submit(slot, inputs);
            }
            for (int slot = batches.length - 1; slot >= 0; slot--) {
                if (!gpu.await(slot, 2_000_000_000L)) throw failure(label, "batch timeout");
                for (int i = 0; i < batches[slot].length; i++) {
                    var chunk = cases.get((batches[slot][i] + pass) % cases.size()).expected();
                    var result = gpu.result(slot, i);
                    if (result == null || !result.matchesNoiseBiomes(chunk) || !result.matchesBiomes(chunk))
                        throw failure(label, "bad slot or palette " + slot + ":" + i);
                    String diff = result.difference(chunk);
                    if (diff != null) throw failure(label, "batch " + slot + ":" + i + " " + diff);
                }
            }
        }
    }

    private void fillAndCheckHalo(GpuHarness gpu, NoiseBasedChunkGenerator generator, RandomState state,
                                  LevelHeightAccessor level, Area area, int stride, String label,
                                  ThreadLocal<?> candidate, NoiseBiomeChunk[] halo) throws ReflectiveOperationException {
        var cpuCandidates = candidate == null ? null : new Object[halo.length];
        // Both passes start cold, then carry their own candidate to the next chunk.
        if (candidate != null) candidate.remove();
        try {
            for (int i = 0; i < halo.length; i++) {
                var chunk = newChunk(area.haloPos(i, stride), level);
                createNoiseBiomes.invoke(generator, Blender.empty(), state, chunk, factory);
                halo[i] = chunk.getNoiseBiomeChunk();
                if (candidate != null) cpuCandidates[i] = candidate.get();
            }
            if (candidate != null) candidate.remove();
            for (int i = 0; i < halo.length; i++) {
                var pos = area.haloPos(i, stride);
                byte[] raw = gpu.noise(newChunk(pos, level));
                String where = label + " chunk=" + pos;
                if (candidate == null) {
                    if (raw != null) throw failure(where, "GPU noise should be unavailable for a non-multinoise source");
                } else {
                    if (raw == null) throw failure(where, "GPU noise returned null for a vanilla multinoise source");
                    compareNoise(where, raw, halo[i], pos, level);
                    if (cpuCandidates[i] == null || candidate.get() != cpuCandidates[i]) {
                        throw failure(where, "climate candidate differs after " + (i == 0 ? "cold" : "continuing") + " search");
                    }
                }
            }
        } finally {
            if (candidate != null) candidate.remove();
        }
    }

    private void compareNoise(String where, byte[] raw, NoiseBiomeChunk expected, ChunkPos pos,
                              LevelHeightAccessor level) {
        int length = (level.getHeight() >> 2) * 16;
        if (raw.length != length) throw failure(where, "GPU noise length: " + raw.length + ", expected " + length);
        int bx = pos.getMinBlockX() >> 2;
        int by = level.getMinY() >> 2;
        int bz = pos.getMinBlockZ() >> 2;
        for (int i = 0; i < length; i++) {
            int x = bx + (i & 3), y = by + (i >> 4), z = bz + ((i >> 2) & 3);
            var biome = expected.getNoiseBiome(x, y, z);
            int id = Byte.toUnsignedInt(raw[i]);
            if (id >= biomes.size() || !biome.equals(biomes.get(id))) {
                throw failure(where, "noise quart (" + x + ", " + y + ", " + z + "): CPU=" + biome
                        + ", GPU=" + (id < biomes.size() ? biomes.get(id) : "invalid ID " + id));
            }
        }
    }

    private void checkTerrain(String where, GpuHarness gpu, NoiseBasedChunkGenerator generator, RandomState state,
                              ProtoChunk expected, CachedChunkBiomeResolver zoomed, Beardifier beard,
                              CarvingMask carving) throws ReflectiveOperationException {
        var pos = expected.getPos();
        var input = newChunk(pos, expected);
        prepareBiomes(input, expected.getNoiseBiomeChunk(), zoomed);
        var packed = gpu.generate(input, beard, carving);
        if (packed == null) throw failure(where, "GPU terrain returned null for vanilla");
        if (!packed.matchesNoiseBiomes(expected)) throw failure(where, "packed noise biomes differ from CPU input");
        if (!packed.matchesBiomes(expected)) throw failure(where, "packed zoomed biomes differ from CPU input");

        var volume = new DensityVolume(16, expected.getHeight(), 16,
                pos.getMinBlockX(), expected.getMinY(), pos.getMinBlockZ());
        var context = ContextMap.builder().set(Beardifier.CONTEXT_KEY, beard).build();
        var materialRule = generator.generatorSettings().value().materialRule().value();
        var possible = expected.collectBiomesInPalette(new HashSet<>());
        try (var noise = (NoiseChunk) createNoiseChunk.invoke(generator, state, volume, context)) {
            new ChunkTerrainBuilder(state, noise.cachingSamplers(), noise.volumeWithBlocks(), materialRule,
                    expected, possible).fillChunk(expected, noise, carving);
        }
        Heightmap.primeHeightmaps(expected, HEIGHTMAPS);
        var difference = packed.difference(expected);
        if (difference != null) throw failure(where, "CPU terrain: " + difference);

        var installed = newChunk(pos, expected);
        packed.installNoiseBiomes(installed, factory);
        installed.setPersistedStatus(ChunkStatus.NOISE_BIOMES);
        packed.installBiomes(installed);
        installed.setPersistedStatus(ChunkStatus.BIOMES);
        packed.installTerrain(installed);
        if (!packed.matchesNoiseBiomes(installed)) throw failure(where, "installed noise biomes differ");
        if (!packed.matchesBiomes(installed)) throw failure(where, "installed zoomed biomes differ");
        difference = packed.difference(installed);
        if (difference != null) throw failure(where, "installed terrain: " + difference);
        for (int i = 0; i < expected.getSectionsCount(); i++) {
            for (var field : counts) {
                int cpu = field.getShort(expected.getSection(i));
                int actual = field.getShort(installed.getSection(i));
                if (cpu != actual) {
                    throw failure(where, "section " + (expected.getMinSectionY() + i) + ' ' + field.getName()
                            + ": CPU=" + cpu + ", installed=" + actual);
                }
            }
        }
    }

    private static CarvingMask carvingAroundSurface(ProtoChunk chunk) {
        int minY = chunk.getMinY();
        var mask = new CarvingMask(minY, chunk.getMaxY());
        var floor = chunk.getHeightmap(Heightmap.Types.OCEAN_FLOOR_WG);
        for (int x = 1; x < 16; x += 4) {
            for (int z = 0; z < 16; z += 3) {
                int top = floor.getFirstAvailable(x, z) - 1;
                for (int y = Math.max(minY, top - 13); y <= top; y++) mask.carve(x, y, z);
                mask.carve(x, minY, z);
            }
        }
        return mask;
    }

    private static Beardifier structureBeard(ProtoChunk chunk) {
        int x = chunk.getPos().getMinBlockX(), z = chunk.getPos().getMinBlockZ();
        int ground = chunk.getHeightmap(Heightmap.Types.OCEAN_FLOOR_WG).getFirstAvailable(8, 8);
        var box = new BoundingBox(x + 3, ground, z + 4, x + 12, ground + 5, z + 11);
        var rigid = new Beardifier.Rigid(box, TerrainAdjustment.BEARD_BOX, 1);
        var junction = new JigsawJunction(x + 13, ground + 2, z + 8, -1, StructureTemplatePool.Projection.RIGID);
        var affected = new BoundingBox(x + 3, ground, z + 4, x + 13, ground + 5, z + 11)
                .inflatedBy(2 * Beardifier.BEARD_KERNEL_RADIUS);
        return new Beardifier(List.of(rigid), List.of(junction), affected);
    }

    private ProtoChunk newChunk(ChunkPos pos, LevelHeightAccessor level) {
        return new ProtoChunk(pos, UpgradeData.EMPTY, level, factory, null);
    }

    private static void prepareBiomes(ProtoChunk chunk, NoiseBiomeChunk raw, CachedChunkBiomeResolver zoomed) {
        chunk.setNoiseBiomeChunk(raw);
        chunk.setPersistedStatus(ChunkStatus.NOISE_BIOMES);
        chunk.fillBiomes(zoomed);
        chunk.setPersistedStatus(ChunkStatus.BIOMES);
    }

    private static ThreadLocal<?> climateCandidate(NoiseBasedChunkGenerator generator) throws ReflectiveOperationException {
        if (!(generator.getBiomeSource() instanceof MultiNoiseBiomeSource source)) return null;
        Object parameters = method(MultiNoiseBiomeSource.class, "parameters").invoke(source);
        Object tree = field(Climate.ParameterList.class, "index").get(parameters);
        return (ThreadLocal<?>) field(tree.getClass(), "lastResult").get(tree);
    }

    private static void loadTags() throws Exception {
        var vanilla = ServerPacksSource.createVanillaPackSource().fullResources();
        try (var packs = new MultiPackResourceManager(PackType.SERVER_DATA, List.of(vanilla))) {
            var registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
            TagLoader.loadTagsForExistingRegistries(packs, registries).forEach(tags -> tags.apply());
        }
        if (!Blocks.BEDROCK.defaultBlockState().is(BlockTags.UNCARVABLE)
                || !Heightmap.Types.OCEAN_FLOOR_WG.isOpaque().test(Blocks.STONE.defaultBlockState())) {
            throw new IllegalStateException("missing vanilla block tags");
        }
    }

    private static Method method(Class<?> type, String name, Class<?>... arguments) throws NoSuchMethodException {
        var method = type.getDeclaredMethod(name, arguments);
        method.setAccessible(true);
        return method;
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        var field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static AssertionError failure(String where, String detail) {
        return new AssertionError(where + ": " + detail);
    }

    private record Area(long seed, int x, int z, int width, int depth) {
        static Area parse(String spec) {
            String[] fields = spec.split(",", -1);
            if (fields.length < 3 || fields.length > 5) throw new IllegalArgumentException(USAGE);
            int width = fields.length >= 4 ? Integer.parseInt(fields[3]) : 1;
            int depth = fields.length == 5 ? Integer.parseInt(fields[4]) : width;
            if (width < 1 || depth < 1) throw new IllegalArgumentException("area dimensions must be positive: " + spec);
            return new Area(Long.parseLong(fields[0]), Integer.parseInt(fields[1]), Integer.parseInt(fields[2]), width, depth);
        }

        ChunkPos haloPos(int index, int stride) {
            return new ChunkPos(x - 1 + index % stride, z - 1 + index / stride);
        }
    }
}
