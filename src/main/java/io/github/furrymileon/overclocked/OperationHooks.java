package io.github.furrymileon.overclocked;

import org.objectweb.asm.Handle;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceInterpreter;
import org.objectweb.asm.tree.analysis.SourceValue;
import org.spongepowered.asm.util.Annotations;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.*;

import static org.objectweb.asm.Opcodes.*;

public final class OperationHooks {
    @Retention(RetentionPolicy.CLASS)
    @Target(ElementType.METHOD)
    public @interface Boundary {
        String value();
        boolean lazyResult() default false;
    }

    public enum Mode { FORWARD, NATIVE, REPLACES }
    public record Plan(Mode mode, String reason) {}

    static final String OP = "com/llamalad7/mixinextras/injector/wrapoperation/Operation";
    private static final Type OPERATION = Type.getObjectType(OP);
    private static final String BRIDGE = "$mixinextras$bridge$";

    private OperationHooks() {}

    public static boolean foreign(String origin) {
        return !origin.startsWith("com.ishland.c2me.") && !origin.startsWith("io.github.furrymileon.overclocked.mixin.");
    }

    public static Map<String, Plan> inspect(ClassNode type, Map<String, String> merged) {
        Map<MethodNode, AnnotationNode> boundaries = new HashMap<>();
        for (var m : type.methods) {
            var annotation = Annotations.getInvisible(m, Boundary.class);
            if (annotation != null && !m.name.contains(BRIDGE)) boundaries.put(m, annotation);
        }
        if (boundaries.isEmpty()) return Map.of();
        return new Inspection(type, merged, boundaries).inspect();
    }

    private static final class Inspection {
        final ClassNode type;
        final Map<String, String> merged;
        final Map<MethodNode, AnnotationNode> boundaries;
        final Map<String, MethodNode> methods = new HashMap<>();
        final Map<MethodNode, Plan> plans = new HashMap<>();
        final Map<MethodNode, Set<MethodNode>> covered = new HashMap<>();

        Inspection(ClassNode type, Map<String, String> merged, Map<MethodNode, AnnotationNode> boundaries) {
            this.type = type;
            this.merged = merged;
            this.boundaries = boundaries;
            for (var m : type.methods) methods.put(m.name + m.desc, m);
        }

        Map<String, Plan> inspect() {
            for (var root : type.methods) {
                if (merged.containsKey(root.name + root.desc) || root.name.startsWith("mixinextras$bridge$")
                        || root.name.contains(BRIDGE)) continue;
                Frame<SourceValue>[] frames = null;
                for (var i : root.instructions) {
                    if (!(i instanceof MethodInsnNode call)) continue;
                    var wrapper = wrapper(call);
                    if (wrapper == null) continue;
                    if (frames == null) {
                        try {
                            frames = new Analyzer<>(new Sources()).analyze(type.name, root);
                        } catch (AnalyzerException unsupported) {
                            break;
                        }
                    }
                    inspectChain(root, call, wrapper, frames);
                }
            }
            Map<String, Plan> result = new HashMap<>();
            Map<String, Set<MethodNode>> coverage = new HashMap<>();
            for (var entry : boundaries.entrySet()) {
                String site = Annotations.getValue(entry.getValue(), "value");
                result.merge(site, plans.getOrDefault(entry.getKey(), new Plan(Mode.NATIVE, null)), OperationHooks::stricter);
                var handlers = covered.get(entry.getKey());
                if (handlers != null) coverage.computeIfAbsent(site, _ -> new HashSet<>()).addAll(handlers);
            }
            result.replaceAll((site, plan) -> {
                if (plan.mode() != Mode.FORWARD) return plan;
                var handlers = coverage.get(site);
                for (var m : type.methods) {
                    if (foreign(m) && !handlers.contains(m)
                            && (!(m.name.contains(BRIDGE) || m.name.startsWith("mixinextras$bridge$"))
                            || !handlers.contains(bridgeHandler(m)))) {
                        return new Plan(Mode.NATIVE, null);
                    }
                }
                return plan;
            });
            return result;
        }

