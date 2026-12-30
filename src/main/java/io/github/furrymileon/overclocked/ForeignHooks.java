package io.github.furrymileon.overclocked;

import org.objectweb.asm.Handle;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.spongepowered.asm.util.Annotations;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.objectweb.asm.Opcodes.*;

public final class ForeignHooks {
    @Retention(RetentionPolicy.CLASS)
    @Target(ElementType.METHOD)
    public @interface Cut {}

    private static final String CALLBACK = "org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable";

    private static final Set<String> VALIDATION_EXCEPTIONS = Set.of("java/lang/RuntimeException",
            "java/lang/IllegalArgumentException", "java/lang/IllegalStateException");

    private ForeignHooks() {}

    public static boolean validatingRedirect(MethodNode method, String target) {
        if (!Type.INT_TYPE.equals(Type.getReturnType(method.desc))
                || (method.access & ACC_SYNCHRONIZED) != 0 || !method.tryCatchBlocks.isEmpty()) return false;
        var code = new ArrayList<AbstractInsnNode>();
        for (var instruction : method.instructions) if (instruction.getOpcode() >= 0) code.add(instruction);
        Type[] args = Type.getArgumentTypes(method.desc);
        int callAt = args.length;
        if (code.size() < callAt + 11 || !(code.get(callAt) instanceof MethodInsnNode call)
                || !("L" + call.owner + ";" + call.name + call.desc).equals(target)
                || !Type.INT_TYPE.equals(Type.getReturnType(call.desc))) return false;
        boolean instance = call.getOpcode() != INVOKESTATIC;
        if (instance && (call.getOpcode() != INVOKEINTERFACE && call.getOpcode() != INVOKEVIRTUAL
                || args.length == 0 || !args[0].equals(Type.getObjectType(call.owner)))) return false;
        Type[] passed = Type.getArgumentTypes(call.desc);
        if (args.length != passed.length + (instance ? 1 : 0)
                || !loads(code, 0, args, 0, args.length, args, (method.access & ACC_STATIC) == 0 ? 1 : 0)) return false;
        for (int i = 0; i < passed.length; i++) if (!passed[i].equals(args[i + (instance ? 1 : 0)])) return false;

        int at = callAt + 1;
        if (!(code.get(at++) instanceof VarInsnNode result) || result.getOpcode() != ISTORE
                || result.var < argumentSlots(method)
                || !var(code, at++, ILOAD, result.var) || !integer(code.get(at++))
                || !(code.get(at++) instanceof JumpInsnNode branch)) return false;
        int destination = code.indexOf(executable(branch.label));
        int end = code.size();
        if (branch.getOpcode() == IF_ICMPNE) {
            return destination == end - 2 && unchangedResult(code, destination, result.var)
                    && throwsValidation(method, code, at, destination);
        }
        return branch.getOpcode() == IF_ICMPEQ && destination == at + 2 && unchangedResult(code, at, result.var)
                && throwsValidation(method, code, destination, end);
    }

    private static AbstractInsnNode executable(AbstractInsnNode instruction) {
        while (instruction != null && instruction.getOpcode() < 0) instruction = instruction.getNext();
        return instruction;
    }

    private static boolean unchangedResult(List<AbstractInsnNode> code, int at, int result) {
        return var(code, at, ILOAD, result) && var(code, at + 1, IRETURN, -1);
    }

    private static boolean throwsValidation(MethodNode method, List<AbstractInsnNode> code, int from, int end) {
        if (end - from < 4 || !(code.get(from) instanceof TypeInsnNode exception) || exception.getOpcode() != NEW
                || !VALIDATION_EXCEPTIONS.contains(exception.desc) || !var(code, from + 1, DUP, -1)
                || !(code.get(end - 2) instanceof MethodInsnNode init) || init.getOpcode() != INVOKESPECIAL
                || !init.owner.equals(exception.desc) || !init.name.equals("<init>")
                || !var(code, end - 1, ATHROW, -1)) return false;
        int at = from + 2;
        if (init.desc.equals("()V")) return at == end - 2;
        if (!init.desc.equals("(Ljava/lang/String;)V") || at >= end - 2
                || !(code.get(at++) instanceof LdcInsnNode message) || !(message.cst instanceof String)) return false;
        if (at == end - 2) return true;
        return at + 7 == end - 2 && var(code, at++, ICONST_1, -1)
                && code.get(at++) instanceof TypeInsnNode array && array.getOpcode() == ANEWARRAY
                && array.desc.equals("java/lang/Object") && var(code, at++, DUP, -1) && var(code, at++, ICONST_0, -1)
                && referenceArgument(method, code.get(at++)) && var(code, at++, AASTORE, -1)
                && code.get(at) instanceof MethodInsnNode format && format.getOpcode() == INVOKEVIRTUAL
                && format.owner.equals("java/lang/String") && format.name.equals("formatted")
                && format.desc.equals("([Ljava/lang/Object;)Ljava/lang/String;");
    }

