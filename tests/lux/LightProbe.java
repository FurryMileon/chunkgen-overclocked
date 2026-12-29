package lighttest;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import ca.spottedleaf.starlight.common.light.StarLightLightingProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;

public final class LightProbe {
    private static final int X = -1700, Z = 2100;
    private static final BlockPos EDGE = new BlockPos(X * 16, 287, Z * 16);
    private static final CountDownLatch ENTERED = new CountDownLatch(1);
    private static final CountDownLatch RELEASE = new CountDownLatch(1);
    private static final Path START = Path.of("start");
    private static int stage;
    private static CompletableFuture<Void> settled;
    private static LevelChunk centre, diagonal;
    private static boolean centreUnloaded, diagonalUnloaded;

    public static void unloaded(LevelChunk chunk) {
        if (chunk == centre) centreUnloaded = true;
        if (chunk == diagonal) diagonalUnloaded = true;
    }

    private static void tickets(ServerChunkCache chunks, boolean add) {
        for (int x = X - 2; x <= X + 2; x++) {
            for (int z = Z - 2; z <= Z + 2; z++) {
                ChunkPos pos = new ChunkPos(x, z);
                if (add) chunks.addTicketWithRadius(TicketType.DRAGON, pos, 0);
                else chunks.removeTicketWithRadius(TicketType.DRAGON, pos, 0);
            }
        }
    }

    private static boolean loaded(ServerChunkCache chunks) {
        for (int x = X - 2; x <= X + 2; x++) {
            for (int z = Z - 2; z <= Z + 2; z++) {
                LevelChunk chunk = chunks.getChunkNow(x, z);
                if (chunk == null || !chunk.isLightCorrect()) return false;
            }
        }
        return true;
    }

    private static void decorate(ServerChunkCache chunks) {
        for (int x = X - 3; x <= X + 3; x++) {
            for (int z = Z - 3; z <= Z + 3; z++) {
                if (chunks.getChunk(x, z, ChunkStatus.FEATURES, true) == null) {
                    throw new AssertionError("Missing FEATURES at " + x + ", " + z);
                }
            }
        }
    }

