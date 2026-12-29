package io.github.furrymileon.overclocked.compiler;

import com.google.common.collect.MapMaker;
import com.google.common.cache.CacheBuilder;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.Type;

import java.lang.invoke.MethodHandles;
import java.nio.ByteBuffer;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Function;

import static org.objectweb.asm.Opcodes.*;

public final class Kernels {
    private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();
    private static final ConcurrentMap<ByteBuffer, Class<?>> CLASSES = new MapMaker().weakValues().makeMap();
    private static final ConcurrentMap<String, Code> PROGRAMS =
            CacheBuilder.newBuilder().maximumSize(256).<String, Code>build().asMap();

    private Kernels() {}

    public interface Branch {
        boolean matches();
        Object apply(int x, int y, int z);
        int onFalse();
        boolean guarded();
        boolean terminal();
    }

    public interface Code {
        Object first(Branch[] steps, int x, int y, int z);
    }

    public static Class<?> share(byte[] code, Function<byte[], Class<?>> define) {
        return CLASSES.computeIfAbsent(ByteBuffer.wrap(code), key -> define.apply(code));
    }

    public static Code compile(Branch[] steps) {
        if (steps.length < 4 || steps.length > 160) return null;
        char[] shape = new char[steps.length];
        for (int i = 0; i < steps.length; i++) {
            Branch b = steps[i];
            shape[i] = (char) ((b.guarded() ? b.onFalse() : 0) << 1 | (b.terminal() ? 1 : 0));
        }
        return PROGRAMS.computeIfAbsent(new String(shape), Kernels::emit);
    }

    private static Code emit(String shape) {
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        String owner = Type.getInternalName(Branch.class);
        writer.visit(V25, ACC_FINAL, Type.getInternalName(Kernels.class) + "$Tree", null, "java/lang/Object",
                new String[]{Type.getInternalName(Code.class)});
        var ctor = writer.visitMethod(ACC_PUBLIC, "<init>", "()V", null, null);
        ctor.visitVarInsn(ALOAD, 0);
        ctor.visitMethodInsn(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        ctor.visitInsn(RETURN);
        ctor.visitMaxs(0, 0);
        ctor.visitEnd();
        var m = writer.visitMethod(ACC_PUBLIC, "first", "([L" + owner + ";III)Ljava/lang/Object;", null, null);
        var labels = new Label[shape.length() + 1];
        for (int i = 0; i < labels.length; i++) labels[i] = new Label();
        for (int i = 0; i < shape.length(); i++) {
            m.visitLabel(labels[i]);
            int row = shape.charAt(i);
            if ((row >>> 1) != 0) {
                m.visitVarInsn(ALOAD, 1);
                m.visitLdcInsn(i);
                m.visitInsn(AALOAD);
                m.visitMethodInsn(INVOKEINTERFACE, owner, "matches", "()Z", true);
                m.visitJumpInsn(IFEQ, labels[row >>> 1]);
            }
            if ((row & 1) != 0) {
                m.visitVarInsn(ALOAD, 1);
                m.visitLdcInsn(i);
                m.visitInsn(AALOAD);
                m.visitVarInsn(ILOAD, 2);
                m.visitVarInsn(ILOAD, 3);
                m.visitVarInsn(ILOAD, 4);
                m.visitMethodInsn(INVOKEINTERFACE, owner, "apply", "(III)Ljava/lang/Object;", true);
                m.visitVarInsn(ASTORE, 5);
                m.visitVarInsn(ALOAD, 5);
                m.visitJumpInsn(IFNULL, labels[i + 1]);
                m.visitVarInsn(ALOAD, 5);
                m.visitInsn(ARETURN);
            }
        }
        m.visitLabel(labels[shape.length()]);
        m.visitInsn(ACONST_NULL);
        m.visitInsn(ARETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();
        writer.visitEnd();
        try {
            return (Code) LOOKUP.defineHiddenClass(writer.toByteArray(), true).lookupClass().getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
