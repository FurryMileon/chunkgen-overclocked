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
    record Group(String id, String mod, String version, String marker, List<String> mixins,
                 List<String> cancel, Map<String, String> hashes, String cost, List<String> mixinTargets,
                 List<String> startup) {}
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
            if (statuses.putIfAbsent(group.id, status) != null) throw new IllegalArgumentException(group.id);
        }
        select();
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

    static Status check(Group group, Installation installed, Properties switches) {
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
