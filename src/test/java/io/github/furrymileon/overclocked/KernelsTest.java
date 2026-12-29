package io.github.furrymileon.overclocked;

import io.github.furrymileon.overclocked.compiler.Kernels;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class KernelsTest {
    record Rule(List<Integer> calls, int id, int onFalse, boolean accepts, String value) implements Kernels.Branch {
        public boolean matches() { calls.add(id); return accepts; }
        public boolean guarded() { return true; }
        public boolean terminal() { return value != null || id == 3; }
        public Object apply(int x, int y, int z) { calls.add(-id); return value; }
    }

    @Test void skipsChildrenAndResumesAfterUnknownCallbackReturnsNull() {
        var calls = new ArrayList<Integer>();
        var rules = new Rule[]{new Rule(calls, 1, 2, false, null), new Rule(calls, 2, 2, true, "bad"),
                new Rule(calls, 3, 3, true, null), new Rule(calls, 4, 4, true, "stone")};
        var code = Kernels.compile(rules);
        assertEquals("stone", code.first(rules, 5, -20, 9));
        assertEquals(List.of(1, 3, -3, 4, -4), calls);
        calls.clear();
        rules[0] = new Rule(calls, 1, 2, true, null);
        rules[1] = new Rule(calls, 2, 2, true, "dirt");
        assertEquals("dirt", code.first(rules, 0, 0, 0));
        assertEquals(List.of(1, 2, -2), calls);
    }
}