    private static boolean referenceArgument(MethodNode method, AbstractInsnNode instruction) {
        if (!(instruction instanceof VarInsnNode load) || load.getOpcode() != ALOAD) return false;
        int slot = (method.access & ACC_STATIC) == 0 ? 1 : 0;
        for (Type arg : Type.getArgumentTypes(method.desc)) {
            if (load.var == slot) return arg.getSort() >= Type.ARRAY;
            slot += arg.getSize();
        }
        return false;
    }

    private static boolean integer(AbstractInsnNode instruction) {
        int op = instruction.getOpcode();
        return op >= ICONST_M1 && op <= ICONST_5 || instruction instanceof IntInsnNode && (op == BIPUSH || op == SIPUSH)
                || instruction instanceof LdcInsnNode constant && constant.cst instanceof Integer;
    }

    public static Map<String, Set<String>> weave(ClassNode owner, Map<String, String> merged) {
        Set<String> cuts = new HashSet<>();
        Map<String, MethodNode> handlers = new HashMap<>();
        for (var method : owner.methods) {
            if (Annotations.getInvisible(method, Cut.class) != null) cuts.add(key(method));
        }
        if (cuts.isEmpty()) return Map.of();
        for (var method : owner.methods) {
            String origin = merged.get(key(method));
            if (origin != null && !origin.startsWith("com.ishland.c2me.")
                    && !origin.startsWith("io.github.furrymileon.overclocked.mixin.")) handlers.put(key(method), method);
        }
        if (handlers.isEmpty()) return Map.of();
        Map<String, Set<String>> result = new HashMap<>();
        for (var method : owner.methods) {
            var kept = weave(owner.name, method, cuts, handlers);
            if (kept != null) result.put(key(method), kept);
        }
        return result;
    }

