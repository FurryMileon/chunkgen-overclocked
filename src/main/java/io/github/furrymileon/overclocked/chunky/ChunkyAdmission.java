package io.github.furrymileon.overclocked.chunky;

import com.ishland.c2me.rewrites.chunksystem.common.ducks.IChunkSystemAccess;
import io.github.furrymileon.overclocked.dh.DeferredLods;
import io.github.furrymileon.overclocked.gpu.Pregeneration;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import org.popcraft.chunky.GenerationTask;
import org.popcraft.chunky.iterator.ChunkIterator;
import org.popcraft.chunky.platform.FabricWorld;
import org.popcraft.chunky.util.ChunkCoordinate;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeoutException;

public final class ChunkyAdmission {
    private static final TicketType TICKET = new TicketType(0, TicketType.FLAG_LOADING);
    private static final int MAX_PENDING = 2048;
    private static final long MIB = 1L << 20;
    private static final long TICK_BUDGET = 40_000_000;
    private static final long CHUNK_DEADLINE = 60_000_000_000L;
    private static final Comparator<Entry> SQUARE_ORDER = Comparator.comparingInt((Entry e) -> e.tile)
            .thenComparingInt(e -> e.coordinate.z()).thenComparingInt(e -> e.coordinate.x());

    public static ChunkyAdmission open(GenerationTask task, boolean continued) {
        if (!(task.getSelection().world() instanceof FabricWorld fabric)
                || task.getChunkIterator().name().equals("world")
                || Integer.getInteger("chunky.tickingLoadDuration", 0) > 0) return null;
        ServerLevel level = fabric.getWorld();
        if (!(level.getChunkSource().chunkMap instanceof IChunkSystemAccess)) return null;
        return new ChunkyAdmission(task, level, continued);
    }

    public static final class Entry {
        public final ChunkCoordinate coordinate;
        private int tile;
        private boolean done;
        private final long ordinal;
        private CompletableFuture<Boolean> existing;
        private CompletableFuture<Void> completion;
        private ChunkPos pos; // Server-thread ticket ownership; null when not admitted.
        private long deadline;

        Entry(ChunkCoordinate coordinate, long ordinal) {
            this.coordinate = coordinate;
            this.ordinal = ordinal;
        }
    }

    private final GenerationTask task;
    final ServerLevel level;
    private final int window;
    private final boolean reorder;
    private final ArrayDeque<Entry> original = new ArrayDeque<>(); // Guarded by this; original iterator order.
    private final ArrayList<Entry> order;
    private final Long2IntOpenHashMap tiles = new Long2IntOpenHashMap();
    private final ConcurrentLinkedQueue<Entry> awaiting = new ConcurrentLinkedQueue<>();
    private final ArrayList<Entry> active = new ArrayList<>(); // Server thread only.
    private final ArrayDeque<Entry> retry = new ArrayDeque<>();
    private final LongOpenHashSet activePositions;
    private volatile boolean fullyEnumerated;
    private long enumerated;
    private volatile long prefix;
    private int index;
    private volatile boolean stopped;
    private volatile boolean closed;
    private boolean joiningDrain;
    private Pregeneration.Scope area;
    private boolean warming;
    private final ChunkyCheckpoint checkpoint;
    private DeferredLods lods;
    private long[] admitted;

    private ChunkyAdmission(GenerationTask task, ServerLevel level, boolean continued) {
        this.task = task;
        this.level = level;
        var selection = task.getSelection();
        var iterator = task.getChunkIterator();
        var cpus = Runtime.getRuntime().availableProcessors();
        long memory = Runtime.getRuntime().maxMemory() - (1536 + 8L * level.getServer().getPlayerList().getViewDistance()) * MIB;
        window = (int) Math.clamp(Math.min(memory / (4 * MIB), cpus * 64L), 64, MAX_PENDING);
        order = new ArrayList<>(window);
        reorder = !iterator.name().startsWith("csv");
        activePositions = reorder ? null : new LongOpenHashSet();
        enumerated = prefix = task.getCount();
        checkpoint = ChunkyCheckpoint.start(this, continued);
    }

    public int permits(int stock) {
        // Status lookups are part of Chunky's semaphore but not part of the ticket window.
        return System.getProperty("chunky.maxWorkingCount") == null ? window + Math.min(256, window / 8) : Math.min(stock, window);
    }

