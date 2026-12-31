package io.github.furrymileon.overclocked.gpu;

import com.ishland.c2me.base.common.GlobalExecutors;
import net.minecraft.SharedConstants;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import org.spongepowered.asm.mixin.transformer.meta.MixinMerged;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;

import static io.github.furrymileon.overclocked.gpu.GpuSnapshot.Kind.*;

public final class GpuTerrain {
    private static final boolean SIMULATE_MISMATCH = Boolean.getBoolean("chunkgen.gpu.simulateMismatch");
    private static final Logger LOG = LoggerFactory.getLogger("Chunkgen Overclocked");
    private static final IdentityHashMap<RandomState, World> WORLDS = new IdentityHashMap<>();
    // A successor waits for the previous owner to destroy its Vulkan resources.
    private static final IdentityHashMap<RandomState, World> OWNERS = new IdentityHashMap<>();
    private static volatile boolean active;
    private static final boolean BULK_STORAGE = Boolean.getBoolean("chunkgen.gpu.pregeneration")
            || io.github.furrymileon.overclocked.Overclocked.enabled("chunky.pregeneration");
    private static final int CAPACITY = BULK_STORAGE ? 192 : 64, SLOTS = 3;
    private static final long GATHER_NS = 15_000_000, FENCE_NS = 2_000_000_000L;
    private static final long WARM_NS = 10_000_000_000L, STARTUP_NS = 30_000_000_000L;
    private static final boolean SIMULATE_LOSS = Boolean.getBoolean("chunkgen.gpu.simulateDeviceLoss");
    private static final boolean TRACE = Boolean.getBoolean("chunkgen.gpu.trace");
    private static final Set<Heightmap.Types> MAPS = Set.of(Heightmap.Types.WORLD_SURFACE_WG, Heightmap.Types.OCEAN_FLOOR_WG);

    private GpuTerrain() {}

    public static boolean active() {
        return active;
    }

    static synchronized void begin(NoiseBasedChunkGenerator generator, RandomState random, Pregeneration.Scope area) {
        if (WORLDS.containsKey(random)) throw new IllegalStateException("Another pregeneration cohort is active");
        var owner = OWNERS.get(random);
        var world = owner != null && owner.generator == generator && owner.resume(area)
                ? owner : new World(generator, random, area);
        WORLDS.put(random, world);
        active = true;
        if (owner == null) start(world);
    }

    private static void start(World world) {
        OWNERS.put(world.random, world);
        world.owner.start();
    }

    private static synchronized void finished(World world) {
        WORLDS.remove(world.random, world);
        active = !WORLDS.isEmpty();
        OWNERS.remove(world.random);
        var successor = WORLDS.get(world.random);
        if (successor != null) start(successor);
    }

    static synchronized void end(RandomState random, Pregeneration.Scope area) {
        World world = WORLDS.get(random);
        if (world == null || world.area != area) return;
        WORLDS.remove(random);
        active = !WORLDS.isEmpty();
        world.park();
    }

    static synchronized boolean preparing(RandomState random, Pregeneration.Scope area) {
        var world = WORLDS.get(random);
        return world != null && world.area == area && world.model == null && !world.stopped
                && System.nanoTime() - world.created < STARTUP_NS;
    }

    public static synchronized void playerArriving() {
        active = false;
        for (World world : WORLDS.values()) world.stop();
        for (World world : OWNERS.values()) world.stop();
        WORLDS.clear();
    }

    public static synchronized void playerMoving(net.minecraft.server.level.ServerLevel level, net.minecraft.world.level.ChunkPos pos) {
        if (!active) return;
        World world = WORLDS.get(level.getChunkSource().randomState());
        if (world == null) return;
        world.area.protectPlayer(pos.x(), pos.z());
        if (world.area.blocked()) world.stop();
    }

    private static Ticket biome(NoiseBasedChunkGenerator generator, RandomState random, ProtoChunk chunk, GpuSnapshot.Kind kind) {
        if (chunk.getClass() != ProtoChunk.class || chunk.isUpgrading()) return null;
        World world;
        synchronized (GpuTerrain.class) { world = WORLDS.get(random); }
        if (world == null || world.generator != generator) return null;
        var model = world.model;
        if (model == null || model.minY != chunk.getMinY() || model.height != chunk.getHeight()) return null;
        if (kind == NOISE && model.regional == null && (model.tree == null || !world.plainClimate || model.namespaced)) return null;
        if (kind == ZOOM) {
            for (var section : chunk.getSections()) if (section.getBiomes().getClass() != PalettedContainer.class) return null;
        }
        return world.reserve(model, chunk, kind);
    }

