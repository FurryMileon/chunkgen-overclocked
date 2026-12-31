package io.github.furrymileon.overclocked.gpu.vk;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;

import static java.lang.foreign.MemorySegment.NULL;
import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

public final class Vk {
    public static final int API_1_2 = (1 << 22) | (2 << 12);
    public static final int SUCCESS = 0, NOT_READY = 1, TIMEOUT = 2, INCOMPLETE = 5, DEVICE_LOST = -4;
    private static SymbolLookup library;
    public static final int OUT_OF_DEVICE_MEMORY = -2, INCOMPATIBLE_DRIVER = -9;

    public static final class Unavailable extends IllegalStateException {
        public Unavailable(String reason) { super(reason); }
    }

    public static final class Failure extends IllegalStateException {
        public final int result;
        Failure(String reason, int result) { super(reason); this.result = result; }
    }

    private static synchronized SymbolLookup library() {
        if (library != null) return library;
        String os = System.getProperty("os.name");
        if (ADDRESS.byteSize() != 8 || !(os.equals("Linux") || os.startsWith("Windows"))) {
            throw new Unavailable("Vulkan requires a 64-bit Linux or Windows JVM");
        }
        String file = os.equals("Linux") ? "libvulkan.so.1" : "vulkan-1.dll";
        try {
            return library = SymbolLookup.libraryLookup(file, Arena.global());
        } catch (IllegalArgumentException primary) {
            if (os.equals("Linux")) {
                try {
                    return library = SymbolLookup.libraryLookup("libvulkan.so", Arena.global());
                } catch (IllegalArgumentException fallback) {
                    primary.addSuppressed(fallback);
                }
            }
            throw new Unavailable("Vulkan loader not installed");
        }
    }

    public static final class Loader {
        private final Linker linker = Linker.nativeLinker();
        private final MethodHandle getInstanceProcAddr;
        public final MethodHandle createInstance, destroyInstance, enumerateInstanceVersion;

        public Loader(Arena arena) throws Throwable {
            SymbolLookup symbols = library();
            getInstanceProcAddr = downcall(symbol(symbols, "vkGetInstanceProcAddr"), "p pp");
            destroyInstance = downcall(symbol(symbols, "vkDestroyInstance"), "v pp");
            createInstance = command(arena, NULL, "vkCreateInstance", "i ppp");
            MemorySegment address = address(arena, NULL, "vkEnumerateInstanceVersion");
            if (address.equals(NULL)) throw new Unavailable("Vulkan loader does not support Vulkan 1.2");
            enumerateInstanceVersion = downcall(address, "i p");
        }

        private MemorySegment address(Arena arena, MemorySegment instance, String name) throws Throwable {
            return (MemorySegment) getInstanceProcAddr.invokeExact(instance, arena.allocateFrom(name));
        }

        private MethodHandle command(Arena arena, MemorySegment instance, String name, String signature) throws Throwable {
            MemorySegment address = address(arena, instance, name);
            if (address.equals(NULL)) throw new IllegalStateException("Missing Vulkan command " + name);
            return downcall(address, signature);
        }

        private MethodHandle downcall(MemorySegment address, String signature) {
            MemoryLayout[] arguments = new MemoryLayout[signature.length() - 2];
            for (int i = 0; i < arguments.length; i++) arguments[i] = layout(signature.charAt(i + 2));
            FunctionDescriptor type = signature.charAt(0) == 'v' ? FunctionDescriptor.ofVoid(arguments)
                    : FunctionDescriptor.of(layout(signature.charAt(0)), arguments);
            return linker.downcallHandle(address, type);
        }

        private static MemoryLayout layout(char kind) {
            return switch (kind) {
                case 'p' -> ADDRESS;
                case 'i' -> JAVA_INT;
                case 'l' -> JAVA_LONG;
                default -> throw new AssertionError(kind);
            };
        }

