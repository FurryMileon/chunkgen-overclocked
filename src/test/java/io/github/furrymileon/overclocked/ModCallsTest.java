package io.github.furrymileon.overclocked;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.objectweb.asm.Opcodes.*;

class ModCallsTest {
    private static final String LEVEL = "net/minecraft/world/level/";
    private static final String POS = "Lnet/minecraft/core/BlockPos;";
    private static final String BLOCK = "L" + LEVEL + "block/state/BlockState;";
    private static final String VIEW = LEVEL + "WorldGenLevel";

    private static MethodInsnNode read(String owner) {
        return new MethodInsnNode(INVOKEINTERFACE, owner, "getBlockState", "(" + POS + ")" + BLOCK, true);
    }

    @Test void followsPrivateCallsAndLeavesUnrelatedMethodsAndForeignOverridesAlone() {
        var node = new ClassNode();
        node.name = "example/Feature";
        node.interfaces = List.of(LEVEL + "levelgen/feature/Feature");
        var place = new MethodNode(ACC_PUBLIC, "place", "(L" + VIEW + ";L" + LEVEL + "chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;" + POS + ")Z", null, null);
        var helper = new MethodNode(ACC_PRIVATE, "plant", "()V", null, null);
        var other = new MethodNode(ACC_PUBLIC, "tick", "()V", null, null);
        node.methods = List.of(place, helper, other);
        place.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, node.name, "plant", "()V", false));
        var eligible = read(VIEW);
        var foreign = read("example/Reader");
        var unrelated = read(VIEW);
        helper.instructions.add(eligible);
        helper.instructions.add(foreign);
        other.instructions.add(unrelated);
        assertEquals(1, ModCalls.rewrite(node, false));
        assertEquals(INVOKESTATIC, eligible.getOpcode());
        assertEquals("(L" + LEVEL + "BlockGetter;" + POS + ")" + BLOCK, eligible.desc);
        assertEquals(INVOKEINTERFACE, foreign.getOpcode());
        assertEquals(INVOKEINTERFACE, unrelated.getOpcode());
    }
}