    public static CompletableFuture<ChunkAccess> noise(NoiseBasedChunkGenerator generator, RandomState random, ProtoChunk chunk,
                                                        PalettedContainerFactory factory, Supplier<ChunkAccess> cpu) {
        try (var ticket = biome(generator, random, chunk, NOISE)) {
            if (ticket == null) return null;
            var input = ticket.input;
            if (input.regional != null && !input.regional.prepare(input.x, input.z)) return null;
            return ticket.enqueue(cpu, factory);
        }
    }

    public static CompletableFuture<ChunkAccess> zoom(NoiseBasedChunkGenerator generator, RandomState random, ProtoChunk chunk,
                                                       NoiseBiomeResolver resolver, Supplier<ChunkAccess> cpu) {
        try (var ticket = biome(generator, random, chunk, ZOOM)) {
            if (ticket == null || !ticket.input.border(ticket.model, resolver)) return null;
            return ticket.enqueue(cpu, null);
        }
    }

    public static Ticket claim(NoiseBasedChunkGenerator generator, RandomState random, ProtoChunk chunk, Blender blender) {
        if (!blender.isEmpty() || chunk.isUpgrading() || chunk.getClass() != ProtoChunk.class
                || SharedConstants.DEBUG_DISABLE_AQUIFERS || SharedConstants.DEBUG_DISABLE_FLUID_GENERATION
                || SharedConstants.debugVoidTerrain(chunk.getPos())) return null;
        World world;
        synchronized (GpuTerrain.class) { world = WORLDS.get(random); }
        if (world == null || world.generator != generator) return null;
        TerrainModel model = world.model;
        if (model == null || chunk.getMinY() != model.minY || chunk.getHeight() != model.height
                || chunk.getHeightAccessorForGeneration().getHeight() != model.height) return null;
        for (var section : chunk.getSections()) if (!section.hasOnlyAir()) return null;
        for (var marks : chunk.getPostProcessing()) if (marks != null && !marks.isEmpty()) return null;
        return world.reserve(model, chunk, TERRAIN);
    }

    public static final class Ticket implements AutoCloseable {
        private final World world;
        private final TerrainModel model;
        private final ProtoChunk chunk;
        private final GpuSnapshot input;
        private boolean handedOff;

        private Ticket(World world, TerrainModel model, ProtoChunk chunk, GpuSnapshot input) {
            this.world = world;
            this.model = model;
            this.chunk = chunk;
            this.input = input;
            input.x = chunk.getPos().x();
            input.z = chunk.getPos().z();
        }

        public CompletableFuture<ChunkAccess> submit(Beardifier beard, CarvingMask carving, Supplier<ChunkAccess> cpu) {
            if (beard != Beardifier.EMPTY) input.beard = world.beard(model.blocks);
            if (input.capture(model, chunk, beard, carving)) return enqueue(cpu, null);
            return fallback(cpu);
        }

        private CompletableFuture<ChunkAccess> fallback(Supplier<ChunkAccess> cpu) {
            if (input.kind == TERRAIN) GpuStatus.fallback(1);
            return CompletableFuture.completedFuture(cpu.get());
        }

        private CompletableFuture<ChunkAccess> enqueue(Supplier<ChunkAccess> cpu, PalettedContainerFactory factory) {
            var request = new Request(input, System.nanoTime(), new CompletableFuture<>());
            if (!world.offer(request)) return fallback(cpu);
            handedOff = true;
            var validation = world.validation;
            boolean compare = GpuStatus.check() || validation.checking();
            return request.result.orTimeout(3, TimeUnit.SECONDS).handleAsync((ok, failure) -> {
                // A timed-out snapshot can still be in the owner's hands. Never pool it.
                if (failure != null) GpuStatus.disable(validation, "terrain dispatch deadline exceeded");
                try {
                    var area = world.area;
                    if (Boolean.TRUE.equals(ok) && !world.stopped && area != null && area.covers(input.x, input.z)
                            && validation.failure() == null) {
                        if (input.kind == NOISE) return finishNoise(cpu, factory, compare);
                        return finishPacked(cpu, compare);
                    }
                    if (input.kind == TERRAIN) GpuStatus.fallback(1);
                    return cpu.get();
                } finally {
                    if (failure == null) world.release(input);
                }
            }, GlobalExecutors.p0Executor);
        }

