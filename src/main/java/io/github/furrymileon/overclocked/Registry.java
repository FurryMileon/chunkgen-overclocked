package io.github.furrymileon.overclocked;

import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

final class Registry {
    record Group(String id, String mod, String version, String marker, List<String> mixins,
                 List<String> cancel, Map<String, String> hashes, String cost) {}
    enum State { ON, OFF, SUSPENDED }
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

    Registry(Group[] groups, Installation installed, Properties switches) {
        for (var group : groups) {
            Status status = check(group, installed, switches);
            if (status.state == State.ON && group.id.equals("lithium.terrain-counts") && !enabled("c2me.terrain")) {
                status = new Status(group, State.OFF, "requires terrain spans");
            }
            if (status.state == State.ON && group.id.equals("lithostitched.density-volumes") && !enabled("c2me.dfc")) {
                status = new Status(group, State.OFF, "requires the density compiler");
            }
            if (status.state == State.ON && group.id.equals("terrablender.material-sequences") && !enabled("c2me.surface")) {
                status = new Status(group, State.OFF, "requires the surface compiler");
            }
            if (statuses.putIfAbsent(group.id, status) != null) throw new IllegalArgumentException(group.id);
            if (status.state == State.ON) {
                mixins.addAll(group.mixins);
                if (group.cancel != null) cancelled.addAll(group.cancel);
            }
        }
    }

    boolean enabled(String id) {
        var status = statuses.get(id);
        return status != null && status.state == State.ON;
    }

    Iterable<Status> statuses() {
        return statuses.values();
    }

    private static Status check(Group group, Installation installed, Properties switches) {
        String version = installed.version(group.mod);
        if (version == null) return new Status(group, State.OFF, "not installed");
        if (group.id.equals("c2me.light-hooks") && installed.version("scalablelux") == null) {
            return new Status(group, State.OFF, "ScalableLux not installed");
        }
        if (group.id.equals("c2me.shifts") && !Boolean.parseBoolean(switches.getProperty("c2me.lattice", "true").trim())) {
            return new Status(group, State.OFF, "requires the lattice sampler, disabled in config");
        }
        if (!Boolean.parseBoolean(switches.getProperty(group.id, "true").trim())) {
            return new Status(group, State.OFF, "disabled in config");
        }
        try {
            if ((group.marker != null && installed.read(group.marker) != null) ||
                    (group.id.equals("c2me.light-hooks") &&
                            installed.read("ca.spottedleaf.starlight.common.light.InitialLight") != null)) {
                return new Status(group, State.OFF, "already integrated");
            }
            if (!version.equals(group.version)) {
                return new Status(group, State.SUSPENDED, "found " + version + ", expected " + group.version);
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
