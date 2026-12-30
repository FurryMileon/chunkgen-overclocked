package io.github.furrymileon.overclocked;

import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.Map;

public final class Suspensions {
    private static final String ID = "chunkgen_overclocked";
    private static final ThreadLocal<String> REASON = new ThreadLocal<>();
    private static final Map<String, Registry.Status> failures = new LinkedHashMap<>();
    private static final Map<String, java.util.Set<String>> hooks = new LinkedHashMap<>();
    private static volatile int pending;

    public static void cause(String detail) {
        REASON.set(detail);
    }

    public static boolean checked(boolean supported, String group) {
        if (!supported) {
            String detail = REASON.get();
            if (detail != null) {
                REASON.remove();
                record(group, detail);
            }
        }
        return supported;
    }

    public static void overwritten(String mixin, String reason) {
        String prefix = "io.github.furrymileon.overclocked.mixin.";
        if (!mixin.startsWith(prefix)) return;
        String name = mixin.substring(prefix.length());
        for (var status : Overclocked.registry().statuses()) {
            if (status.group().mixins().contains(name)) record(status.group().id(), reason);
        }
    }

    public static synchronized void record(String id, String reason) {
        if (failures.containsKey(id)) return;
        for (var status : Overclocked.registry().statuses()) {
            if (status.group().id().equals(id) && status.state() == Registry.State.ON) {
                failures.put(id, new Registry.Status(status.group(), Registry.State.SUSPENDED, reason));
                pending++;
                return;
            }
        }
    }

    static synchronized void queue(Iterable<Registry.Status> statuses) {
        for (var status : statuses) {
            if (status.state() == Registry.State.SUSPENDED && failures.putIfAbsent(status.group().id(), status) == null) pending++;
        }
    }

    public static void preflight() {
        String worldgen = "com.ishland.c2me.opts.worldgen.vanilla.common.";
        check("c2me.beard", worldgen + "structure_weight_sampler.OverclockedStructureSupport");
        check("c2me.terrain", worldgen + "terrain.OverclockedColumnFill");
        check("c2me.snow", worldgen + "snow.OverclockedWarmSurface");
        check("c2me.scheduler", "com.ishland.c2me.rewrites.chunksystem.common.statuses.VanillaWorldGenerationDelegate$OverclockedReuse");
        flush();
    }

    private static void check(String group, String name) {
        if (!Overclocked.enabled(group)) return;
        try {
            Class.forName(name);
        } catch (ClassNotFoundException | LinkageError e) {
            record(group, "cannot preflight " + name + ": " + e);
        }
    }

    public static synchronized void foreignHook(String group, String mixin) {
        String path = mixin.replace('.', '/') + ".class";
        String name = FabricLoader.getInstance().getAllMods().stream()
                .filter(mod -> mod.findPath(path).isPresent()).findFirst()
                .map(mod -> mod.getMetadata().getName()).orElse(mixin);
        hooks.computeIfAbsent(group, _ -> new java.util.TreeSet<>()).add(name);
    }

    static synchronized String hooks(String group) {
        var mods = hooks.get(group);
        return mods == null ? "" : ", with " + String.join(", ", mods);
    }

    static synchronized Registry.Status status(Registry.Status initial) {
        return failures.getOrDefault(initial.group().id(), initial);
    }

    public static void flush() {
        if (pending == 0) return;
        synchronized (Suspensions.class) {
            if (pending == 0) return;
            var all = java.util.List.copyOf(failures.values());
            report(all.subList(all.size() - pending, all.size()));
            pending = 0;
        }
    }

    private static String version(String mod) {
        return FabricLoader.getInstance().getModContainer(mod)
                .map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("absent");
    }

    private static void report(Iterable<Registry.Status> statuses) {
        StringBuilder report = new StringBuilder();
        for (var status : statuses) {
            if (status.state() != Registry.State.SUSPENDED) continue;
            var group = status.group();
            report.append("\n  ").append(group.id()).append(" (").append(group.mod()).append("): ")
                    .append(status.reason()).append(". Cost: ")
                    .append(group.cost() == null ? "not isolated" : group.cost());
        }
        if (report.isEmpty()) return;
        var metadata = FabricLoader.getInstance().getModContainer(ID).orElseThrow().getMetadata();
        String line = "================================================================";
        LoggerFactory.getLogger("Chunkgen Overclocked").warn("\n\n{}\nChunkgen Overclocked {} — optimizations suspended:{}\n" +
                        "Пожалуйста, сообщите об этом разработчику / Please report this to the developer\n" +
                        "{}\nMinecraft {} | C2ME {} | ScalableLux {} | Chunkgen Overclocked {}\n{}",
                line, version(ID), report, metadata.getContact().get("issues").orElseThrow(), version("minecraft"),
                version("c2me"), version("scalablelux"), version(ID), line);
    }
}