        private void compared(String difference) {
            GpuStatus.compared(world.validation, input.kind, SIMULATE_MISMATCH ? "injected mismatch" : difference);
        }

        private ChunkAccess finishNoise(Supplier<ChunkAccess> cpu, PalettedContainerFactory factory, boolean compare) {
            if (input.regional != null) {
                var batch = input.regional;
                if (!batch.valid()) {
                    GpuStatus.disable(world.validation, "invalid regional climate leaf");
                    return cpu.get();
                }
                try {
                    batch.comparing = compare;
                    var result = ScopedValue.where(RegionalClimate.CURRENT, batch).call(cpu::get);
                    if (compare && (batch.mismatch != null || batch.resolved == model.quarts)) compared(batch.mismatch);
                    if ((!compare || GpuStatus.check()) && batch.resolved == model.quarts) GpuStatus.noise();
                    return result;
                } finally {
                    batch.bind(null);
                }
            }
            boolean accepted;
            try {
                accepted = input.canPublishNoise(model);
            } catch (IllegalArgumentException malformed) {
                GpuStatus.disable(world.validation, malformed.getMessage());
                return cpu.get();
            }
            if (!accepted) return cpu.get();
            if (compare) {
                var result = cpu.get();
                var noise = chunk.getNoiseBiomeChunk();
                for (int i = 0; i < input.result.length; i++) {
                    var section = noise.getSection(chunk.getMinSectionY() + (i >>> 6));
                    if (model.biome(section.get(i & 3, (i >>> 4) & 3, (i >>> 2) & 3)) != Byte.toUnsignedInt(input.result[i])) {
                        compared(chunk.getPos() + ": noise biome at quart " + i);
                        return result;
                    }
                }
                compared(model.tree.candidate() != input.lastLeaf ? chunk.getPos() + ": final climate leaf" : null);
                if (GpuStatus.check()) GpuStatus.noise();
                return result;
            }
            chunk.fillNoiseBiomesFromNoise(factory, (x, y, z) -> model.biomes.get(Byte.toUnsignedInt(
                    input.result[(x & 3) | ((z & 3) << 2) | ((y - (model.minY >> 2)) << 4)])));
            model.tree.advance(input.lastLeaf);
            GpuStatus.noise();
            return chunk;
        }

        private ChunkAccess finishPacked(Supplier<ChunkAccess> cpu, boolean compare) {
            PackedTerrain packed;
            try {
                packed = new PackedTerrain(input, model, compare);
            } catch (IllegalArgumentException malformed) {
                GpuStatus.disable(world.validation, "invalid terrain readback: " + malformed.getMessage());
                if (input.kind == TERRAIN) GpuStatus.fallback(1);
                return cpu.get();
            }
            if (input.kind == ZOOM) {
                if (compare) {
                    var result = cpu.get();
                    compared(packed.matchesBiomes(chunk) ? null : chunk.getPos() + ": zoomed biomes");
                    if (GpuStatus.check()) GpuStatus.zoom();
                    return result;
                }
                packed.installBiomes(chunk);
                GpuStatus.zoom();
                return chunk;
            }
            if (compare) {
                var result = cpu.get();
                Heightmap.primeHeightmaps(chunk, MAPS);
                String diff = GpuStatus.check() && !packed.matchesBiomes(chunk) ? "biome snapshot changed" : packed.difference(chunk);
                compared(diff == null ? null : chunk.getPos() + ": " + diff);
                if (GpuStatus.check()) GpuStatus.completed(1);
                else GpuStatus.fallback(1);
                return result;
            }
            packed.installTerrain(chunk);
            GpuStatus.completed(1);
            return chunk;
        }

        @Override public void close() {
            if (!handedOff) world.release(input);
        }
    }

    private record Request(GpuSnapshot input, long admitted, CompletableFuture<Boolean> result) {}

    private static final class Queue {
        final ArrayDeque<Request> waiting = new ArrayDeque<>();
        final ArrayDeque<GpuSnapshot> pool = new ArrayDeque<>();
        int admitted;
    }
    private static final class Batch {
        final ArrayList<Request> requests;
        final ArrayList<GpuSnapshot> inputs;
        long submitted, id;
        boolean sharedAtSubmit;
        int rectangles, points;

