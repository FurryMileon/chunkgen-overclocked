package io.github.furrymileon.overclocked.gpu;

import io.github.furrymileon.overclocked.gpu.vk.Vk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Objects;

import static io.github.furrymileon.overclocked.gpu.vk.Vk.struct;
import static java.lang.foreign.MemorySegment.NULL;
import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

final class VulkanDevice implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger("Chunkgen Overclocked");
    private static final int STORAGE = 0x20, TRANSFER_SRC = 1, TRANSFER_DST = 2;
    private static final int DEVICE_LOCAL = 1, HOST_VISIBLE = 2, HOST_COHERENT = 4, HOST_CACHED = 8;
    private static final int STORAGE_DESCRIPTOR = 7, COMPUTE = 1, COMPUTE_SHADER = 0x20;
    private static final int COMPUTE_STAGE = 0x800, TRANSFER_STAGE = 0x1000, HOST_STAGE = 0x4000, ALL_COMMANDS = 0x10000;
    private static final int SHADER_READ = 0x20, SHADER_WRITE = 0x40, TRANSFER_READ = 0x800, TRANSFER_WRITE = 0x1000, HOST_READ = 0x2000;
    private static final int MEMORY_READ = 0x8000, MEMORY_WRITE = 0x10000;
    private static final int UPLOAD = 1, DISPATCH = 2, DOWNLOAD = 4, TIMESTAMPS = 6;
    private static final int GRID_WIDTH = 65535;
    private static final ValueLayout.OfInt SPIRV_LE = ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfInt SPIRV_BE = SPIRV_LE.withOrder(ByteOrder.BIG_ENDIAN);

    private record Queues(int computeFamily, int transferFamily, int transferCount, int timestampBits) {}

    record Adapter(MemorySegment physical, String name, int rank, Queues queues, int[] memoryFlags, long[] memoryHeapBytes,
                           long localBytes, long maxStorage, long maxPush, long maxBindings, long maxAllocations, long maxAllocationBytes,
                           long groupsX, long groupsY, float timestampPeriod, int vendor, int device, int driver,
                           byte[] uuid, byte[] deviceUuid, byte[] driverUuid) {
        PipelineCacheFile cache(byte[][] code, ByteBuffer rules, int bindings, int pushBytes) {
            return new PipelineCacheFile(Path.of(System.getProperty("chunkgen.gpu.cacheDir", ".cache/chunkgen-overclocked")),
                    vendor, device, driver, uuid, code, rules, bindings, pushBytes);
        }
    }

    private final Thread owner = Thread.currentThread();
    private final Vk vk;
    private final MemorySegment instance, device, queue, uploadQueue, downloadQueue;
    private final Adapter adapter;
    private final PipelineCacheFile cache;
    private final int timestampBits;
    private final MethodHandle calibratedTimestamps;
    private final ArrayList<Program> programs = new ArrayList<>();
    private int allocations;
    private boolean lost, closed, destroyed;

    private VulkanDevice(Vk vk, MemorySegment instance, MemorySegment device, MemorySegment queue, Adapter adapter,
                         MemorySegment uploadQueue, MemorySegment downloadQueue, int timestampBits, MethodHandle calibratedTimestamps,
                         PipelineCacheFile cache) {
        this.vk = vk;
        this.instance = instance;
        this.device = device;
        this.queue = queue;
        this.adapter = adapter;
        this.cache = cache;
        this.uploadQueue = uploadQueue;
        this.downloadQueue = downloadQueue;
        this.timestampBits = timestampBits;
        this.calibratedTimestamps = calibratedTimestamps;
    }

    static VulkanDevice open(int vendor) {
        return open(vendor, 0, _ -> null);
    }

    static VulkanDevice open(int vendor, long deviceBytes, java.util.function.Function<Adapter, PipelineCacheFile> prepare) {
        Vk.Loader loader = null;
        Vk vk = null;
        MemorySegment instance = NULL, device = NULL;
        try (Arena arena = Arena.ofConfined()) {
            loader = new Vk.Loader(arena);
            MemorySegment version = arena.allocate(JAVA_INT);
            Vk.check("vkEnumerateInstanceVersion", (int) loader.enumerateInstanceVersion.invokeExact(version));
            if (!supports12(version.get(JAVA_INT, 0))) throw new Vk.Unavailable("Vulkan loader does not support Vulkan 1.2");

            // Vulkan C structure sizes and field offsets for 64-bit Linux and Windows.
            MemorySegment app = struct(arena, 48, 0); // VkApplicationInfo
            app.set(JAVA_INT, 44, Vk.API_1_2);
            MemorySegment create = struct(arena, 64, 1); // VkInstanceCreateInfo
            create.set(ADDRESS, 24, app);
            MemorySegment out = arena.allocate(ADDRESS);
            Vk.check("vkCreateInstance", (int) loader.createInstance.invokeExact(create, NULL, out));
            instance = out.get(ADDRESS, 0);
            vk = new Vk(loader, arena, instance);
            boolean trace = Boolean.getBoolean("chunkgen.gpu.trace");
            Adapter adapter = select(vk, instance, arena, vendor, trace, deviceBytes);
            PipelineCacheFile cache = prepare.apply(adapter);
            Queues queues = adapter.queues();
            int timestampBits = adapter.timestampPeriod() > 0 && Float.isFinite(adapter.timestampPeriod()) ? queues.timestampBits() : 0;
            String calibration = null;
            if (timestampBits != 0) {
                // Core timestamp queries are not guaranteed comparable across submissions.
                calibration = calibrationExtension(vk, adapter.physical(), arena);
                if (calibration == null) timestampBits = 0;
            }

            MemorySegment features = arena.allocate(220, 4); // VkPhysicalDeviceFeatures
            features.set(JAVA_INT, 156, 1); // shaderFloat64
            features.set(JAVA_INT, 160, 1); // shaderInt64
            MemorySegment v12 = struct(arena, 208, 51); // VkPhysicalDeviceVulkan12Features
            v12.set(JAVA_INT, 24, 1); // storageBuffer8BitAccess
            v12.set(JAVA_INT, 48, 1); // shaderInt8
            v12.set(JAVA_INT, 140, 1); // scalarBlockLayout
            if (timestampBits != 0) v12.set(JAVA_INT, 160, 1); // hostQueryReset
            boolean separateFamily = queues.computeFamily() != queues.transferFamily();
            MemorySegment queueInfos = arena.allocate(separateFamily ? 80 : 40, 8); // VkDeviceQueueCreateInfo[]
            queueInfo(arena, queueInfos, queues.computeFamily(), separateFamily ? 1 : 1 + queues.transferCount());
            if (separateFamily) queueInfo(arena, queueInfos.asSlice(40, 40), queues.transferFamily(), queues.transferCount());
            MemorySegment deviceInfo = struct(arena, 72, 3); // VkDeviceCreateInfo
            deviceInfo.set(ADDRESS, 8, v12);
            deviceInfo.set(JAVA_INT, 20, separateFamily ? 2 : 1);
            deviceInfo.set(ADDRESS, 24, queueInfos);
            if (calibration != null) {
                deviceInfo.set(JAVA_INT, 48, 1);
                deviceInfo.set(ADDRESS, 56, arena.allocateFrom(ADDRESS, arena.allocateFrom("VK_" + calibration + "_calibrated_timestamps")));
            }
            deviceInfo.set(ADDRESS, 64, features);
            Vk.check("vkCreateDevice (" + adapter.name() + ')',
                    (int) vk.createDevice.invokeExact(adapter.physical(), deviceInfo, NULL, out));
            device = out.get(ADDRESS, 0);
            vk.getDeviceQueue.invokeExact(device, queues.computeFamily(), 0, out);
            MemorySegment queue = out.get(ADDRESS, 0), uploadQueue = queue, downloadQueue = queue;
            if (queues.transferCount() != 0) {
                int first = separateFamily ? 0 : 1;
                vk.getDeviceQueue.invokeExact(device, queues.transferFamily(), first, out);
                uploadQueue = out.get(ADDRESS, 0);
                downloadQueue = uploadQueue;
                if (queues.transferCount() == 2) {
                    vk.getDeviceQueue.invokeExact(device, queues.transferFamily(), first + 1, out);
                    downloadQueue = out.get(ADDRESS, 0);
                }
            }
            MethodHandle clock = timestampBits != 0 && timestampBits < 64 ? vk.calibratedTimestamps(loader, arena, device, calibration) : null;
            return new VulkanDevice(vk, instance, device, queue, adapter, uploadQueue, downloadQueue, timestampBits, clock, cache);
        } catch (Throwable failure) {
            if (!device.equals(NULL)) {
                try {
                    vk.destroyDevice.invokeExact(device, NULL);
                } catch (Throwable cleanup) {
                    failure.addSuppressed(cleanup);
                    throw Vk.failure("Opening Vulkan", failure);
                }
            }
            if (!instance.equals(NULL)) {
                try {
                    loader.destroyInstance.invokeExact(instance, NULL);
                } catch (Throwable cleanup) {
                    failure.addSuppressed(cleanup);
                }
            }
            throw Vk.failure("Opening Vulkan", failure);
        }
    }

    private static void queueInfo(Arena arena, MemorySegment info, int family, int count) {
        MemorySegment priorities = arena.allocate(JAVA_FLOAT, count);
        for (int i = 0; i < count; i++) priorities.setAtIndex(JAVA_FLOAT, i, 0.2f);
        info.set(JAVA_INT, 0, 2);
        info.set(JAVA_INT, 20, family);
        info.set(JAVA_INT, 24, count);
        info.set(ADDRESS, 32, priorities);
    }

    private static String calibrationExtension(Vk vk, MemorySegment physical, Arena arena) throws Throwable {
        MemorySegment count = arena.allocate(JAVA_INT);
        MemorySegment extensions;
        int result;
        do {
            Vk.check("vkEnumerateDeviceExtensionProperties",
                    (int) vk.enumerateDeviceExtensionProperties.invokeExact(physical, NULL, count, NULL));
            int n = count.get(JAVA_INT, 0);
            if (n == 0) return null;
            extensions = arena.allocate(n * 260L, 4); // VkExtensionProperties[]
            result = (int) vk.enumerateDeviceExtensionProperties.invokeExact(physical, NULL, count, extensions);
        } while (result == Vk.INCOMPLETE);
        Vk.check("vkEnumerateDeviceExtensionProperties", result);
        boolean ext = false;
        for (int i = 0; i < count.get(JAVA_INT, 0); i++) {
            String name = extensions.getString(i * 260L);
            if (name.equals("VK_KHR_calibrated_timestamps")) return "KHR";
            ext |= name.equals("VK_EXT_calibrated_timestamps");
        }
        return ext ? "EXT" : null;
    }

    private static boolean supports12(int version) {
        return (version >>> 29) == 0 && version >= Vk.API_1_2;
    }

    private static Adapter select(Vk vk, MemorySegment instance, Arena arena, int vendor, boolean trace, long deviceBytes) throws Throwable {
        MemorySegment count = arena.allocate(JAVA_INT);
        MemorySegment physicals;
        int result;
        do {
            Vk.check("vkEnumeratePhysicalDevices", (int) vk.enumeratePhysicalDevices.invokeExact(instance, count, NULL));
            int n = count.get(JAVA_INT, 0);
            if (n == 0) throw new Vk.Unavailable("Vulkan loader found no physical devices");
            physicals = arena.allocate(ADDRESS, n);
            result = (int) vk.enumeratePhysicalDevices.invokeExact(instance, count, physicals);
        } while (result == Vk.INCOMPLETE);
        Vk.check("vkEnumeratePhysicalDevices", result);

        MemorySegment properties = struct(arena, 840, 1000059001); // VkPhysicalDeviceProperties2
        MemorySegment fp = struct(arena, 88, 1000197000); // VkPhysicalDeviceFloatControlsProperties
        MemorySegment maintenance = struct(arena, 32, 1000168000); // VkPhysicalDeviceMaintenance3Properties
        properties.set(ADDRESS, 8, fp);
        fp.set(ADDRESS, 8, maintenance);
        MemorySegment identity = struct(arena, 64, 1000071004); // VkPhysicalDeviceIDProperties
        maintenance.set(ADDRESS, 8, identity);
        MemorySegment limits = properties.asSlice(312, 504);
        MemorySegment features = struct(arena, 240, 1000059000); // VkPhysicalDeviceFeatures2
        MemorySegment v12 = struct(arena, 208, 51);
        features.set(ADDRESS, 8, v12);
        MemorySegment memory = arena.allocate(520, 8); // VkPhysicalDeviceMemoryProperties
        Adapter best = null;
        StringBuilder rejected = new StringBuilder();
        int n = count.get(JAVA_INT, 0);
        for (int i = 0; i < n; i++) {
            MemorySegment physical = physicals.getAtIndex(ADDRESS, i);
            vk.getPhysicalDeviceProperties2.invokeExact(physical, properties);
            if (vendor != 0 && vendor != properties.get(JAVA_INT, 24)) continue;
            int type = properties.get(JAVA_INT, 32);
            int rank = type == 2 ? 2 : type == 1 ? 1 : 0;
            if (rank == 0) continue;
            String name = properties.asSlice(36, 256).getString(0).replace('\n', ' ').replace('\r', ' ');
            if (!supports12(properties.get(JAVA_INT, 16))) {
                reject(rejected, name, "requires Vulkan 1.2");
                continue;
            }
            vk.getPhysicalDeviceFeatures2.invokeExact(physical, features);
            String missing = missingFeature(features, v12, fp);
            if (missing != null) {
                reject(rejected, name, "missing " + missing);
                continue;
            }
            boolean timestamps = trace && v12.get(JAVA_INT, 160) != 0;
            Queues queues = queues(vk, physical, arena, count, timestamps);
            if (queues == null) {
                reject(rejected, name, "no compute queue");
                continue;
            }
            vk.getPhysicalDeviceMemoryProperties.invokeExact(physical, memory);
            int[] memoryFlags = new int[memory.get(JAVA_INT, 0)];
            long[] memoryHeapBytes = new long[memoryFlags.length];
            long localBytes = 0;
            boolean visible = false;
            for (int j = 0; j < memoryFlags.length; j++) {
                int flags = memoryFlags[j] = memory.get(JAVA_INT, 4 + j * 8L);
                int heap = memory.get(JAVA_INT, 8 + j * 8L);
                long bytes = memoryHeapBytes[j] = memory.get(JAVA_LONG, 264 + heap * 16L);
                if ((flags & DEVICE_LOCAL) != 0) localBytes = Math.max(localBytes, bytes);
                visible |= (flags & HOST_VISIBLE) != 0;
            }
            if (!visible || localBytes == 0) {
                reject(rejected, name, "no host-visible or device-local memory");
                continue;
            }
            if (localBytes < deviceBytes) {
                reject(rejected, name, "insufficient video memory");
                continue;
            }
            long maxBindings = Math.min(Math.min(u32(limits, 76), u32(limits, 92)), Math.min(u32(limits, 108), u32(maintenance, 16)));
            if (best == null || rank > best.rank() || (rank == best.rank() && localBytes > best.localBytes())) {
                best = new Adapter(physical, name, rank, queues, memoryFlags, memoryHeapBytes, localBytes, u32(limits, 28), u32(limits, 32),
                        maxBindings, u32(limits, 36), maintenance.get(JAVA_LONG, 24), u32(limits, 220), u32(limits, 224), limits.get(JAVA_FLOAT, 424),
                        properties.get(JAVA_INT, 24), properties.get(JAVA_INT, 28), properties.get(JAVA_INT, 20),
                        properties.asSlice(292, 16).toArray(JAVA_BYTE), identity.asSlice(16, 16).toArray(JAVA_BYTE),
                        identity.asSlice(32, 16).toArray(JAVA_BYTE));
            }
        }
        if (best != null) return best;
        String requested = vendor == 0 ? "discrete or integrated GPU" : "GPU for vendor 0x" + Integer.toHexString(vendor);
        throw new Vk.Unavailable("No qualifying Vulkan " + requested + rejected);
    }

    private static void reject(StringBuilder rejected, String name, String reason) {
        rejected.append(rejected.isEmpty() ? ": " : "; ").append(name).append(" (").append(reason).append(')');
    }

    private static String missingFeature(MemorySegment features, MemorySegment v12, MemorySegment fp) {
        if (features.get(JAVA_INT, 172) == 0) return "shaderFloat64";
        if (features.get(JAVA_INT, 176) == 0) return "shaderInt64";
        if (v12.get(JAVA_INT, 24) == 0) return "storageBuffer8BitAccess";
        if (v12.get(JAVA_INT, 48) == 0) return "shaderInt8";
        if (v12.get(JAVA_INT, 140) == 0) return "scalarBlockLayout";
        if (fp.get(JAVA_INT, 28) == 0) return "shaderSignedZeroInfNanPreserveFloat32";
        if (fp.get(JAVA_INT, 32) == 0) return "shaderSignedZeroInfNanPreserveFloat64";
        if (fp.get(JAVA_INT, 64) == 0) return "shaderRoundingModeRTEFloat32";
        if (fp.get(JAVA_INT, 68) == 0) return "shaderRoundingModeRTEFloat64";
        return null;
    }

    private static Queues queues(Vk vk, MemorySegment physical, Arena arena, MemorySegment count, boolean timestamps) throws Throwable {
        vk.getPhysicalDeviceQueueFamilyProperties.invokeExact(physical, count, NULL);
        int n = count.get(JAVA_INT, 0);
        if (n == 0) return null;
        MemorySegment families = arena.allocate(n * 24L, 4);
        vk.getPhysicalDeviceQueueFamilyProperties.invokeExact(physical, count, families);
        n = count.get(JAVA_INT, 0);
        int compute = -1;
        for (int i = 0; i < n; i++) {
            int flags = families.get(JAVA_INT, i * 24L);
            if ((flags & 2) == 0 || families.get(JAVA_INT, i * 24L + 4) == 0) continue;
            if (compute < 0) compute = i;
            if ((flags & 1) == 0) {
                compute = i;
                break;
            }
        }
        if (compute < 0) return null;

        int transfer = compute, available = 0, bestRank = 0;
        for (int i = 0; i < n; i++) {
            int flags = families.get(JAVA_INT, i * 24L);
            if ((flags & 7) == 0) continue; // Graphics and compute queues implicitly support buffer copies.
            int extra = families.get(JAVA_INT, i * 24L + 4) - (i == compute ? 1 : 0);
            if (extra <= 0) continue;
            int rank = (flags & 3) == 0 ? 3 : i == compute ? 2 : 1;
            int usable = Math.min(2, extra);
            if (rank > bestRank || (rank == bestRank && usable > available)) {
                transfer = i;
                available = usable;
                bestRank = rank;
            }
        }
        int bits = timestamps ? Math.min(families.get(JAVA_INT, 8 + compute * 24L), families.get(JAVA_INT, 8 + transfer * 24L)) : 0;
        return new Queues(compute, transfer, available, bits);
    }

    private static long u32(MemorySegment segment, long offset) {
        return Integer.toUnsignedLong(segment.get(JAVA_INT, offset));
    }

    String name() {
        requireOwner();
        return adapter.name();
    }

    GraphicsBudget.Probe graphicsProbe() {
        requireOwner();
        return GraphicsBudget.open(adapter.vendor(), adapter.deviceUuid());
    }

    int transferQueues() {
        requireOwner();
        return adapter.queues().transferCount();
    }

    Program create(byte[][] spirv, ByteBuffer rules, int[] sizes, int pushBytes, int slots, int[] uploads, int[] downloads) {
        requireOpen();
        if (slots <= 0 || pushBytes < 0 || (pushBytes & 3) != 0) throw new IllegalArgumentException("Invalid Vulkan slots or push size");
        if (pushBytes > adapter.maxPush()) throw new Vk.Unavailable("Vulkan maxPushConstantsSize: " + adapter.maxPush());
        if (sizes.length > adapter.maxBindings()) throw new Vk.Unavailable("Vulkan storage descriptor limit: " + adapter.maxBindings());
        for (int i = 0; i < sizes.length; i++) {
            if (sizes[i] <= 0) throw new IllegalArgumentException("Invalid Vulkan storage size at binding " + i);
            if (sizes[i] > adapter.maxStorage()) throw new Vk.Unavailable("Vulkan maxStorageBufferRange: " + adapter.maxStorage());
        }
        Transfer upload = Transfer.layout(sizes, uploads), download = Transfer.layout(sizes, downloads);
        try {
            reapClosed();
            requireOpen();
            long perSlot = (long) sizes.length + (upload.bytes() == 0 ? 0 : 1) + (download.bytes() == 0 ? 0 : 1);
            long needed = allocations + slots * perSlot;
            if (needed > adapter.maxAllocations()) throw new Vk.Unavailable("Vulkan maxMemoryAllocationCount: " + adapter.maxAllocations());
        } catch (Throwable failure) {
            throw Vk.failure("Preparing Vulkan program", failure);
        }
        Program program = new Program(spirv.length, sizes.clone(), pushBytes, slots, upload, download);
        try (Arena arena = Arena.ofConfined()) {
            program.init(arena, spirv, rules);
            programs.add(program);
            return program;
        } catch (Throwable failure) {
            try {
                program.stop();
                program.destroy();
            } catch (Throwable cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw Vk.failure("Creating Vulkan program", failure);
        }
    }

    private void requireOwner() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Vulkan accessed outside its owner thread");
    }

    private void requireOpen() {
        requireOwner();
        if (closed) throw new IllegalStateException("Vulkan device is closed");
        if (lost) throw Vk.error("Vulkan device", Vk.DEVICE_LOST);
    }

    private void check(String command, int result) {
        if (result == Vk.DEVICE_LOST) lost = true;
        Vk.check(command, result);
    }

    private MemorySegment make(MethodHandle command, String name, MemorySegment info, MemorySegment out) throws Throwable {
        check(name, (int) command.invokeExact(device, info, NULL, out));
        return out.get(ADDRESS, 0);
    }

    private void destroy(MethodHandle command, MemorySegment handle) throws Throwable {
        if (!handle.equals(NULL)) command.invokeExact(device, handle, NULL);
    }

    private void reapClosed() throws Throwable {
        for (int i = programs.size() - 1; i >= 0; i--) {
            Program program = programs.get(i);
            if (program.closed && program.retired()) {
                program.destroy();
                programs.remove(i);
            }
        }
    }

    @Override
    public void close() {
        requireOwner();
        if (destroyed) return;
        closed = true;
        boolean wasLost = lost;
        try {
            int status = (int) vk.deviceWaitIdle.invokeExact(device);
            if (status == Vk.DEVICE_LOST) lost = true;
            else Vk.check("vkDeviceWaitIdle", status);
            for (Program program : programs) {
                program.stop();
                program.destroy();
            }
            programs.clear();
            vk.destroyDevice.invokeExact(device, NULL);
            vk.destroyInstance.invokeExact(instance, NULL);
            destroyed = true;
            if (lost && !wasLost) throw Vk.error("vkDeviceWaitIdle", Vk.DEVICE_LOST);
        } catch (Throwable failure) {
            throw Vk.failure("Closing Vulkan device", failure);
        }
    }

    private record Transfer(long[] offsets, int[] capacities, long bytes) {
        static Transfer layout(int[] sizes, int[] capacities) {
            if (capacities.length != sizes.length) throw new IllegalArgumentException("Invalid Vulkan staging layout");
            long[] offsets = new long[sizes.length];
            long bytes = 0;
            for (int i = 0; i < sizes.length; i++) {
                if (capacities[i] < 0 || capacities[i] > sizes[i]) {
                    throw new IllegalArgumentException("Invalid Vulkan staging capacity at binding " + i);
                }
                if (capacities[i] == 0) {
                    offsets[i] = -1;
                    continue;
                }
                offsets[i] = (bytes + 7) & -8L;
                bytes = offsets[i] + capacities[i];
            }
            return new Transfer(offsets, capacities.clone(), bytes);
        }

        boolean requested(int[] bytes) {
            boolean any = false;
            for (int i = 0; i < bytes.length; i++) {
                if (bytes[i] < 0 || bytes[i] > capacities[i]) {
                    throw new IllegalArgumentException("Invalid Vulkan transfer size at binding " + i + ": " + bytes[i]);
                }
                any |= bytes[i] != 0;
            }
            return any;
        }
    }

    private final class Buffer {
        MemorySegment handle = NULL, memory = NULL, mapping = NULL, range = NULL;
        long allocated;
        boolean mapped;

        void destroy() throws Throwable {
            if (mapped) vk.unmapMemory.invokeExact(device, memory);
            VulkanDevice.this.destroy(vk.destroyBuffer, handle);
            if (!memory.equals(NULL)) {
                vk.freeMemory.invokeExact(device, memory, NULL);
                allocations--;
            }
        }
    }

    private Buffer buffer(Arena temp, Arena maps, MemorySegment out, long bytes, int usage, MemorySegment sharingFamilies) throws Throwable {
        checkAllocationSize(bytes);
        Buffer buffer = new Buffer();
        try {
            MemorySegment info = struct(temp, 56, 12); // VkBufferCreateInfo
            info.set(JAVA_LONG, 24, bytes);
            info.set(JAVA_INT, 32, usage);
            if (!sharingFamilies.equals(NULL)) {
                info.set(JAVA_INT, 36, 1); // CONCURRENT
                info.set(JAVA_INT, 40, 2);
                info.set(ADDRESS, 48, sharingFamilies);
            }
            buffer.handle = make(vk.createBuffer, "vkCreateBuffer", info, out);
            MemorySegment query = struct(temp, 24, 1000146000); // VkBufferMemoryRequirementsInfo2
            query.set(ADDRESS, 16, buffer.handle);
            MemorySegment requirements = struct(temp, 40, 1000146003); // VkMemoryRequirements2
            MemorySegment dedicated = struct(temp, 24, 1000127000); // VkMemoryDedicatedRequirements
            requirements.set(ADDRESS, 8, dedicated);
            vk.getBufferMemoryRequirements2.invokeExact(device, query, requirements);
            buffer.allocated = requirements.get(JAVA_LONG, 16);
            checkAllocationSize(buffer.allocated);
            int type = memoryType(requirements.get(JAVA_INT, 32), buffer.allocated, maps != null, usage == TRANSFER_DST);
            MemorySegment allocation = struct(temp, 32, 5); // VkMemoryAllocateInfo
            allocation.set(JAVA_LONG, 16, buffer.allocated);
            allocation.set(JAVA_INT, 24, type);
            if (dedicated.get(JAVA_INT, 20) != 0) {
                MemorySegment dedicatedInfo = struct(temp, 32, 1000127001); // VkMemoryDedicatedAllocateInfo
                dedicatedInfo.set(ADDRESS, 24, buffer.handle);
                allocation.set(ADDRESS, 8, dedicatedInfo);
            }
            buffer.memory = make(vk.allocateMemory, "vkAllocateMemory", allocation, out);
            allocations++;
            check("vkBindBufferMemory", (int) vk.bindBufferMemory.invokeExact(device, buffer.handle, buffer.memory, 0L));
            if (maps != null) {
                check("vkMapMemory", (int) vk.mapMemory.invokeExact(device, buffer.memory, 0L, -1L, 0, out));
                buffer.mapped = true;
                buffer.mapping = out.get(ADDRESS, 0).reinterpret(bytes, maps, null);
                if ((adapter.memoryFlags()[type] & HOST_COHERENT) == 0) {
                    buffer.range = struct(maps, 40, 6); // VkMappedMemoryRange
                    buffer.range.set(ADDRESS, 16, buffer.memory);
                    buffer.range.set(JAVA_LONG, 32, -1L);
                }
            }
            return buffer;
        } catch (Throwable failure) {
            try {
                buffer.destroy();
            } catch (Throwable cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private void checkAllocationSize(long bytes) {
        if (Long.compareUnsigned(bytes, adapter.maxAllocationBytes()) > 0) {
            throw new Vk.Unavailable("Vulkan maxMemoryAllocationSize: " + Long.toUnsignedString(adapter.maxAllocationBytes()));
        }
    }

    private int memoryType(int allowed, long bytes, boolean host, boolean download) {
        int needed = host ? HOST_VISIBLE : DEVICE_LOCAL;
        int best = -1, bestRank = -1;
        long bestBytes = 0;
        for (int i = 0; i < adapter.memoryFlags().length; i++) {
            int flags = adapter.memoryFlags()[i];
            long capacity = adapter.memoryHeapBytes()[i];
            if ((allowed & (1 << i)) == 0 || (flags & needed) == 0 || capacity < bytes) continue;
            int coherent = (flags & HOST_COHERENT) != 0 ? 1 : 0;
            int cached = (flags & HOST_CACHED) != 0 ? 1 : 0;
            int rank = !host ? 0 : download ? 2 * cached + coherent : 2 * coherent + cached;
            if (rank > bestRank || (rank == bestRank && capacity > bestBytes)) {
                best = i;
                bestRank = rank;
                bestBytes = capacity;
            }
        }
        if (best < 0) throw new Vk.Unavailable("No compatible Vulkan " + (host ? "host-visible" : "device-local") + " memory type for " + bytes + " bytes");
        return best;
    }

    private static MemorySegment barrier(Arena arena, int from, int to) {
        MemorySegment barrier = struct(arena, 24, 46); // VkMemoryBarrier
        barrier.set(JAVA_INT, 16, from);
        barrier.set(JAVA_INT, 20, to);
        return barrier;
    }

    final class Program implements AutoCloseable {
        private final int[] sizes;
        private final int pushBytes;
        private final Transfer uploads, downloads;
        private final boolean split;
        private final Slot[] slots;
        private final MemorySegment[] pipelines;
        private final Arena arena;
        private MemorySegment commandPool = NULL, copyPool = NULL, setLayout = NULL, pipelineLayout = NULL, descriptorPool = NULL;
        private MemorySegment pushData, copyRegion, gpuBarrier, computeBarrier, downloadBarrier, begin, waitStage;
        private MemorySegment timestampBarrier, timestampResults, clockInfo, clockSample, clockDeviation;
        private long deviceBytes, stagingBytes;
        private boolean closed;

        private Program(int kernels, int[] sizes, int pushBytes, int slotCount, Transfer uploads, Transfer downloads) {
            this.sizes = sizes;
            this.pushBytes = pushBytes;
            this.uploads = uploads;
            this.downloads = downloads;
            split = transferQueues() != 0 && (uploads.bytes() != 0 || downloads.bytes() != 0);
            slots = new Slot[slotCount];
            pipelines = new MemorySegment[kernels];
            arena = Arena.ofConfined();
        }

        private void init(Arena temp, byte[][] spirv, ByteBuffer rules) throws Throwable {
            MemorySegment out = temp.allocate(ADDRESS);
            int count = sizes.length;
            MemorySegment layoutPointer = NULL;
            if (count != 0) {
                MemorySegment bindings = temp.allocate(count * 24L, 8); // VkDescriptorSetLayoutBinding[]
                for (int i = 0; i < count; i++) {
                    long binding = i * 24L;
                    bindings.set(JAVA_INT, binding, i);
                    bindings.set(JAVA_INT, binding + 4, STORAGE_DESCRIPTOR);
                    bindings.set(JAVA_INT, binding + 8, 1);
                    bindings.set(JAVA_INT, binding + 12, COMPUTE_SHADER);
                }
                MemorySegment info = struct(temp, 32, 32); // VkDescriptorSetLayoutCreateInfo
                info.set(JAVA_INT, 20, count);
                info.set(ADDRESS, 24, bindings);
                setLayout = make(vk.createDescriptorSetLayout, "vkCreateDescriptorSetLayout", info, out);
                layoutPointer = temp.allocateFrom(ADDRESS, setLayout);
            }
            MemorySegment layoutInfo = struct(temp, 48, 30); // VkPipelineLayoutCreateInfo
            if (count != 0) {
                layoutInfo.set(JAVA_INT, 20, 1);
                layoutInfo.set(ADDRESS, 24, layoutPointer);
            }
            if (pushBytes != 0) {
                MemorySegment range = temp.allocate(12, 4); // VkPushConstantRange
                range.set(JAVA_INT, 0, COMPUTE_SHADER);
                range.set(JAVA_INT, 8, pushBytes);
                layoutInfo.set(JAVA_INT, 32, 1);
                layoutInfo.set(ADDRESS, 40, range);
                pushData = arena.allocate(pushBytes, 4);
            }
            pipelineLayout = make(vk.createPipelineLayout, "vkCreatePipelineLayout", layoutInfo, out);
            buildPipelines(spirv, rules, out);

            Queues queues = adapter.queues();
            commandPool = commandPool(temp, out, queues.computeFamily());
            MemorySegment sharingFamilies = NULL;
            if (split) {
                waitStage = arena.allocateFrom(JAVA_INT, ALL_COMMANDS);
                if (queues.computeFamily() != queues.transferFamily()) {
                    copyPool = commandPool(temp, out, queues.transferFamily());
                    sharingFamilies = temp.allocateFrom(JAVA_INT, queues.computeFamily(), queues.transferFamily());
                }
            }
            MemorySegment allocate = struct(temp, 32, 40); // VkCommandBufferAllocateInfo
            allocate.set(JAVA_INT, 28, 1);
            MemorySegment fenceInfo = struct(temp, 24, 8); // VkFenceCreateInfo
            MemorySegment semaphoreInfo = split ? struct(temp, 24, 9) : NULL; // VkSemaphoreCreateInfo
            MemorySegment queryInfo = NULL;
            if (timestampBits != 0) {
                queryInfo = struct(temp, 32, 11); // VkQueryPoolCreateInfo
                queryInfo.set(JAVA_INT, 20, 2); // TIMESTAMP
                queryInfo.set(JAVA_INT, 24, TIMESTAMPS);
                timestampBarrier = barrier(arena, MEMORY_WRITE, MEMORY_READ);
                timestampResults = arena.allocate(JAVA_LONG, 2);
                if (calibratedTimestamps != null) {
                    clockInfo = struct(arena, 24, 1000184000); // VkCalibratedTimestampInfoKHR, DEVICE time domain
                    clockSample = arena.allocate(JAVA_LONG);
                    clockDeviation = arena.allocate(JAVA_LONG);
                }
            }
            MemorySegment transferPool = copyPool.equals(NULL) ? commandPool : copyPool;
            for (int i = 0; i < slots.length; i++) {
                Slot slot = slots[i] = new Slot(count);
                slot.compute = stage(allocate, fenceInfo, out, commandPool, queue);
                for (int b = 0; b < count; b++) {
                    int transfers = (uploads.offsets()[b] < 0 ? 0 : TRANSFER_DST) | (downloads.offsets()[b] < 0 ? 0 : TRANSFER_SRC);
                    slot.storage[b] = buffer(temp, null, out, sizes[b], STORAGE | transfers, transfers == 0 ? NULL : sharingFamilies);
                    deviceBytes += slot.storage[b].allocated;
                }
                if (uploads.bytes() != 0) {
                    slot.upload = buffer(temp, arena, out, uploads.bytes(), TRANSFER_SRC, NULL);
                    stagingBytes += slot.upload.allocated;
                    slot.uploadViews = views(slot.upload, uploads, false);
                    if (split) {
                        slot.copyIn = stage(allocate, fenceInfo, out, transferPool, uploadQueue);
                        slot.uploadDone = signal(semaphoreInfo);
                    }
                }
                if (downloads.bytes() != 0) {
                    slot.download = buffer(temp, arena, out, downloads.bytes(), TRANSFER_DST, NULL);
                    stagingBytes += slot.download.allocated;
                    slot.downloadViews = views(slot.download, downloads, true);
                    if (split) {
                        slot.copyOut = stage(allocate, fenceInfo, out, transferPool, downloadQueue);
                        slot.computeDone = signal(semaphoreInfo);
                    }
                }
                if (split) {
                    slot.tailA = signal(semaphoreInfo);
                    slot.tailB = signal(semaphoreInfo);
                }
                if (timestampBits != 0) {
                    slot.timeline = new long[TIMESTAMPS];
                    slot.queryPool = make(vk.createQueryPool, "vkCreateQueryPool", queryInfo, out);
                }
            }
            if (count != 0) descriptors(temp, out);
            copyRegion = arena.allocate(24, 8); // VkBufferCopy
            if (!split) gpuBarrier = barrier(arena, SHADER_WRITE | TRANSFER_WRITE, SHADER_READ | SHADER_WRITE | TRANSFER_READ | TRANSFER_WRITE);
            computeBarrier = barrier(arena, SHADER_WRITE, SHADER_READ | SHADER_WRITE);
            downloadBarrier = barrier(arena, TRANSFER_WRITE, HOST_READ);
            begin = struct(arena, 32, 42); // VkCommandBufferBeginInfo
            begin.set(JAVA_INT, 16, 1); // ONE_TIME_SUBMIT
        }

        private MemorySegment commandPool(Arena temp, MemorySegment out, int family) throws Throwable {
            MemorySegment info = struct(temp, 24, 39); // VkCommandPoolCreateInfo
            info.set(JAVA_INT, 16, 2); // RESET_COMMAND_BUFFER
            info.set(JAVA_INT, 20, family);
            return make(vk.createCommandPool, "vkCreateCommandPool", info, out);
        }

        private Stage stage(MemorySegment allocate, MemorySegment fenceInfo, MemorySegment out, MemorySegment pool, MemorySegment queue) throws Throwable {
            allocate.set(ADDRESS, 16, pool);
            MemorySegment commandPointer = arena.allocate(ADDRESS);
            check("vkAllocateCommandBuffers", (int) vk.allocateCommandBuffers.invokeExact(device, allocate, commandPointer));
            MemorySegment submit = struct(arena, 72, 4); // VkSubmitInfo
            submit.set(JAVA_INT, 40, 1);
            submit.set(ADDRESS, 48, commandPointer);
            MemorySegment fencePointer = arena.allocate(ADDRESS);
            MemorySegment fence = make(vk.createFence, "vkCreateFence", fenceInfo, fencePointer);
            return new Stage(queue, commandPointer.get(ADDRESS, 0), submit, fence, fencePointer);
        }

        private Signal signal(MemorySegment info) throws Throwable {
            MemorySegment pointer = arena.allocate(ADDRESS);
            return new Signal(make(vk.createSemaphore, "vkCreateSemaphore", info, pointer), pointer);
        }

        private void buildPipelines(byte[][] spirv, ByteBuffer rules, MemorySegment out) throws Throwable {
            long start = System.nanoTime();
            var file = VulkanDevice.this.cache;
            if (file == null) file = adapter.cache(spirv, rules, sizes.length, pushBytes);
            byte[] previous = file.read();
            MemorySegment cache;
            try (Arena temp = Arena.ofConfined()) {
                var info = struct(temp, 40, 17); // VkPipelineCacheCreateInfo
                if (previous != null) {
                    info.set(JAVA_LONG, 24, previous.length);
                    info.set(ADDRESS, 32, temp.allocateFrom(JAVA_BYTE, previous));
                }
                int result = (int) vk.createPipelineCache.invokeExact(device, info, NULL, out);
                if (result == Vk.DEVICE_LOST) check("vkCreatePipelineCache", result);
                if (result != Vk.SUCCESS) LOG.warn("Vulkan pipeline cache unavailable: {}", result);
                cache = result == Vk.SUCCESS ? out.get(ADDRESS, 0) : NULL;
            }
            try {
                for (int i = 0; i < pipelines.length; i++) {
                    String stage = TerrainModel.STAGES[i];
                    LOG.info("GPU pipeline begin: {} ({} bytes)", stage, spirv[i].length);
                    long begin = System.nanoTime();
                    createPipeline(spirv[i], i, out, cache);
                    LOG.info("GPU pipeline built: {} in {} ms", stage, (System.nanoTime() - begin) / 1_000_000);
                }
                long saved = cache.equals(NULL) ? 0 : saveCache(cache, file);
                LOG.info("GPU pipeline build {} ms, cache input {} bytes, driver output {} bytes",
                        (System.nanoTime() - start) / 1_000_000, previous == null || cache.equals(NULL) ? 0 : previous.length, saved);
            } finally {
                VulkanDevice.this.destroy(vk.destroyPipelineCache, cache);
            }
        }

        private long saveCache(MemorySegment cache, PipelineCacheFile file) throws Throwable {
            try (Arena temp = Arena.ofConfined()) {
                var size = temp.allocate(JAVA_LONG);
                int result = (int) vk.getPipelineCacheData.invokeExact(device, cache, size, NULL);
                if (result == Vk.DEVICE_LOST) check("vkGetPipelineCacheData", result);
                long bytes = size.get(JAVA_LONG, 0);
                if (result != Vk.SUCCESS || bytes <= 0 || bytes > PipelineCacheFile.LIMIT) return 0;
                var data = temp.allocate(bytes, 8);
                result = (int) vk.getPipelineCacheData.invokeExact(device, cache, size, data);
                if (result == Vk.DEVICE_LOST) check("vkGetPipelineCacheData", result);
                if (result != Vk.SUCCESS) return 0;
                long count = size.get(JAVA_LONG, 0);
                file.write(data.asSlice(0, count).asByteBuffer());
                return count;
            }
        }

        private void createPipeline(byte[] spirv, int kernel, MemorySegment out, MemorySegment cache) throws Throwable {
            if (spirv.length < 20 || (spirv.length & 3) != 0) throw new IllegalStateException("Invalid SPIR-V size for Vulkan kernel " + kernel);
            MemorySegment source = MemorySegment.ofArray(spirv);
            ValueLayout.OfInt order = source.get(SPIRV_LE, 0) == 0x07230203 ? SPIRV_LE : SPIRV_BE;
            if (source.get(order, 0) != 0x07230203) throw new IllegalStateException("Invalid SPIR-V magic for Vulkan kernel " + kernel);
            try (Arena temp = Arena.ofConfined()) {
                MemorySegment entry = entryPoint(temp, source, order, spirv.length, kernel);
                MemorySegment code = temp.allocate(spirv.length, 4);
                MemorySegment.copy(source, order, 0, code, JAVA_INT, 0, spirv.length / 4);
                MemorySegment shader = struct(temp, 40, 16); // VkShaderModuleCreateInfo
                shader.set(JAVA_LONG, 24, spirv.length);
                shader.set(ADDRESS, 32, code);
                MemorySegment module = make(vk.createShaderModule, "vkCreateShaderModule (kernel " + kernel + ')', shader, out);
                try {
                    MemorySegment info = struct(temp, 96, 29); // VkComputePipelineCreateInfo
                    info.set(JAVA_INT, 24, 18); // VkPipelineShaderStageCreateInfo
                    info.set(JAVA_INT, 44, COMPUTE_SHADER);
                    info.set(ADDRESS, 48, module);
                    info.set(ADDRESS, 56, entry);
                    info.set(ADDRESS, 72, pipelineLayout);
                    info.set(JAVA_INT, 88, -1);
                    out.set(ADDRESS, 0, NULL);
                    int result = (int) vk.createComputePipelines.invokeExact(device, cache, 1, info, NULL, out);
                    pipelines[kernel] = out.get(ADDRESS, 0);
                    check("vkCreateComputePipelines (kernel " + kernel + ')', result);
                } finally {
                    VulkanDevice.this.destroy(vk.destroyShaderModule, module);
                }
            }
        }

        private void descriptors(Arena temp, MemorySegment out) throws Throwable {
            int count = sizes.length;
            MemorySegment poolSize = temp.allocate(8, 4); // VkDescriptorPoolSize
            poolSize.set(JAVA_INT, 0, STORAGE_DESCRIPTOR);
            poolSize.set(JAVA_INT, 4, Math.multiplyExact(count, slots.length));
            MemorySegment poolInfo = struct(temp, 40, 33); // VkDescriptorPoolCreateInfo
            poolInfo.set(JAVA_INT, 20, slots.length);
            poolInfo.set(JAVA_INT, 24, 1);
            poolInfo.set(ADDRESS, 32, poolSize);
            descriptorPool = make(vk.createDescriptorPool, "vkCreateDescriptorPool", poolInfo, out);
            MemorySegment layouts = temp.allocate(ADDRESS, slots.length);
            for (int i = 0; i < slots.length; i++) layouts.setAtIndex(ADDRESS, i, setLayout);
            MemorySegment allocate = struct(temp, 40, 34); // VkDescriptorSetAllocateInfo
            allocate.set(ADDRESS, 16, descriptorPool);
            allocate.set(JAVA_INT, 24, slots.length);
            allocate.set(ADDRESS, 32, layouts);
            MemorySegment sets = arena.allocate(ADDRESS, slots.length);
            check("vkAllocateDescriptorSets", (int) vk.allocateDescriptorSets.invokeExact(device, allocate, sets));
            MemorySegment info = temp.allocate(count * 24L, 8); // VkDescriptorBufferInfo[]
            MemorySegment writes = temp.allocate(count * 64L, 8); // VkWriteDescriptorSet[]
            for (int i = 0; i < count; i++) {
                long b = i * 24L, w = i * 64L;
                info.set(JAVA_LONG, b + 16, sizes[i]);
                writes.set(JAVA_INT, w, 35);
                writes.set(JAVA_INT, w + 24, i);
                writes.set(JAVA_INT, w + 32, 1);
                writes.set(JAVA_INT, w + 36, STORAGE_DESCRIPTOR);
                writes.set(ADDRESS, w + 48, info.asSlice(b, 24));
            }
            for (int s = 0; s < slots.length; s++) {
                Slot slot = slots[s];
                slot.setPointer = sets.asSlice(s * 8L, 8);
                MemorySegment set = sets.getAtIndex(ADDRESS, s);
                for (int i = 0; i < count; i++) {
                    info.set(ADDRESS, i * 24L, slot.storage[i].handle);
                    writes.set(ADDRESS, i * 64L + 16, set);
                }
                vk.updateDescriptorSets.invokeExact(device, count, writes, 0, NULL);
            }
        }

        private MemorySegment[] views(Buffer buffer, Transfer transfer, boolean readOnly) {
            MemorySegment[] views = new MemorySegment[sizes.length];
            for (int i = 0; i < views.length; i++) {
                if (transfer.offsets()[i] < 0) continue;
                MemorySegment slice = buffer.mapping.asSlice(transfer.offsets()[i], transfer.capacities()[i]);
                views[i] = readOnly ? slice.asReadOnly() : slice;
            }
            return views;
        }

        private Slot slot(int index) {
            requireOpen();
            if (closed) throw new IllegalStateException("Vulkan program is closed");
            return slots[index];
        }

        // Staging views are confined and may only be accessed while their slot is idle.
        MemorySegment upload(int index, int binding) {
            return view(slot(index), binding, true);
        }

        MemorySegment download(int index, int binding) {
            return view(slot(index), binding, false);
        }

        private MemorySegment view(Slot slot, int binding, boolean upload) {
            slot.requireIdle();
            Objects.checkIndex(binding, sizes.length);
            MemorySegment[] views = upload ? slot.uploadViews : slot.downloadViews;
            if (views == null || views[binding] == null) throw new IllegalArgumentException("No Vulkan staging for binding " + binding);
            return views[binding];
        }

        long deviceBytes() {
            requireOwner();
            return deviceBytes;
        }

        long stagingBytes() {
            requireOwner();
            return stagingBytes;
        }

        void submit(int index, int[] push, int[] groups, int[] uploadSizes, int[] downloadSizes) {
            Slot slot = slot(index);
            slot.requireIdle();
            if (push.length != pushBytes / 4 || groups.length != pipelines.length || uploadSizes.length != sizes.length || downloadSizes.length != sizes.length) {
                throw new IllegalArgumentException("Vulkan submit arrays do not match the program");
            }
            boolean dispatch = false;
            for (int n : groups) {
                if (n < 0 || (n != 0 && (Math.min(GRID_WIDTH, n) > adapter.groupsX() || rows(n) > adapter.groupsY()))) {
                    throw new IllegalArgumentException("Invalid Vulkan workgroup count " + n);
                }
                dispatch |= n != 0;
            }
            boolean upload = uploads.requested(uploadSizes), download = downloads.requested(downloadSizes);
            int work = (upload ? UPLOAD : 0) | (dispatch ? DISPATCH : 0) | (download ? DOWNLOAD : 0);
            try {
                if (upload && !slot.upload.range.equals(NULL)) {
                    check("vkFlushMappedMemoryRanges", (int) vk.flushMappedMemoryRanges.invokeExact(device, 1, slot.upload.range));
                }
                if (!slot.queryPool.equals(NULL)) {
                    vk.resetQueryPool.invokeExact(device, slot.queryPool, 0, TIMESTAMPS);
                    if (calibratedTimestamps != null) slot.traceStart = System.nanoTime();
                    slot.traceValid = false;
                }
                if (!split) {
                    record(slot, slot.compute.command, work, push, groups, uploadSizes, downloadSizes);
                } else {
                    if (upload) record(slot, slot.copyIn.command, UPLOAD, push, groups, uploadSizes, downloadSizes);
                    if (dispatch || work == 0) record(slot, slot.compute.command, work & DISPATCH, push, groups, uploadSizes, downloadSizes);
                    if (download) record(slot, slot.copyOut.command, DOWNLOAD, push, groups, uploadSizes, downloadSizes);
                }
                slot.work = work;
                slot.inFlight = true;
                if (split) submitSplit(slot, upload, dispatch, download);
                else submitStage(slot.compute, null, null);
            } catch (Throwable failure) {
                if (slot.inFlight) slot.failed = true;
                throw Vk.failure("Submitting Vulkan program", failure);
            }
        }

        private void submitSplit(Slot slot, boolean upload, boolean dispatch, boolean download) throws Throwable {
            Signal previous = slot.tail;
            // Carry visibility across slot reuse, including upload-only seed submissions.
            Signal tail = previous == slot.tailA ? slot.tailB : slot.tailA;
            if (upload) {
                Signal next = dispatch || download ? slot.uploadDone : tail;
                submitStage(slot.copyIn, previous, next);
                previous = next;
            }
            if (dispatch || slot.work == 0) {
                Signal next = download ? slot.computeDone : tail;
                submitStage(slot.compute, previous, next);
                previous = next;
            }
            if (download) {
                // A waiting download on the sole copy queue would also stall later slots' uploads.
                slot.deferDownload = dispatch && transferQueues() == 1;
                if (!slot.deferDownload) submitStage(slot.copyOut, previous, tail);
            }
            slot.tail = tail;
        }

        private void submitStage(Stage stage, Signal wait, Signal signal) throws Throwable {
            if (split) {
                stage.submit.set(JAVA_INT, 16, wait == null ? 0 : 1);
                stage.submit.set(ADDRESS, 24, wait == null ? NULL : wait.pointer());
                stage.submit.set(ADDRESS, 32, wait == null ? NULL : waitStage);
                stage.submit.set(JAVA_INT, 56, signal == null ? 0 : 1);
                stage.submit.set(ADDRESS, 64, signal == null ? NULL : signal.pointer());
            }
            check("vkResetFences", (int) vk.resetFences.invokeExact(device, 1, stage.fencePointer));
            stage.pending = true;
            int result = (int) vk.queueSubmit.invokeExact(stage.queue, 1, stage.submit, stage.fence);
            stage.pending = result == Vk.SUCCESS || result == Vk.DEVICE_LOST;
            check("vkQueueSubmit", result);
        }

        private void record(Slot slot, MemorySegment command, int work, int[] push, int[] groups,
                            int[] uploadSizes, int[] downloadSizes) throws Throwable {
            check("vkResetCommandBuffer", (int) vk.resetCommandBuffer.invokeExact(command, 0));
            check("vkBeginCommandBuffer", (int) vk.beginCommandBuffer.invokeExact(command, begin));
            int stages = COMPUTE_STAGE | TRANSFER_STAGE;
            if (!split && work != 0) pipelineBarrier(command, stages, stages, gpuBarrier);
            if ((work & UPLOAD) != 0) {
                beginStage(slot, command, 0, TRANSFER_STAGE);
                copies(slot, command, slot.upload, uploads, uploadSizes, true);
                endStage(slot, command, 1, TRANSFER_STAGE);
            }
            if ((work & DISPATCH) != 0) {
                if ((work & UPLOAD) != 0) pipelineBarrier(command, stages, stages, gpuBarrier);
                beginStage(slot, command, 2, COMPUTE_STAGE);
                if (!slot.setPointer.equals(NULL)) {
                    vk.cmdBindDescriptorSets.invokeExact(command, COMPUTE, pipelineLayout, 0, 1, slot.setPointer, 0, NULL);
                }
                if (pushBytes != 0) {
                    MemorySegment.copy(push, 0, pushData, JAVA_INT, 0, push.length);
                    vk.cmdPushConstants.invokeExact(command, pipelineLayout, COMPUTE_SHADER, 0, pushBytes, pushData);
                }
                boolean dirty = false;
                for (int i = 0; i < groups.length; i++) {
                    int n = groups[i];
                    if (n == 0) continue;
                    if (dirty) pipelineBarrier(command, COMPUTE_STAGE, COMPUTE_STAGE, computeBarrier);
                    vk.cmdBindPipeline.invokeExact(command, COMPUTE, pipelines[i]);
                    vk.cmdDispatch.invokeExact(command, Math.min(GRID_WIDTH, n), rows(n), 1);
                    dirty = true;
                }
                endStage(slot, command, 3, COMPUTE_STAGE);
            }
            if ((work & DOWNLOAD) != 0) {
                if ((work & (UPLOAD | DISPATCH)) != 0) pipelineBarrier(command, stages, stages, gpuBarrier);
                beginStage(slot, command, 4, TRANSFER_STAGE);
                copies(slot, command, slot.download, downloads, downloadSizes, false);
                pipelineBarrier(command, TRANSFER_STAGE, HOST_STAGE, downloadBarrier);
                endStage(slot, command, 5, TRANSFER_STAGE);
            }
            check("vkEndCommandBuffer", (int) vk.endCommandBuffer.invokeExact(command));
        }

        private void beginStage(Slot slot, MemorySegment command, int query, int stage) throws Throwable {
            if (slot.queryPool.equals(NULL)) return;
            vk.cmdWriteTimestamp.invokeExact(command, ALL_COMMANDS, slot.queryPool, query);
            pipelineBarrier(command, ALL_COMMANDS, stage, NULL);
        }

        private void endStage(Slot slot, MemorySegment command, int query, int stage) throws Throwable {
            if (slot.queryPool.equals(NULL)) return;
            pipelineBarrier(command, stage, ALL_COMMANDS, timestampBarrier);
            vk.cmdWriteTimestamp.invokeExact(command, ALL_COMMANDS, slot.queryPool, query);
        }

        private void copies(Slot slot, MemorySegment command, Buffer staging, Transfer transfer, int[] bytes, boolean upload) throws Throwable {
            for (int i = 0; i < bytes.length; i++) {
                if (bytes[i] == 0) continue;
                long offset = transfer.offsets()[i];
                copyRegion.set(JAVA_LONG, 0, upload ? offset : 0L);
                copyRegion.set(JAVA_LONG, 8, upload ? 0L : offset);
                copyRegion.set(JAVA_LONG, 16, bytes[i]);
                MemorySegment buffer = slot.storage[i].handle;
                MemorySegment source = upload ? staging.handle : buffer;
                MemorySegment destination = upload ? buffer : staging.handle;
                vk.cmdCopyBuffer.invokeExact(command, source, destination, 1, copyRegion);
            }
        }

        private void pipelineBarrier(MemorySegment command, int from, int to, MemorySegment barrier) throws Throwable {
            vk.cmdPipelineBarrier.invokeExact(command, from, to, 0, barrier.equals(NULL) ? 0 : 1, barrier, 0, NULL, 0, NULL);
        }

        boolean await(int index, long timeoutNanos) {
            Slot slot = slot(index);
            if (timeoutNanos < 0) throw new IllegalArgumentException("Negative Vulkan fence timeout");
            if (slot.failed) throw new IllegalStateException("Vulkan slot submission failed");
            if (!slot.inFlight) return true;
            long deadline = timeoutNanos == 0 ? 0 : System.nanoTime() + timeoutNanos;
            try {
                if (!awaitStage(slot.copyIn, timeoutNanos, deadline) || !awaitStage(slot.compute, timeoutNanos, deadline)) return false;
                if (slot.deferDownload) {
                    submitStage(slot.copyOut, slot.computeDone, slot.tail);
                    slot.deferDownload = false;
                }
                if (!awaitStage(slot.copyOut, timeoutNanos, deadline)) return false;
                if ((slot.work & DOWNLOAD) != 0 && !slot.download.range.equals(NULL)) {
                    check("vkInvalidateMappedMemoryRanges", (int) vk.invalidateMappedMemoryRanges.invokeExact(device, 1, slot.download.range));
                }
                if (!slot.queryPool.equals(NULL)) slot.traceValid = readTimeline(slot);
                slot.inFlight = false;
                return true;
            } catch (Throwable failure) {
                slot.failed = true;
                throw Vk.failure("Waiting for Vulkan fence", failure);
            }
        }

        private boolean awaitStage(Stage stage, long timeoutNanos, long deadline) throws Throwable {
            if (stage == null || !stage.pending) return true;
            long remaining = timeoutNanos == 0 ? 0 : Math.max(0L, deadline - System.nanoTime());
            if (remaining == 0) {
                int result = (int) vk.getFenceStatus.invokeExact(device, stage.fence);
                if (result == Vk.NOT_READY) return false;
                check("vkGetFenceStatus", result);
            } else {
                int result = (int) vk.waitForFences.invokeExact(device, 1, stage.fencePointer, 1, remaining);
                if (result == Vk.TIMEOUT) return false;
                check("vkWaitForFences", result);
            }
            stage.pending = false;
            return true;
        }

        // Absent stages are -1/-1. Only completed, comparable device timestamps are exposed.
        long[] timeline(int index) {
            Slot slot = slot(index);
            slot.requireIdle();
            return slot.traceValid ? slot.timeline.clone() : null;
        }

        private boolean readTimeline(Slot slot) throws Throwable {
            if (slot.work == 0) return false;
            double period = adapter.timestampPeriod();
            int shift = 64 - timestampBits;
            long anchor = 0;
            double sampleWindow = 0;
            if (calibratedTimestamps != null) {
                int result = (int) calibratedTimestamps.invokeExact(device, 1, clockInfo, clockSample, clockDeviation);
                if (result == Vk.DEVICE_LOST) check("vkGetCalibratedTimestamps", result);
                if (result != Vk.SUCCESS) return false;
                anchor = clockSample.get(JAVA_LONG, 0);
                sampleWindow = System.nanoTime() - slot.traceStart + (double) clockDeviation.get(JAVA_LONG, 0);
                if (sampleWindow < 0 || sampleWindow >= Math.scalb(period, timestampBits - 1)) return false;
            }
            Arrays.fill(slot.timeline, -1L);
            long previous = -1;
            for (int q = 0; q < TIMESTAMPS; q += 2) {
                if ((slot.work & (1 << (q / 2))) == 0) continue;
                int result = (int) vk.getQueryPoolResults.invokeExact(device, slot.queryPool, q, 2, 16L, timestampResults, 8L, 1);
                if (result == Vk.DEVICE_LOST) check("vkGetQueryPoolResults", result);
                if (result != Vk.SUCCESS) return false;
                for (int i = 0; i < 2; i++) {
                    long ticks = timestampResults.getAtIndex(JAVA_LONG, i);
                    if (calibratedTimestamps != null) {
                        long delta = ((ticks - anchor) << shift) >> shift;
                        if (delta > 0 || -delta * period > sampleWindow + period) return false;
                        ticks = anchor + delta;
                    }
                    double ns = ticks * period;
                    if (ticks < 0 || ns >= 0x1.0p63 || ticks < previous) return false;
                    slot.timeline[q + i] = (long) ns;
                    previous = ticks;
                }
            }
            return true;
        }

        @Override
        public void close() {
            requireOwner();
            boolean wasLost = lost;
            try {
                stop();
                reapClosed();
                if (lost && !wasLost) throw Vk.error("vkGetFenceStatus", Vk.DEVICE_LOST);
            } catch (Throwable failure) {
                throw Vk.failure("Closing Vulkan program", failure);
            }
        }

        private void stop() {
            if (closed) return;
            closed = true;
            arena.close();
        }

        private boolean retired() throws Throwable {
            for (Slot slot : slots) {
                if (!retired(slot.copyIn) || !retired(slot.compute) || !retired(slot.copyOut)) return false;
            }
            return true;
        }

        private boolean retired(Stage stage) throws Throwable {
            if (stage == null || !stage.pending) return true;
            int result = (int) vk.getFenceStatus.invokeExact(device, stage.fence);
            if (result == Vk.NOT_READY) return false;
            // A lost result from this fence retires its resources under Vulkan's lost-device rules.
            if (result == Vk.DEVICE_LOST) lost = true;
            else Vk.check("vkGetFenceStatus", result);
            stage.pending = false;
            return true;
        }

        private void destroy() throws Throwable {
            VulkanDevice.this.destroy(vk.destroyCommandPool, commandPool);
            VulkanDevice.this.destroy(vk.destroyCommandPool, copyPool);
            for (MemorySegment pipeline : pipelines) if (pipeline != null) VulkanDevice.this.destroy(vk.destroyPipeline, pipeline);
            VulkanDevice.this.destroy(vk.destroyDescriptorPool, descriptorPool);
            VulkanDevice.this.destroy(vk.destroyPipelineLayout, pipelineLayout);
            VulkanDevice.this.destroy(vk.destroyDescriptorSetLayout, setLayout);
            for (Slot slot : slots) {
                if (slot == null) continue;
                destroyStage(slot.compute);
                destroyStage(slot.copyIn);
                destroyStage(slot.copyOut);
                destroySignal(slot.uploadDone);
                destroySignal(slot.computeDone);
                destroySignal(slot.tailA);
                destroySignal(slot.tailB);
                VulkanDevice.this.destroy(vk.destroyQueryPool, slot.queryPool);
                if (slot.download != null) slot.download.destroy();
                if (slot.upload != null) slot.upload.destroy();
                for (Buffer buffer : slot.storage) if (buffer != null) buffer.destroy();
            }
        }

        private void destroyStage(Stage stage) throws Throwable {
            if (stage != null) VulkanDevice.this.destroy(vk.destroyFence, stage.fence);
        }

        private void destroySignal(Signal signal) throws Throwable {
            if (signal != null) VulkanDevice.this.destroy(vk.destroySemaphore, signal.handle());
        }
    }

    private static int rows(int groups) {
        return 1 + (groups - 1) / GRID_WIDTH;
    }

    private static MemorySegment entryPoint(Arena arena, MemorySegment code, ValueLayout.OfInt order, int bytes, int kernel) {
        long best = -1;
        int length = 0;
        for (long pc = 20; pc < bytes;) {
            int instruction = code.get(order, pc), words = instruction >>> 16;
            long end = pc + words * 4L;
            if (words == 0 || end > bytes) throw new IllegalStateException("Invalid SPIR-V instruction for Vulkan kernel " + kernel);
            if ((instruction & 0xffff) == 15 && words >= 4 && code.get(order, pc + 4) == 5) { // OpEntryPoint GLCompute
                long start = pc + 12;
                int nameBytes = 0;
                while (start + nameBytes < end && stringByte(code, order, start, nameBytes) != 0) nameBytes++;
                if (start + nameBytes == end) throw new IllegalStateException("Invalid SPIR-V entry point for Vulkan kernel " + kernel);
                boolean main = nameBytes == 4 && code.get(order, start) == 0x6e69616d;
                if (main || best < 0) {
                    best = start;
                    length = nameBytes;
                }
                if (main) break;
            }
            pc = end;
        }
        if (best < 0) throw new IllegalStateException("No compute entry point in Vulkan kernel " + kernel);
        MemorySegment name = arena.allocate(length + 1L);
        for (int i = 0; i < length; i++) name.set(JAVA_BYTE, i, stringByte(code, order, best, i));
        return name;
    }

    private static byte stringByte(MemorySegment code, ValueLayout.OfInt order, long start, int index) {
        return (byte) (code.get(order, start + (index & ~3)) >>> ((index & 3) * 8));
    }

    private record Signal(MemorySegment handle, MemorySegment pointer) {}

    private static final class Stage {
        final MemorySegment queue, command, submit, fence, fencePointer;
        boolean pending;

        Stage(MemorySegment queue, MemorySegment command, MemorySegment submit, MemorySegment fence, MemorySegment fencePointer) {
            this.queue = queue;
            this.command = command;
            this.submit = submit;
            this.fence = fence;
            this.fencePointer = fencePointer;
        }
    }

    private final class Slot {
        final Buffer[] storage;
        Stage compute, copyIn, copyOut;
        Signal uploadDone, computeDone, tailA, tailB, tail;
        MemorySegment setPointer = NULL, queryPool = NULL;
        Buffer upload, download;
        MemorySegment[] uploadViews, downloadViews;
        long[] timeline;
        long traceStart;
        int work;
        boolean inFlight, deferDownload, failed, traceValid;

        Slot(int bindings) {
            storage = new Buffer[bindings];
        }

        void requireIdle() {
            if (failed) throw new IllegalStateException("Vulkan slot submission failed");
            if (inFlight) throw new IllegalStateException("Vulkan slot is still in flight");
        }
    }
}
