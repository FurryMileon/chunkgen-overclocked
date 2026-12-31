package io.github.furrymileon.overclocked.gpu;

import io.github.furrymileon.overclocked.Overclocked;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;

import java.util.Arrays;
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
            var area = new Scope(random, x, z, width, height, online, online || !level.getServer().isDedicatedServer());
            area.protect(level);
            if (!area.surrounded()) GpuTerrain.begin(generator, random, area);
            return area;
        }
        return new Scope(null, x, z, width, height, false, false);
    }

    Pregeneration(RandomState random, int x, int z, int width, int height) {
        this(Math.multiplyExact(width, height), new Scope(random, x, z, width, height, false, false));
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
        private final boolean online;
        /** Whether a game may be drawing on this card. */
        final boolean playing;
        private volatile long[] players = {};
        private volatile int margin;

        Scope(RandomState random, int x, int z, long width, long height, boolean online, boolean playing) {
            if (width <= 0 || height <= 0) throw new IllegalArgumentException("Empty pregeneration area");
            this.x = x;
            this.z = z;
            this.width = width;
            this.height = height;
            this.random = random;
            this.online = online;
            this.playing = playing;
        }

        public boolean preparing() {
            return random != null && GpuTerrain.preparing(random, this);
        }

        /** Leaves the surroundings of every player to the CPU. */
        public void protect(ServerLevel level) {
            if (!online) return;
            var list = level.getServer().getPlayerList();
            var present = level.players();
            var positions = new long[present.size()];
            for (int i = 0; i < positions.length; i++) positions[i] = present.get(i).chunkPosition().pack();
            protect(positions, Math.max(list.getViewDistance(), list.getSimulationDistance()) + 2 * EDGE);
        }

        void protect(long[] positions, int margin) {
            this.margin = margin;
            players = positions;
        }

        /** A teleport requests chunks before the next protect call. */
        void arrived(int px, int pz) {
            var current = players;
            if (!online || near(current, px, pz, EDGE)) return;
            var next = Arrays.copyOf(current, current.length + 1);
            next[current.length] = ChunkPos.pack(px, pz);
            players = next;
        }

        /** Whether one player's surroundings hold the whole area. */
        boolean surrounded() {
            int reach = margin;
            for (long player : players) {
                long px = ChunkPos.getX(player), pz = ChunkPos.getZ(player);
                if (px - reach <= (long) x - EDGE && px + reach >= x + width + EDGE - 1
                        && pz - reach <= (long) z - EDGE && pz + reach >= z + height + EDGE - 1) return true;
            }
            return false;
        }

        private static boolean near(long[] players, int chunkX, int chunkZ, int reach) {
            for (long player : players) {
                if (Math.abs((long) ChunkPos.getX(player) - chunkX) <= reach
                        && Math.abs((long) ChunkPos.getZ(player) - chunkZ) <= reach) return true;
            }
            return false;
        }

        boolean covers(int chunkX, int chunkZ) {
            // Noise, terrain, feature and lighting neighbours are not necessarily FULL targets.
            return chunkX >= (long) x - EDGE && chunkX < x + width + EDGE
                    && chunkZ >= (long) z - EDGE && chunkZ < z + height + EDGE
                    && !near(players, chunkX, chunkZ, margin);
        }

        @Override public void close() {
            if (random != null) GpuTerrain.end(random, this);
        }
    }
}
