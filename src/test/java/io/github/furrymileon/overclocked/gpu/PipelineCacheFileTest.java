package io.github.furrymileon.overclocked.gpu;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class PipelineCacheFileTest {
    @TempDir Path directory;
    private final byte[] uuid = new byte[16];
    private final byte[][] shaders = {{1, 2}, {3, 4}};

    private PipelineCacheFile cache(int driver, int rule) {
        return new PipelineCacheFile(directory, 42, 17, driver, uuid, shaders,
                ByteBuffer.allocate(4).putInt(0, rule), 16, 112);
    }

    private ByteBuffer blob(int device) {
        return ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN).putInt(32).putInt(1)
                .putInt(42).putInt(device).put(uuid).putLong(123456).flip();
    }

    @Test void separatesRulesDriversAndModuleBoundaries() {
        var data = blob(17);
        cache(71, 123).write(data);
        assertArrayEquals(data.array(), cache(71, 123).read());
        assertNull(cache(72, 123).read());
        assertNull(cache(71, 124).read());
        shaders[0] = new byte[]{1};
        shaders[1] = new byte[]{2, 3, 4};
        assertNull(cache(71, 123).read());
    }

    @Test void provesEachActiveStageAndRemembersRejectionForOnlyThatCombination() {
        int required = (1 << GpuSnapshot.Kind.values().length) - 1;
        var installed = cache(71, 123);
        var file = installed.validation(uuid, uuid, "1.2.2", 0xff, true, required);
        var validation = new GpuValidation(file, required);
        for (int i = 0; i < GpuValidation.WITNESSES; i++) {
            validation.matched(GpuSnapshot.Kind.NOISE);
            validation.matched(GpuSnapshot.Kind.TERRAIN);
        }
        assertTrue(validation.checking(), "Biome zoom has not passed");
        assertTrue(new GpuValidation(file, required).checking(), "An interrupted check must not be trusted");
        for (int i = 0; i < GpuValidation.WITNESSES; i++) validation.matched(GpuSnapshot.Kind.ZOOM);
        assertFalse(new GpuValidation(file, required).checking());

        assertTrue(validation.reject("mismatch"));
        assertFalse(validation.reject("already rejected"));
        assertEquals("mismatch", new GpuValidation(file, required).failure());
        var otherDevice = uuid.clone();
        otherDevice[0] = 1;
        assertNull(new GpuValidation(installed.validation(otherDevice, uuid, "1.2.2", 0xff, true, required), required).failure());
        assertNull(new GpuValidation(installed.validation(uuid, uuid, "1.2.3", 0xff, true, required), required).failure());
        assertNull(new GpuValidation(cache(72, 123).validation(uuid, uuid, "1.2.2", 0xff, true, required), required).failure());
    }

    @Test void rejectsWrongDeviceDamagedOrInterruptedWrites() throws IOException {
        var cache = cache(71, 123);
        cache.write(blob(23));
        assertNull(cache.read());
        var data = blob(17);
        cache.write(data);
        Path file;
        try (var paths = Files.list(directory)) { file = paths.findFirst().orElseThrow(); }
        byte[] bytes = Files.readAllBytes(file);
        bytes[bytes.length - 1] ^= 1;
        Files.write(file, bytes);
        assertNull(cache.read());
        Files.write(file, Arrays.copyOf(bytes, 27));
        assertNull(cache.read());
        cache.write(data);
        assertArrayEquals(data.array(), cache.read());
    }
}
