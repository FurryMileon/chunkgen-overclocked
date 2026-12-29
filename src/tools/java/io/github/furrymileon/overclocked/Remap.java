package io.github.furrymileon.overclocked;

import net.fabricmc.mappingio.MappingReader;
import net.fabricmc.mappingio.MappingWriter;
import net.fabricmc.mappingio.adapter.MappingNsCompleter;
import net.fabricmc.mappingio.format.MappingFormat;
import net.fabricmc.mappingio.tree.MemoryMappingTree;
import net.fabricmc.tinyremapper.OutputConsumerPath;
import net.fabricmc.tinyremapper.TinyRemapper;
import net.fabricmc.tinyremapper.TinyUtils;
import net.fabricmc.tinyremapper.extension.mixin.MixinExtension;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.zip.ZipFile;

public final class Remap {
    public static void main(String[] args) throws IOException {
        Path dir = Path.of(args[0]);
        Files.createDirectories(dir);
        Path tiny = dir.resolve("joined.tiny");
        Path named = dir.resolve("named.jar");
        boolean preparing = args.length > 2;
        if (preparing) {
            var tree = new MemoryMappingTree();
            read(tree, args[1]);
            read(tree, args[2]);
            var completed = new MemoryMappingTree();
            tree.accept(new MappingNsCompleter(completed, Map.of("named", "intermediary"), true));
            completed.propagateOuterClassNames("intermediary", java.util.List.of("named"), false);
            try (var writer = MappingWriter.create(tiny, MappingFormat.TINY_2_FILE)) {
                completed.accept(writer);
            }
        }
        String src = preparing ? "official" : "named";
        String dst = preparing ? "named" : "official";
        var builder = TinyRemapper.newRemapper().threads(4).ignoreConflicts(true)
                .withMappings(TinyUtils.createTinyMappingProvider(tiny, src, dst));
        if (!preparing) builder.extension(new MixinExtension());
        var remapper = builder.build();
        Path target = preparing ? named : dir.resolveSibling("patches.jar");
        Files.deleteIfExists(target);
        try (var output = new OutputConsumerPath.Builder(target).build()) {
            if (preparing) {
                for (int i = 3; i < args.length; i++) remapper.readInputsAsync(Path.of(args[i]));
            } else {
                remapper.readClassPathAsync(named);
                remapper.readInputsAsync(Path.of(args[1]));
            }
            remapper.apply(output);
        } finally {
            remapper.finish();
        }
    }

    private static void read(MemoryMappingTree tree, String path) throws IOException {
        try (var jar = new ZipFile(path); var reader = new InputStreamReader(
                jar.getInputStream(jar.getEntry("mappings/mappings.tiny")), StandardCharsets.UTF_8)) {
            MappingReader.read(reader, tree);
        }
    }
}
