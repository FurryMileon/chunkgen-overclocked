package io.github.furrymileon.overclocked;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IdentityHolderGuardTest {
    @Test void identityOnlyReadsCanIgnoreOverridesButNotOtherHolderMethods() throws Exception {
        assertTrue(MethodFootprint.objectEquality(Holder.class.getMethod("equals", Object.class)));
        assertTrue(MethodFootprint.objectEquality(Holder.class.getMethod("hashCode")));
        assertFalse(MethodFootprint.objectEquality(Holder.class.getMethod("equals", String.class)));
        assertFalse(MethodFootprint.objectEquality(Holder.class.getMethod("value")));
    }

    public static final class Holder {
        @Override public boolean equals(Object other) { return this == other; }
        @Override public int hashCode() { return System.identityHashCode(this); }
        public boolean equals(String key) { return key.equals(value()); }
        public String value() { return "biome"; }
    }
}