        private void inspectChain(MethodNode root, MethodInsnNode call, MethodNode outer, Frame<SourceValue>[] frames) {
            List<MethodNode> chain = new ArrayList<>();
            chain.add(outer);
            var operation = argument(frames[root.instructions.indexOf(call)], Type.getArgumentTypes(call.desc));
            MethodNode bridge = bridge(operation);
            while (bridge != null) {
                var next = bridgeHandler(bridge);
                if (next == null || chain.contains(next)) break;
                chain.add(next);
                var dynamic = (InvokeDynamicInsnNode) operation;
                operation = argument(frames[root.instructions.indexOf(dynamic)], Type.getArgumentTypes(dynamic.desc));
                bridge = bridge(operation);
            }
            boolean terminal = bridge != null && bridgeHandler(bridge) == null
                    && operation instanceof InvokeDynamicInsnNode dynamic
                    && Arrays.stream(Type.getArgumentTypes(dynamic.desc)).noneMatch(OPERATION::equals);
            for (var own : chain) {
                var annotation = boundaries.get(own);
                if (annotation == null) continue;
                Plan plan = new Plan(terminal && chain.getLast() == own ? Mode.FORWARD : Mode.NATIVE, null);
                boolean lazy = Boolean.TRUE.equals(Annotations.getValue(annotation, "lazyResult"));
                for (var handler : chain) {
                    if (!foreign(handler)) continue;
                    Mode use = classify(handler, lazy);
                    String reason = use == Mode.REPLACES ? merged.get(handler.name + handler.desc)
                            + " replaces a wrapped operation in " + type.name.replace('/', '.') + "#" + root.name : null;
                    plan = stricter(plan, new Plan(use, reason));
                }
                if (plans.putIfAbsent(own, plan) != null) {
                    plans.merge(own, stricter(plan, new Plan(Mode.NATIVE, null)), OperationHooks::stricter);
                }
                covered.computeIfAbsent(own, _ -> new HashSet<>()).addAll(chain);
            }
        }

        private boolean foreign(MethodNode m) {
            String origin = merged.get(m.name + m.desc);
            return origin != null && OperationHooks.foreign(origin);
        }

        private MethodNode wrapper(MethodInsnNode call) {
            if (!type.name.equals(call.owner) || !call.name.startsWith("wrapOperation$")) return null;
            var m = methods.get(call.name + call.desc);
            return m == null || !m.name.contains(BRIDGE) ? m : bridgeHandler(m);
        }

        private MethodNode bridgeHandler(MethodNode bridge) {
            for (int remaining = methods.size(); bridge != null && remaining > 0; remaining--) {
                MethodNode next = null;
                for (var i : bridge.instructions) {
                    if (i instanceof MethodInsnNode call && type.name.equals(call.owner) && call.name.startsWith("wrapOperation$")) {
                        next = methods.get(call.name + call.desc);
                        break;
                    }
                }
                if (next == null || !next.name.contains(BRIDGE)) return next;
                bridge = next;
            }
            return null;
        }

        private MethodNode bridge(AbstractInsnNode source) {
            if (!(source instanceof InvokeDynamicInsnNode dynamic) || !OPERATION.equals(Type.getReturnType(dynamic.desc))) return null;
            for (Object arg : dynamic.bsmArgs) {
                if (arg instanceof Handle h && type.name.equals(h.getOwner()) && h.getName().startsWith("mixinextras$bridge$")) {
                    return methods.get(h.getName() + h.getDesc());
                }
            }
            return null;
        }
    }

    private static Plan stricter(Plan a, Plan b) {
        return a.mode().ordinal() >= b.mode().ordinal() ? a : b;
    }

    private static AbstractInsnNode argument(Frame<SourceValue> frame, Type[] args) {
        if (frame == null) return null;
        int base = frame.getStackSize() - args.length;
        for (int p = 0; p < args.length; p++) {
            if (!args[p].equals(OPERATION)) continue;
            var value = frame.getStack(base + p);
            return value.insns.size() == 1 ? value.insns.iterator().next() : null;
        }
        return null;
    }

