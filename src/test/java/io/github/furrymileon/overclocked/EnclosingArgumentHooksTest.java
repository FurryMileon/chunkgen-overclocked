package io.github.furrymileon.overclocked;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EnclosingArgumentHooksTest {
    @Test void retainedSeedMutationIsNotAReplacementButThePlacerCanBeReplaced() {
        var seed = "modifyArg$seed(J)J";
        assertTrue(EnclosingHooks.replacements(Map.of(seed, "fixture.Seed"), Set.of()).isEmpty());
        assertEquals(Set.of("place"), EnclosingHooks.replacements(
                Map.of(seed, "fixture.Seed", "place()Z", "fixture.Placer"), Set.of("place()Z")).get("fixture.Placer"));
    }
}