        Batch(int capacity) {
            requests = new ArrayList<>(capacity);
            inputs = new ArrayList<>(capacity);
        }
    }

    private static final class World implements Runnable {
        private final NoiseBasedChunkGenerator generator;
        private final RandomState random;
        private final Thread owner;
        private final Queue[] queues = {new Queue(), new Queue(), new Queue()};
        private final ArrayDeque<DensityBuffer> beards = new ArrayDeque<>();
        private final boolean plainClimate;
        private final Batch[] flights;
        private final int capacity;
        private volatile TerrainModel model;
        private GpuValidation validation;
        private volatile Pregeneration.Scope area;
        private volatile boolean stopped;
        private final long created = System.nanoTime();
        private long warmUntil;
        private final GraphicsBudget graphics = new GraphicsBudget();
        private long sequence;

        World(NoiseBasedChunkGenerator generator, RandomState random, Pregeneration.Scope area) {
            this.generator = generator;
            this.random = random;
            this.area = area;
            plainClimate = generator.getBiomeSource().getClass() == MultiNoiseBiomeSource.class
                    && vanillaSource(MultiNoiseBiomeSource.class);
            owner = Thread.ofPlatform().daemon().name("Chunkgen Vulkan").unstarted(this);
            capacity = CAPACITY;
            flights = new Batch[SLOTS];
            for (int i = 0; i < flights.length; i++) flights[i] = new Batch(capacity);
        }

        private static boolean vanillaSource(Class<?> type) {
            for (var method : type.getDeclaredMethods()) {
                var merged = method.getDeclaredAnnotation(MixinMerged.class);
                if (merged != null && !merged.mixin().startsWith("com.ishland.c2me.")
                        && !merged.mixin().startsWith("io.github.furrymileon.overclocked.mixin.c2me.")) {
                    LOG.info("GPU noise biomes using CPU for {}", merged.mixin());
                    return false;
                }
            }
            return true;
        }

        Ticket reserve(TerrainModel model, ProtoChunk chunk, GpuSnapshot.Kind kind) {
            var scope = area;
            if (scope == null || !scope.covers(chunk.getPos().x(), chunk.getPos().z())) return null;
            GpuSnapshot input;
            synchronized (this) {
                Queue queue = queues[kind.ordinal()];
                if (stopped || area != scope || validation.failure() != null || graphics.cooling()
                        || queue.admitted >= capacity * (BULK_STORAGE && !scope.online ? flights.length + 1 : 1)) return null;
                queue.admitted++;
                input = queue.pool.pollLast();
            }
            return new Ticket(this, model, chunk, input == null ? new GpuSnapshot(kind, model) : input);
        }

        DensityBuffer beard(int size) {
            DensityBuffer buffer;
            synchronized (this) { buffer = beards.pollLast(); }
            return buffer == null ? DensityBuffer.createUnpooled(size) : buffer;
        }

        synchronized void release(GpuSnapshot input) {
            if (input.beard != null) {
                beards.addLast(input.beard);
                input.beard = null;
            }
            input.mask = null;
            Queue queue = queues[input.kind.ordinal()];
            queue.pool.addLast(input);
            queue.admitted--;
        }

        synchronized boolean offer(Request request) {
            if (stopped || validation.failure() != null || graphics.cooling() || !area.accepting()) return false;
            var waiting = queues[request.input.kind.ordinal()].waiting;
            waiting.addLast(request);
            if (!BULK_STORAGE || waiting.size() == 1 || waiting.size() == capacity) LockSupport.unpark(owner);
            return true;
        }

        private synchronized long drain(Batch batch, long now, int cap) {
            if (stopped || area == null) return Long.MAX_VALUE;
            if (graphics.cooling(now) || !area.accepting()) {
                for (Queue queue : queues) {
                    Request request;
                    while ((request = queue.waiting.pollFirst()) != null) request.result.complete(false);
                }
                return Long.MAX_VALUE;
            }
            ArrayDeque<Request> waiting = null;
            long delay = Long.MAX_VALUE;
            for (Queue queue : queues) {
                var candidates = queue.waiting;
                if (candidates.isEmpty()) continue;
                long age = now - candidates.getFirst().admitted;
                long remaining = BULK_STORAGE && !area.online && !graphics.shared() && candidates.size() < cap ? GATHER_NS - age : -age;
                if (remaining < delay) {
                    delay = remaining;
                    waiting = candidates;
                }
            }
            if (waiting == null || delay > 0) return delay;
            while (!waiting.isEmpty() && batch.requests.size() < cap) {
                Request request = waiting.removeFirst();
                batch.requests.add(request);
                batch.inputs.add(request.input);
            }
            return 0;
        }

