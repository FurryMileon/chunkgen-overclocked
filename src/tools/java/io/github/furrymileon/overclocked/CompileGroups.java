package io.github.furrymileon.overclocked;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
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
