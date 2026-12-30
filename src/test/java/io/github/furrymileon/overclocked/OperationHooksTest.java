package io.github.furrymileon.overclocked;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.IOException;
import java.util.Map;

import static io.github.furrymileon.overclocked.OperationHooks.Mode.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.objectweb.asm.Opcodes.*;

class OperationHooksTest {
    @Test void forwardingPostprocessorWrapsTheActualShortcut() throws IOException {
        var node = fixture(Forwarded.class);
        var plan = OperationHooks.inspect(node, Map.of(key(node, "wrapOperation$post"), "fixture.Forwarder")).get("space");
        assertEquals(FORWARD, plan.mode());
        assertEquals(18, Forwarded.place(4));
    }

    @Test void readingAnInputShapeOrADeferredResultRequiresNativeValues() throws IOException {
        var node = fixture(Shapes.class);
        assertEquals(NATIVE, OperationHooks.classify(method(node, "observeInput"), false));
        assertEquals(NATIVE, OperationHooks.classify(method(node, "observeResult"), true));
        assertEquals(FORWARD, OperationHooks.classify(method(node, "forwardResult"), true));
        assertEquals("turning", Shapes.observeResult("raw", ignored -> "turning!"));
    }

    @Test void replacementThatReturnsWithoutItsContinuationDisablesTheChain() throws IOException {
        var node = fixture(Competing.class);
        var plan = OperationHooks.inspect(node, Map.of(key(node, "wrapOperation$takeOver"), "fixture.Competing")).get("space");
        assertEquals(REPLACES, plan.mode());
        assertTrue(plan.reason().contains("fixture.Competing"));
        assertEquals(51, Competing.place(-1));
    }

    @Test void swappingTheArgsIsNotForwarding() throws IOException {
        assertEquals(REPLACES, OperationHooks.classify(method(fixture(Competing.class), "swap"), false));
    }

    private static ClassNode fixture(Class<?> type) throws IOException {
        var node = new ClassNode();
        try (var bytes = type.getResourceAsStream('/' + type.getName().replace('.', '/') + ".class")) {
            new ClassReader(bytes).accept(node, 0);
        }
        if (type == Forwarded.class) {
            var original = method(node, "wrapOperation$ours");
            var sugar = new MethodNode(ACC_PRIVATE | ACC_STATIC | ACC_SYNTHETIC,
                    original.name + "$mixinextras$bridge$0", original.desc, null, null);
            sugar.invisibleAnnotations = original.invisibleAnnotations;
            sugar.visitVarInsn(ILOAD, 0);
            sugar.visitVarInsn(ALOAD, 1);
            sugar.visitMethodInsn(INVOKESTATIC, node.name, original.name, original.desc, false);
            sugar.visitInsn(IRETURN);
            sugar.visitMaxs(2, 2);
            for (var m : node.methods) {
                if (!m.name.startsWith("lambda$place$")) continue;
                for (var instruction : m.instructions) {
                    if (instruction instanceof MethodInsnNode call && call.name.equals(original.name)) call.name = sugar.name;
                }
            }
            node.methods.add(sugar);
        }
        for (var m : node.methods) {
            if (m.name.startsWith("lambda$place$")) m.name = "mixinextras$bridge$" + m.name;
            for (var instruction : m.instructions) {
                if (!(instruction instanceof InvokeDynamicInsnNode dynamic)) continue;
                for (int i = 0; i < dynamic.bsmArgs.length; i++) {
                    if (dynamic.bsmArgs[i] instanceof Handle h && h.getName().startsWith("lambda$place$")) {
                        dynamic.bsmArgs[i] = new Handle(h.getTag(), h.getOwner(), "mixinextras$bridge$" + h.getName(),
                                h.getDesc(), h.isInterface());
                    }
                }
            }
        }
        return node;
    }

    private static MethodNode method(ClassNode node, String name) {
        return node.methods.stream().filter(m -> m.name.equals(name)).findFirst().orElseThrow();
    }

    private static String key(ClassNode node, String name) { return name + method(node, name).desc; }

    static class Forwarded {
        @OperationHooks.Boundary("space")
        static int wrapOperation$ours(int value, Operation<Integer> next) { return next.call(value) + 10; }
        static int wrapOperation$post(int value, Operation<Integer> next) { return next.call(value) + 3; }
        static Integer mixinextras$bridge$native(Object... args) { return (Integer) args[0] + 1; }
        static int place(int value) {
            Operation<Integer> nativeOp = Forwarded::mixinextras$bridge$native;
            return wrapOperation$post(value, args -> wrapOperation$ours((Integer) args[0], nativeOp));
        }
    }

    static class Shapes {
        static boolean observeInput(String shape, Operation<Boolean> next) { return next.call(shape) && !shape.isEmpty(); }
        static String observeResult(String shape, Operation<String> next) { return next.call(shape).replace("!", ""); }
        static String forwardResult(String shape, Operation<String> next) { return next.call(shape); }
    }

    static class Competing {
        @OperationHooks.Boundary("space")
        static int wrapOperation$ours(int value, Operation<Integer> next) { return next.call(value) + 10; }
        static int wrapOperation$takeOver(int value, Operation<Integer> next) {
            if (value < 0) return 51;
            return next.call(value);
        }
        static Integer mixinextras$bridge$native(Object... args) { return (Integer) args[0] + 1; }
        static int place(int value) {
            Operation<Integer> nativeOp = Competing::mixinextras$bridge$native;
            return wrapOperation$takeOver(value, args -> wrapOperation$ours((Integer) args[0], nativeOp));
        }
        static int swap(int a, int b, Operation<Integer> next) { return next.call(b, a); }
    }
}
