package io.github.furrymileon.overclocked;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.LabelNode;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.objectweb.asm.Opcodes.*;

public class ForeignHooksTest {
    private static final String OWNER = "io/github/furrymileon/overclocked/TestForeignHooks";
    private static final String TEST = Type.getInternalName(ForeignHooksTest.class);
    private static final String CIR = Type.getInternalName(CallbackInfoReturnable.class);
    private static final String CALLBACK = "L" + CIR + ";";
    private static final ThreadLocal<List<String>> TRACE = ThreadLocal.withInitial(ArrayList::new);

    public static void note(String name, int value) {
        TRACE.get().add(name + value);
    }

    @Test void headCancellationAndPrefixOperationAreKept() throws Exception {
        var fixture = new Fixture("run");
        var head = fixture.foreign("handler$head", "(I" + CALLBACK + ")V");
        fixture.note(head, "head", 0);
        var ordinary = new LabelNode();
        head.visitVarInsn(ILOAD, 0);
        head.visitJumpInsn(IFGE, ordinary.getLabel());
        fixture.setResult(head, 1, 4);
        head.visitLabel(ordinary.getLabel());
        head.visitInsn(RETURN);
        fixture.callback(fixture.target, 2, true);
        fixture.target.visitVarInsn(ILOAD, 1);
        fixture.target.visitVarInsn(ALOAD, 2);
        fixture.call(fixture.target, head);
        fixture.finishCallback(fixture.target, 2);

        var wrap = fixture.foreign("wrapOperation$prefix", "(I)V");
        fixture.note(wrap, "prefix", 0);
        wrap.visitInsn(RETURN);
        fixture.target.visitVarInsn(ILOAD, 1);
        fixture.call(fixture.target, wrap);
        fixture.cut();
        fixture.target.visitInsn(ICONST_1);
        fixture.target.visitInsn(IRETURN);
        var proof = fixture.weave();
        assertEquals(java.util.Set.of(head.name + head.desc, wrap.name + wrap.desc), proof.get("run(ZI)I"));
        var run = fixture.load();
        fixture.invoke(run, true, 7, 8, "head7", "prefix7");
        fixture.invoke(run, false, 7, 1, "head7", "prefix7");
        fixture.invoke(run, true, -3, 4, "head-3");
    }

    @Test void orderedReturnAndTailReadTheFastResultAndOriginalArguments() throws Exception {
        var fixture = new Fixture("run");
        fixture.cut();
        fixture.target.visitInsn(ICONST_1);
        var modify = fixture.foreign("modifyReturnValue$add", "(IZI)I");
        fixture.note(modify, "modify-argument", 2);
        modify.visitVarInsn(ILOAD, 0);
        modify.visitIntInsn(BIPUSH, 10);
        modify.visitInsn(IADD);
        modify.visitInsn(IRETURN);
        fixture.target.visitVarInsn(ILOAD, 0);
        fixture.target.visitVarInsn(ILOAD, 1);
        fixture.call(fixture.target, modify);

        var returned = fixture.foreign("handler$return", "(" + CALLBACK + ")V");
        returned.visitLdcInsn("return");
        returned.visitVarInsn(ALOAD, 0);
        returned.visitMethodInsn(INVOKEVIRTUAL, CIR, "getReturnValueI", "()I", false);
        fixture.writeNote(returned);
        returned.visitInsn(RETURN);
        fixture.returnCallback(returned);
        var tail = fixture.foreign("handler$tail", "(" + CALLBACK + ")V");
        tail.visitLdcInsn("tail");
        tail.visitInsn(ICONST_0);
        fixture.writeNote(tail);
        tail.visitInsn(RETURN);
        fixture.returnCallback(tail);
        fixture.target.visitInsn(IRETURN);
        assertEquals(3, fixture.weave().get("run(ZI)I").size());
        var run = fixture.load();
        fixture.invoke(run, true, 7, 18, "modify-argument7", "return18", "tail0");
        fixture.invoke(run, false, 7, 11, "modify-argument7", "return11", "tail0");
    }

