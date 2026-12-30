package io.github.furrymileon.overclocked.dh;

import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiWorldGenerationStep;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiChunkModifiedEvent;
import com.seibel.distanthorizons.common.wrappers.chunk.ChunkWrapper;
import com.seibel.distanthorizons.common.wrappers.world.ServerLevelWrapper;
import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.core.config.eventHandlers.IgnoredDimensionCsvHandler;
import com.seibel.distanthorizons.core.dataObjects.fullData.sources.FullDataSourceV2;
import com.seibel.distanthorizons.core.generation.DhLightingEngine;
import com.seibel.distanthorizons.core.level.IDhServerLevel;
import com.seibel.distanthorizons.core.pos.DhChunkPos;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import com.seibel.distanthorizons.core.util.ThreadUtil;
import com.seibel.distanthorizons.core.world.DhApiWorldProxy;
import com.seibel.distanthorizons.core.wrapperInterfaces.chunk.IChunkWrapper;
import com.seibel.distanthorizons.coreapi.DependencyInjection.ApiEventInjector;
import it.unimi.dsi.fastutil.bytes.ByteArrayList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import net.minecraft.world.ticks.LevelChunkTicks;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/** One region plus a one-chunk halo. Never install the detached sections in Minecraft. */
final class LodReplay {
    private static final int SIDE = 34;
    private final ServerLevel level;
    private final IDhServerLevel dh;
    private final int x, z;
    private final BitSet selected;
    private final Executor executor;
    private final BooleanSupplier current;
    private final ChunkWrapper[] chunks = new ChunkWrapper[SIDE * SIDE];

    static ExecutorService workers(int count) {
        return ThreadUtil.makeThreadPool(count, "Chunkgen LOD", Thread.MIN_PRIORITY, true);
    }

    static boolean ready(ServerLevel level) {
        var wrapper = ServerLevelWrapper.getWrapper(level);
        return wrapper.getDhLevel() instanceof IDhServerLevel && !DhApiWorldProxy.INSTANCE.tryGetReadOnly()
                && !IgnoredDimensionCsvHandler.INSTANCE.dimensionNameShouldBeIgnored(wrapper.getDimensionName());
    }

    static CompletableFuture<Integer> submit(ServerLevel level, long region, BitSet selected, BitSet required, Executor executor,
                                              BooleanSupplier current) {
        var replay = new LodReplay(level, region, selected, executor, current);
        return CompletableFuture.supplyAsync(() -> replay.run(required), executor);
    }

    private LodReplay(ServerLevel level, long region, BitSet selected, Executor executor, BooleanSupplier current) {
        this.level = level;
        this.dh = (IDhServerLevel) ServerLevelWrapper.getWrapper(level).getDhLevel();
        this.x = (int) (region >>> 32) << 5;
        this.z = (int) region << 5;
        this.selected = selected;
        this.executor = executor;
        this.current = current;
    }

    private static int slot(int dx, int dz) { return (dz + 1) * SIDE + dx + 1; }