    private static Set<String> weave(String owner, MethodNode method, Set<String> cuts, Map<String, MethodNode> handlers) {
        MethodInsnNode cut = null;
        for (var instruction : method.instructions) {
            if (instruction instanceof MethodInsnNode call && owner.equals(call.owner) && cuts.contains(key(call))) {
                if (cut != null) return null;
                cut = call;
            }
        }
        if (cut == null || !method.tryCatchBlocks.isEmpty()) return null;
        List<AbstractInsnNode> code = new ArrayList<>();
        for (var instruction : method.instructions) if (instruction.getOpcode() >= 0) code.add(instruction);
        int split = code.indexOf(cut);
        Type result = Type.getReturnType(method.desc);
        if (result.getSort() == Type.VOID || result.getSize() != 1) return null;
        int fast = fastReturn(code, split, result);
        if (fast < 0 || hasBackEdge(cut)) return null;

        Set<String> kept = new HashSet<>();
        Set<String> skipped = new HashSet<>();
        int tail = -1;
        for (int i = 0; i < code.size(); i++) {
            var instruction = code.get(i);
            if (i > fast && instruction.getOpcode() == result.getOpcode(IRETURN)) tail = tail == -1 ? i : -2;
            if (instruction instanceof MethodInsnNode call && owner.equals(call.owner) && handlers.containsKey(key(call))) {
                if (i < split) kept.add(key(call));
                if (i > fast) skipped.add(key(call));
            } else if (instruction instanceof InvokeDynamicInsnNode dynamic) {
                for (Object arg : dynamic.bsmArgs) {
                    if (arg instanceof Handle handle && owner.equals(handle.getOwner())) {
                        String key = handle.getName() + handle.getDesc();
                        if (i > fast && handlers.containsKey(key)) skipped.add(key);
                    }
                }
            }
        }
        Set<String> retained = new HashSet<>(kept);
        retained.removeAll(skipped);
        if (tail < 0 || skipped.isEmpty() || !argumentLocalsUnchanged(method, code, split, tail)) return retained;
        List<Replay> replays = new ArrayList<>();
        int at = tail;
        while (at > fast + 1 && code.get(at - 1) instanceof MethodInsnNode call && owner.equals(call.owner)) {
            var handler = handlers.get(key(call));
            if (handler == null) break;
            var replay = returnHook(method, result, code, at - 1, handler);
            if (replay == null || replay.from <= fast) break;
            at = replay.from;
            replays.add(replay);
        }
        if (replays.isEmpty() || branchesInto(method, code.get(at), code.get(tail))) return retained;
        for (var replay : replays) skipped.remove(replay.key);
        if (!skipped.isEmpty()) return retained;
        // Multiple calls to the same handler outside the return chain are different join points.
        for (int i = fast + 1; i < at; i++) {
            var instruction = code.get(i);
            if (instruction instanceof MethodInsnNode call && owner.equals(call.owner) && handlers.containsKey(key(call))) return retained;
            if (instruction instanceof InvokeDynamicInsnNode dynamic) {
                for (Object arg : dynamic.bsmArgs) if (arg instanceof Handle handle && owner.equals(handle.getOwner())
                        && handlers.containsKey(handle.getName() + handle.getDesc())) return retained;
            }
        }
        Collections.reverse(replays);
        for (var replay : replays) {
            method.instructions.insertBefore(code.get(fast), replay.code);
            retained.add(replay.key);
        }
        return retained;
    }

    private static boolean branchesInto(MethodNode method, AbstractInsnNode first, AbstractInsnNode end) {
        var labels = new HashSet<LabelNode>();
        for (var i = first.getNext(); i != end; i = i.getNext()) if (i instanceof LabelNode label) labels.add(label);
        if (labels.isEmpty()) return false;
        for (var i : method.instructions) if (i instanceof JumpInsnNode j && labels.contains(j.label)) return true;
        return false;
    }

    private record Replay(int from, String key, InsnList code) {}

    private static Replay returnHook(MethodNode target, Type result, List<AbstractInsnNode> code, int at, MethodNode handler) {
        var call = (MethodInsnNode) code.get(at);
        boolean instance = call.getOpcode() != INVOKESTATIC;
        Type[] args = Type.getArgumentTypes(call.desc);
        Type[] params = Type.getArgumentTypes(target.desc);
        int locals = (target.access & ACC_STATIC) == 0 ? 1 : 0;
        if (instance && locals == 0 || args.length == 0) return null;
        if (call.name.startsWith("modifyReturnValue$") && result.equals(args[0]) && result.equals(Type.getReturnType(call.desc))) {
            int from = at - args.length + 1;
            if (!loads(code, from, args, 1, args.length, params, locals)) return null;
            if (instance && (!var(code, --from, SWAP, -1) || !var(code, --from, ALOAD, 0))) return null;
            return new Replay(from, key(call), copy(code, from, at + 1));
        }
        if (!call.name.startsWith("handler$") || Type.getReturnType(call.desc).getSort() != Type.VOID
                || !args[args.length - 1].equals(Type.getObjectType(CALLBACK)) || at < 8) return null;
        int ctor = at - 1;
        if (!(code.get(ctor) instanceof MethodInsnNode init) || !init.owner.equals(CALLBACK)
                || !init.name.equals("<init>") || !init.desc.equals("(Ljava/lang/String;Z" +
                (result.getSort() >= Type.ARRAY ? "Ljava/lang/Object;" : result.getDescriptor()) + ")V")) return null;
        int newAt = ctor - 5;
        if (!(code.get(newAt) instanceof TypeInsnNode make) || make.getOpcode() != NEW || !make.desc.equals(CALLBACK)
                || code.get(newAt + 1).getOpcode() != DUP || !(code.get(newAt + 2) instanceof LdcInsnNode id)
                || !(id.cst instanceof String) || code.get(newAt + 3).getOpcode() != ICONST_0
                || !(code.get(ctor - 1) instanceof VarInsnNode load) || load.getOpcode() != result.getOpcode(ILOAD)) return null;
        int argsAt = newAt - args.length + 1;
        if (!loads(code, argsAt, args, 0, args.length - 1, params, locals)) return null;
        int receiver = argsAt - (instance ? 1 : 0);
        if (instance && !var(code, receiver, ALOAD, 0)) return null;
        int from = receiver - 2;
        if (load.var < argumentSlots(target) || !var(code, from, DUP, -1)
                || !var(code, from + 1, result.getOpcode(ISTORE), load.var)) return null;
        int callbackSlot = (handler.access & ACC_STATIC) == 0 ? 1 : 0;
        for (int i = 0; i < args.length - 1; i++) callbackSlot += args[i].getSize();
        for (var instruction : handler.instructions) {
            if (instruction instanceof VarInsnNode v && v.var == callbackSlot && v.getOpcode() == ALOAD) {
                return new Replay(from, key(call), copy(code, from, at + 1));
            }
        }
        var direct = copy(code, receiver, newAt);
        direct.add(new InsnNode(ACONST_NULL));
        direct.add(call.clone(null));
        return new Replay(from, key(call), direct);
    }

