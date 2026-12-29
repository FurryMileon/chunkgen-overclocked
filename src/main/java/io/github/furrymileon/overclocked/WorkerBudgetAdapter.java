package io.github.furrymileon.overclocked;

import com.electronwill.nightconfig.core.Config;
import net.fabricmc.loader.api.LanguageAdapter;
import net.fabricmc.loader.api.LanguageAdapterException;
import net.fabricmc.loader.api.ModContainer;

public final class WorkerBudgetAdapter implements LanguageAdapter {
    private static final String PROPERTY = C2meSettings.OVERRIDE + C2meSettings.WORKERS;
    private static String injected;

    public WorkerBudgetAdapter() {
        if (!Overclocked.enableWorkers()) return;
        var runtime = Runtime.getRuntime();
        double memory = (runtime.maxMemory() / 0x1.0p30 - 0.5) * 3;
        injected = Long.toString(Math.max(1L, (long) Math.min(runtime.availableProcessors() * 0.875, memory)));
        System.setProperty(PROPERTY, injected);
    }

    static boolean active() {
        return injected != null;
    }

    static void restoreDefault() {
        if (!active() || !injected.equals(System.getProperty(PROPERTY))) return;
        try {
            Class.forName("com.ishland.c2me.base.ModuleEntryPoint");
            var field = Class.forName("com.ishland.c2me.base.common.config.ConfigSystem").getDeclaredField("CONFIG");
            field.setAccessible(true);
            Config config = (Config) field.get(null);
            if (injected.equals(String.valueOf((Object) config.get(C2meSettings.WORKERS)))) {
                config.set(C2meSettings.WORKERS, "default");
            }
        } catch (ReflectiveOperationException | LinkageError e) {
            Suspensions.record("c2me.workers", "cannot restore the C2ME default worker setting: " + e);
            Suspensions.flush();
        } finally {
            System.clearProperty(PROPERTY);
        }
    }

    @Override public <T> T create(ModContainer mod, String value, Class<T> type) throws LanguageAdapterException {
        return LanguageAdapter.getDefault().create(mod, value, type);
    }
}
