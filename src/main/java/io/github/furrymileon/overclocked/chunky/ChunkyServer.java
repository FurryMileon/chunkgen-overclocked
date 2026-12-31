package io.github.furrymileon.overclocked.chunky;

import io.github.furrymileon.overclocked.dh.DeferredLods;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.network.config.PrepareSpawnTask;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class ChunkyServer {
    public interface Access { ChunkyServer chunkgen$chunky(); }

    static final int MAX_ACTIVE = 2048;
    // Chunks admitted at once with players online. 50 is Chunky's own limit. A larger window holds what
    // the machine finishes in TURNOVER ticks, because chunks requested by players queue behind it.
    private static final int MIN_FOREGROUND = 4, START_FOREGROUND = 50, MAX_FOREGROUND = 1024, TURNOVER = 8;
    private static final long SLOW_TICK = 40_000_000, FAST_TICK = 25_000_000, PAUSED = 100_000_000;

    static ChunkyServer of(MinecraftServer server) {
        return ((Access) server).chunkgen$chunky();
    }

    final ConcurrentHashMap<ServerLevel, ChunkyCheckpoint> checkpoints = new ConcurrentHashMap<>();
    private final ArrayList<ChunkyAdmission> running = new ArrayList<>();
    private final Set<PrepareSpawnTask> preparing = Collections.newSetFromMap(new IdentityHashMap<>());
    private long lastPump;
    private boolean players;
    private boolean closing;
    private int blockedUntilTick;
    private long lastTick;
    private int foreground = START_FOREGROUND;
    private double finished; // Chunks per tick, smoothed.

    void register(ChunkyAdmission admission) {
        if (!closing && !admission.closed()) running.add(admission);
    }

    public void spawnPreparation(PrepareSpawnTask attempt, boolean active) {
        if (closing) return;
        if (!active) preparing.remove(attempt);
        else if (preparing.add(attempt) && preparing.size() == 1) {
            for (var admission : running) admission.prepareForLogin();
        }
    }

    public void arriving(MinecraftServer server) {
        for (var level : server.getAllLevels()) {
            var lods = DeferredLods.get(level);
            if (lods != null) lods.pause();
        }
        players = true;
        foreground = START_FOREGROUND;
        blockedUntilTick = server.getTickCount() + 20;
        for (var admission : running) admission.disarm();
    }

    public void pump(MinecraftServer server, boolean endOfTick, long tickNanos) {
        if (running.isEmpty() || closing) return;
        boolean joining = !preparing.isEmpty();
        boolean online = joining || !server.getPlayerList().getPlayers().isEmpty() || server.getTickCount() < blockedUntilTick;
        long now = System.nanoTime();
        if (endOfTick) lastTick = now;
        // A paused singleplayer world has no ticks, but still polls tasks.
        else if (now - lastPump < 1_000_000L || online && now - lastTick < PAUSED) return;
        lastPump = now;
        if (players != online) {
            players = online;
            foreground = START_FOREGROUND;
            for (var admission : running) admission.disarm();
        }
        if (endOfTick && online) foreground = resize(foreground, finished, tickNanos);
        for (int i = running.size() - 1; i >= 0; i--) {
            var admission = running.get(i);
            if (!admission.closed() && !admission.stopped()) continue;
            admission.release();
            running.remove(i);
        }
        int count = running.size();
        if (count == 0) return;
        int capacity = online ? foreground : MAX_ACTIVE;
        int budget = joining || online && server.getTickCount() < blockedUntilTick ? 0 : capacity;
        int shard = Math.max(1, capacity / count);
        int remaining = capacity;
        for (var admission : running) remaining -= admission.active();
        int full = 0;
        for (int i = count - 1; i >= 0; i--) {
            var admission = running.get(i);
            int prior = admission.active();
            full += admission.pump(server, online, Math.min(shard, prior + Math.max(0, remaining)), budget);
            remaining += prior - admission.active();
        }
        if (endOfTick) finished += (full - finished) / 8;
    }

    static int resize(int foreground, double finished, long tickNanos) {
        if (tickNanos >= SLOW_TICK) return Math.max(MIN_FOREGROUND, foreground / 2);
        int grown = tickNanos < FAST_TICK ? foreground + Math.max(1, foreground / 8) : foreground;
        return Math.min(grown, Math.clamp((long) (finished * TURNOVER), START_FOREGROUND, MAX_FOREGROUND));
    }

    public void stop() {
        closing = true;
        for (var admission : running) {
            admission.shutdown();
            admission.release();
        }
        running.clear();
        preparing.clear();
    }

    public Runnable afterSave(ServerLevel level) {
        var checkpoint = checkpoints.get(level);
        if (checkpoint == null) return null;
        long prefix = checkpoint.prefix();
        return () -> checkpoint.saved(prefix);
    }
}
