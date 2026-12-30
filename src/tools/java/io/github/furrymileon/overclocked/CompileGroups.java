package io.github.furrymileon.overclocked;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.util.Annotations;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarFile;

public final class CompileGroups {
    public static void main(String[] args) throws IOException {
        Path input = Path.of(args[0]);
        Path output = Path.of(args[1]);
        Gson gson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
        JsonArray declarations = new JsonArray();
        new C2mePatches(Path.of(args[2]), output).emit(declarations);
        if (Files.exists(input)) {
            try (var paths = Files.list(input)) {
                for (var path : paths.sorted().toList()) {
                    if (!path.toString().endsWith(".json")) continue;
                    for (var group : gson.fromJson(Files.readString(path), JsonObject[].class)) {
                        declarations.add(group);
                    }
                }
            }
        }
        Set<String> ids = new HashSet<>();
        try (var server = new JarFile(args[3]); var client = new JarFile(args[4])) {
            for (var declaration : declarations) {
                var group = declaration.getAsJsonObject();
                String id = group.get("id").getAsString();
                if (!ids.add(id)) throw new IllegalArgumentException("Duplicate group " + id);
                var targets = new TreeSet<String>();
                for (var mixin : group.getAsJsonArray("mixins")) {
                    addMixinTargets(output, mixin.getAsString(), targets);
                }
                group.add("mixinTargets", gson.toJsonTree(targets));
                if (!group.has("startup")) group.add("startup", new JsonArray());
                if (group.has("hashes")) {
                    var reviewed = group.getAsJsonObject("hashes");
                    if (group.has("targets") || reviewed.isEmpty() || reviewed.entrySet().stream()
                            .anyMatch(e -> !e.getValue().getAsString().matches("[0-9a-f]{64}"))) {
                        throw new IllegalArgumentException(id + ": invalid reviewed bytecode hashes");
                    }
                    continue;
                }
                JsonObject hashes = new JsonObject();
                for (var entry : group.remove("targets").getAsJsonArray()) {
                    String target = entry.getAsString();
                    String name = Fingerprint.owner(target).replace('.', '/') + ".class";
                    String hash;
                    if (name.startsWith("net/minecraft/")) {
                        String a = fingerprint(server, name, target);
                        String b = fingerprint(client, name, target);
                        hash = a.equals(b) ? a : a + "," + b;
                    } else {
                        try (var in = CompileGroups.class.getResourceAsStream("/" + name)) {
                            if (in == null) throw new IllegalArgumentException(id + ": missing class " + name);
                            byte[] bytes = in.readAllBytes();
                            hash = Fingerprint.digest(bytes, target);
                            if (target.indexOf('#') < 0) {
                                Path methods = output.resolve("overclocked/checks/" + name + ".json");
                                Files.createDirectories(methods.getParent());
                                Files.writeString(methods, gson.toJson(Fingerprint.methods(bytes)));
                            }
                        }
                    }
                    if (hash == null) throw new IllegalArgumentException(id + ": unknown target " + target);
                    hashes.addProperty(target, hash);
                }
                if (hashes.size() == 0) throw new IllegalArgumentException(id + ": no target methods");
                group.add("hashes", hashes);
            }
        }
        Files.writeString(output.resolve("overclocked-groups.json"), gson.toJson(declarations));
    }

    private static void addMixinTargets(Path output, String mixin, Set<String> targets) throws IOException {
        String path = "io/github/furrymileon/overclocked/mixin/" + mixin.replace('.', '/') + ".class";
        Path generated = output.resolve(path);
        var node = new ClassNode();
        try (var bytes = Files.exists(generated) ? Files.newInputStream(generated)
                : CompileGroups.class.getResourceAsStream("/" + path)) {
            if (bytes == null) throw new IOException("Missing mixin " + mixin);
            new ClassReader(bytes).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        }
        var annotation = Annotations.getInvisible(node, Mixin.class);
        if (annotation == null) throw new IllegalArgumentException("Not a mixin: " + mixin);
        List<Type> classes = Annotations.getValue(annotation, "value", true);
        for (var type : classes) targets.add(type.getClassName());
        List<String> names = Annotations.getValue(annotation, "targets", true);
        for (String name : names) targets.add(name.replace('/', '.'));
    }

    private static String fingerprint(JarFile game, String name, String target) throws IOException {
        var entry = game.getEntry(name);
        if (entry == null) throw new IllegalArgumentException("Missing target " + name + " in " + game.getName());
        try (var input = game.getInputStream(entry)) {
            var hash = Fingerprint.digest(input.readAllBytes(), target);
            if (hash == null) throw new IllegalArgumentException("Unknown method: " + target);
            return hash;
        }
    }
}
