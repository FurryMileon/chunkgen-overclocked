package io.github.furrymileon.overclocked;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;

import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import static io.github.furrymileon.overclocked.Registry.State.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.objectweb.asm.Opcodes.*;

class RegistryTest {
    private static byte[] fixture(int value) {
        var out = new ClassWriter(0);
        out.visit(V25, ACC_PUBLIC, "example/Test", null, "java/lang/Object", null);
        for (var desc : List.of("()I", "(I)I")) {
            var method = out.visitMethod(ACC_PUBLIC | ACC_STATIC, "get", desc, null, null);
            method.visitCode();
            method.visitLdcInsn(desc.equals("()I") ? value : 4);
            method.visitInsn(IRETURN);
            method.visitMaxs(1, 1);
            method.visitEnd();
        }
        out.visitEnd();
        return out.toByteArray();
    }

    private static final String TARGET = "example.Test#get";
    private static final byte[] ORIGINAL = fixture(17);
    private static final String MOD = "c2me";
    private static final String VERSION = "0.4.2-alpha.0.175+26.4.1";

    private static Registry.Group group(String id, String desc) {
        String target = TARGET + desc;
        return new Registry.Group(id, MOD, VERSION, "example.Integrated", List.of(id), List.of("old." + id),
                Map.of(target, Fingerprint.digest(ORIGINAL, target)), "extra generation work", List.of("example.Test"), List.of());
    }

    private static Registry registry(String version, byte[] target, boolean integrated, Properties config) {
        return new Registry(new Registry.Group[]{group("first", "()I"), group("second", "(I)I")},
                new Registry.Installation() {
                    public String version(String mod) { return version; }
                    public byte[] read(String name) {
                        return switch (name) {
                            case "example.Integrated" -> integrated ? ORIGINAL : null;
                            case "example.Test" -> target;
                            default -> fail(name);
                        };
                    }
                }, config);
    }

    @Test void recompilingForANewerJvmDoesNotReplaceAnUnchangedMethod() {
        var older = ORIGINAL.clone();
        older[7] = (byte) V21;
        assertEquals(Fingerprint.methods(older), Fingerprint.methods(ORIGINAL));
    }

    @Test void changingOneOverloadDoesNotDisableTheOtherOrCancelTheWrongOriginal() {
        var changed = fixture(18);
        var registry = registry(VERSION, changed, false, new Properties());
        assertEquals(SUSPENDED, registry.statuses().iterator().next().state());
        assertEquals(java.util.Set.of("second"), registry.mixins);
        assertEquals(java.util.Set.of("old.second"), registry.cancelled);
        assertNotEquals(Fingerprint.digest(ORIGINAL, TARGET), Fingerprint.digest(changed, TARGET));
        assertNull(Fingerprint.digest(changed, TARGET + "(I)V"));
    }

    @Test void unrecognizedVersionSuspendsEvenIfTheBytecodeMatches() {
        var registry = registry(VERSION + ".1", ORIGINAL, false, new Properties());
        registry.statuses().forEach(s -> assertEquals(SUSPENDED, s.state()));
        assertTrue(registry.cancelled.isEmpty());
    }

    @Test void recognizedForkAndMissingOptionalModAreNotErrors() {
        registry("custom", ORIGINAL, true, new Properties()).statuses().forEach(s -> assertEquals(OFF, s.state()));
        registry(null, null, false, new Properties()).statuses().forEach(s -> assertEquals(OFF, s.state()));
    }

    @Test void loadedTargetSuspendsTheWholeGroupAndKeepsOtherReplacements() {
        var registry = new Registry(new Registry.Group[]{
                new Registry.Group("first", MOD, VERSION, null, List.of("one", "two", "shared"),
                        List.of("old.first", "old.shared"), Map.of(), null, List.of("example.Loaded", "example.Other"), List.of()),
                new Registry.Group("second", MOD, VERSION, null, List.of("three", "shared"),
                        List.of("old.second", "old.shared"), Map.of(), null, List.of("example.Other"), List.of())
        }, new Registry.Installation() {
            public String version(String mod) { return VERSION; }
            public byte[] read(String name) { return null; }
        }, new Properties());

        var suspended = registry.suspendLoaded("example.Loaded"::equals);
        assertEquals(1, suspended.size());
        assertEquals("first", suspended.getFirst().group().id());
        assertEquals(SUSPENDED, suspended.getFirst().state());
        assertTrue(suspended.getFirst().reason().contains("example.Loaded"));
        assertFalse(registry.enabled("first"));
        assertTrue(registry.enabled("second"));
        assertEquals(Set.of("three", "shared"), registry.mixins);
        assertEquals(Set.of("old.second", "old.shared"), registry.cancelled);
    }

    @Test void auditResolvesTargetsBeforeInitializingOnlyActiveGuardOwners() {
        var first = new Registry.Group("first", MOD, VERSION, null, List.of(), List.of(), Map.of(), null,
                List.of("Shared", "Broken"), List.of("MustNotInitialize"));
        var second = new Registry.Group("second", MOD, VERSION, null, List.of(), List.of(), Map.of(), null,
                List.of("Shared"), List.of("Guard", "Guard"));
        var disabled = new Registry.Group("disabled", MOD, VERSION, null, List.of(), List.of(), Map.of(), null,
                List.of("DisabledTarget"), List.of("DisabledGuard"));
        var calls = new java.util.ArrayList<String>();
        var failures = new java.util.LinkedHashMap<String, String>();
        StartupChecks.run(List.of(new Registry.Status(first, ON, null), new Registry.Status(second, ON, null),
                new Registry.Status(disabled, OFF, "disabled in config")), (name, initialize) -> {
            calls.add(name + ":" + initialize);
            if (name.equals("Broken")) throw new ClassNotFoundException(name);
        }, failures::put);

        assertEquals(List.of("Shared:false", "Broken:false", "Guard:true"), calls);
        assertEquals(Set.of("first"), failures.keySet());
        assertTrue(failures.get("first").contains("Broken"));
    }

    @Test void userSwitchWinsOverMismatch() {
        Properties config = new Properties();
        config.setProperty("first", "false");
        var registry = registry(VERSION, fixture(19), false, config);
        assertEquals(OFF, registry.statuses().iterator().next().state());
        assertTrue(registry.enabled("second"));
    }
}
