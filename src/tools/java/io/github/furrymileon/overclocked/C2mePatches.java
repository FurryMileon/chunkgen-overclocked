package io.github.furrymileon.overclocked;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.ClassNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.JarFile;

import static org.objectweb.asm.Opcodes.*;

final class C2mePatches {
    private static final String C2ME = "com/ishland/c2me/";
    private static final String MIXINS = "io/github/furrymileon/overclocked/mixin/";
    private static final String MIXIN = "Lorg/spongepowered/asm/mixin/Mixin;";
    private static final String GENERAL = "opts/worldgen/general/mixin/";
    private static final String VANILLA = "opts/worldgen/vanilla/mixin/";
    private static final String ACCESS = GENERAL + "region/BlockPaletteAccess";
    private static final String OFFSET = VANILLA + "snow/OffsetPredicateAccess";

    private final Map<String, byte[]> sources = new TreeMap<>();
    private final Map<String, byte[]> official = new TreeMap<>();
    private final Map<String, Group> groups = new TreeMap<>();
    private final Path output;

    private static final class Group {
        final String id;
        final Set<String> mixins = new TreeSet<>();
        final Set<String> cancel = new TreeSet<>();
        final Set<String> targets = new TreeSet<>();
        final Set<String> startup = new TreeSet<>();

        Group(String id) { this.id = id; }

        void cancel(String name) {
            cancel.add(name.replace('/', '.'));
            targets.add(name.replace('/', '.'));
        }

        JsonObject json() {
            var group = new JsonObject();
            group.addProperty("id", "c2me." + id);
            group.addProperty("mod", "c2me");
            group.addProperty("version", "0.4.2-alpha.0.175+26.4.1");
            group.addProperty("marker", "com.ishland.c2me.base.common.util.WorldgenMixins");
            group.addProperty("cost", cost(id));
            group.add("mixins", array(mixins));
            group.add("cancel", array(cancel));
            group.add("targets", array(targets));
            group.add("startup", array(startup));
            return group;
        }

        private static JsonArray array(Set<String> items) {
            JsonArray array = new JsonArray();
            items.forEach(array::add);
            return array;
        }
    }

    private static String cost(String id) {
        return switch (id) {
            case "surface" -> "about 15% in the original short-run ablation";
            case "sculk" -> "about 7% on the original route; depends on biome";
            case "climate" -> "about 5% in the original ablation";
            case "region" -> "about 4% in the original ablation";
            case "fiddle", "cave" -> "about 3% for biome jitter and cave sampling together";
            case "aquifer", "veins", "beard" -> "about 2.5% for aquifers, veins and structures together";
            case "scheduler" -> "at least one extra scheduling pass per transition; early FlowSched result ~1.6%";
            case "native", "lattice", "density", "shifts" -> "more scalar noise work; depends on CPU";
            case "dfc" -> "interpreted density chains and repeated volume sampling";
            case "lighting", "light-thread", "light-hooks" -> "serialized light updates can limit high worker counts";
            case "storage", "palette" -> "more encoding and compression work on saves";
            case "terrain" -> "per-block section updates instead of column writes";
            case "ore" -> "extra block tests; stone spans saved ~37 us per chunk";
            case "placement" -> "extra feature placement work; early chain result ~2%";
            case "featureloops" -> "repeat section lookups while scanning layers and testing blocks";
            case "regionnoise" -> "sample the same horizontal noise again for every biome height";
            case "templaterules" -> "test every processor against every template block";
            default -> "minor or route-dependent; no isolated steady-state measurement";
        };
    }

    private static String groupOf(String name) {
        if (name.startsWith("com/ishland/flowsched/")) return "scheduler";
        String source = name.substring(C2ME.length());
        if (source.startsWith(GENERAL) || source.startsWith(VANILLA)) {
            String path = source.substring(source.indexOf("/mixin/") + 7);
            return switch (path.split("/")[0]) {
                case "border", "shift", "cave" -> "shifts";
                case "modheights" -> "mod-calls";
                case "ridges", "columns", "density" -> "density";
                case "aquifer", "column" -> "aquifer";
                case "structure_weight_sampler" -> "beard";
                case "random_instances" -> "surface";
                case "fluid" -> "terrain";
                default -> path.split("/")[0];
            };
        }
        if (source.startsWith("rewrites/chunksystem/mixin/scalablelux/")) return "light-hooks";
        if (source.startsWith("rewrites/chunksystem/") || source.startsWith("base/common/scheduler/")
                || source.startsWith("base/common/util/RxJavaUtils")) return "scheduler";
        if (source.startsWith("rewrites/chunkio/") || source.endsWith("/INbtList")) return "storage";
        if (source.startsWith("threading/lighting/mixin/vanilla_engine/")) return "lighting";
        if (source.startsWith("threading/lighting/")) return "light-thread";
        if (source.startsWith("opts/natives_math/")) return "native";
        if (source.startsWith("opts/dfc/")) return "dfc";
        if (source.startsWith("opts/math/")) return "lattice";
        if (source.startsWith("opts/chunkio/")) return "autosave";
        if (source.startsWith("base/mixin/density/")) return "density";
        if (source.startsWith("opts/allocs/") || source.endsWith("/IChunkNoiseSampler")) return "buffers";
        if (source.startsWith("notickvd/")) return "view-distance";
        if (source.startsWith("fixes/")) return "structures";
        if (source.endsWith("/SimplifiedAtomicSimpleRandom")) return "carver";
        throw new IllegalArgumentException("Ungrouped patch: " + name);
    }

