package io.github.furrymileon.overclocked.dh;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

import static org.junit.jupiter.api.Assertions.*;

class LodJournalTest {
    @Test void interruptedAcknowledgementReplaysOnlyUncommittedRegions(@TempDir Path dir) throws IOException {
        var file = dir.resolve("backlog");
        long a = ((long) -32 << 32) | 0xffffffffL;
        long b = 1L << 32 | 33;
        try (var journal = new LodJournal(file)) {
            journal.admit(new long[] {a, b, a}, 3);
            journal.finish(LodJournal.region(33, 1));
        }
        // Lost power after recording the beginning of the second region acknowledgement.
        Files.write(file, new byte[]{-1, -1, -1, -1, -1, -1}, StandardOpenOption.APPEND);
        try (var journal = new LodJournal(file)) {
            assertTrue(journal.contains(-1, -32));
            assertFalse(journal.contains(33, 1));
            assertEquals(1, journal.size());
            journal.admit(new long[]{0}, 1);
        }
        try (var journal = new LodJournal(file)) {
            assertTrue(journal.contains(0, 0));
            assertTrue(journal.contains(-1, -32));
            journal.finish(LodJournal.region(-1, -32));
            journal.finish(LodJournal.region(0, 0));
            assertFalse(Files.exists(file));
        }
    }

    @Test void badChecksumDoesNotSilentlyDiscardPendingRegions(@TempDir Path dir) throws IOException {
        var file = dir.resolve("backlog");
        try (var journal = new LodJournal(file)) {
            journal.admit(new long[]{1, 2}, 2);
        }
        byte[] image = Files.readAllBytes(file);
        image[8] ^= 1;
        Files.write(file, image);
        assertThrows(IOException.class, () -> new LodJournal(file));
        assertArrayEquals(image, Files.readAllBytes(file));
    }
}
