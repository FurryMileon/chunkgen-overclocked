package io.github.furrymileon.overclocked;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MethodFootprintTest {
    private static final Set<String> DISK_READS = Set.of("storage", "palette");

    @Test void aPacketWriterDoesNotChangeTheDiskPath() {
        assertTrue(MethodFootprint.conflicts(Set.of("write", "getSerializedSize"), DISK_READS, Set.of(), Set.of()).isEmpty());
    }

    @Test void changingTheStorageAccessorOrUnknownMethodsStillConflicts() {
        assertEquals(Set.of("storage"), MethodFootprint.conflicts(Set.of("write", "storage"), DISK_READS, Set.of(), Set.of()));
        assertEquals(Set.of("*"), MethodFootprint.conflicts(Set.of("*"), DISK_READS, Set.of(), Set.of()));
    }
}