    C2mePatches(Path jar, Path output) throws IOException {
        this.output = output;
        try (var files = new JarFile(jar.toFile())) {
            for (var entry : files.stream().filter(e -> e.getName().endsWith(".class")).toList()) {
                String name = entry.getName().substring(0, entry.getName().length() - 6);
                try (var in = files.getInputStream(entry)) { sources.put(name, in.readAllBytes()); }
                try (var in = getClass().getResourceAsStream("/" + entry.getName())) {
                    if (in != null) official.put(name, in.readAllBytes());
                }
            }
        }
    }

    private final Remapper relocation = new Remapper(ASM9) {
        @Override public String map(String name) {
            if (!sources.containsKey(name)) return name;
            if (name.contains("/mixin/")) return MIXINS + "c2me/" + name.substring(C2ME.length());
            if (ordinary(name)) return name;
            int start = name.lastIndexOf('/') + 1;
            int inner = name.indexOf('$', start);
            if (inner >= 0 && ordinary(name.substring(0, inner))) start = inner + 1;
            return name.substring(0, start) + "Overclocked" + name.substring(start);
        }
    };

    private boolean ordinary(String name) {
        return official.containsKey(name) && !name.startsWith(C2ME + "opts/natives_math/common/") && !name.contains("/mixin/");
    }

    void emit(JsonArray declarations) throws IOException {
        for (var source : sources.entrySet()) {
            String name = source.getKey();
            ClassNode node = new ClassNode();
            new ClassReader(source.getValue()).accept(new ClassRemapper(node, relocation), 0);
            attributeChecks(name, node);
            if (ordinary(name)) {
                emitDelta(name, node);
            } else {
                if (name.contains("/mixin/")) {
                    String group = groupOf(name);
                    addMixin(group, name, node);
                    if (official.containsKey(name) && !name.startsWith(C2ME + "base/mixin/access/")
                            && !name.equals(C2ME + "rewrites/chunksystem/mixin/MixinServerChunkManager")
                            && !name.endsWith("/scalablelux/MixinChunkSystemHooks")) {
                        groups.get(group).cancel(name);
                    }
                }
                write(node, node.name + ".class");
            }
        }
        for (String id : List.of("fiddle", "surface", "terrain", "snow", "palette", "ore", "disk", "dungeon", "sculk", "geode", "lichen", "placement")) {
            share(id, ACCESS);
        }
        share("disk", OFFSET);
        cancel("lattice", "opts/math/mixin/", "MixinPerlinNoiseSampler", "MixinLegacyPerlinNoiseSampler");
        cancel("native", "opts/natives_math/mixin/", "MixinPerlinNoiseSampler", "MixinLegacyPerlinNoiseSampler");
        for (String id : List.of("native", "shifts")) {
            cancel(id, "opts/natives_math/mixin/", "MixinCompositeNoiseSamplerBuilder", "MixinCompositeNoiseSamplerMultiPerlin",
                    "MixinCompositeNoiseSamplerMultiLegacyPerlin", "MixinNoiseDensityFunctionXyzShiftedSampler",
                    "MixinNoiseDensityFunctionXzShiftedSampler");
        }
        cancel("beard", VANILLA + "structure_weight_sampler/", "MixinStructureWeightSampler");
        groups.get("dfc").targets.addAll(List.of(
                "com.ishland.c2me.opts.dfc.common.gen.jvm.BytecodeGen",
                "com.ishland.c2me.opts.dfc.common.gen.jvm.BytecodeGen$Unit",
                "com.ishland.c2me.opts.dfc.common.gen.jvm.CompiledSampler",
                "com.ishland.c2me.opts.dfc.common.gen.jvm.support.SplineSupport",
                "com.ishland.c2me.opts.dfc.common.gen.jvm.emitters.BinaryNodeBytecodeEmitters$MulEmitter"));
        groups.get("native").targets.add("com.ishland.c2me.opts.natives_math.common.BindingsTemplate");
        groups.get("mod-calls").mixins.add("ColumnScope");
        groups.get("mod-calls").targets.addAll(List.of("net.minecraft.world.level.chunk.ChunkGenerator",
                "net.minecraft.server.level.WorldGenRegion", "net.minecraft.world.level.LevelReader",
                "net.minecraft.world.level.biome.BiomeResolver"));
        groups.values().forEach(g -> declarations.add(g.json()));
    }

