package io.github.furrymileon.overclocked;

import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.LongAdder;

import static org.objectweb.asm.Opcodes.*;

final class ModCalls {
    static final String MARKER = "generated.GeneratorCalls";
    private static final String PACKAGE = "io.github.furrymileon.overclocked.mixin.";
    private static final String ROUTES = "io/github/furrymileon/overclocked/calls/GenerationCalls";
    private static final String LEVEL = "net/minecraft/world/level/";
    private static final String GEN = LEVEL + "levelgen/";
    private static final String STATE = LEVEL + "block/state/BlockState";
    private static final String SHAPE = "net/minecraft/world/phys/shapes/VoxelShape";
    private static final String POS = "Lnet/minecraft/core/BlockPos;";
    private static final String GETTER = "L" + LEVEL + "BlockGetter;";
    private static final String COLLISION = "(" + GETTER + POS + ")";
    private static final String GENERATOR = LEVEL + "chunk/ChunkGenerator";
    private static final String HEIGHT = "(IIL" + GEN + "Heightmap$Types;L" + LEVEL + "LevelHeightAccessor;L" + GEN + "RandomState;)I";
    private static final Set<String> VIEWS = Set.of(LEVEL + "LevelReader", LEVEL + "WorldGenLevel", LEVEL + "LevelAccessor",
            LEVEL + "ServerLevelAccessor", LEVEL + "BlockGetter", "net/minecraft/server/level/WorldGenRegion");
    private static final Set<String> SLABS = Set.of("isPosUpDownValid", "isCollisionShapeEmpty", "validSurroundingBottom",
            "shouldPlaceTopSlab", "isValidTopDirection");
    private static final String WORLD = "L" + LEVEL + "WorldGenLevel;";
    private static final String RANDOM = "Lnet/minecraft/util/RandomSource;";
    private static final String MANAGER = "L" + LEVEL + "StructureManager;";
    private static final String GENERATOR_ARG = "L" + GENERATOR + ";";
    private static final String BOX = "L" + GEN + "structure/BoundingBox;";
    private static final String CHUNK = "L" + LEVEL + "ChunkPos;";
    private static final String TEMPLATE = GEN + "structure/templatesystem/";
    private static final String INFO = "L" + TEMPLATE + "StructureTemplate$StructureBlockInfo;";
    private static final Map<String, String> ROOTS = Map.of(
            GEN + "feature/Feature", "place(" + WORLD + GENERATOR_ARG + RANDOM + POS + ")Z",
            GEN + "placement/PlacementModifier", "modify(L" + GEN + "placement/PlacementContext;" + RANDOM + POS + "Ljava/util/function/Consumer;)V",
            GEN + "structure/Structure", "findGenerationPoint(L" + GEN + "structure/Structure$GenerationContext;)Ljava/util/Optional;",
            GEN + "structure/StructurePiece", "postProcess(" + WORLD + MANAGER + GENERATOR_ARG + RANDOM + BOX + CHUNK + POS + ")V",
            TEMPLATE + "StructureProcessor", "processBlock(L" + LEVEL + "LevelReader;" + POS + POS + POS + INFO + "L" + TEMPLATE + "StructurePlaceSettings;)" + INFO,
            LEVEL + "biome/BiomeSource", "createResolverForChunk(L" + LEVEL + "biome/Climate$Sampler;IIIIII)L" + LEVEL + "biome/NoiseBiomeResolver;",
            GEN + "structure/pools/StructurePoolElement", "place(L" + TEMPLATE + "StructureTemplateManager;" + WORLD + MANAGER
                    + GENERATOR_ARG + POS + POS + "L" + LEVEL + "block/Rotation;" + BOX + RANDOM + "L" + TEMPLATE + "LiquidSettings;Z)Z",
            GEN + "carver/WorldCarver", "carve(L" + GEN + "VerticalAnchor$Context;" + RANDOM + CHUNK + CHUNK + "L" + LEVEL + "chunk/CarverOutput;)Z");
    private static final LongAdder CLASSES = new LongAdder(), CALLS = new LongAdder();

    static String summary() { return CLASSES.sum() + " classes, " + CALLS.sum() + " calls"; }

    static boolean install() {
        var targets = new TreeSet<String>();
        try {
            for (var mod : FabricLoader.getInstance().getAllMods()) {
                String id = mod.getMetadata().getId();
                if (id.equals("minecraft") || id.equals("java") || id.equals("fabricloader") || id.startsWith("fabric-")
                        || id.startsWith("c2me") || id.equals("chunkgen_overclocked")) continue;
                for (var root : mod.getRootPaths()) {
                    try (var files = Files.walk(root)) {
                        var paths = files.filter(p -> p.toString().endsWith(".class")).iterator();
                        while (paths.hasNext()) {
                            var path = paths.next();
                            String file = root.relativize(path).toString().replace('\\', '/');
                            if (file.startsWith("META-INF/") || file.startsWith("net/minecraft/") || file.contains("/mixin/")) continue;
                            ClassReader reader;
                            try {
                                reader = new ClassReader(Files.readAllBytes(path));
                            } catch (IllegalArgumentException unsupportedVersion) {
                                continue;
                            }
                            if (!file.equals(reader.getClassName() + ".class") || (reader.getAccess() & (ACC_INTERFACE | ACC_ABSTRACT)) != 0
                                    || !generationClass(reader)) continue;
                            ClassNode node = new ClassNode();
                            reader.accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                            if (rewrite(node, false) != 0) targets.add(node.name.replace('/', '.'));
                        }
                    }
                }
            }
            if (targets.isEmpty()) return false;
            String marker = PACKAGE + MARKER;
            var writer = new ClassWriter(0);
            writer.visit(V25, ACC_ABSTRACT, marker.replace('.', '/'), null, "java/lang/Object", null);
            writer.visitAnnotation("Lorg/spongepowered/asm/mixin/Pseudo;", false).visitEnd();
            var mixin = writer.visitAnnotation("Lorg/spongepowered/asm/mixin/Mixin;", false);
            mixin.visit("remap", false);
            var list = mixin.visitArray("targets");
            targets.forEach(name -> list.visit(null, name));
            list.visitEnd();
            mixin.visitEnd();
            writer.visitEnd();
            var root = Files.createTempDirectory("chunkgen-calls-");
            var file = root.resolve(marker.replace('.', '/') + ".class");
            Files.createDirectories(file.getParent());
            Files.write(file, writer.toByteArray());
            root.toFile().deleteOnExit();
            var current = root;
            for (var p : root.relativize(file)) {
                current = current.resolve(p);
                current.toFile().deleteOnExit();
            }
            FabricLauncherBase.getLauncher().addToClassPath(root, marker);
            return true;
        } catch (IOException | UncheckedIOException e) {
            LoggerFactory.getLogger("Chunkgen Overclocked").warn("Could not read generator classes", e);
            return false;
        }
    }

