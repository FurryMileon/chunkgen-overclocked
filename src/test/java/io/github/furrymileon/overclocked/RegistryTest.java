package io.github.furrymileon.overclocked;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;

import java.nio.file.Files;
import java.nio.file.Path;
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
                Map.of(target, Fingerprint.digest(ORIGINAL, target)), "extra generation work", List.of("example.Test"),
                List.of(), id.equals(Registry.GPU_TERRAIN));
    }

    private static Registry registry(String version, byte[] target, boolean integrated, Properties config) {
        return new Registry(new Registry.Group[]{group("first", "()I"), group("second", "(I)I"),
                group(Registry.GPU_TERRAIN, "()I")},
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
        var config = new Properties();
        config.setProperty(Registry.GPU_TERRAIN, "true");
        var registry = registry(VERSION + ".1", ORIGINAL, false, config);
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
                        List.of("old.first", "old.shared"), Map.of(), null, List.of("example.Loaded", "example.Other"),
                        List.of(), false),
                new Registry.Group("second", MOD, VERSION, null, List.of("three", "shared"),
                        List.of("old.second", "old.shared"), Map.of(), null, List.of("example.Other"), List.of(), false)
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
                List.of("Shared", "Broken"), List.of("MustNotInitialize"), false);
        var second = new Registry.Group("second", MOD, VERSION, null, List.of(), List.of(), Map.of(), null,
                List.of("Shared"), List.of("Guard", "Guard"), false);
        var disabled = new Registry.Group("disabled", MOD, VERSION, null, List.of(), List.of(), Map.of(), null,
                List.of("DisabledTarget"), List.of("DisabledGuard"), false);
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

    @Test void gpuModesDefaultToPlayersAndAcceptLegacyValues() {
        var config = new Properties();
        assertEquals(Registry.GpuMode.WITH_PLAYERS, registry(VERSION, ORIGINAL, false, config).gpuMode);
        var cases = Map.of("1", Registry.GpuMode.OFF, "2", Registry.GpuMode.EMPTY_SERVER,
                "3", Registry.GpuMode.WITH_PLAYERS, "off", Registry.GpuMode.OFF, "empty-server", Registry.GpuMode.EMPTY_SERVER,
                "with-players", Registry.GpuMode.WITH_PLAYERS, "true", Registry.GpuMode.EMPTY_SERVER,
                "false", Registry.GpuMode.OFF, "garbage", Registry.GpuMode.OFF);
        cases.forEach((value, mode) -> {
            config.setProperty(Registry.GPU_TERRAIN, value);
            var loaded = registry(VERSION, ORIGINAL, false, config);
            assertEquals(mode, loaded.gpuMode, value);
            assertEquals(mode != Registry.GpuMode.OFF, loaded.enabled(Registry.GPU_TERRAIN), value);
        });
    }

    @Test void fillsMissingGpuConfigButLeavesExistingValuesUntouched(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        var path = dir.resolve("overclocked.properties");
        var groups = new Registry.Group[]{group("test", "()I")};
        String block = """
                gpu.terrain=3
                # 1 = off, CPU only
                # 2 = Chunky uses the graphics card while nobody is online
                # 3 = Chunky also uses it with players online and in singleplayer (default)
                """;
        assertEquals("3", Overclocked.readConfig(path, groups).getProperty(Registry.GPU_TERRAIN));
        assertTrue(Files.readString(path).endsWith(block));
        String existing = "# Site setting\r\ntest=false";
        Files.writeString(path, existing);
        assertEquals("3", Overclocked.readConfig(path, groups).getProperty(Registry.GPU_TERRAIN));
        assertEquals(existing + "\n\n" + block, Files.readString(path));
        for (String value : List.of("with-players", "1", "2", "garbage")) {
            String content = existing + "\r\ngpu.terrain=" + value;
            Files.writeString(path, content);
            assertEquals(value, Overclocked.readConfig(path, groups).getProperty(Registry.GPU_TERRAIN));
            assertEquals(content, Files.readString(path));
        }
    }

    @Test void gpuVendorSelectionDoesNotFallBackToAnotherAdapterOnInvalidInput() {
        var config = new Properties();
        config.setProperty(Registry.GPU_TERRAIN, "true");
        config.setProperty(Registry.GPU_CHECK, "true");
        config.setProperty(Registry.GPU_VENDOR, " 0x10de ");
        var nvidia = registry(VERSION, ORIGINAL, false, config);
        assertTrue(nvidia.enabled(Registry.GPU_TERRAIN));
        assertTrue(nvidia.gpuCheck);
        assertEquals(0x10de, nvidia.gpuVendor);

        config.setProperty(Registry.GPU_VENDOR, "4098");
        var amd = registry(VERSION, ORIGINAL, false, config);
        assertTrue(amd.enabled(Registry.GPU_TERRAIN));
        assertEquals(0x1002, amd.gpuVendor);

        for (String invalid : List.of("0x8086", "not a vendor id")) {
            config.setProperty(Registry.GPU_VENDOR, invalid);
            var registry = registry(VERSION, ORIGINAL, false, config);
            assertFalse(registry.enabled(Registry.GPU_TERRAIN));
            assertTrue(registry.enabled("first"));
        }
    }

    @Test void unknownExternalVersionsOnlyDisableTheirOwnIntegrations() {
        var groups = new Registry.Group[]{
                group("cpu", "()I"), group(Registry.GPU_TERRAIN, "()I"),
                optional("chunky.pregeneration", "chunky", "1.5.123"),
                optional("dh.column-runs", "distanthorizons", "3.5.0"),
                optional("dh.backlog", "distanthorizons", "3.5.0")
        };
        var config = new Properties();
        config.setProperty(Registry.GPU_TERRAIN, "true");
        var candidate = new Registry(groups, new Registry.Installation() {
            public String version(String mod) { return mod.equals(MOD) ? VERSION : "unknown"; }
            public byte[] read(String name) { return name.equals("example.Test") ? ORIGINAL : null; }
        }, config);
        assertEquals(Set.of("cpu", Registry.GPU_TERRAIN), candidate.mixins);
        for (var status : candidate.statuses()) {
            if (Registry.optionalExternal(status.group().mod())) {
                assertEquals(OFF, status.state());
                assertTrue(status.reason().contains("unknown"));
            }
        }
    }

    @Test void newerC2meKeepsMatchingTerrainAndDisablesPinnedIntegrations() {
        var config = new Properties();
        config.setProperty(Registry.GPU_TERRAIN, "with-players");
        var groups = new Registry.Group[]{group("changed", "()I"), group("unchanged", "(I)I"),
                group("c2me.storage", "(I)I"), group("c2me.scheduler", "(I)I"), group("c2me.workers", "(I)I"),
                group(Registry.GPU_TERRAIN, "(I)I"), group("gpu.chunky-players", "(I)I"),
                optional("chunky.pregeneration", "chunky", "1.5.123")};
        var registry = new Registry(groups, new Registry.Installation() {
            public String version(String mod) {
                return mod.equals("c2me") ? "0.4.2-alpha.0.176+26.4.1" : "1.5.123";
            }

            public byte[] read(String name) {
                return name.equals("example.Test") ? fixture(18) : null;
            }
        }, config);
        assertEquals(Set.of("unchanged"), registry.mixins);
        assertEquals(Set.of("old.unchanged"), registry.cancelled);
        assertEquals(Registry.GpuMode.OFF, registry.gpuMode);
        var statuses = registry.statuses().iterator();
        assertEquals(SUSPENDED, statuses.next().state());
        assertEquals(ON, statuses.next().state());
        statuses.forEachRemaining(s -> assertEquals(OFF, s.state(), s.group().id()));
    }

    private static Registry.Group optional(String id, String mod, String version) {
        return new Registry.Group(id, mod, version, null, List.of(id), List.of(), Map.of(), null, List.of(),
                List.of(), false);
    }

    @Test void userSwitchWinsOverMismatch() {
        Properties config = new Properties();
        config.setProperty("first", "false");
        var registry = registry(VERSION, fixture(19), false, config);
        assertEquals(OFF, registry.statuses().iterator().next().state());
        assertTrue(registry.enabled("second"));
    }
}