    private static void inputs(ServerLevel world) throws IOException {
        var chunks = world.getChunkSource();
        var biomes = world.registryAccess().lookupOrThrow(Registries.BIOME);
        try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(Path.of("blocks"))))) {
            for (int cx = X - 2; cx <= X + 2; cx++) {
                for (int cz = Z - 2; cz <= Z + 2; cz++) {
                    for (var section : chunks.getChunkNow(cx, cz).getSections()) {
                        for (int i = 0; i < 4096; i++) {
                            out.writeInt(Block.getId(section.getBlockState(i & 15, i >>> 8, (i >>> 4) & 15)));
                            out.writeInt(biomes.getId(section.getBiome(i & 15, i >>> 8, (i >>> 4) & 15).value()));
                        }
                    }
                }
            }
        }
    }

    private static CompletableFuture<Void> fence(ServerChunkCache chunks) {
        CompletableFuture<?>[] work = new CompletableFuture<?>[25];
        int i = 0;
        for (int x = X - 2; x <= X + 2; x++) {
            for (int z = Z - 2; z <= Z + 2; z++) {
                work[i++] = chunks.getLightEngine().waitForPendingTasks(x, z);
            }
        }
        return CompletableFuture.allOf(work);
    }

    private static void snapshot(ServerLevel world, String name) throws IOException {
        var engine = world.getChunkSource().getLightEngine();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        try (var out = new BufferedOutputStream(Files.newOutputStream(Path.of(name)))) {
            for (LightLayer layer : LightLayer.values()) {
                var light = engine.getLayerListener(layer);
                for (int y = world.getMinY() - 16; y <= world.getMaxY() + 16; y++) {
                    for (int z = (Z - 1) * 16; z < (Z + 2) * 16; z++) {
                        for (int x = (X - 1) * 16; x < (X + 2) * 16; x++) {
                            out.write(light.getLightValue(pos.set(x, y, z)));
                        }
                    }
                }
            }
        }
        if (!name.equals("generated")) {
            var light = engine.getLayerListener(LightLayer.BLOCK);
            if (light.getLightValue(EDGE) != 15 || light.getLightValue(EDGE.offset(-1, 1, -1)) != 12) {
                throw new AssertionError("Light lost across a chunk and section corner: " + name);
            }
        }
    }

    private static void hold() {
        ENTERED.countDown();
        try {
            if (!RELEASE.await(30, TimeUnit.SECONDS)) throw new AssertionError("Worker not released");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }
    }

    public static void tick(MinecraftServer server) throws IOException {
        if (stage < 0 || (stage == 0 && !Files.exists(START))) return;
        ServerLevel world = server.overworld();
        ServerChunkCache chunks = world.getChunkSource();
        var engine = chunks.getLightEngine();
        switch (stage) {
            case 0 -> {
                decorate(chunks);
                tickets(chunks, true);
            }
            case 1, 5, 10 -> {
                if (!loaded(chunks)) return;
                settled = fence(chunks);
            }
            case 2 -> {
                if (!settled.isDone()) return;
                settled.join();
                inputs(world);
                snapshot(world, "generated");
                centre = chunks.getChunkNow(X, Z);
                diagonal = chunks.getChunkNow(X - 1, Z - 1);
                if (!world.setBlock(EDGE, Blocks.GLOWSTONE.defaultBlockState(), 18)) throw new AssertionError("No edit");
                world.setBlock(EDGE.offset(15, 12, 15), Blocks.TINTED_GLASS.defaultBlockState(), 18);
                settled = fence(chunks);
            }
            case 3 -> {
                if (!settled.isDone()) return;
                settled.join();
                snapshot(world, "edited");
                tickets(chunks, false);
            }
            case 4, 9 -> {
                if (!centreUnloaded || !diagonalUnloaded) return;
                if (chunks.getChunkForLighting(X, Z) != null || chunks.getChunkForLighting(X - 1, Z - 1) != null) return;
                centreUnloaded = diagonalUnloaded = false;
                tickets(chunks, true);
            }
            case 6 -> {
                if (!settled.isDone()) return;
                settled.join();
                if (centre == chunks.getChunkNow(X, Z) || diagonal == chunks.getChunkNow(X - 1, Z - 1)) {
                    throw new AssertionError("Chunks were not physically reloaded");
                }
                snapshot(world, "reloaded");
                if (Files.readString(START).equals("official")) {
                    done();
                    return;
                }
                centre = chunks.getChunkNow(X, Z);
                diagonal = chunks.getChunkNow(X - 1, Z - 1);
                var lux = ((StarLightLightingProvider) engine).scalablelux$getLightEngine();
                lux.scheduleChunkLight(new ChunkPos(X, Z), LightProbe::hold);
                engine.tryScheduleUpdate();
            }
            case 7 -> {
                if (ENTERED.getCount() != 0) return;
                try {
                    engine.waitForPendingTasks(X, Z).cancel(false);
                    if (engine.waitForPendingTasks(X, Z).isDone()) throw new AssertionError("Running task not covered");
                    if (!world.setBlock(EDGE, Blocks.AIR.defaultBlockState(), 18)) throw new AssertionError("No removal");
                    settled = fence(chunks);
                    tickets(chunks, false);
                    if (settled.isDone()) throw new AssertionError("Unloading bypassed pending decrease");
                } finally {
                    RELEASE.countDown();
                }
            }
            case 8 -> {
                if (!settled.isDone()) return;
                settled.join();
            }
            case 11 -> {
                if (!settled.isDone()) return;
                settled.join();
                if (!world.getBlockState(EDGE).isAir()
                        || engine.getLayerListener(LightLayer.BLOCK).getLightValue(EDGE.offset(-1, 1, -1)) != 0) {
                    throw new AssertionError("Stale light after removal during unload");
                }
                done();
                return;
            }
        }
        stage++;
    }

    private static void done() throws IOException {
        Files.writeString(Path.of("done"), "ok");
        stage = -1;
    }

    public static void stop() {
        RELEASE.countDown();
    }
}
