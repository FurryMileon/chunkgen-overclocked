package io.github.furrymileon.overclocked;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

public final class EnclosingHooks {
    private EnclosingHooks() {}

    public static Map<String, Set<String>> replacements(Map<String, String> merged, Set<String> replaced) {
        if (replaced.isEmpty()) return Map.of();
        var result = new HashMap<String, Set<String>>();
        for (var key : replaced) {
            result.computeIfAbsent(merged.get(key), _ -> new TreeSet<>()).add(key.substring(0, key.indexOf('(')));
        }
        return result;
    }
}
