package io.github.furrymileon.overclocked.chunky;

import io.github.furrymileon.overclocked.Overclocked;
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
    private int foregroundCursor;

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
        blockedUntilTick = server.getTickCount() + 20;
        for (var admission : running) admission.disarm();
    }

    public void pump(MinecraftServer server, boolean endOfTick, long tickNanos) {
        if (running.isEmpty() || closing) return;
        boolean joining = !preparing.isEmpty();
        boolean online = joining || !server.getPlayerList().getPlayers().isEmpty() || server.getTickCount() < blockedUntilTick;
        if (!endOfTick && online) return;
        long now = System.nanoTime();
        if (!endOfTick && now - lastPump < 1_000_000L) return;
        lastPump = now;
        if (players != online) {
            players = online;
            if (online || Overclocked.gpuWithPlayers()) for (var admission : running) admission.disarm();
        }
        if (online && tickNanos >= 40_000_000L) blockedUntilTick = server.getTickCount() + 20;
        for (int i = running.size() - 1; i >= 0; i--) {
            var admission = running.get(i);
            if (!admission.closed() && !admission.stopped()) continue;
            admission.release();
            running.remove(i);
        }
        int count = running.size();
        if (count == 0) return;
        int selected = online ? Math.floorMod(foregroundCursor++, count) : -1;
        int quota = online && !joining && server.getTickCount() >= blockedUntilTick ? ChunkyAdmission.allowance(server) : 0;
        boolean gpuOnline = quota > 0 && Overclocked.gpuWithPlayers();
        int remaining = online ? 4 : 2048;
        for (var admission : running) remaining -= admission.active();
        for (int i = count - 1; i >= 0; i--) {
            var admission = running.get(i);
            int prior = admission.active();
            int shard = online ? Math.max(1, 4 / count) : 2048 / count;
            int budget = online ? (selected == i ? quota : 0) : 2048;
            admission.pump(server, online, gpuOnline, Math.min(shard, prior + Math.max(0, remaining)), budget);
            remaining += prior - admission.active();
        }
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
