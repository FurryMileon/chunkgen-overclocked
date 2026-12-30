package mccuda.oracle;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.IdMapper;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.tags.TagLoader;
import net.minecraft.util.context.ContextMap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.*;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.*;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.*;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.synth.NormalNoise;

// Vanilla oracle, adapted from minecraft-terrain-cuda (LICENSE.bonquifo).
public final class Main {
    static final String MC_VERSION = "26.4.1";
    static final int MIN = -64, HEIGHT = 384, BLOCKS = 256 * HEIGHT;
    static final int STRIDE = 1536 + BLOCKS * 7 + 1024 + BLOCKS / 8;

    static final class Vanilla {
        final HolderLookup.Provider lookup = VanillaRegistries.createWorldLookup();
        final HolderGetter<NormalNoise> noises = lookup.lookupOrThrow(Registries.NOISE);
        final NoiseGeneratorSettings overworld = lookup.lookupOrThrow(Registries.NOISE_SETTINGS)
                .getOrThrow(NoiseGeneratorSettings.OVERWORLD).value();
    }

    static Method method(Class<?> type, String name, Class<?>... args) throws Exception {
        Method m = type.getDeclaredMethod(name, args);
        m.setAccessible(true);
        return m;
    }

    static Field field(Class<?> type, String name) throws Exception {
        Field f = type.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static void loadTags() throws Exception {
        var vanilla = ServerPacksSource.createVanillaPackSource().fullResources();
        try (var packs = new MultiPackResourceManager(PackType.SERVER_DATA, List.of(vanilla))) {
            var registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
            TagLoader.loadTagsForExistingRegistries(packs, registries).forEach(tags -> tags.apply());
        }
        if (!Heightmap.Types.OCEAN_FLOOR_WG.isOpaque().test(Blocks.STONE.defaultBlockState())) {
            throw new IllegalStateException("missing block tags");
        }
    }

    @SuppressWarnings("unchecked")
    private static void writeNode(Object node, TerrainModel model, ByteBuffer dst) throws Exception {
        var type = node.getClass();
        var bounds = (Climate.Parameter[])field(type.getSuperclass(), "parameterSpace").get(node);
        if (bounds.length != 7) throw new IllegalStateException("unexpected climate axes");
        for (var p : bounds) dst.putInt(Math.toIntExact(p.min()));
        for (var p : bounds) dst.putInt(Math.toIntExact(p.max()));
        int end = dst.position();
        dst.putInt(0);
        if (type.getSimpleName().equals("Leaf")) {
            dst.putInt(model.biomeIndex((Holder<Biome>)field(type, "value").get(node)));
        } else {
            dst.putInt(-1);
            for (Object child : (Object[])field(type, "children").get(node)) writeNode(child, model, dst);
        }
        dst.putInt(end, dst.position() / 64);
    }

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        if (!SharedConstants.getCurrentVersion().name().equals(MC_VERSION)) throw new IllegalStateException("wrong server jar");
        loadTags();
        var v = new Vanilla();
        var model = new TerrainModel(v);
        model.export(Path.of("./terrain.json"));
        new IrExporter(v, model).export(Path.of("./ir.json"));
        long motionMask = 0;
        if (model.palette.size() > 64) throw new IllegalStateException("palette too large");
        for (int i = 0; i < model.palette.size(); i++) {
            if (Heightmap.Types.OCEAN_FLOOR_WG.isOpaque().test(model.palette.get(i))) motionMask |= 1L << i;
        }
        Files.writeString(Path.of("motion.bits"), Long.toHexString(motionMask));
        Object params = method(MultiNoiseBiomeSource.class, "parameters").invoke(model.biomeSource);
        Object tree = field(Climate.ParameterList.class, "index").get(params);
        var nodes = ByteBuffer.allocate(16384 * 64).order(ByteOrder.LITTLE_ENDIAN);
        writeNode(field(tree.getClass(), "root").get(tree), model, nodes);
        Files.write(Path.of("tree.bin"), Arrays.copyOf(nodes.array(), nodes.position()));
        if (args.length == 0) return;
        var registry = v.lookup.lookupOrThrow(Registries.BIOME);
        var ids = new IdMapper<Holder<Biome>>();
        registry.listElements().forEach(ids::add);
        var factory = new PalettedContainerFactory(Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY),
                Blocks.AIR.defaultBlockState(), null, registry.getOrThrow(Biomes.PLAINS),
                Strategy.createForNoiseBiomes(ids), null, Strategy.createForBiomes(ids), null);
        var level = LevelHeightAccessor.create(MIN, HEIGHT);
        Method noise = method(ChunkGenerator.class, "doCreateNoiseBiomes", Blender.class, RandomState.class, ProtoChunk.class, PalettedContainerFactory.class);
        Method chunk = method(NoiseBasedChunkGenerator.class, "createNoiseChunk", RandomState.class, DensityVolume.class, ContextMap.class);
        Field density = field(NoiseChunk.class, "densityBuffer");
        ThreadLocal<?> last = (ThreadLocal<?>) field(tree.getClass(), "lastResult").get(tree);
        var context = ContextMap.builder().set(Beardifier.CONTEXT_KEY, Beardifier.EMPTY).build();
        int[] palette = new int[Block.BLOCK_STATE_REGISTRY.size()];
        Arrays.fill(palette, -1);
        for (int i = 0; i < model.palette.size(); i++) palette[Block.getId(model.palette.get(i))] = i;
        for (String spec : args) {
            String[] p = spec.split(",");
            long seed = Long.parseLong(p[0]);
            int x0 = Integer.parseInt(p[1]), z0 = Integer.parseInt(p[2]);
            int w = Integer.parseInt(p[3]), h = Integer.parseInt(p[4]);
            var rs = RandomState.createForGenerator(v.noises, seed, model.generator, level);
            var border = new ProtoChunk[(w + 2) * (h + 2)];
            IntStream.range(0, border.length).parallel().forEach(i -> {
                var pos = new ChunkPos(x0 - 1 + i % (w + 2), z0 - 1 + i / (w + 2));
                var c = new ProtoChunk(pos, UpgradeData.EMPTY, level, factory, null);
                last.remove();
                try {
                    noise.invoke(model.generator, Blender.empty(), rs, c, factory);
                } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
                c.setPersistedStatus(ChunkStatus.NOISE_BIOMES);
                border[i] = c;
            });
            NoiseBiomeResolver adjacent = (x, y, z) -> border[((z >> 2) - z0 + 1) * (w + 2) + (x >> 2) - x0 + 1].getNoiseBiomeChunk().getNoiseBiome(x, y, z);
            try (var file = FileChannel.open(Path.of(spec + ".bin"), StandardOpenOption.WRITE, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)) {
                IntStream.range(0, w*h).parallel().forEach(i -> {
                    int cx = i % w, cz = i / w;
                    var c = border[(cz + 1) * (w + 2) + cx + 1];
                    int bx = c.getPos().getMinBlockX(), bz = c.getPos().getMinBlockZ();
                    c.fillBiomes(new CachedChunkBiomeResolver(c, adjacent, BiomeManager.obfuscateSeed(seed)));
                    c.setPersistedStatus(ChunkStatus.BIOMES);
                    var possible = c.collectBiomesInPalette(new HashSet<>());
                    var buf = ByteBuffer.allocate(STRIDE).order(ByteOrder.LITTLE_ENDIAN);
                    for (int q = 0; q < 1536; q++) buf.put((byte) model.biomeIndex(adjacent.getNoiseBiome((bx >> 2) + (q & 3), (MIN >> 2) + (q >> 4), (bz >> 2) + ((q >> 2) & 3))));
                    var vol = new DensityVolume(16, HEIGHT, 16, bx, MIN, bz);
                    try (var nc = (NoiseChunk) chunk.invoke(model.generator, rs, vol, context)) {
                        var d = (DensityBuffer) density.get(nc);
                        int base = buf.position();
                        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                            var column = nc.prepareColumn(x, z);
                            for (int y = 0; y < HEIGHT; y++) {
                                int index = y * 256 + z * 16 + x;
                                buf.putFloat(base + 4 * index, d.get(vol.indexUnchecked(x, y, z)));
                                var state = column.getBlockForIndex(y);
                                buf.put(base + 4 * BLOCKS + index, (byte)(state == NoiseColumn.SOLID ? 1 : palette[Block.getId(state)]));
                                buf.put(base + 5 * BLOCKS + index, (byte)model.biomeIndex(c.getBiome(bx + x, MIN + y, bz + z)));
                            }
                        }
                        buf.position(base + 6 * BLOCKS);
                        new ChunkTerrainBuilder(rs, nc.cachingSamplers(), nc.volumeWithBlocks(), model.materialRule(), c, possible)
                                .fillChunk(c, nc, new CarvingMask(MIN, MIN + HEIGHT - 1));
                        for (var section : c.getSections()) for (int j = 0; j < 4096; j++) {
                            var state = section.getBlockState(j & 15, j >> 8, j >> 4 & 15);
                            int id = palette[Block.getId(state)];
                            if (id < 0) throw new IllegalStateException(state.toString());
                            buf.put((byte)id);
                        }
                        var maps = Set.of(Heightmap.Types.WORLD_SURFACE_WG, Heightmap.Types.OCEAN_FLOOR_WG);
                        Heightmap.primeHeightmaps(c, maps);
                        for (var type : new Heightmap.Types[]{Heightmap.Types.WORLD_SURFACE_WG, Heightmap.Types.OCEAN_FLOOR_WG}) {
                            var hm = c.getHeightmap(type);
                            for (int j = 0; j < 256; j++) buf.putShort((short)hm.getFirstAvailable(j & 15, j >> 4));
                        }
                        int off = buf.position();
                        for (var section : c.getPostProcessing()) {
                            if (section != null) for (short s : section) {
                                int bit = (s & 15) | ((s >> 8 & 15) << 4) | ((s >> 4 & 15) << 8);
                                int b = off + (bit >> 3);
                                buf.put(b, (byte)(buf.get(b) | (1 << (bit & 7))));
                            }
                            off += 512;
                        }
                        buf.rewind();
                        while (buf.hasRemaining()) file.write(buf, (long)i * STRIDE + buf.position());
                    } catch (Exception e) { throw new IllegalStateException(e); }
                });
            }
            System.out.println("captured " + spec);
        }
    }
}
