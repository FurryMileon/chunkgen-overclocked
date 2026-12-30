package io.github.furrymileon.overclocked;

import org.objectweb.asm.Handle;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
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

    private ForeignHooks() {}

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