        synchronized void park() {
            if (!stopped && !area.online && model != null) {
                boolean idle = true;
                for (Queue queue : queues) idle &= queue.admitted == 0;
                if (idle) {
                    warmUntil = System.nanoTime() + WARM_NS;
                    area = null;
                    LockSupport.unpark(owner);
                    return;
                }
            }
            stop();
        }

        synchronized boolean resume(Pregeneration.Scope next) {
            if (stopped || area != null || System.nanoTime() - warmUntil >= 0) return false;
            area = next;
            LockSupport.unpark(owner);
            return true;
        }

        private synchronized long parked() {
            if (area != null) return 0;
            long remaining = warmUntil - System.nanoTime();
            if (remaining <= 0) stop();
            return remaining;
        }

        synchronized void stop() {
            stopped = true;
            model = null;
            LockSupport.unpark(owner);
        }

        @Override public void run() {
            try {
                if (stopped) return;
                // The registry's identity-set iteration order is not stable across JVMs.
                // Keep emitted masks (and therefore the driver cache key) reproducible.
                var biomes = generator.getBiomeSource().possibleBiomes().stream()
                        .sorted(Comparator.comparing(b -> b.unwrapKey()
                                .orElseThrow(() -> new IllegalArgumentException("unregistered terrain biome")).identifier()))
                        .toList();
                try (var live = new GpuHarness(GpuStatus.vendor(), generator, random, biomes, capacity, flights.length,
                        plainClimate, BULK_STORAGE, check -> validation = check);
                     var probe = live.device.graphicsProbe(); var trace = trace()) {
                    if (stopped || area.blocked() || validation.failure() != null) return;
                    var pipeline = live.pipeline;
                    GpuStatus.ready(random, live.device.name(), pipeline.deviceBytes(), pipeline.stagingBytes(), validation);
                    LOG.info("GPU terrain ready: {}, transfer queues {}, {} slots, {}/{} material rules, climate tree {}",
                            live.device.name(), live.device.transferQueues(), flights.length,
                            live.model.surface.supportedRules(), live.model.surface.totalRules(),
                            live.model.regional != null || plainClimate && live.model.tree != null && !live.model.namespaced);
                    model = live.model;
                    while (!stopped && validation.failure() == null) {
                        long idle = parked();
                        if (idle > 0) LockSupport.parkNanos(this, idle);
                        else if (idle < 0) break;
                        else {
                            var scope = area;
                            if (scope == null) continue;
                            if (scope.blocked()) break;
                            turn(live, probe, trace);
                        }
                    }
                }
            } catch (io.github.furrymileon.overclocked.gpu.vk.Vk.Unavailable unavailable) {
                GpuStatus.unavailable(unavailable.getMessage());
            } catch (io.github.furrymileon.overclocked.gpu.vk.Vk.Failure failure) {
                if (failure.result == io.github.furrymileon.overclocked.gpu.vk.Vk.OUT_OF_DEVICE_MEMORY
                        || failure.result == io.github.furrymileon.overclocked.gpu.vk.Vk.INCOMPATIBLE_DRIVER) {
                    GpuStatus.unavailable(failure.getMessage());
                } else GpuStatus.disable(validation, failure.getMessage());
            } catch (IllegalArgumentException unsupported) {
                if (validation == null) GpuStatus.unavailable(unsupported.getMessage());
                else GpuStatus.disable(validation, unsupported.toString());
            } catch (RuntimeException | IOException | LinkageError | OutOfMemoryError failure) {
                GpuStatus.disable(validation, failure.toString());
            } finally {
                stop();
                GpuStatus.released(random);
                for (Batch batch : flights) for (Request request : batch.requests) request.result.complete(null);
                for (Queue queue : queues) {
                    for (Request request : queue.waiting) request.result.complete(null);
                    queue.waiting.clear();
                }
                for (Batch batch : flights) { batch.requests.clear(); batch.inputs.clear(); }
                finished(this);
            }
        }