    @Test void outerWrapperContinuesToWrapBothResults() throws Exception {
        var fixture = new Fixture("run$mixinextras$wrapped$0");
        var wrapper = fixture.foreign("wrapMethod$outer", "(ZI)I");
        fixture.note(wrapper, "outer", 1);
        wrapper.visitVarInsn(ILOAD, 0);
        wrapper.visitVarInsn(ILOAD, 1);
        fixture.call(wrapper, fixture.target);
        wrapper.visitInsn(ICONST_3);
        wrapper.visitInsn(IADD);
        wrapper.visitInsn(IRETURN);
        var entry = fixture.add("run", "(ZI)I");
        entry.visitVarInsn(ILOAD, 0);
        entry.visitVarInsn(ILOAD, 1);
        fixture.call(entry, wrapper);
        entry.visitInsn(IRETURN);
        fixture.cut();
        fixture.target.visitInsn(ICONST_1);
        fixture.target.visitInsn(IRETURN);
        assertTrue(fixture.weave().containsKey("run$mixinextras$wrapped$0(ZI)I"));
        var run = fixture.load();
        fixture.invoke(run, true, 7, 11, "outer7");
        fixture.invoke(run, false, 7, 4, "outer7");
    }

    @Test void anOperationInTheReplacedBodyStillRequiresFallback() throws Exception {
        var fixture = new Fixture("run");
        fixture.cut();
        var wrap = fixture.foreign("wrapOperation$body", "(I)I");
        fixture.note(wrap, "body", 0);
        wrap.visitVarInsn(ILOAD, 0);
        wrap.visitInsn(IRETURN);
        fixture.target.visitVarInsn(ILOAD, 1);
        fixture.call(fixture.target, wrap);
        fixture.target.visitInsn(IRETURN);
        var compatible = fixture.weave().get("run(ZI)I").contains(wrap.name + wrap.desc);
        assertFalse(compatible);
        fixture.invoke(fixture.load(), compatible, 7, 7, "body7");
    }

