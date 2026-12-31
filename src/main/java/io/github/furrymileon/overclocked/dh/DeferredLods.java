package io.github.furrymileon.overclocked.dh;

import com.seibel.distanthorizons.core.api.internal.chunkUpdating.ChunkUpdateQueueManager;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.BitSet;
import java.util.HashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Per-dimension ownership. No live chunks or player references are retained in the backlog. */
public final class DeferredLods {
    public interface Access { DeferredLods chunkgen$lods(); }
    private static final Logger LOG = LoggerFactory.getLogger("Chunkgen Overclocked");
    // A queued update keeps its whole chunk, so a small heap gets a shorter queue.
    private static final int QUEUE = (int) Math.min(8192, Runtime.getRuntime().maxMemory() >> 20);
    private static final long GRACE = TimeUnit.SECONDS.toNanos(2);
    private final ServerLevel level;
    private final AtomicLong revision = new AtomicLong();
    private final LodJournal journal;
    private ExecutorService pool;
    private CompletableFuture<Integer> draining;
    private long started, region, idleAfter;
    private final HashMap<Long, BitSet> reachedFull = new HashMap<>();
    private volatile int active;
    private volatile boolean flush, online;
    private volatile ChunkUpdateQueueManager updates;
    private int completed, skipped;
    private boolean announced, stopped, failed;
    private volatile String state = "idle";

    public static DeferredLods get(ServerLevel level) {
        return level instanceof Access owner ? owner.chunkgen$lods() : null;
    }

    public DeferredLods(ServerLevel level) {
        this.level = level;
        var root = level.getServer().getWorldPath(LevelResource.ROOT);
        var dir = DimensionType.getStorageFolder(level.dimension(), root).resolve("data");
        LodJournal opened = null;
        try {
            opened = new LodJournal(dir.resolve("chunkgen-dh.wal"));
            if (opened.size() > 0) announce();
        } catch (IOException e) { failure(e); }
        journal = opened;
    }

    private void announce() {
        if (!announced) {
            announced = true;
            completed = skipped = 0;
            LOG.info("Distant Horizons: deferring LODs in {} until generation and player activity finish", level.dimension().identifier());
        }
    }

    public void begin() {
        active++;
        revision.incrementAndGet();
        state = "generating";
    }

    public boolean record(long[] positions, int count) {
        if (failed || stopped) return false;
        try {
            synchronized (this) { journal.admit(positions, count); }
            announce();
            return true;
        } catch (IOException e) {
            failure(e);
            return false;
        }
    }

    public void full(int x, int z) {
        reachedFull.computeIfAbsent(LodJournal.region(x, z), ignored -> new BitSet(1024)).set(LodJournal.index(x, z));
    }

    public void end() {
        if (--active == 0) pause();
    }

    public void queue(ChunkUpdateQueueManager updates) {
        if (this.updates != updates) this.updates = updates;
    }

    /** How many more chunks Chunky may hand to DH. */
    public int room() {
        var updates = this.updates;
        return updates == null ? QUEUE : Math.max(0, Math.min(QUEUE, updates.maxSize / 2) - updates.getQueuedCount());
    }

    public synchronized boolean defer(int x, int z) {
        // The backlog waits for an empty server, which singleplayer never has.
        // Its positions stay recorded and are replayed again when everyone leaves.
        if (online) return false;
        if (journal == null || !journal.contains(x, z)) return false;
        // A live update during replay invalidates the read snapshot. Leave its bit set;
        // the next pass flushes the newer state before taking a new snapshot.
        if (active == 0) {
            flush = true;
            if (draining != null && LodJournal.region(x, z) == region) revision.incrementAndGet();
        }
        return true;
    }

    public void pause() {
        if (!announced && active == 0) return;
        revision.incrementAndGet();
        idleAfter = System.nanoTime() + GRACE;
        flush = true;
        state = "paused";
    }

    public void tick(MinecraftServer server) {
        online = !server.getPlayerList().getPlayers().isEmpty();
        if (stopped || failed || active != 0 || !announced || !server.isReady()) return;
        if (online || server.getAverageTickTimeNanos() >= 40_000_000L) {
            pause();
            return;
        }
        if (System.nanoTime() - idleAfter < 0) return;
        if (draining != null) {
            if (!draining.isDone()) return;
            try {
                int count = draining.join();
                synchronized (this) {
                    if (started == revision.get()) {
                        int before = journal.size();
                        journal.finish(region);
                        reachedFull.remove(region);
                        completed += count;
                        skipped += before - journal.size() - count;
                    } else flush = true;
                    draining = null;
                }
            } catch (CompletionException | IOException e) {
                failure(e);
                return;
            }
        }
        if (journal.size() == 0) {
            LOG.info("Distant Horizons: stored {} deferred LODs in {}; {} unfinished positions", completed, level.dimension().identifier(), skipped);
            announced = false;
            state = "idle";
            if (pool != null) { pool.shutdown(); pool = null; }
            return;
        }
        if (flush) {
            // Only once at the offline boundary; never race the last Chunky save or player edits.
            flush = false;
            level.getChunkSource().save(true);
            return;
        }
        if (!LodReplay.ready(level)) return;
        if (pool == null) {
            int workers = Math.clamp(Runtime.getRuntime().availableProcessors() / 2, 1, 16);
            pool = LodReplay.workers(workers + 1);
        }
        state = "replaying";
        synchronized (this) {
            region = journal.first();
            var positions = journal.snapshot(region);
            long stamp = started = revision.get();
            BitSet required = reachedFull.get(region);
            draining = LodReplay.submit(level, region, positions, required == null ? null : (BitSet) required.clone(),
                    pool, () -> revision.get() == stamp);
        }
    }

    private void failure(Exception error) {
        failed = true;
        state = "stopped; check the log";
        LOG.error("Cannot checkpoint deferred LODs in {}; retaining the journal", level.dimension().identifier(), error);
    }

    public synchronized String status() {
        return state + ", stored " + completed + ", pending " + (journal == null ? 0 : journal.size()) + ", unfinished " + skipped;
    }

    public void close() {
        stopped = true;
        revision.incrementAndGet();
        if (pool != null) {
            pool.shutdown();
            try {
                if (!pool.awaitTermination(8, TimeUnit.SECONDS)) pool.shutdownNow();
            } catch (InterruptedException e) {
                pool.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
        try { if (journal != null) journal.close(); }
        catch (IOException e) { failure(e); }
    }
}