    public void start() {
        task.getChunky().getTaskLoader().saveTask(task);
        level.getServer().execute(() -> ChunkyServer.of(level.getServer()).register(this));
    }

    public synchronized boolean hasNext(ChunkIterator iterator) {
        while (!stopped) {
            if (index < order.size()) return true;
            if (original.size() < 3 * window && iterator.hasNext()) {
                order.clear();
                tiles.clear();
                index = 0;
                var selection = task.getSelection();
                int anchorX = selection.centerChunkX() - selection.radiusChunksX();
                int anchorZ = selection.centerChunkZ() - selection.radiusChunksZ();
                for (int i = 0; i < window && iterator.hasNext(); i++) {
                    var entry = new Entry(iterator.next(), ++enumerated);
                    if (reorder) {
                        long tile = ChunkPos.pack((entry.coordinate.x() - anchorX) >> 4, (entry.coordinate.z() - anchorZ) >> 4);
                        int rank = tiles.getOrDefault(tile, -1);
                        if (rank < 0) {
                            rank = tiles.size();
                            tiles.put(tile, rank);
                        }
                        entry.tile = rank;
                    }
                    original.addLast(entry);
                    order.add(entry);
                }
                if (reorder) order.sort(SQUARE_ORDER);
                return true;
            }
            if (original.isEmpty()) {
                fullyEnumerated = true;
                return false;
            }
            try {
                wait();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                task.stop(task.isCancelled());
                return false;
            }
        }
        return false;
    }

    public Entry next() {
        return order.get(index++);
    }

    public CompletableFuture<Void> enqueue(Entry entry, CompletableFuture<Boolean> existing) {
        entry.existing = existing;
        var future = entry.completion = new CompletableFuture<>();
        if (stopped) future.complete(null);
        else {
            awaiting.add(entry);
            if (stopped && awaiting.remove(entry)) future.complete(null);
        }
        return future;
    }

    public synchronized void completed(Entry entry) {
        if (stopped) return;
        entry.done = true;
        while (!original.isEmpty() && original.getFirst().done) prefix = original.removeFirst().ordinal;
        notifyAll();
    }

    public long prefix() { return prefix; }
    public boolean fullyEnumerated() { return fullyEnumerated; }
    public ChunkyCheckpoint checkpoint() { return checkpoint; }
    org.popcraft.chunky.util.TaskLoader taskLoader() { return task.getChunky().getTaskLoader(); }
    void shutdown() { task.stop(false); }

    public synchronized void stop(boolean cancelled) {
        checkpoint.explicitCancel |= cancelled;
        stopped = true;
        notifyAll();
    }

    public synchronized void close() {
        order.clear();
        original.clear();
        closed = true;
    }

    boolean closed() { return closed; }
    boolean stopped() { return stopped; }
    int active() { return active.size(); }

    void disarm() {
        if (area != null) {
            area.close();
            area = null;
            warming = false;
        }
        joiningDrain = active.size() > 4;
    }

    void prepareForLogin() {
        disarm();
        withdraw(0, active.size());
    }

    private void withdraw(int keep, int budget) {
        var source = level.getChunkSource();
        for (int i = 0; i < budget && active.size() > keep; i++) {
            var entry = active.removeLast();
            source.removeTicketWithRadius(TICKET, entry.pos, 0);
            if (activePositions != null) activePositions.remove(entry.pos.pack());
            entry.pos = null;
            retry.addFirst(entry);
        }
        joiningDrain = active.size() > keep;
    }

    void release() {
        disarm();
        if (lods != null) {
            lods.end();
            lods = null;
        }
        var source = level.getChunkSource();
        for (Entry entry : active) {
            source.removeTicketWithRadius(TICKET, entry.pos, 0);
            entry.completion.complete(null);
        }
        active.clear();
        if (activePositions != null) activePositions.clear();
        for (Entry entry : retry) entry.completion.complete(null);
        retry.clear();
        for (Entry entry; (entry = awaiting.poll()) != null;) entry.completion.complete(null);
    }