        private void turn(GpuHarness live, GraphicsBudget.Probe probe, BufferedWriter trace) throws IOException {
            long delay = Long.MAX_VALUE;
            int pending = -1, inFlight = 0;
            boolean previouslyShared = graphics.shared();
            graphics.sample(System.nanoTime(), probe);
            boolean shared = graphics.shared();
            if (shared != previouslyShared) LOG.info("GPU terrain graphics contention: {}", shared ? "small batches" : "full batches");
            if (shared) for (Batch batch : flights) if (!batch.requests.isEmpty()) inFlight++;
            for (int slot = 0; slot < flights.length; slot++) {
                Batch batch = flights[slot];
                if (!batch.requests.isEmpty()) {
                    if (!live.await(slot, 0)) {
                        if (System.nanoTime() - batch.submitted > FENCE_NS) throw new IllegalStateException("terrain fence timeout");
                        if (pending < 0 || flights[pending].submitted > batch.submitted) pending = slot;
                        continue;
                    }
                    long now = System.nanoTime();
                    graphics.completed(now, now - batch.submitted, batch.sharedAtSubmit);
                    if (shared) inFlight--;
                    if (trace != null) record(trace, slot, batch, now, live.pipeline.timeline(slot));
                    for (int i = 0; i < batch.requests.size(); i++) {
                        Request request = batch.requests.get(i);
                        request.result.complete(live.readBatch(slot, i, request.input));
                    }
                    batch.requests.clear();
                    batch.inputs.clear();
                }
                if (shared && inFlight != 0) continue;
                long wait = drain(batch, System.nanoTime(), graphics.limit(capacity));
                if (wait == 0) {
                    if (SIMULATE_LOSS) throw new IllegalStateException("VK_ERROR_DEVICE_LOST (simulation)");
                    live.dispatchBatch(slot, batch.inputs, BULK_STORAGE);
                    if (trace != null) {
                        batch.rectangles = live.grid.count;
                        batch.points = live.grid.points;
                    }
                    if (shared) inFlight++;
                    batch.sharedAtSubmit = shared;
                    batch.submitted = System.nanoTime();
                    batch.id = ++sequence;
                }
                delay = Math.min(delay, wait);
            }
            if (delay == 0 || stopped || validation.failure() != null) return;
            if (pending >= 0) live.await(pending, Math.min(delay, 150_000));
            else LockSupport.parkNanos(this, Math.min(delay, 250_000_000));
        }

        private BufferedWriter trace() throws IOException {
            if (!TRACE) return null;
            var out = Files.newBufferedWriter(Path.of(System.getProperty("chunkgen.gpu.traceFile", "gpu.tsv")));
            out.write("batch\tslot\tchunks\tadmitted\tsubmit\tretire\tuploadStart\tuploadEnd\tcomputeStart\tcomputeEnd\tdownloadStart\tdownloadEnd\tstage\trectangles\tgridPoints\n");
            return out;
        }

        private static void record(BufferedWriter out, int slot, Batch batch, long retired, long[] times) throws IOException {
            out.write(batch.id + "\t" + slot + "\t" + batch.requests.size() + "\t" + batch.requests.getFirst().admitted
                    + "\t" + batch.submitted + "\t" + retired);
            for (int i = 0; i < 6; i++) out.write("\t" + (times == null ? 0 : times[i]));
            out.write("\t" + batch.inputs.getFirst().kind + "\t" + batch.rectangles + "\t" + batch.points);
            out.newLine();
            if ((batch.id & 31) == 0) out.flush();
        }
    }

    public static void close() {
        Thread[] retiring;
        synchronized (GpuTerrain.class) {
            playerArriving();
            // A completed cohort has left WORLDS, but its daemon may still be
            // destroying the native device. Don't race the JVM's driver teardown.
            if (OWNERS.isEmpty()) return;
            retiring = new Thread[OWNERS.size()];
            int i = 0;
            for (World world : OWNERS.values()) retiring[i++] = world.owner;
        }
        // finished() takes the class lock. Never join under it or on player arrival.
        boolean interrupted = false;
        try {
            for (Thread thread : retiring) {
                while (thread.isAlive()) {
                    try {
                        thread.join();
                    } catch (InterruptedException e) {
                        interrupted = true;
                    }
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
