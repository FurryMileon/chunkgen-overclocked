package io.github.furrymileon.overclocked;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static io.github.furrymileon.overclocked.OperationHooks.Mode.FORWARD;
import static io.github.furrymileon.overclocked.OperationHooks.Mode.REPLACES;
import static org.junit.jupiter.api.Assertions.assertEquals;

class LocalOperationHooksTest {
    @Test void profilerOperationRetainsItsOwnResultAndDoesNotVetoLookup() throws Exception {
        assertEquals(FORWARD, inspect(Disjoint.class, "wrapOperation$profiler"));
        assertEquals(85, Disjoint.lookup(3));
    }

    @Test void competingLookupStillSuspendsEvenWithLocalBoundary() throws Exception {
        assertEquals(REPLACES, inspect(Competing.class, "wrapOperation$replace"));
        assertEquals(55, Competing.place(-1));
    }

    private static OperationHooks.Mode inspect(Class<?> target, String name) throws Exception {
        var node = OperationHooksTest.fixture(target);
        String method = node.methods.stream().filter(m -> m.name.equals(name)).findFirst().orElseThrow().desc;
        return OperationHooks.inspect(node, Map.of(name + method, "fixture.Foreign")).get("lookup").mode();
    }

    static class Disjoint {
        @OperationHooks.Boundary(value = "lookup", local = true)
        static int wrapOperation$ours(int value, Operation<Integer> op) { return op.call(value) * 20; }
        static int wrapOperation$profiler(Operation<Integer> op) { return 5; }
        static Integer mixinextras$bridge$holder(Object... args) { return (Integer) args[0] + 1; }
        static Integer mixinextras$bridge$profiler(Object... args) { return 0; }
        static int lookup(int value) {
            return wrapOperation$profiler(Disjoint::mixinextras$bridge$profiler)
                    + wrapOperation$ours(value, Disjoint::mixinextras$bridge$holder);
        }
    }

    static class Competing {
        @OperationHooks.Boundary(value = "lookup", local = true)
        static int wrapOperation$ours(int value, Operation<Integer> op) { return op.call(value) * 20; }
        static int wrapOperation$replace(int value, Operation<Integer> op) { return value < 0 ? 55 : op.call(value); }
        static int place(int value) {
            Operation<Integer> terminal = Competing::mixinextras$bridge$holder;
            return wrapOperation$replace(value, args -> wrapOperation$ours((Integer) args[0], terminal));
        }
        static Integer mixinextras$bridge$holder(Object... args) { return (Integer) args[0] + 1; }
    }
}