    void pump(MinecraftServer server, boolean players, boolean gpuOnline, int sharedLimit, int allowance) {
        var source = level.getChunkSource();
        if (players && joiningDrain) withdraw(sharedLimit, 64);
        long now = System.nanoTime();
        int retained = 0, depth = active.size();
        Entry timedOut = null;
        for (int i = 0; i < depth; i++) {
            var entry = active.get(i);
            if (source.getChunkNow(entry.pos.x(), entry.pos.z()) == null || !level.areEntitiesLoaded(entry.pos.pack())) {
                if (now - entry.deadline >= 0) timedOut = entry;
                if (retained != i) active.set(retained, entry);
                retained++;
                continue;
            }
            if (lods != null) lods.full(entry.pos.x(), entry.pos.z());
            source.removeTicketWithRadius(TICKET, entry.pos, 0);
            if (activePositions != null) activePositions.remove(entry.pos.pack());
            entry.pos = null;
            entry.completion.complete(null);
        }
        if (retained != depth) active.subList(retained, depth).clear();
        if (timedOut != null) {
            timedOut.completion.completeExceptionally(new TimeoutException("Waiting for FULL chunk " + timedOut.pos));
            return;
        }
        int limit = Math.min(window, sharedLimit);
        int wanted = Math.min(allowance, Math.max(0, limit - active.size()));
        int first = active.size();
        while (!stopped && wanted > 0) {
            var entry = retry.isEmpty() ? awaiting.peek() : retry.getFirst();
            if (entry == null || !entry.existing.isDone()) break;
            long position = ChunkPos.pack(entry.coordinate.x(), entry.coordinate.z());
            if (activePositions != null && activePositions.contains(position)) break;
            if (!entry.existing.isCompletedExceptionally() && !Boolean.TRUE.equals(entry.existing.getNow(false))) {
                if ((!players || gpuOnline) && area == null && reorder) {
                    var selection = task.getSelection();
                    int radius = Math.max(selection.radiusChunksX(), selection.radiusChunksZ());
                    area = Pregeneration.openChunky(level, selection.centerChunkX() - radius,
                            selection.centerChunkZ() - radius, 2L * radius + 1, 2L * radius + 1, players);
                    warming = !players;
                }
                if (warming && !players && area.preparing()) break;
                warming = false;
            }
            if (retry.isEmpty()) awaiting.remove();
            else retry.removeFirst();
            if (entry.existing.isCompletedExceptionally()) {
                entry.existing.whenComplete((present, failure) -> entry.completion.completeExceptionally(failure));
                continue;
            }
            if (Boolean.TRUE.equals(entry.existing.getNow(false))) {
                entry.completion.complete(null);
                continue;
            }
            entry.pos = new ChunkPos(entry.coordinate.x(), entry.coordinate.z());
            entry.deadline = now + CHUNK_DEADLINE;
            if (activePositions != null) activePositions.add(position);
            active.addLast(entry);
            wanted--;
        }
        if (players && area != null) {
            area.pressure(!gpuOnline);
            area.protect(level);
            if (retained != depth || first < active.size()) {
                long[] positions = active.isEmpty() ? null : new long[active.size()];
                if (positions != null) for (int i = 0; i < positions.length; i++) positions[i] = active.get(i).pos.pack();
                area.tickets(positions);
            }
        }
        if (first < active.size()) {
            if (lods == null && level instanceof DeferredLods.Access) {
                lods = DeferredLods.get(level);
                lods.begin();
                admitted = new long[window];
            }
            if (lods != null) {
                for (int i = first; i < active.size(); i++) admitted[i - first] = active.get(i).pos.pack();
                if (!lods.record(admitted, active.size() - first)) {
                    var failure = new IllegalStateException("Cannot persist Distant Horizons backlog");
                    while (active.size() > first) active.removeLast().completion.completeExceptionally(failure);
                    return;
                }
            }
            for (int i = first; i < active.size(); i++) source.addTicketWithRadius(TICKET, active.get(i).pos, 0);
        }
        if (!active.isEmpty() || !retry.isEmpty() || !awaiting.isEmpty())
            ((org.popcraft.chunky.ducks.MinecraftServerExtension) server).chunky$markChunkSystemHousekeeping();
    }

    static int allowance(MinecraftServer server) {
        return server.getAverageTickTimeNanos() < TICK_BUDGET && server.getCurrentSmoothedTickTime() < 40 ? 2 : 0;
    }
}