    private static boolean generationClass(ClassReader reader) {
        if (reader.getSuperName() != null && ROOTS.containsKey(reader.getSuperName())) return true;
        for (String owner : reader.getInterfaces()) if (ROOTS.containsKey(owner)) return true;
        return false;
    }

    static void apply(ClassNode node, boolean slabs) {
        int count = rewrite(node, slabs);
        if (!slabs && count != 0) {
            CLASSES.increment();
            CALLS.add(count);
        }
    }

    static int rewrite(ClassNode node, boolean slabs) {
        var pending = new ArrayDeque<MethodNode>();
        var local = new HashMap<String, MethodNode>();
        var roots = new HashSet<String>();
        if (node.superName != null) roots.add(ROOTS.get(node.superName));
        for (String iface : node.interfaces) roots.add(ROOTS.get(iface));
        for (var method : node.methods) {
            if ((method.access & (ACC_ABSTRACT | ACC_NATIVE)) != 0) continue;
            if (slabs ? SLABS.contains(method.name) : (method.access & ACC_STATIC) == 0 && roots.contains(method.name + method.desc))
                pending.add(method);
            if ((method.access & ACC_PRIVATE) != 0) local.put(method.name + method.desc, method);
        }
        int count = 0;
        var seen = new HashSet<MethodNode>();
        while (!pending.isEmpty()) {
            var method = pending.removeFirst();
            if (!seen.add(method)) continue;
            for (var insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                if (!(insn instanceof MethodInsnNode call)) continue;
                if (!slabs && node.name.equals(call.owner)) {
                    var child = local.get(call.name + call.desc);
                    if (child != null && !child.name.startsWith("<")) pending.add(child);
                }
                if (replace(method, call, slabs)) count++;
            }
        }
        return count;
    }

    private static boolean replace(MethodNode method, MethodInsnNode call, boolean slabs) {
        String dest = null, desc = null;
        if (call.getOpcode() == INVOKESTATIC && !slabs && call.owner.equals(LEVEL + "block/Block")
                && call.name.equals("isShapeFullBlock") && call.desc.equals("(L" + SHAPE + ";)Z")) {
            dest = "full";
            desc = call.desc;
        } else if (call.getOpcode() == INVOKEINTERFACE || call.getOpcode() == INVOKEVIRTUAL) {
            if (STATE.equals(call.owner)) {
                if (call.name.equals("getCollisionShape") && call.desc.equals(COLLISION + "L" + SHAPE + ";")
                        && call.getNext() instanceof MethodInsnNode next && next.getOpcode() == INVOKEVIRTUAL
                        && next.owner.equals(SHAPE) && next.name.equals("isEmpty") && next.desc.equals("()Z")) {
                    method.instructions.remove(next);
                    dest = "empty";
                } else if (call.name.equals("isCollisionShapeFullBlock") && call.desc.equals(COLLISION + "Z")) dest = "full";
                desc = "(L" + STATE + ";" + GETTER + POS + ")Z";
            } else if (!slabs && VIEWS.contains(call.owner)) {
                if (call.name.equals("getBlockState") && call.desc.equals("(" + POS + ")L" + STATE + ";")) dest = "block";
                if (call.name.equals("getFluidState") && call.desc.equals("(" + POS + ")L" + LEVEL + "material/FluidState;")) dest = "fluid";
                desc = "(" + GETTER + call.desc.substring(1);
                if (!call.owner.equals(LEVEL + "BlockGetter") && call.name.equals("getBiome")
                        && call.desc.equals("(" + POS + ")Lnet/minecraft/core/Holder;")) {
                    dest = "biome";
                    desc = "(L" + LEVEL + "biome/BiomeResolver;" + call.desc.substring(1);
                }
            } else if (!slabs && call.owner.equals(SHAPE) && call.name.equals("isEmpty") && call.desc.equals("()Z")) {
                dest = "empty";
                desc = "(L" + SHAPE + ";)Z";
            } else if (!slabs && (GENERATOR.equals(call.owner) || call.owner.equals(GEN + "NoiseBasedChunkGenerator")) && HEIGHT.equals(call.desc)) {
                if (call.name.equals("getFirstFreeHeight")) dest = "free";
                if (call.name.equals("getFirstOccupiedHeight")) dest = "occupied";
                desc = "(L" + GENERATOR + ";" + HEIGHT.substring(1);
            }
        }
        if (dest == null) return false;
        call.setOpcode(INVOKESTATIC);
        call.owner = ROUTES;
        call.name = dest;
        call.desc = desc;
        call.itf = false;
        return true;
    }
}
