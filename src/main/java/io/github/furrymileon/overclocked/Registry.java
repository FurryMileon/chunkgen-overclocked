package io.github.furrymileon.overclocked;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.function.Predicate;

final class Registry {
    static final String GPU_TERRAIN = "gpu.terrain";
    static final String GPU_CHECK = GPU_TERRAIN + ".check";
    static final String GPU_VENDOR = GPU_TERRAIN + ".vendor";
    static final String VERSION_MISMATCH = "found ";
    static final String TESTED_C2ME = "0.4.2-alpha.0.175+26.4.1";
    private static final Set<String> PINNED = Set.of("c2me.storage", "c2me.autosave",
            "c2me.scheduler", "c2me.workers", GPU_TERRAIN, "gpu.chunky-players", "chunky.pregeneration");

    record Group(String id, String mod, String version, String marker, List<String> mixins,
                 List<String> cancel, Map<String, String> hashes, String cost, List<String> mixinTargets,
                 List<String> startup, boolean optIn) {
        String defaultSwitch() { return optIn ? "false" : "true"; }
    }
    enum State { ON, OFF, SUSPENDED }
    enum GpuMode {
        OFF("1 (off, CPU only)"), EMPTY_SERVER("2 (empty server only)"),
        WITH_PLAYERS("3 (with players and in singleplayer)");
        final String description;
        GpuMode(String description) { this.description = description; }

        static GpuMode read(Properties switches) {
            return switch (switches.getProperty(GPU_TERRAIN, "2").trim().toLowerCase(java.util.Locale.ROOT)) {
                case "1", "off", "false" -> OFF;
                case "2", "empty-server", "true" -> EMPTY_SERVER;
                case "3", "with-players" -> WITH_PLAYERS;
                default -> null;
            };
        }
    }
    record Status(Group group, State state, String reason) {}

    interface Installation {
        String version(String mod);
        byte[] read(String binaryName) throws IOException;
        default String disabled(String id) { return null; }
        default String describe(String name, byte[] bytes) throws IOException { return name; }
    }

    private final Map<String, Status> statuses = new LinkedHashMap<>();
    final Set<String> mixins = new LinkedHashSet<>();
    final Set<String> cancelled = new HashSet<>();
    final boolean gpuCheck;
    final GpuMode gpuMode;
    final int gpuVendor;
    final String newerC2me;

    Registry(Group[] groups, Installation installed, Properties switches) {
        String c2me = installed.version("c2me");
        newerC2me = isNewer(c2me) ? c2me : null;
        gpuCheck = Boolean.parseBoolean(switches.getProperty(GPU_CHECK, "false").trim());
        var mode = GpuMode.read(switches);
        if (mode == null) org.slf4j.LoggerFactory.getLogger("Chunkgen Overclocked")
                .warn("Invalid gpu.terrain: expected 1, 2, or 3. Using {}.", GpuMode.OFF.description);
        gpuMode = newerC2me == null && mode != null ? mode : GpuMode.OFF;
        int vendor = parseVendor(switches.getProperty(GPU_VENDOR, "0"));
        gpuVendor = vendor < 0 ? 0 : vendor;
        for (var group : groups) {
            Status status = check(group, installed, switches);
            if (status.state == State.ON && group.id.equals(GPU_TERRAIN) && vendor < 0) {
                status = new Status(group, State.OFF, "invalid " + GPU_VENDOR + " (expected 0, 0x10de or 0x1002)");
            }
            if (statuses.putIfAbsent(group.id, status) != null) throw new IllegalArgumentException(group.id);
        }
        select();
    }