        private static MemorySegment symbol(SymbolLookup symbols, String name) {
            return symbols.find(name).orElseThrow(() -> new IllegalStateException("Missing Vulkan loader symbol " + name));
        }
    }

    public final MethodHandle destroyInstance, enumeratePhysicalDevices, getPhysicalDeviceProperties2, getPhysicalDeviceFeatures2,
            getPhysicalDeviceMemoryProperties, getPhysicalDeviceQueueFamilyProperties, enumerateDeviceExtensionProperties,
            createDevice, destroyDevice, getDeviceQueue;
    private final MethodHandle getDeviceProcAddr;
    public final MethodHandle createBuffer, destroyBuffer, getBufferMemoryRequirements2, allocateMemory, freeMemory, bindBufferMemory,
            mapMemory, unmapMemory, flushMappedMemoryRanges, invalidateMappedMemoryRanges;
    public final MethodHandle createDescriptorSetLayout, destroyDescriptorSetLayout, createDescriptorPool, destroyDescriptorPool,
            allocateDescriptorSets, updateDescriptorSets, createPipelineLayout, destroyPipelineLayout,
            createShaderModule, destroyShaderModule, createComputePipelines, destroyPipeline,
            createPipelineCache, getPipelineCacheData, destroyPipelineCache;
    public final MethodHandle createCommandPool, destroyCommandPool, allocateCommandBuffers, resetCommandBuffer,
            beginCommandBuffer, endCommandBuffer, createFence, destroyFence, resetFences, getFenceStatus, waitForFences,
            cmdCopyBuffer, cmdPipelineBarrier, cmdBindDescriptorSets, cmdBindPipeline, cmdPushConstants, cmdDispatch, queueSubmit, deviceWaitIdle;
    public final MethodHandle createSemaphore, destroySemaphore, createQueryPool, destroyQueryPool, resetQueryPool,
            cmdWriteTimestamp, getQueryPoolResults;

