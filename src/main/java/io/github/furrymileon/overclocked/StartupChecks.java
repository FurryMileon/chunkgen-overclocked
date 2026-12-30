package io.github.furrymileon.overclocked;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

final class StartupChecks {
    interface Resolver {
        void load(String name, boolean initialize) throws ClassNotFoundException;
    }

    private StartupChecks() {}

    static void run(Iterable<Registry.Status> statuses, Resolver resolver, BiConsumer<String, String> suspend) {
        Map<String, String> checked = new HashMap<>();
        Set<String> failed = new HashSet<>();
        for (boolean initialize : new boolean[]{false, true}) {
            checked.clear();
            for (var status : statuses) {
                var group = status.group();
                if (status.state() != Registry.State.ON || failed.contains(group.id())) continue;
                for (String name : initialize ? group.startup() : group.mixinTargets()) {
                    if (!checked.containsKey(name)) {
                        String problem = null;
                        try {
                            resolver.load(name, initialize);
                        } catch (ClassNotFoundException | LinkageError e) {
                            problem = "cannot " + (initialize ? "check " : "resolve ") + name + ": " + e;
                        }
                        checked.put(name, problem);
                    }
                    String problem = checked.get(name);
                    if (problem != null && failed.add(group.id())) suspend.accept(group.id(), problem);
                }
            }
        }
    }
}