    private static int parseVendor(String value) {
        try {
            int vendor = Integer.decode(value.trim());
            return switch (vendor) {
                case 0, 0x10de, 0x1002 -> vendor;
                default -> -1;
            };
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private void select() {
        mixins.clear();
        cancelled.clear();
        for (var entry : statuses.entrySet()) {
            var status = entry.getValue();
            if (status.state != State.ON) continue;
            var group = status.group;
            String reason = switch (group.id) {
                case "lithium.terrain-counts" -> enabled("c2me.terrain") ? null : "requires terrain spans";
                case "lithostitched.density-volumes" -> enabled("c2me.dfc") ? null : "requires the density compiler";
                case "terrablender.material-sequences" -> enabled("c2me.surface") ? null : "requires the surface compiler";
                case "chunky.login-yield" -> enabled("chunky.pregeneration") ? null : "requires Chunky pregeneration";
                case "gpu.chunky-players" -> gpuMode != GpuMode.WITH_PLAYERS ? "requires gpu.terrain=3 (with players and in singleplayer)"
                        : !enabled(GPU_TERRAIN) || !enabled("chunky.pregeneration") ? "requires Vulkan and Chunky pregeneration" : null;
                default -> null;
            };
            if (reason != null) {
                entry.setValue(new Status(group, State.OFF, reason));
            } else {
                mixins.addAll(group.mixins);
                if (group.cancel != null) cancelled.addAll(group.cancel);
            }
        }
    }

    List<Status> suspendLoaded(Predicate<String> isLoaded) {
        List<Status> suspended = null;
        for (var entry : statuses.entrySet()) {
            var status = entry.getValue();
            if (status.state != State.ON) continue;
            for (String name : status.group.mixinTargets) {
                if (isLoaded.test(name)) {
                    var failure = new Status(status.group, State.SUSPENDED, "target already loaded: " + name);
                    entry.setValue(failure);
                    if (suspended == null) suspended = new ArrayList<>();
                    suspended.add(failure);
                    break;
                }
            }
        }
        if (suspended == null) return List.of();
        select();
        return suspended;
    }

    boolean enabled(String id) {
        var status = statuses.get(id);
        return status != null && status.state == State.ON;
    }

    Iterable<Status> statuses() {
        return statuses.values();
    }

    static boolean optionalExternal(String mod) {
        return mod.equals("chunky") || mod.equals("distanthorizons");
    }

    private static boolean isNewer(String version) {
        if (version == null || version.equals(TESTED_C2ME)) return false;
        try {
            return net.fabricmc.loader.api.SemanticVersion.parse(version)
                    .compareTo(net.fabricmc.loader.api.SemanticVersion.parse(TESTED_C2ME)) > 0;
        } catch (net.fabricmc.loader.api.VersionParsingException ignored) {
            return false;
        }
    }

    static Status check(Group group, Installation installed, Properties switches) {
        String version = installed.version(group.mod);
        if (version == null) return new Status(group, State.OFF, "not installed");
        boolean newer = isNewer(group.mod.equals("c2me") ? version : installed.version("c2me"));
        if (newer && PINNED.contains(group.id)) {
            return new Status(group, State.OFF, "requires tested C2ME .175");
        }
        if (group.id.equals("chunky.pregeneration")) {
            String c2me = installed.version("c2me");
            if (c2me == null) return new Status(group, State.OFF, "C2ME not installed");
            if (!TESTED_C2ME.equals(c2me))
                return new Status(group, State.SUSPENDED, "unsupported C2ME " + c2me);
        }
        if (group.id.equals("c2me.light-hooks") && installed.version("scalablelux") == null) {
            return new Status(group, State.OFF, "ScalableLux not installed");
        }
        if (group.id.equals("c2me.shifts") && !Boolean.parseBoolean(switches.getProperty("c2me.lattice", "true").trim())) {
            return new Status(group, State.OFF, "requires the lattice sampler, disabled in config");
        }
        if (group.id.equals(GPU_TERRAIN)) {
            var mode = GpuMode.read(switches);
            if (mode == null) return new Status(group, State.OFF, "invalid gpu.terrain");
            if (mode == GpuMode.OFF) return new Status(group, State.OFF, "disabled in config");
        } else if (!Boolean.parseBoolean(switches.getProperty(group.id, group.defaultSwitch()).trim())) {
            return new Status(group, State.OFF, "disabled in config");
        }
        try {
            if ((group.marker != null && installed.read(group.marker) != null) ||
                    (group.id.equals("c2me.light-hooks") &&
                            installed.read("ca.spottedleaf.starlight.common.light.InitialLight") != null)) {
                return new Status(group, State.OFF, "already integrated");
            }
            if (!version.equals(group.version) && !(newer && group.mod.equals("c2me") && !group.hashes.isEmpty())) {
                return new Status(group, optionalExternal(group.mod) ? State.OFF : State.SUSPENDED,
                        VERSION_MISMATCH + version + ", expected " + group.version);
            }
            if (group.id.equals("c2me.light-hooks") && !"0.3.0-alpha.0.11+26.4.1".equals(installed.version("scalablelux"))) {
                return new Status(group, State.SUSPENDED, "unsupported ScalableLux " + installed.version("scalablelux"));
            }
            for (var target : group.hashes.entrySet()) {
                String name = target.getKey();
                byte[] bytes = installed.read(Fingerprint.owner(name));
                String actual = Fingerprint.digest(bytes, name);
                String expected = target.getValue();
                if (actual == null || !(expected.equals(actual) || (expected.length() == 129
                        && (expected.startsWith(actual) || expected.endsWith(actual))))) {
                    return new Status(group, State.SUSPENDED,
                            actual == null ? "missing " + name : "changed " + installed.describe(name, bytes));
                }
            }
            String reason = installed.disabled(group.id);
            if (reason != null) return new Status(group, State.OFF, reason);
        } catch (IOException | IllegalArgumentException e) {
            return new Status(group, State.SUSPENDED, "cannot read bytecode: " + e.getMessage());
        }
        return new Status(group, State.ON, null);
    }
}
