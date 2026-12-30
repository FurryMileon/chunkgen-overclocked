package io.github.furrymileon.overclocked;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;

public final class MethodFootprint {
    public static final String UNKNOWN = "*";

    private MethodFootprint() {}

    public static boolean objectEquality(Method method) {
        return switch (method.getName()) {
            case "equals" -> method.getReturnType() == boolean.class && method.getParameterCount() == 1
                    && method.getParameterTypes()[0] == Object.class;
            case "hashCode" -> method.getReturnType() == int.class && method.getParameterCount() == 0;
            default -> false;
        };
    }

    public static Set<String> conflicts(Set<String> changed, Set<String> used, Set<String> excluded, Set<String> harmless) {
        if (!changed.contains(UNKNOWN) && used != null && Collections.disjoint(used, changed)) return Set.of();
        var conflicts = new TreeSet<>(changed);
        if (!conflicts.contains(UNKNOWN)) {
            if (used != null) conflicts.retainAll(used);
            conflicts.removeAll(excluded);
        }
        conflicts.removeAll(harmless);
        return conflicts;
    }
}
