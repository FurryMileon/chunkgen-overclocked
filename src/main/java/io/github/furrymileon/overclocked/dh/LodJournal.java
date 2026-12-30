package io.github.furrymileon.overclocked.dh;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.BitSet;
import java.util.TreeMap;
import java.util.zip.CRC32C;

/** One writer (the server thread). The durable log precedes ticket admission. */
final class LodJournal implements AutoCloseable {
    static final int LIMIT = 2048;
    private final Path path;
    private final TreeMap<Long, BitSet> regions = new TreeMap<>();
    private final ByteBuffer buffer = ByteBuffer.allocate(8 + LIMIT * 8);
    private final CRC32C crc = new CRC32C();
    private FileChannel file;
    private int pending;

    LodJournal(Path path) throws IOException {
        this.path = path;
        if (!Files.exists(path)) return;
        try (var in = FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            long good = 0;
            while (in.position() < in.size()) {
                buffer.clear().limit(4);
                if (!read(in)) break;
                int n = buffer.getInt(0);
                if (n < -1 || n == 0 || n > LIMIT) throw new IOException("Invalid LOD journal record");
                buffer.limit(8 + Math.abs(n) * 8);
                if (!read(in)) break;
                if (buffer.getInt(buffer.limit() - 4) != checksum()) throw new IOException("LOD journal checksum mismatch");
                apply(n);
                good = in.position();
            }
            // An interrupted append never admitted its tickets. A torn acknowledgement is redone.
            if (in.size() != good) in.truncate(good);
        }
        if (regions.isEmpty()) Files.deleteIfExists(path);
    }

    private boolean read(FileChannel in) throws IOException {
        while (buffer.hasRemaining()) if (in.read(buffer) < 0) return false;
        return true;
    }

    private int checksum() {
        crc.reset();
        crc.update(buffer.array(), 0, buffer.limit() - 4);
        return (int) crc.getValue();
    }

    void admit(long[] positions, int count) throws IOException {
        buffer.clear().putInt(count);
        for (int i = 0; i < count; i++) buffer.putLong(positions[i]);
        append(count);
    }

    void finish(long region) throws IOException {
        buffer.clear().putInt(-1).putLong(region);
        append(-1);
        if (pending == 0) {
            close();
            Files.deleteIfExists(path);
            forceDirectory();
        }
    }

    private void append(int n) throws IOException {
        boolean opening = file == null;
        if (opening) {
            Files.createDirectories(path.getParent());
            file = FileChannel.open(path, StandardOpenOption.WRITE, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        }
        buffer.limit(buffer.position() + 4);
        buffer.putInt(checksum()).flip();
        while (buffer.hasRemaining()) file.write(buffer);
        file.force(true);
        if (opening) forceDirectory();
        apply(n);
    }

    private void forceDirectory() throws IOException {
        if (path.getFileSystem().getSeparator().equals("/")) {
            try (var directory = FileChannel.open(path.getParent(), StandardOpenOption.READ)) { directory.force(true); }
        }
    }

    static long region(int x, int z) { return (long) (x >> 5) << 32 | (z >> 5) & 0xffffffffL; }
    static int index(int x, int z) { return (z & 31) * 32 + (x & 31); }

    private void apply(int n) {
        if (n == -1) {
            var old = regions.remove(buffer.getLong(4));
            if (old != null) pending -= old.cardinality();
            return;
        }
        for (int i = 0; i < n; i++) {
            long position = buffer.getLong(4 + 8 * i);
            int x = (int) position, z = (int) (position >>> 32);
            var bits = regions.computeIfAbsent(region(x, z), ignored -> new BitSet(1024));
            int bit = index(x, z);
            if (!bits.get(bit)) {
                bits.set(bit);
                pending++;
            }
        }
    }

    boolean contains(int x, int z) {
        BitSet bits = regions.get(region(x, z));
        return bits != null && bits.get(index(x, z));
    }

    int size() { return pending; }
    long first() { return regions.firstKey(); }
    BitSet snapshot(long region) { return (BitSet) regions.get(region).clone(); }

    @Override public void close() throws IOException {
        if (file != null) {
            file.close();
            file = null;
        }
    }
}
