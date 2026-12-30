package io.github.furrymileon.overclocked.gpu;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

final class ClimateTree {
    private static final int NODE_COUNT = NoiseSeed.NODE_COUNT;
    private static final int NODES = NODE_COUNT + Integer.BYTES;
    private static final int AXES = 7;
    private static final int END = 2 * AXES * Integer.BYTES;
    private static final int BIOME = END + Integer.BYTES;
    private static final int NODE_BYTES = BIOME + Integer.BYTES;
    static final int MAX_NODES = 16384;
    private static final int MAX_BIOMES = NoiseSeed.MAX_BIOMES;
    // Samples have the same bound: each delta is at most 2^29+1, and seven squares fit in a long.
    private static final int COORD_LIMIT = 1 << 28;
    private static final Access ACCESS = Access.load();

    final int root;
    private final ThreadLocal<Object> lastResult;
    private final Object[] leaves;
    private final IdentityHashMap<Object, Integer> leafIds;

    private ClimateTree(int root, ThreadLocal<Object> lastResult, Object[] leaves, IdentityHashMap<Object, Integer> leafIds) {
        this.root = root;
        this.lastResult = lastResult;
        this.leaves = leaves;
        this.leafIds = leafIds;
    }

    static ClimateTree capture(BiomeSource source, List<Holder<Biome>> biomes, ByteBuffer seed) {
        if (!(source instanceof MultiNoiseBiomeSource multiNoise) || ACCESS == null || seed.isReadOnly()) return null;
        try {
            return append(ACCESS.index.get(parameters(multiNoise)), biomes, seed);
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    static Object parameters(MultiNoiseBiomeSource source) throws ReflectiveOperationException {
        return ACCESS == null ? null : ACCESS.parameters.invoke(source);
    }

    static ClimateTree append(Object tree, List<Holder<Biome>> biomes, ByteBuffer seed) {
        int root = seed.getInt(NODE_COUNT);
        int capacity = (seed.capacity() - NODES) / NODE_BYTES - root;
        if (capacity < 1) return null;
        var nodes = new ArrayList<PackedNode>();
        var leafIds = new IdentityHashMap<Object, Integer>();
        if (!collect(ACCESS.root.get(tree), biomes, capacity, nodes, leafIds)) return null;
        var leaves = new Object[nodes.size()];
        leafIds.forEach((leaf, id) -> leaves[id] = leaf);
        @SuppressWarnings("unchecked")
        var lastResult = (ThreadLocal<Object>) ACCESS.lastResult.get(tree);

        var out = seed.duplicate().clear().order(ByteOrder.LITTLE_ENDIAN);
        for (int id = 0; id < nodes.size(); id++) {
            var node = nodes.get(id);
            int offset = NODES + (root + id) * NODE_BYTES;
            for (int axis = 0; axis < AXES; axis++) {
                var bound = node.bounds[axis];
                out.putInt(offset + axis * Integer.BYTES, (int) bound.min());
                out.putInt(offset + (AXES + axis) * Integer.BYTES, (int) bound.max());
            }
            out.putInt(offset + END, root + node.end);
            out.putInt(offset + BIOME, node.biome);
        }
        out.putInt(NODE_COUNT, root + nodes.size());
        return new ClimateTree(root, lastResult, leaves, leafIds);
    }

    private static boolean collect(Object node, List<Holder<Biome>> biomes, int capacity,
                                   List<PackedNode> nodes, IdentityHashMap<Object, Integer> leafIds) {
        int id = nodes.size();
        if (id == capacity || node == null) return false;
        var bounds = (Climate.Parameter[]) ACCESS.bounds.get(node);
        if (bounds.length != AXES) return false;
        for (var bound : bounds) {
            if (bound.min() < -COORD_LIMIT || bound.max() > COORD_LIMIT || bound.min() > bound.max()) return false;
        }
        if (node.getClass() == ACCESS.leafType) {
            if (!(ACCESS.value.get(node) instanceof Holder<?> holder)) return false;
            // Regional trees hold intermediate biomes, including deferred placeholders
            // that need not be present in the final terrain palette.
            int biome = biomes == null ? 0 : biomes.indexOf(holder);
            if (biome < 0 || biome >= MAX_BIOMES || leafIds.put(node, id) != null) return false;
            nodes.add(new PackedNode(bounds, id + 1, biome));
        } else if (node.getClass() == ACCESS.branchType) {
            var children = (Object[]) ACCESS.children.get(node);
            if (children.length == 0) return false;
            nodes.add(null);
            for (Object child : children) {
                if (!collect(child, biomes, capacity, nodes, leafIds)) return false;
            }
            nodes.set(id, new PackedNode(bounds, nodes.size(), -1));
        } else {
            return false;
        }
        return true;
    }

    int candidate() {
        Object leaf = lastResult.get();
        if (leaf == null) return -1;
        Integer node = leafIds.get(leaf);
        if (node == null) throw new IllegalStateException("Previous climate leaf is not in the captured tree");
        return node;
    }

    boolean valid(int node) {
        return node >= 0 && node < leaves.length && leaves[node] != null;
    }

    // Search ran with a fresh candidate. Once the first leaf agrees, the rest of the
    // chain is independent of the incoming worker's history. Replay ties on that worker.
    boolean acceptsFirst(int[] first, ByteBuffer seed) {
        return winner(first, 0, seed) == first[6];
    }

    @SuppressWarnings("unchecked")
    Holder<Biome> value(int node) {
        return (Holder<Biome>) ACCESS.value.get(leaves[node]);
    }

    int winner(int[] data, int at, ByteBuffer seed) {
        int fresh = (data[at + 6] & Integer.MAX_VALUE) - root;
        int node = candidate();
        if (node < 0 || node == fresh) return fresh;
        int offset = NODES + (root + node) * NODE_BYTES;
        long distance = 0;
        for (int axis = 0; axis < AXES; axis++) {
            int v = axis == 6 ? 0 : data[at + axis];
            int low = seed.getInt(offset + 4 * axis);
            int high = seed.getInt(offset + 4 * (axis + AXES));
            long delta = Math.max(0, Math.max(low - v, v - high + 1));
            distance += delta * delta;
        }
        return distance > (Integer.toUnsignedLong(data[at + 7]) | (long) data[at + 8] << 32) ? fresh : node;
    }

    void advance(int node) {
        if (node == -1) {
            lastResult.remove();
        } else {
            if (node < 0 || node >= leaves.length || leaves[node] == null) {
                throw new IllegalArgumentException("Invalid climate leaf node: " + node);
            }
            lastResult.set(leaves[node]);
        }
    }

    private record PackedNode(Climate.Parameter[] bounds, int end, int biome) {}

    private record Access(Method parameters, VarHandle index, VarHandle root, VarHandle lastResult,
                          VarHandle bounds, Class<?> leafType, VarHandle value, Class<?> branchType, VarHandle children) {
        private static Access load() {
            try {
                var parameters = MultiNoiseBiomeSource.class.getDeclaredMethod("parameters");
                if (!parameters.trySetAccessible()) return null;
                var index = field(Climate.ParameterList.class, "index");
                var tree = index.varType();
                var root = field(tree, "root");
                var leaf = Class.forName(tree.getName() + "$Leaf", false, tree.getClassLoader());
                var branch = Class.forName(tree.getName() + "$SubTree", false, tree.getClassLoader());
                return new Access(parameters, index, root, field(tree, "lastResult"),
                        field(root.varType(), "parameterSpace"), leaf, field(leaf, "value"), branch, field(branch, "children"));
            } catch (ReflectiveOperationException | SecurityException e) {
                return null;
            }
        }

        private static VarHandle field(Class<?> owner, String name) throws ReflectiveOperationException {
            return MethodHandles.privateLookupIn(owner, MethodHandles.lookup()).unreflectVarHandle(owner.getDeclaredField(name));
        }
    }
}
