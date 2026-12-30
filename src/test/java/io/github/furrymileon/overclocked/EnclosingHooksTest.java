package io.github.furrymileon.overclocked;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EnclosingHooksTest {
    @Test void callbacksDoNotReplaceTheEnclosingBody() {
        var merged = Map.of("handler$entry()V", "fixture.Trace", "handler$exit()V", "fixture.Trace", "decorate()V", "fixture.Replacement");
        assertEquals(Map.of("fixture.Replacement", Set.of("decorate")),
                EnclosingHooks.replacements(merged, Set.of("decorate()V")));
    }
}