    public Vk(Loader loader, Arena arena, MemorySegment instance) throws Throwable {
        destroyInstance = loader.destroyInstance;
        enumeratePhysicalDevices = loader.command(arena, instance, "vkEnumeratePhysicalDevices", "i ppp");
        getPhysicalDeviceProperties2 = loader.command(arena, instance, "vkGetPhysicalDeviceProperties2", "v pp");
        getPhysicalDeviceFeatures2 = loader.command(arena, instance, "vkGetPhysicalDeviceFeatures2", "v pp");
        getPhysicalDeviceMemoryProperties = loader.command(arena, instance, "vkGetPhysicalDeviceMemoryProperties", "v pp");
        getPhysicalDeviceQueueFamilyProperties = loader.command(arena, instance, "vkGetPhysicalDeviceQueueFamilyProperties", "v ppp");
        enumerateDeviceExtensionProperties = loader.command(arena, instance, "vkEnumerateDeviceExtensionProperties", "i pppp");
        getDeviceProcAddr = loader.command(arena, instance, "vkGetDeviceProcAddr", "p pp");
        createDevice = loader.command(arena, instance, "vkCreateDevice", "i pppp");
        destroyDevice = loader.command(arena, instance, "vkDestroyDevice", "v pp");
        getDeviceQueue = loader.command(arena, instance, "vkGetDeviceQueue", "v piip");
        createBuffer = loader.command(arena, instance, "vkCreateBuffer", "i pppp");
        destroyBuffer = loader.command(arena, instance, "vkDestroyBuffer", "v ppp");
        getBufferMemoryRequirements2 = loader.command(arena, instance, "vkGetBufferMemoryRequirements2", "v ppp");
        allocateMemory = loader.command(arena, instance, "vkAllocateMemory", "i pppp");
        freeMemory = loader.command(arena, instance, "vkFreeMemory", "v ppp");
        bindBufferMemory = loader.command(arena, instance, "vkBindBufferMemory", "i pppl");
        mapMemory = loader.command(arena, instance, "vkMapMemory", "i ppllip");
        unmapMemory = loader.command(arena, instance, "vkUnmapMemory", "v pp");
        flushMappedMemoryRanges = loader.command(arena, instance, "vkFlushMappedMemoryRanges", "i pip");
        invalidateMappedMemoryRanges = loader.command(arena, instance, "vkInvalidateMappedMemoryRanges", "i pip");
        createDescriptorSetLayout = loader.command(arena, instance, "vkCreateDescriptorSetLayout", "i pppp");
        destroyDescriptorSetLayout = loader.command(arena, instance, "vkDestroyDescriptorSetLayout", "v ppp");
        createDescriptorPool = loader.command(arena, instance, "vkCreateDescriptorPool", "i pppp");
        destroyDescriptorPool = loader.command(arena, instance, "vkDestroyDescriptorPool", "v ppp");
        allocateDescriptorSets = loader.command(arena, instance, "vkAllocateDescriptorSets", "i ppp");
        updateDescriptorSets = loader.command(arena, instance, "vkUpdateDescriptorSets", "v pipip");
        createPipelineLayout = loader.command(arena, instance, "vkCreatePipelineLayout", "i pppp");
        destroyPipelineLayout = loader.command(arena, instance, "vkDestroyPipelineLayout", "v ppp");
        createShaderModule = loader.command(arena, instance, "vkCreateShaderModule", "i pppp");
        destroyShaderModule = loader.command(arena, instance, "vkDestroyShaderModule", "v ppp");
        createComputePipelines = loader.command(arena, instance, "vkCreateComputePipelines", "i ppippp");
        destroyPipeline = loader.command(arena, instance, "vkDestroyPipeline", "v ppp");
        createPipelineCache = loader.command(arena, instance, "vkCreatePipelineCache", "i pppp");
        getPipelineCacheData = loader.command(arena, instance, "vkGetPipelineCacheData", "i pppp");
        destroyPipelineCache = loader.command(arena, instance, "vkDestroyPipelineCache", "v ppp");
        createCommandPool = loader.command(arena, instance, "vkCreateCommandPool", "i pppp");
        destroyCommandPool = loader.command(arena, instance, "vkDestroyCommandPool", "v ppp");
        allocateCommandBuffers = loader.command(arena, instance, "vkAllocateCommandBuffers", "i ppp");
        resetCommandBuffer = loader.command(arena, instance, "vkResetCommandBuffer", "i pi");
        beginCommandBuffer = loader.command(arena, instance, "vkBeginCommandBuffer", "i pp");
        endCommandBuffer = loader.command(arena, instance, "vkEndCommandBuffer", "i p");
        createFence = loader.command(arena, instance, "vkCreateFence", "i pppp");
        destroyFence = loader.command(arena, instance, "vkDestroyFence", "v ppp");
        resetFences = loader.command(arena, instance, "vkResetFences", "i pip");
        getFenceStatus = loader.command(arena, instance, "vkGetFenceStatus", "i pp");
        waitForFences = loader.command(arena, instance, "vkWaitForFences", "i pipil");
        cmdCopyBuffer = loader.command(arena, instance, "vkCmdCopyBuffer", "v pppip");
        cmdPipelineBarrier = loader.command(arena, instance, "vkCmdPipelineBarrier", "v piiiipipip");
        cmdBindDescriptorSets = loader.command(arena, instance, "vkCmdBindDescriptorSets", "v pipiipip");
        cmdBindPipeline = loader.command(arena, instance, "vkCmdBindPipeline", "v pip");
        cmdPushConstants = loader.command(arena, instance, "vkCmdPushConstants", "v ppiiip");
        cmdDispatch = loader.command(arena, instance, "vkCmdDispatch", "v piii");
        queueSubmit = loader.command(arena, instance, "vkQueueSubmit", "i pipp");
        deviceWaitIdle = loader.command(arena, instance, "vkDeviceWaitIdle", "i p");
        createSemaphore = loader.command(arena, instance, "vkCreateSemaphore", "i pppp");
        destroySemaphore = loader.command(arena, instance, "vkDestroySemaphore", "v ppp");
        createQueryPool = loader.command(arena, instance, "vkCreateQueryPool", "i pppp");
        destroyQueryPool = loader.command(arena, instance, "vkDestroyQueryPool", "v ppp");
        resetQueryPool = loader.command(arena, instance, "vkResetQueryPool", "v ppii");
        cmdWriteTimestamp = loader.command(arena, instance, "vkCmdWriteTimestamp", "v pipi");
        getQueryPoolResults = loader.command(arena, instance, "vkGetQueryPoolResults", "i ppiilpli");
    }