    private void attributeChecks(String name, ClassNode node) {
        if (name.endsWith("/WorldgenMixins")) return;
        String group = null;
        boolean startup = false;
        for (var method : node.methods) {
            boolean changed = false;
            for (var insn : method.instructions) {
                if (!(insn instanceof MethodInsnNode call) || !call.owner.endsWith("/OverclockedWorldgenMixins")
                        || !(call.name.startsWith("unmodified") || call.name.equals("onlyWrapped")
                        || call.name.equals("withForeignHooks"))) continue;
                if (group == null) {
                    String origin = name.replace("/common/", "/mixin/");
                    group = name.contains("/opts/worldgen/") ? groupOf(origin) : groupOf(name);
                    if (origin.contains("/region/") && (origin.contains("Palette") || origin.contains("Tick") || origin.contains("Nbt"))) {
                        group = "palette";
                    }
                    if (name.startsWith(C2ME + "threading/lighting/")) group = "lighting";
                }
                if (!call.name.equals("withForeignHooks")) {
                    method.instructions.insertBefore(call, new LdcInsnNode("c2me." + group));
                    call.desc = call.desc.replace(")Z", "Ljava/lang/String;)Z");
                }
                changed = true;
            }
            if (changed) {
                method.maxStack++;
                startup |= method.name.equals("<clinit>");
            }
        }
        if (startup) {
            var types = groups.computeIfAbsent(group, Group::new).startup;
            if (name.contains("/mixin/")) addTargets(node, types);
            else types.add(node.name.replace('/', '.'));
        }
    }

    private void cancel(String group, String prefix, String... names) {
        for (String name : names) groups.get(group).cancel(C2ME + prefix + name);
    }

    private void share(String group, String path) {
        var node = new ClassNode();
        String name = C2ME + path;
        new ClassReader(sources.get(name)).accept(node, ClassReader.SKIP_CODE);
        addMixin(group, name, node);
    }

    private void addMixin(String id, String name, ClassNode node) {
        var group = groups.computeIfAbsent(id, Group::new);
        group.mixins.add(relocation.map(name).substring(MIXINS.length()).replace('/', '.'));
        addTargets(node, group.targets);
    }

    private static void addTargets(ClassNode node, Set<String> targets) {
        var annotation = node.invisibleAnnotations.stream().filter(a -> MIXIN.equals(a.desc)).findFirst().orElseThrow();
        for (int i = 0; i < annotation.values.size(); i += 2) {
            if (!Set.of("value", "targets").contains(annotation.values.get(i))) continue;
            for (var value : (List<?>) annotation.values.get(i + 1)) {
                String owner = value instanceof Type type ? type.getClassName() : value.toString().replace('/', '.');
                targets.add(owner);
            }
        }
    }

    private void emitDelta(String name, ClassNode node) throws IOException {
        byte[] original = official.get(name);
        var old = new ClassNode();
        new ClassReader(original).accept(old, 0);
        if (!node.superName.equals(old.superName)) throw new IllegalArgumentException("Changed superclass: " + name);
        node.interfaces.removeAll(old.interfaces);
        if (node.nestMembers != null && old.nestMembers != null) node.nestMembers.removeAll(old.nestMembers);
        node.innerClasses.removeIf(i -> old.innerClasses.stream().anyMatch(o -> o.name.equals(i.name)));
        node.fields.removeIf(f -> old.fields.stream().anyMatch(o -> o.name.equals(f.name) && o.desc.equals(f.desc)
                && o.access == f.access && Objects.equals(o.value, f.value)));
        ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        byte[] patched = writer.toByteArray();
        var before = Fingerprint.methods(original);
        var after = Fingerprint.methods(patched);
        node.methods.removeIf(m -> {
            String key = m.name + m.desc;
            return after.get(key).equals(before.get(key));
        });
        if (node.fields.isEmpty() && node.methods.isEmpty() && node.interfaces.isEmpty()
                && (node.nestMembers == null || node.nestMembers.isEmpty())) return;
        write(node, "overclocked/" + name + ".members");
        String trigger = "members/" + name.replace('$', '_');
        ClassNode mixin = new ClassNode();
        mixin.visit(V25, ACC_ABSTRACT | (node.access & ACC_INTERFACE), MIXINS + trigger, null, "java/lang/Object", null);
        var metadata = mixin.visitAnnotation(MIXIN, false);
        metadata.visit("priority", 2500);
        var targets = metadata.visitArray("value");
        targets.visit(null, Type.getObjectType(name));
        targets.visitEnd();
        metadata.visitEnd();
        mixin.visitEnd();
        write(mixin, mixin.name + ".class");
        Group group = groups.computeIfAbsent(groupOf(name), Group::new);
        group.mixins.add(trigger.replace('/', '.'));
        group.targets.add(name.replace('/', '.'));
    }

    private void write(ClassNode node, String file) throws IOException {
        ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        Path path = output.resolve(file);
        Files.createDirectories(path.getParent());
        Files.write(path, writer.toByteArray());
    }
}
