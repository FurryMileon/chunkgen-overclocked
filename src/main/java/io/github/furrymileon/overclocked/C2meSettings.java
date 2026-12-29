package io.github.furrymileon.overclocked;

import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.core.io.ParsingException;
import com.electronwill.nightconfig.toml.TomlParser;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;

public final class C2meSettings {
    static final String OVERRIDE = "c2me.base.config.override.";
    static final String WORKERS = "globalExecutorParallelism";
    private static final String EXPRESSION = "defaultGlobalExecutorParallelismExpression";
    private static final String NATIVE = "vanillaWorldGenOptimizations.nativeAcceleration.";
    private static final Settings SETTINGS = read();

    private record Settings(Config config, String error) {
        String option(String key) {
            if (error != null) throw new IllegalArgumentException(error);
            return String.valueOf(config.getOrElse(key, (Object) "default"));
        }
    }

    private static Settings read() {
        var path = FabricLoader.getInstance().getConfigDir().resolve("c2me.toml");
        if (!Files.exists(path)) return new Settings(Config.inMemory(), null);
        try (var reader = Files.newBufferedReader(path)) {
            return new Settings(new TomlParser().parse(reader), null);
        } catch (IOException | ParsingException e) {
            return new Settings(null, "cannot read c2me.toml: " + e.getMessage());
        }
    }

    private static String option(String key) {
        String override = System.getProperty(OVERRIDE + key);
        return override == null ? SETTINGS.option(key) : override;
    }

    public static boolean compileAllDimensions() {
        return "true".equalsIgnoreCase(option("vanillaWorldGenOptimizations.useDensityFunctionCompiler"));
    }

    public static boolean allowWideVectors() {
        return !"false".equalsIgnoreCase(option(NATIVE + "allowAVX512"));
    }

    static String disabled(String group) {
        var loader = FabricLoader.getInstance();
        return switch (group) {
            case "c2me.workers" -> {
                if (!loader.isModLoaded("scalablelux") || loader.getEnvironmentType() != EnvType.SERVER)
                    yield "requires a dedicated server with ScalableLux";
                if (!WorkerBudgetAdapter.active() && (System.getProperty(OVERRIDE + WORKERS) != null ||
                        System.getProperty(OVERRIDE + EXPRESSION) != null ||
                        !SETTINGS.option(WORKERS).equals("default") || !SETTINGS.option(EXPRESSION).equals("default")))
                    yield "custom C2ME worker budget";
                yield null;
            }
            case "c2me.dfc" -> option("vanillaWorldGenOptimizations.useDensityFunctionCompiler").equals("false")
                    ? "density compilation disabled in C2ME" : null;
            case "c2me.native" -> {
                if (option(NATIVE + "enabled").equals("false")) yield "native acceleration disabled in C2ME";
                if (!nativeAvailable()) yield "native acceleration unavailable";
                yield null;
            }
            case "c2me.aquifer" -> loader.isModLoaded("cavetweaks") || option("vanillaWorldGenOptimizations.optimizeAquifer").equals("false")
                    ? "aquifer optimization disabled in C2ME" : null;
            case "c2me.beard" -> option("vanillaWorldGenOptimizations.optimizeStructureWeightSampler").equals("false")
                    ? "structure weights disabled in C2ME" : null;
            case "c2me.lighting" -> loader.isModLoaded("scalablelux") || loader.isModLoaded("starlight") || loader.isModLoaded("lightbench")
                    ? "light engine replaced" : null;
            case "c2me.light-thread" -> loader.isModLoaded("lightbench") ? "light engine replaced" : null;
            case "c2me.storage" -> option("ioSystem.replaceImpl").equals("false") ? "C2ME storage disabled" : null;
            case "c2me.view-distance" -> Boolean.getBoolean("com.ishland.c2me.notickvd.disable") ? "NoTickVD disabled" : null;
            default -> null;
        };
    }

    private static boolean nativeAvailable() {
        try {
            var enabled = Class.forName("com.ishland.c2me.opts.natives_math.ModuleEntryPoint").getDeclaredField("enabled");
            enabled.setAccessible(true);
            if (!enabled.getBoolean(null)) return false;
            return Class.forName("com.ishland.c2me.opts.natives_math.common.OverclockedNativeLoader")
                    .getField("lookup").get(null) != null;
        } catch (ReflectiveOperationException e) {
            throw new IllegalArgumentException("cannot check native availability", e);
        }
    }
}