    @Test void aRedirectCanValidateTheOriginalResultWithoutReplacingIt() throws Exception {
        var type = new ClassNode();
        try (var bytes = Validators.class.getResourceAsStream("ForeignHooksTest$Validators.class")) {
            new ClassReader(bytes).accept(type, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        }
        var accepted = type.methods.stream().filter(m -> ForeignHooks.validatingRedirect(m,
                "L" + TEST + ";fixtureId(Ljava/lang/String;I)I")).map(m -> m.name).toList();
        assertEquals(List.of("validate"), accepted);
        assertEquals(19, Validators.validate("entry", 19));
        var failure = assertThrows(IllegalArgumentException.class, () -> Validators.validate("entry", -1));
        assertEquals("missing id for entry", failure.getMessage());
    }

    public static int fixtureId(String entry, int id) {
        return id;
    }

    static final class Validators {
        @Redirect(method = "write", at = @At(value = "INVOKE",
                target = "Lio/github/furrymileon/overclocked/ForeignHooksTest;fixtureId(Ljava/lang/String;I)I"))
        static int validate(String value, int id) {
            int result = fixtureId(value, id);
            if (result == -1) throw new IllegalArgumentException("missing id for %s".formatted(value));
            return result;
        }

        @Redirect(method = "write", at = @At(value = "INVOKE",
                target = "Lio/github/furrymileon/overclocked/ForeignHooksTest;fixtureId(Ljava/lang/String;I)I"))
        static int changeResult(String value, int id) {
            int result = fixtureId(value, id);
            if (result == -1) throw new IllegalArgumentException("missing id for %s".formatted(value));
            return result + 1;
        }

        @Redirect(method = "write", at = @At(value = "INVOKE",
                target = "Lio/github/furrymileon/overclocked/ForeignHooksTest;fixtureId(Ljava/lang/String;I)I"))
        static int changeArgument(String value, int id) {
            int result = fixtureId(value, 7);
            if (result == -1) throw new IllegalArgumentException();
            return result;
        }

        @Redirect(method = "write", at = @At(value = "INVOKE",
                target = "Lio/github/furrymileon/overclocked/ForeignHooksTest;fixtureId(Ljava/lang/String;I)I"))
        static int sideEffect(String value, int id) {
            int result = fixtureId(value, id);
            if (result == -1) {
                note(value, id);
                throw new IllegalArgumentException();
            }
            return result;
        }
    }

    @Test void aHandlerBeforeAnExceptionIsInertUnlessItCanReplaceIt() {
        for (var shape : List.of("concurrent use", "cancels", "observes", "normal path")) {
            boolean cancels = !shape.equals("observes");
            var fixture = new Fixture("run");
            var handler = fixture.foreign("handler$guard", "(I" + CALLBACK + ")V");
            if (cancels) fixture.setResult(handler, 1, 4);
            handler.visitInsn(RETURN);
            var normal = new LabelNode();
            fixture.target.visitVarInsn(ILOAD, 0);
            fixture.target.visitJumpInsn(IFNE, normal.getLabel());
            if (cancels) fixture.callback(fixture.target, 2, true);
            fixture.target.visitVarInsn(ILOAD, 1);
            if (cancels) fixture.target.visitVarInsn(ALOAD, 2);
            else fixture.target.visitInsn(ACONST_NULL);
            fixture.call(fixture.target, handler);
            if (cancels) fixture.finishCallback(fixture.target, 2);
            if (shape.equals("concurrent use")) {
                fixture.target.visitLdcInsn("run");
                fixture.target.visitInsn(ACONST_NULL);
                fixture.target.visitMethodInsn(INVOKESTATIC, "net/minecraft/util/ThreadingDetector", "makeThreadingException",
                        "(Ljava/lang/String;Ljava/lang/Thread;)Lnet/minecraft/ReportedException;", false);
                fixture.target.visitInsn(ATHROW);
            } else if (!shape.equals("normal path")) {
                fixture.target.visitMethodInsn(INVOKESTATIC, TEST, "failure", "()Ljava/lang/RuntimeException;", false);
                fixture.target.visitInsn(ATHROW);
            }
            fixture.target.visitLabel(normal.getLabel());
            fixture.target.visitVarInsn(ILOAD, 1);
            fixture.target.visitInsn(IRETURN);
            boolean inert = shape.equals("concurrent use") || shape.equals("observes");
            assertEquals(inert ? java.util.Set.of(handler.name + handler.desc) : java.util.Set.of(),
                    ForeignHooks.inert(fixture.owner, fixture.merged, false), shape);
        }
    }

    public static boolean oldServer;

    @Test void aHandlerIsConditionalOnlyWhenItDoesNothingOtherwise() throws Exception {
        for (var shape : List.of("when", "unless", "argument", "else", "before", "changes")) {
            var fixture = new Fixture("run");
            var handler = fixture.foreign("handler$version", "(I" + CALLBACK + ")V");
            var end = new LabelNode();
            if (shape.equals("before")) handler.visitMethodInsn(INVOKESTATIC, TEST, "count", "()V", false);
            if (shape.equals("argument")) handler.visitVarInsn(ILOAD, 0);
            else if (shape.equals("changes")) {
                handler.visitFieldInsn(GETSTATIC, TEST, "flag", "Ljava/util/concurrent/atomic/AtomicBoolean;");
                handler.visitInsn(ICONST_0);
                handler.visitMethodInsn(INVOKEVIRTUAL, "java/util/concurrent/atomic/AtomicBoolean", "getAndSet", "(Z)Z", false);
            }
            else handler.visitFieldInsn(GETSTATIC, TEST, "oldServer", "Z");
            handler.visitJumpInsn(shape.equals("unless") ? IFNE : IFEQ, end.getLabel());
            fixture.setResult(handler, 1, 4);
            handler.visitInsn(RETURN);
            handler.visitLabel(end.getLabel());
            if (shape.equals("else")) fixture.note(handler, "else", 0);
            handler.visitInsn(RETURN);
            fixture.target.visitVarInsn(ILOAD, 1);
            fixture.target.visitInsn(IRETURN);

            var conditions = ForeignHooks.conditions(fixture.owner, fixture.merged);
            boolean conditional = shape.equals("when") || shape.equals("unless");
            assertEquals(conditional ? java.util.Set.of(handler.name + handler.desc) : java.util.Set.of(), conditions.keySet(), shape);
            if (!conditional) continue;
            var condition = conditions.values().iterator().next();
            fixture.owner.methods.add(condition);
            var active = fixture.load().getDeclaringClass().getMethod(condition.name);
            for (boolean old : List.of(true, false)) {
                oldServer = old;
                assertEquals(shape.equals("when") == old, active.invoke(null), shape);
            }
        }
    }

    @Test void aHandlerForItsOwnObjectsMustNotActOnTheGames() {
        for (var shape : List.of("own", "either", "helper", "game", "before", "other handler")) {
            var fixture = new Fixture("run");
            var handler = fixture.foreign("handler$shape", "(Ljava/lang/Object;Ljava/lang/Object;" + CALLBACK + ")V");
            var body = new LabelNode();
            if (shape.equals("before")) handler.visitMethodInsn(INVOKESTATIC, TEST, "count", "()V", false);
            for (int arg = 0; arg < (shape.equals("either") ? 2 : 1); arg++) {
                handler.visitVarInsn(ALOAD, arg);
                handler.visitTypeInsn(INSTANCEOF, shape.equals("game") ? "net/minecraft/world/phys/shapes/CubeVoxelShape" : "example/OwnShape");
                handler.visitJumpInsn(IFNE, body.getLabel());
            }
            handler.visitInsn(RETURN);
            handler.visitLabel(body.getLabel());
            fixture.setResult(handler, 2, 4);
            handler.visitInsn(RETURN);
            if (shape.equals("other handler") || shape.equals("helper")) {
                var other = fixture.foreign("intersects", "()V");
                other.access = ACC_PRIVATE | ACC_STATIC;
                other.visitInsn(RETURN);
                if (shape.equals("other handler")) fixture.call(fixture.target, other);
            }
            assertEquals(List.of("own", "either", "helper").contains(shape)
                            ? Map.of("example.ForeignMixin", java.util.Set.of("example.OwnShape")) : Map.of(),
                    ForeignHooks.forOwnObjects(fixture.owner, fixture.merged), shape);
        }
    }

    @Test void aWrapperIsInertOnlyWhenItReturnsTheOriginalResult() throws Exception {
        var node = new ClassNode();
        new ClassReader(Wrappers.class.getName()).accept(node, 0);
        var accepted = new HashMap<String, List<Boolean>>();
        for (var method : node.methods) {
            if (method.name.startsWith("wrapMethod$")) accepted.put(method.name.substring(11), List.of(
                    OperationHooks.returnsOriginal(method, false), OperationHooks.returnsOriginal(method, true)));
        }
        assertEquals(Map.of("forwards", List.of(true, true), "guardsFailure", List.of(false, true),
                "rescues", List.of(false, true),
                "changesResult", List.of(false, false), "changesArgument", List.of(false, false),
                "actsFirst", List.of(false, false), "actsAfter", List.of(false, false),
                "decides", List.of(false, false)), accepted);
        var merged = Map.of("wrapMethod$guardsFailure(ILcom/llamalad7/mixinextras/injector/wrapoperation/Operation;)Ljava/lang/String;",
                "example.ForeignMixin");
        assertEquals(merged.keySet(), ForeignHooks.inert(node, merged, true));
        assertEquals(java.util.Set.of(), ForeignHooks.inert(node, merged, false));
    }

    static final class Wrappers {
        static int wrapMethod$forwards(String text, long at, Operation<Integer> original) {
            return original.call(text, at);
        }

        static String wrapMethod$guardsFailure(int id, Operation<String> original) {
            String result;
            try {
                result = original.call(id);
            } catch (NullPointerException | IllegalStateException e) {
                if (Thread.currentThread().isDaemon()) return "";
                throw e;
            }
            if (result == null && Thread.currentThread().isDaemon()) return "";
            return result;
        }

        static int wrapMethod$rescues(int id, Operation<Integer> original) {
            try {
                return original.call(id);
            } catch (IllegalStateException e) {
                return 0;
            }
        }

        static int wrapMethod$changesResult(int id, Operation<Integer> original) {
            return original.call(id) + 1;
        }

        static int wrapMethod$changesArgument(int id, Operation<Integer> original) {
            return original.call(id + 1);
        }

        static int wrapMethod$actsFirst(int id, Operation<Integer> original) {
            note("first", id);
            return original.call(id);
        }

        static int wrapMethod$actsAfter(int id, Operation<Integer> original) {
            int result = original.call(id);
            note("after", id);
            return result;
        }

        static int wrapMethod$decides(int id, Operation<Integer> original) {
            return id == 0 ? 0 : original.call(id);
        }
    }

    @Test void aWriteWatcherAlsoNeedsToHearAboutReplacedContent() {
        String single = "(I" + CALLBACK + ")V", whole = "(Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;)V";
        for (var shape : List.of("both", "single", "callback", "local")) {
            var fixture = new Fixture("set");
            var recount = fixture.add("recount", "()V");
            var write = fixture.foreign("handler$write", shape.equals("local") ? "(I" + CALLBACK + "I)V" : single);
            var replace = fixture.foreign("handler$replace", whole);
            if (shape.equals("callback")) fixture.callback(fixture.target, 2, true);
            fixture.target.visitVarInsn(ILOAD, 1);
            if (shape.equals("callback")) fixture.target.visitVarInsn(ALOAD, 2);
            else fixture.target.visitInsn(ACONST_NULL);
            if (shape.equals("local")) fixture.target.visitVarInsn(ILOAD, 1);
            fixture.call(fixture.target, write);
            fixture.target.visitInsn(ICONST_0);
            fixture.target.visitInsn(IRETURN);
            if (!shape.equals("single")) {
                recount.visitInsn(ACONST_NULL);
                fixture.call(recount, replace);
            }
            recount.visitInsn(RETURN);
            assertEquals(shape.equals("both") ? java.util.Set.of("example.ForeignMixin") : java.util.Set.of(),
                    ForeignHooks.watchers(fixture.owner, fixture.merged, "set", "recount"), shape);
        }
    }

    public static RuntimeException failure() { return new IllegalStateException(); }

    private static final class Fixture {
        final ClassNode owner = new ClassNode();
        final Map<String, String> merged = new HashMap<>();
        final MethodNode target;

        Fixture(String name) {
            owner.visit(V25, ACC_PUBLIC, OWNER, null, "java/lang/Object", null);
            target = add(name, "(ZI)I");
        }

        MethodNode add(String name, String desc) {
            return (MethodNode) owner.visitMethod(ACC_STATIC | ACC_PUBLIC, name, desc, null, null);
        }

        MethodNode foreign(String name, String desc) {
            merged.put(name + desc, "example.ForeignMixin");
            return add(name, desc);
        }

        void cut() {
            var handler = add("handler$fast", "(Z" + CALLBACK + ")V");
            handler.visitAnnotation(Type.getDescriptor(ForeignHooks.Cut.class), false).visitEnd();
            var slow = new LabelNode();
            handler.visitVarInsn(ILOAD, 0);
            handler.visitJumpInsn(IFEQ, slow.getLabel());
            setResult(handler, 1, 8);
            handler.visitLabel(slow.getLabel());
            handler.visitInsn(RETURN);
            callback(target, 2, true);
            target.visitVarInsn(ILOAD, 0);
            target.visitVarInsn(ALOAD, 2);
            call(target, handler);
            finishCallback(target, 2);
        }

        void callback(MethodNode m, int slot, boolean cancellable) {
            m.visitTypeInsn(NEW, CIR);
            m.visitInsn(DUP);
            m.visitLdcInsn("run");
            m.visitInsn(cancellable ? ICONST_1 : ICONST_0);
            m.visitMethodInsn(INVOKESPECIAL, CIR, "<init>", "(Ljava/lang/String;Z)V", false);
            m.visitVarInsn(ASTORE, slot);
        }

        void finishCallback(MethodNode m, int slot) {
            var slow = new LabelNode();
            m.visitVarInsn(ALOAD, slot);
            m.visitMethodInsn(INVOKEVIRTUAL, CIR, "isCancelled", "()Z", false);
            m.visitJumpInsn(IFEQ, slow.getLabel());
            m.visitVarInsn(ALOAD, slot);
            m.visitMethodInsn(INVOKEVIRTUAL, CIR, "getReturnValueI", "()I", false);
            m.visitInsn(IRETURN);
            m.visitLabel(slow.getLabel());
        }

        void setResult(MethodNode m, int slot, int value) {
            m.visitVarInsn(ALOAD, slot);
            m.visitIntInsn(BIPUSH, value);
            m.visitMethodInsn(INVOKESTATIC, "java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;", false);
            m.visitMethodInsn(INVOKEVIRTUAL, CIR, "setReturnValue", "(Ljava/lang/Object;)V", false);
        }

        void returnCallback(MethodNode handler) {
            target.visitInsn(DUP);
            target.visitVarInsn(ISTORE, 3);
            target.visitTypeInsn(NEW, CIR);
            target.visitInsn(DUP);
            target.visitLdcInsn("run");
            target.visitInsn(ICONST_0);
            target.visitVarInsn(ILOAD, 3);
            target.visitMethodInsn(INVOKESPECIAL, CIR, "<init>", "(Ljava/lang/String;ZI)V", false);
            call(target, handler);
        }

        void call(MethodNode from, MethodNode to) {
            from.visitMethodInsn(INVOKESTATIC, OWNER, to.name, to.desc, false);
        }

        void note(MethodNode from, String name, int slot) {
            from.visitLdcInsn(name);
            from.visitVarInsn(ILOAD, slot);
            writeNote(from);
        }

        void writeNote(MethodNode from) {
            from.visitMethodInsn(INVOKESTATIC, TEST, "note", "(Ljava/lang/String;I)V", false);
        }

        Map<String, java.util.Set<String>> weave() {
            return ForeignHooks.weave(owner, merged);
        }

        java.lang.reflect.Method load() throws Exception {
            var writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
            owner.accept(writer);
            return MethodHandles.lookup().defineHiddenClass(writer.toByteArray(), true).lookupClass()
                    .getMethod("run", boolean.class, int.class);
        }

        void invoke(java.lang.reflect.Method method, boolean fast, int arg, int out, String... trace) throws Exception {
            try {
                assertEquals(out, method.invoke(null, fast, arg));
                assertEquals(List.of(trace), TRACE.get());
            } finally {
                TRACE.remove();
            }
        }
    }
}
