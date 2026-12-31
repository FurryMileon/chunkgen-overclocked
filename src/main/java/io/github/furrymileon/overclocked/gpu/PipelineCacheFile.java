package io.github.furrymileon.overclocked.gpu;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;

/** Only complete, matching driver blobs reach vkCreatePipelineCache. Missing storage is not a device failure. */
final class PipelineCacheFile {
    static final int LIMIT = 64 << 20;
    private static final int HEADER = 32, HASH = 32;
    private static final Logger LOG = LoggerFactory.getLogger("Chunkgen Overclocked");
    private final int vendor, device;
    private final byte[] uuid;
    private final byte[] key;
    private final Path file;

    PipelineCacheFile(Path directory, int vendor, int device, int driver, byte[] uuid, byte[][] code,
                      ByteBuffer rules, int bindings, int pushBytes) {
        this.vendor = vendor;
        this.device = device;
        this.uuid = uuid;
        var digest = digest();
        var header = ByteBuffer.allocate(20 + 4 * code.length).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(vendor).putInt(device).putInt(driver).putInt(bindings).putInt(pushBytes);
        for (var stage : code) header.putInt(stage.length);
        digest.update(header.array());
        digest.update(uuid);
        for (var stage : code) digest.update(stage);
        if (rules != null) digest.update(rules.duplicate());
        key = digest.digest();
        file = directory.resolve(HexFormat.of().formatHex(key) + ".vkcache");
    }

    Path validation(byte[] deviceUuid, byte[] driverUuid, String version, int stages, boolean bulk, int required) {
        var digest = digest();
        digest.update(key);
        digest.update(deviceUuid);
        digest.update(driverUuid);
        digest.update(version.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        digest.update(ByteBuffer.allocate(9).putInt(stages).putInt(required).put((byte) (bulk ? 1 : 0)).array());
        return file.resolveSibling(HexFormat.of().formatHex(digest.digest()) + ".vkcheck");
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private byte[] checksum(ByteBuffer data) {
        var digest = digest();
        digest.update(key);
        digest.update(data.duplicate());
        return digest.digest();
    }

    private boolean compatible(ByteBuffer data) {
        if (data.remaining() <= HEADER || data.remaining() > LIMIT) return false;
        var header = data.slice().order(ByteOrder.LITTLE_ENDIAN);
        if (header.getInt() != HEADER || header.getInt() != 1 || header.getInt() != vendor || header.getInt() != device) return false;
        for (byte b : uuid) if (header.get() != b) return false;
        return true;
    }

    byte[] read() {
        try (var in = FileChannel.open(file, StandardOpenOption.READ)) {
            long size = in.size() - HASH;
            if (size <= HEADER || size > LIMIT) return null;
            var expected = ByteBuffer.allocate(HASH);
            var data = ByteBuffer.allocate((int) size);
            while (expected.hasRemaining()) if (in.read(expected) < 0) return null;
            while (data.hasRemaining()) if (in.read(data) < 0) return null;
            data.flip();
            return compatible(data) && Arrays.equals(expected.array(), checksum(data)) ? data.array() : null;
        } catch (NoSuchFileException cold) {
            return null;
        } catch (IOException | SecurityException unavailable) {
            LOG.warn("Cannot read Vulkan pipeline cache: {}", unavailable.toString());
            return null;
        }
    }

    void write(ByteBuffer data) {
        if (!compatible(data)) return;
        try {
            Path dir = Files.createDirectories(file.getParent());
            Path pending = Files.createTempFile(dir, "pipeline-", ".part");
            try {
                try (var out = FileChannel.open(pending, StandardOpenOption.WRITE)) {
                    var hash = ByteBuffer.wrap(checksum(data));
                    while (hash.hasRemaining()) out.write(hash);
                    var source = data.duplicate();
                    while (source.hasRemaining()) out.write(source);
                    out.force(true);
                }
                Files.move(pending, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(pending);
            }
        } catch (IOException | SecurityException unavailable) {
            LOG.warn("Cannot save Vulkan pipeline cache: {}", unavailable.toString());
        }
    }
}
