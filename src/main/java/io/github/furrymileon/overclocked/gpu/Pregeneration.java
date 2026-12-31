package io.github.furrymileon.overclocked.gpu;

import io.github.furrymileon.overclocked.Overclocked;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkPyramid;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;

import java.util.Objects;
import java.util.function.IntFunction;

/** One finite cohort. Open and close on the server thread, before and after issuing its tickets. */
public final class Pregeneration implements AutoCloseable, IntFunction<ChunkPos> {
    static final int EDGE = 16;
    private final int count;
    private final Scope scope;

    public static Pregeneration open(ServerLevel level, int x, int z, int width, int height) {
        return new Pregeneration(Math.multiplyExact(width, height), open(level, x, z, (long) width, height));
    }

    /** Opens the same GPU scope for a producer that supplies its own finite order. */
    public static Scope open(ServerLevel level, int x, int z, long width, long height) {
        return open(level, x, z, width, height, false);
    }

    public static Scope openChunky(ServerLevel level, int x, int z, long width, long height, boolean online) {
        return open(level, x, z, width, height, online && Overclocked.gpuWithPlayers());
    }

    private static Scope open(ServerLevel level, int x, int z, long width, long height, boolean online) {
        if (!level.getServer().isSameThread()) throw new IllegalStateException("Pregeneration admission needs the server thread");
        var source = level.getChunkSource();
        if (Overclocked.enabled("gpu.terrain") && (level.getServer().isDedicatedServer() || Overclocked.gpuWithPlayers())
                && (online || level.getServer().getPlayerList().getPlayers().isEmpty())
                && source.getGenerator() instanceof NoiseBasedChunkGenerator generator) {
            var random = source.randomState();
            int dependencyRadius = online ? ChunkPyramid.GENERATION_PYRAMID.getStepTo(ChunkStatus.FULL)
                    .getAccumulatedRadiusOf(ChunkStatus.NOISE_BIOMES) : 0;
            var area = new Scope(random, x, z, width, height, online, dependencyRadius);
            if (online) area.protect(level);
            if (!area.blocked()) GpuTerrain.begin(generator, random, area);
            return area;
        }
        return new Scope(null, x, z, width, height, false, 0);
    }

    Pregeneration(RandomState random, int x, int z, int width, int height) {
        this(Math.multiplyExact(width, height), new Scope(random, x, z, width, height, false, 0));
    }

    private Pregeneration(int count, Scope scope) {
        this.count = count;
        this.scope = scope;
    }

    @Override public ChunkPos apply(int index) {
        Objects.checkIndex(index, count);
        int width = (int) scope.width, height = (int) scope.height;
        int band = index / width / EDGE * EDGE;
        int rows = Math.min(EDGE, height - band);
        int offset = index - band * width;
        int left = offset / rows / EDGE * EDGE;
        int columns = Math.min(EDGE, width - left);
        offset -= left * rows;
        return new ChunkPos(scope.x + left + offset % columns, scope.z + band + offset / columns);
    }

    @Override public void close() { scope.close(); }

    public static final class Scope implements AutoCloseable {
        private final int x, z;
        private final long width, height;
        private final RandomState random;
        final boolean online;
        private final int dependencyRadius;
        private volatile long[] positions;
        private volatile boolean blocked;
        private volatile boolean pressured;
        private volatile int margin;

        Scope(RandomState random, int x, int z, long width, long height, boolean online, int dependencyRadius) {
            if (width <= 0 || height <= 0) throw new IllegalArgumentException("Empty pregeneration area");
            this.x = x;
            this.z = z;
            this.width = width;
            this.height = height;
            this.random = random;
            this.online = online;
            this.dependencyRadius = dependencyRadius;
        }

        public boolean preparing() {
            return random != null && !online && GpuTerrain.preparing(random, this);
        }

        public void tickets(long[] positions) {
            if (online) this.positions = positions;
        }

        public void pressure(boolean busy) {
            if (online) pressured = busy;
        }

        public void protect(ServerLevel level) {
            if (!online || blocked) return;
            margin = Math.max(level.getServer().getPlayerList().getViewDistance(),
                    level.getServer().getPlayerList().getSimulationDistance()) + 2 * Math.max(EDGE, dependencyRadius);
            for (var player : level.players()) {
                var pos = player.chunkPosition();
                protectPlayer(pos.x(), pos.z());
                if (blocked) return;
            }
        }

        void protectPlayer(int px, int pz) {
            if (online && near(px, pz, margin)) blocked = true;
        }

        boolean blocked() { return blocked; }

        boolean near(int px, int pz, int margin) {
            return px >= (long) x - margin && px < x + width + margin
                    && pz >= (long) z - margin && pz < z + height + margin;
        }

        boolean accepting() { return !blocked && !pressured; }

        boolean covers(int chunkX, int chunkZ) {
            if (online) {
                var allowed = positions;
                if (!accepting() || allowed == null) return false;
                for (long position : allowed) {
                    if (Math.abs((long) ChunkPos.getX(position) - chunkX) <= dependencyRadius
                            && Math.abs((long) ChunkPos.getZ(position) - chunkZ) <= dependencyRadius) return true;
                }
                return false;
            }
            // Noise, terrain, feature and lighting neighbours are not necessarily FULL targets.
            return chunkX >= (long) x - EDGE && chunkX < x + width + EDGE
                    && chunkZ >= (long) z - EDGE && chunkZ < z + height + EDGE;
        }

        @Override public void close() {
            if (random != null) GpuTerrain.end(random, this);
        }
    }
}