    public MethodHandle calibratedTimestamps(Loader loader, Arena arena, MemorySegment device, String suffix) throws Throwable {
        String name = "vkGetCalibratedTimestamps" + suffix;
        MemorySegment address = (MemorySegment) getDeviceProcAddr.invokeExact(device, arena.allocateFrom(name));
        if (address.equals(NULL)) throw new IllegalStateException("Missing Vulkan command " + name);
        return loader.downcall(address, "i pippp");
    }

    public static MemorySegment struct(Arena arena, int bytes, int type) {
        MemorySegment s = arena.allocate(bytes, 8);
        s.set(JAVA_INT, 0, type);
        return s;
    }

    public static void check(String command, int result) {
        if (result != SUCCESS) throw error(command, result);
    }

    public static IllegalStateException error(String command, int result) {
        String name = switch (result) {
            case NOT_READY -> "VK_NOT_READY";
            case TIMEOUT -> "VK_TIMEOUT";
            case INCOMPLETE -> "VK_INCOMPLETE";
            case -1 -> "VK_ERROR_OUT_OF_HOST_MEMORY";
            case -2 -> "VK_ERROR_OUT_OF_DEVICE_MEMORY";
            case -3 -> "VK_ERROR_INITIALIZATION_FAILED";
            case DEVICE_LOST -> "VK_ERROR_DEVICE_LOST";
            case -5 -> "VK_ERROR_MEMORY_MAP_FAILED";
            case -6 -> "VK_ERROR_LAYER_NOT_PRESENT";
            case -7 -> "VK_ERROR_EXTENSION_NOT_PRESENT";
            case -8 -> "VK_ERROR_FEATURE_NOT_PRESENT";
            case -9 -> "VK_ERROR_INCOMPATIBLE_DRIVER";
            case -10 -> "VK_ERROR_TOO_MANY_OBJECTS";
            case -11 -> "VK_ERROR_FORMAT_NOT_SUPPORTED";
            case -12 -> "VK_ERROR_FRAGMENTED_POOL";
            case -13 -> "VK_ERROR_UNKNOWN";
            case -1000011001 -> "VK_ERROR_VALIDATION_FAILED";
            case -1000012000 -> "VK_ERROR_INVALID_SHADER_NV";
            case -1000069000 -> "VK_ERROR_OUT_OF_POOL_MEMORY";
            case -1000161000 -> "VK_ERROR_FRAGMENTATION";
            case 1000297000 -> "VK_PIPELINE_COMPILE_REQUIRED";
            default -> "VkResult";
        };
        return new Failure(command + ": " + name + " (" + result + ')', result);
    }

    public static IllegalStateException failure(String operation, Throwable cause) {
        if (cause instanceof IllegalStateException state) return state;
        if (cause instanceof Error error && !(error instanceof LinkageError)) throw error;
        String detail = cause.getMessage();
        return new IllegalStateException(operation + ": " + (detail == null ? cause.getClass().getSimpleName()
                : detail.replace('\r', ' ').replace('\n', ' ')), cause);
    }
}
