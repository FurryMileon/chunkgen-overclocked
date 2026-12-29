package io.github.furrymileon.overclocked;

import com.google.gson.Gson;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

public final class Overclocked {
    private static final Logger LOG = LoggerFactory.getLogger("Chunkgen Overclocked");
    private static final String ID = "chunkgen_overclocked";
    private record Inputs(Registry.Group[] groups, Registry.Installation installation, Properties switches) {}
    private static Inputs startup;

    private static final class Active {
        static final Registry REGISTRY = load();
    }

    static Registry registry() {
        return Active.REGISTRY;
    }

    public static boolean enabled(String id) {
        return registry().enabled(id);
    }

    static boolean enableWorkers() {
        var inputs = inputs();
        for (var group : inputs.groups) {
            if (group.id().equals("c2me.workers")) {
                return Registry.check(group, inputs.installation, inputs.switches).state() == Registry.State.ON;
            }
        }
        return false;
    }

    private static Registry load() {
        var inputs = inputs();
        startup = null;
        var registry = new Registry(inputs.groups, inputs.installation, inputs.switches);
        Suspensions.report(registry.statuses());
        return registry;
    }

    private static Inputs inputs() {
        if (startup != null) return startup;
        FabricLoader loader = FabricLoader.getInstance();
        var installation = new Registry.Installation() {
            private final Map<String, byte[]> cache = new HashMap<>();
            @Override public String version(String mod) {
                return loader.getModContainer(mod).map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse(null);
            }
            @Override public String disabled(String id) {
                return id.startsWith("c2me.") ? C2meSettings.disabled(id) : null;
            }
            @Override public String describe(String name, byte[] bytes) throws IOException {
                if (name.indexOf('#') >= 0) return name;
                String path = "/overclocked/checks/" + name.replace('.', '/') + ".class.json";
                try (var in = Overclocked.class.getResourceAsStream(path)) {
                    if (in == null) return name;
                    var expected = com.google.gson.JsonParser.parseReader(
                            new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
                    var methods = Fingerprint.methods(bytes);
                    for (var item : expected.entrySet()) {
                        if (!item.getValue().getAsString().equals(methods.get(item.getKey()))) {
                            return name + "#" + item.getKey();
                        }
                    }
                    return name;
                }
            }
            @Override public byte[] read(String name) throws IOException {
                if (!cache.containsKey(name)) {
                    try (var in = Overclocked.class.getResourceAsStream("/" + name.replace('.', '/') + ".class")) {
                        cache.put(name, in == null ? null : in.readAllBytes());
                    }
                }
                return cache.get(name);
            }
        };
        Registry.Group[] groups;
        try (var in = Overclocked.class.getResourceAsStream("/overclocked-groups.json")) {
            groups = new Gson().fromJson(new InputStreamReader(in, StandardCharsets.UTF_8), Registry.Group[].class);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        var path = loader.getConfigDir().resolve(ID + ".properties");
        Properties config = new Properties();
        try {
            if (Files.exists(path)) {
                try (var reader = Files.newBufferedReader(path)) { config.load(reader); }
            } else {
                StringBuilder defaults = new StringBuilder("# Set a group to false to turn it off. Restart after editing.\n");
                for (var group : groups) defaults.append(group.id()).append("=true\n");
                Files.createDirectories(path.getParent());
                Files.writeString(path, defaults);
            }
        } catch (IOException | IllegalArgumentException e) {
            LOG.error("Cannot read or create {}: {}", path, e.getMessage());
            for (var group : groups) config.setProperty(group.id(), "false");
        }
        return startup = new Inputs(groups, installation, config);
    }
}