    private static void await(CompletableFuture<?> future) {
        try {
            future.get(60, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CompletionException(e);
        } catch (ExecutionException | TimeoutException e) {
            throw new CompletionException(e);
        }
    }

    private int run(BitSet required) {
        BitSet needed = new BitSet(chunks.length);
        for (int i = selected.nextSetBit(0); i >= 0; i = selected.nextSetBit(i + 1)) {
            int center = slot(i & 31, i >>> 5);
            for (int row = center - SIDE; row <= center + SIDE; row += SIDE) needed.set(row - 1, row + 2);
        }
        var jobs = new ArrayList<CompletableFuture<?>>();
        var storage = level.getChunkSource().chunkMap;
        for (int i = needed.nextSetBit(0); i >= 0 && current.getAsBoolean(); i = needed.nextSetBit(i + 1)) {
            int index = i;
            var pos = new ChunkPos(x + i % SIDE - 1, z + i / SIDE - 1);
            jobs.add(storage.read(pos).thenAcceptAsync(tag -> {
                if (current.getAsBoolean() && tag.isPresent()) chunks[index] = decode(pos, tag.get());
            }, executor));
        }
        await(CompletableFuture.allOf(jobs.toArray(CompletableFuture[]::new)));
        if (!current.getAsBoolean()) return 0;
        if (required != null) {
            for (int i = required.nextSetBit(0); i >= 0; i = required.nextSetBit(i + 1)) {
                if (chunks[slot(i & 31, i >>> 5)] == null)
                    throw new IllegalStateException("Missing saved FULL chunk " + new ChunkPos(x + (i & 31), z + (i >>> 5)));
            }
        }
        jobs.clear();
        // One owner per DH leaf. Neighbor wrappers are private copies; only the section data is shared.
        for (int dz = 0; dz < 32; dz += 4) {
            for (int dx = 0; dx < 32; dx += 4) {
                int sx = dx, sz = dz;
                jobs.add(CompletableFuture.runAsync(() -> build(sx, sz), executor));
            }
        }
        await(CompletableFuture.allOf(jobs.toArray(CompletableFuture[]::new)));
        if (!current.getAsBoolean()) return 0;
        var hashes = new HashMap<DhChunkPos, Integer>();
        for (int i = selected.nextSetBit(0); i >= 0; i = selected.nextSetBit(i + 1)) {
            var chunk = chunks[slot(i & 31, i >>> 5)];
            if (chunk != null) hashes.put(chunk.getChunkPos(), chunk.getBlockBiomeHashCode());
        }
        if (!hashes.isEmpty() && !Config.Common.LodBuilding.disableUnchangedChunkCheck.get() && current.getAsBoolean()) {
            dh.saveChunkHashes(hashes);
            for (var entry : hashes.entrySet()) {
                var pos = entry.getKey();
                if (dh.getChunkHash(pos) != entry.getValue()) throw new IllegalStateException("Uncommitted DH hash " + pos);
                ApiEventInjector.INSTANCE.fireAllEvents(DhApiChunkModifiedEvent.class,
                        new DhApiChunkModifiedEvent.EventParam(dh.getLevelWrapper(), pos.getX(), pos.getZ()));
            }
        }
        return hashes.size();
    }

    private ChunkWrapper decode(ChunkPos pos, CompoundTag tag) {
        if (SerializableChunkData.getChunkStatusFromTag(tag) != ChunkStatus.FULL) return null;
        // Do not use SerializableChunkData.read: it installs light and POI data into the live world.
        var data = SerializableChunkData.parse(level, level.palettedContainerFactory(), tag);
        if (data == null || !pos.equals(data.chunkPos())) throw new IllegalStateException("Invalid saved chunk " + pos);
        var sections = new LevelChunkSection[level.getSectionsCount()];
        for (var row : data.sectionData()) {
            int index = row.y() - level.getMinSectionY();
            if (index >= 0 && index < sections.length) sections[index] = row.chunkSection();
        }
        var detached = new LevelChunk(level, pos, UpgradeData.EMPTY, new LevelChunkTicks<>(), new LevelChunkTicks<>(),
                data.inhabitedTime(), sections, null, null);
        return ColumnRuns.PLAIN && (level.getMinY() & 15) == 0
                ? new ReplayChunk(detached, dh.getLevelWrapper()) : new ChunkWrapper(detached, dh.getLevelWrapper());
    }

    private void build(int sx, int sz) {
        if (!current.getAsBoolean()) return;
        int mask = 0;
        for (int i = 0; i < 16; i++) {
            int dx = sx + i % 4, dz = sz + i / 4;
            if (selected.get(dz * 32 + dx) && chunks[slot(dx, dz)] != null) mask |= 1 << i;
        }
        if (mask == 0) return; // cancelled before FULL, or only halo data
        long pos = DhSectionPos.encode((byte) 6, (x + sx) >> 2, (z + sz) >> 2);
        var levelWrapper = dh.getLevelWrapper();
        var leaf = FullDataSourceV2.createEmpty(pos);
        CompletableFuture<Void> writing = null;
        try {
            for (int bits = mask; bits != 0; bits &= bits - 1) {
                if (!current.getAsBoolean()) return;
                int i = Integer.numberOfTrailingZeros(bits);
                int dx = sx + i % 4, dz = sz + i / 4;
                var center = chunks[slot(dx, dz)];
                center.createDhHeightMaps();
                var halo = new ArrayList<IChunkWrapper>(9);
                for (int a = dx - 1; a <= dx + 1; a++) {
                    for (int b = dz - 1; b <= dz + 1; b++) {
                        var other = chunks[slot(a, b)];
                        if (other == null) continue;
                        if (other == center) halo.add(center);
                        else if (other instanceof ReplayChunk disk) halo.add(disk.neighbor(a - dx, b - dz));
                        else halo.add(other.copy());
                    }
                }
                DhLightingEngine.INSTANCE.bakeChunkBlockLighting(center, halo, levelWrapper.hasSkyLight() ? 15 : 0);
                dh.updateBeaconBeamsForChunk(center, halo);
                try (var data = FullDataSourceV2.createFromChunk(levelWrapper, center)) {
                    leaf.updateFromDataSource(data);
                }
            }
            if (!current.getAsBoolean()) return;
            writing = dh.updateDataSourcesAsync(leaf);
            // The DH writer still owns its pooled columns if shutdown interrupts this waiter.
            await(writing.whenComplete((ignored, failure) -> leaf.close()));
        } finally {
            if (writing == null) leaf.close();
        }
        // DH can log an I/O error and complete normally. The write-ahead bit must survive it.
        var steps = new ByteArrayList(4096);
        dh.getFullDataProvider().repo.getColumnGenerationStepForPos(pos, steps);
        for (int bits = mask; bits != 0; bits &= bits - 1) {
            int i = Integer.numberOfTrailingZeros(bits);
            int start = 1024 * (i % 4) + 16 * (i / 4);
            for (int col = 0; col < 256; col++) {
                if (steps.getByte(start + (col >>> 4) * 64 + col % 16) != EDhApiWorldGenerationStep.LIGHT.value)
                    throw new IllegalStateException("Missing DH columns at " + pos);
            }
        }
    }
}