    private static final class Sources extends SourceInterpreter {
        Sources() { super(ASM9); }
        @Override public SourceValue copyOperation(AbstractInsnNode insn, SourceValue value) { return value; }
    }

    static Mode classify(MethodNode method, boolean lazyResult) {
        Type[] args = Type.getArgumentTypes(method.desc);
        int first = (method.access & ACC_STATIC) == 0 ? 1 : 0;
        int operation = 0, opSlot = first;
        while (operation < args.length && !args[operation].equals(OPERATION)) opSlot += args[operation++].getSize();
        if (operation == args.length) return Mode.NATIVE;
        var code = new ArrayList<AbstractInsnNode>();
        int loads = 0, call = -1, begin = -1;
        for (var i : method.instructions) {
            if (i.getOpcode() < 0) continue;
            if (variable(i, ALOAD, opSlot)) { begin = code.size(); loads++; }
            if (i instanceof MethodInsnNode m && OP.equals(m.owner) && m.name.equals("call")) {
                if (call >= 0) return Mode.NATIVE;
                call = code.size();
            }
            code.add(i);
        }
        if (loads == 0) return Mode.REPLACES;
        if (loads != 1 || call < 0 || begin >= call || !method.tryCatchBlocks.isEmpty()) return Mode.NATIVE;
        Mode passed = arguments(code, begin + 1, call, args, operation, first);
        if (passed != Mode.FORWARD) return passed;
        if (returnsWithout(method, code.get(call))) return Mode.REPLACES;
        int argSlots = (Type.getArgumentsAndReturnSizes(method.desc) >> 2) - 1 + first;
        for (int i = 0; i < code.size(); i++) {
            if (i >= begin && i <= call) continue;
            if (code.get(i) instanceof VarInsnNode v && v.var < argSlots) {
                if (v.getOpcode() == ALOAD || v.getOpcode() >= ISTORE && v.getOpcode() <= ASTORE) return Mode.NATIVE;
            }
            if (code.get(i) instanceof IincInsnNode inc && inc.var < argSlots) return Mode.NATIVE;
        }
        if (lazyResult) {
            int tail = call + 1;
            if (tail < code.size() && code.get(tail).getOpcode() == CHECKCAST) tail++;
            if (tail + 1 != code.size() || code.get(tail).getOpcode() != ARETURN) return Mode.NATIVE;
        }
        return Mode.FORWARD;
    }

    /** Whether the operation gets exactly the arguments of the handler. */
    private static Mode arguments(List<AbstractInsnNode> code, int p, int call, Type[] args, int operation, int first) {
        if (p + 1 >= call || !integer(code.get(p++), operation)
                || !(code.get(p++) instanceof TypeInsnNode arr) || arr.getOpcode() != ANEWARRAY || !arr.desc.equals("java/lang/Object")) {
            return Mode.NATIVE;
        }
        int slot = first;
        for (int arg = 0; arg < operation; arg++) {
            if (p + 3 >= call || code.get(p++).getOpcode() != DUP || !integer(code.get(p++), arg)) return Mode.NATIVE;
            var load = code.get(p++);
            if (!variable(load, args[arg].getOpcode(ILOAD), slot)) {
                return load instanceof VarInsnNode || load instanceof LdcInsnNode || load.getOpcode() == ACONST_NULL
                        ? Mode.REPLACES : Mode.NATIVE;
            }
            if (args[arg].getSort() < Type.ARRAY) {
                if (p >= call || !(code.get(p++) instanceof MethodInsnNode box) || !box.name.equals("valueOf")
                        || box.getOpcode() != INVOKESTATIC || !box.owner.startsWith("java/lang/")
                        || !box.desc.equals("(" + args[arg].getDescriptor() + ")L" + box.owner + ";")) return Mode.NATIVE;
            }
            if (p >= call || code.get(p++).getOpcode() != AASTORE) return Mode.NATIVE;
            slot += args[arg].getSize();
        }
        return p == call ? Mode.FORWARD : Mode.NATIVE;
    }

