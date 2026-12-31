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
import java.util.HashSet;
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

    public static boolean reviewedClass(String name, String digest) {
        try (var stream = Overclocked.class.getResourceAsStream("/" + name.replace('.', '/') + ".class")) {
            return stream != null && digest.equals(Fingerprint.digest(stream.readAllBytes(), name));
        } catch (IOException unavailable) {
            return false;
        }
    }

    public static boolean gpuCheck() {
        return registry().gpuCheck;
    }

    public static boolean gpuWithPlayers() {
        return registry().enabled("gpu.chunky-players");
    }

    public static String gpuMode() {
        return registry().gpuMode.description;
    }

    public static boolean gpuPlayersRequested() {
        return registry().gpuMode == Registry.GpuMode.WITH_PLAYERS;
    }

    public static int gpuVendor() {
        return registry().gpuVendor;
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
        var reported = new HashSet<String>();
        for (var status : registry.statuses()) {
            String mod = status.group().mod();
            String reason = status.reason();
            if (status.state() == Registry.State.OFF && Registry.optionalExternal(mod)
                    && reason != null && reason.startsWith(Registry.VERSION_MISMATCH) && reported.add(mod)) {
                LOG.info("Using {} without Overclocked integration: {}", mod, reason);
            }
        }
        Suspensions.queue(registry.statuses());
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
        Properties config;
        try {
            config = readConfig(path, groups);
        } catch (IOException | IllegalArgumentException e) {
            LOG.error("Cannot read or create {}: {}", path, e.getMessage());
            config = new Properties();
            for (var group : groups) config.setProperty(group.id(), "false");
            config.setProperty(Registry.GPU_TERRAIN, "1");
        }
        return startup = new Inputs(groups, installation, config);
    }

    static Properties readConfig(java.nio.file.Path path, Registry.Group[] groups) throws IOException {
        String gpu = """
                gpu.terrain=2
                # 1 = off, CPU only
                # 2 = Chunky uses the graphics card while nobody is online (default)
                # 3 = Chunky also uses it with players online and in singleplayer
                """;
        var config = new Properties();
        if (Files.exists(path)) {
            try (var reader = Files.newBufferedReader(path)) { config.load(reader); }
            if (config.containsKey(Registry.GPU_TERRAIN)) return config;
            Files.writeString(path, "\n\n" + gpu, java.nio.file.StandardOpenOption.APPEND);
        } else {
            StringBuilder defaults = new StringBuilder("# Set a group to true or false. Restart after editing.\n");
            for (var group : groups) {
                if (!group.id().startsWith("gpu.")) {
                    defaults.append(group.id()).append('=').append(group.defaultSwitch()).append('\n');
                }
            }
            Files.createDirectories(path.toAbsolutePath().getParent());
            Files.writeString(path, defaults.append('\n').append(gpu), java.nio.file.StandardOpenOption.CREATE_NEW);
        }
        config.setProperty(Registry.GPU_TERRAIN, "2");
        return config;
    }
}