    private static boolean loads(List<AbstractInsnNode> code, int from, Type[] args, int first, int end, Type[] params, int slot) {
        if (from < 0 || end - first > params.length) return false;
        for (int i = first; i < end; i++) {
            if (!args[i].equals(params[i - first]) || !var(code, from++, args[i].getOpcode(ILOAD), slot)) return false;
            slot += args[i].getSize();
        }
        return true;
    }

    private static boolean var(List<AbstractInsnNode> code, int index, int op, int slot) {
        if (index < 0 || index >= code.size()) return false;
        var insn = code.get(index);
        return insn.getOpcode() == op && (slot < 0 || insn instanceof VarInsnNode v && v.var == slot);
    }

    private static int fastReturn(List<AbstractInsnNode> code, int split, Type result) {
        int index = split + (result.getSort() >= Type.ARRAY ? 7 : 6);
        if (index >= code.size() || !(code.get(split + 2) instanceof MethodInsnNode test)
                || !test.owner.equals(CALLBACK) || !test.name.equals("isCancelled")
                || code.get(split + 3).getOpcode() != IFEQ || !(code.get(split + 5) instanceof MethodInsnNode get)
                || !get.owner.equals(CALLBACK) || !get.name.startsWith("getReturnValue")) return -1;
        return code.get(index).getOpcode() == result.getOpcode(IRETURN) ? index : -1;
    }

    private static boolean hasBackEdge(AbstractInsnNode cut) {
        var prefix = new HashSet<LabelNode>();
        for (var i = cut.getPrevious(); i != null; i = i.getPrevious()) if (i instanceof LabelNode l) prefix.add(l);
        for (var i = cut.getNext(); i != null; i = i.getNext()) {
            if (i instanceof JumpInsnNode j && prefix.contains(j.label) || i.getOpcode() == TABLESWITCH || i.getOpcode() == LOOKUPSWITCH) return true;
        }
        return false;
    }

    private static int argumentSlots(MethodNode method) {
        return (Type.getArgumentsAndReturnSizes(method.desc) >> 2) - ((method.access & ACC_STATIC) == 0 ? 0 : 1);
    }

    private static boolean argumentLocalsUnchanged(MethodNode method, List<AbstractInsnNode> code, int from, int end) {
        int args = argumentSlots(method);
        for (int i = from; i < end; i++) {
            var insn = code.get(i);
            if (insn instanceof VarInsnNode v && v.var < args && v.getOpcode() >= ISTORE && v.getOpcode() <= ASTORE
                    || insn instanceof org.objectweb.asm.tree.IincInsnNode inc && inc.var < args) return false;
        }
        return true;
    }

    private static InsnList copy(List<AbstractInsnNode> code, int from, int end) {
        var instructions = new InsnList();
        while (from < end) instructions.add(code.get(from++).clone(null));
        return instructions;
    }

    private static String key(MethodNode method) { return method.name + method.desc; }
    private static String key(MethodInsnNode call) { return call.name + call.desc; }
}