    /**
     * Whether a method wrapper calls the original first and returns its result untouched. With {@code nonNull} it may
     * also replace an exception or a null result, because the original has neither.
     */
    static boolean returnsOriginal(MethodNode method, boolean nonNull) {
        Type[] args = Type.getArgumentTypes(method.desc);
        Type result = Type.getReturnType(method.desc);
        int operation = args.length - 1;
        if (operation < 0 || !args[operation].equals(OPERATION) || result.getSort() == Type.VOID
                || (method.access & ACC_SYNCHRONIZED) != 0 || !nonNull && !method.tryCatchBlocks.isEmpty()) return false;
        int first = (method.access & ACC_STATIC) == 0 ? 1 : 0, opSlot = first;
        for (int arg = 0; arg < operation; arg++) opSlot += args[arg].getSize();
        var code = new ArrayList<AbstractInsnNode>();
        int call = -1;
        for (var i : method.instructions) {
            if (i.getOpcode() < 0) continue;
            if (call < 0 && i instanceof MethodInsnNode m && OP.equals(m.owner) && m.name.equals("call")) call = code.size();
            code.add(i);
        }
        if (call < 0 || !variable(code.getFirst(), ALOAD, opSlot)
                || arguments(code, 1, call, args, operation, first) != Mode.FORWARD) return false;
        int kept = -1;
        var i = ForeignHooks.executable(code.get(call).getNext());
        for (int steps = code.size(); i != null && steps > 0; steps--) {
            if (i.getOpcode() == GOTO) {
                i = ForeignHooks.executable(((JumpInsnNode) i).label);
                continue;
            }
            var next = ForeignHooks.executable(i.getNext());
            if (kept < 0) {
                if (i.getOpcode() == result.getOpcode(IRETURN)) return true;
                if (i instanceof VarInsnNode store && store.getOpcode() == result.getOpcode(ISTORE)) kept = store.var;
                else if (i.getOpcode() != CHECKCAST && !unboxes(i, result)) return false;
            } else {
                if (!variable(i, result.getOpcode(ILOAD), kept) || next == null) return false;
                if (next.getOpcode() == result.getOpcode(IRETURN)) return true;
                if (!nonNull || next.getOpcode() != IFNONNULL && next.getOpcode() != IFNULL) return false;
                next = ForeignHooks.executable(next.getOpcode() == IFNONNULL ? ((JumpInsnNode) next).label : next.getNext());
            }
            i = next;
        }
        return false;
    }

    private static boolean unboxes(AbstractInsnNode i, Type result) {
        return result.getSort() < Type.ARRAY && i instanceof MethodInsnNode m && m.getOpcode() == INVOKEVIRTUAL
                && m.owner.startsWith("java/lang/") && m.name.equals(result.getClassName() + "Value")
                && m.desc.equals("()" + result.getDescriptor());
    }

    private static boolean returnsWithout(MethodNode method, AbstractInsnNode operation) {
        Set<AbstractInsnNode> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<AbstractInsnNode> work = new ArrayDeque<>();
        work.add(method.instructions.getFirst());
        while (!work.isEmpty()) {
            var i = work.removeLast();
            if (i == operation || !seen.add(i)) continue;
            int op = i.getOpcode();
            if (op >= IRETURN && op <= RETURN) return true;
            if (i instanceof JumpInsnNode j) work.add(j.label);
            if (i instanceof TableSwitchInsnNode s) { work.add(s.dflt); work.addAll(s.labels); continue; }
            if (i instanceof LookupSwitchInsnNode s) { work.add(s.dflt); work.addAll(s.labels); continue; }
            if (op != ATHROW && op != GOTO && i.getNext() != null) work.add(i.getNext());
        }
        return false;
    }

    private static boolean variable(AbstractInsnNode i, int op, int slot) {
        return i instanceof VarInsnNode v && v.getOpcode() == op && v.var == slot;
    }

    private static boolean integer(AbstractInsnNode n, int value) {
        return n.getOpcode() == ICONST_0 + value && value >= 0 && value <= 5
                || n instanceof IntInsnNode i && (i.getOpcode() == BIPUSH || i.getOpcode() == SIPUSH) && i.operand == value
                || n instanceof LdcInsnNode l && l.cst instanceof Integer i && i == value;
    }
}
