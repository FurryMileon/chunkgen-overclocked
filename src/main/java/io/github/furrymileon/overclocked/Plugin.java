package io.github.furrymileon.overclocked;

import com.bawnorton.mixinsquared.canceller.MixinCancellerRegistrar;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.service.MixinService;

import java.util.List;
import java.util.Set;

public final class Plugin implements IMixinConfigPlugin {
    @Override public void onLoad(String mixinPackage) {
        var cancelled = Overclocked.registry().cancelled;
        if (!cancelled.isEmpty()) MixinCancellerRegistrar.register((targets, name) -> cancelled.contains(name));
        var mixins = Overclocked.registry().mixins;
        if (mixins.stream().anyMatch(name -> name.startsWith("c2me.") || name.startsWith("members."))) {
            Members.installObserver();
        }
    }

    @Override public List<String> getMixins() {
        WorkerBudgetAdapter.restoreDefault();
        suspendLoadedTargets();
        var result = new java.util.ArrayList<String>();
        for (String name : Overclocked.registry().mixins) {
            if (!name.contains(".sync_entities.") || PatchOptions.syncEntityManager) result.add(name);
        }
        if (Overclocked.enabled("c2me.mod-calls")) {
            if (ModCalls.install()) result.add(ModCalls.MARKER);
            else result.remove("ColumnScope");
        }
        return result;
    }
    private static void suspendLoadedTargets() {
        var tracker = MixinService.getService().getClassTracker();
        if (tracker != null) Suspensions.queue(Overclocked.registry().suspendLoaded(tracker::isClassLoaded));
    }

    @Override public boolean shouldApplyMixin(String target, String mixin) { return true; }
    @Override public String getRefMapperConfig() { return null; }
    private Set<String> shared = Set.of();
    @Override public void acceptTargets(Set<String> mine, Set<String> others) {
        var overlap = new java.util.HashSet<>(mine);
        overlap.retainAll(others);
        shared = overlap;
    }
    @Override public void preApply(String target, ClassNode node, String mixin, IMixinInfo info) {
        if (mixin.startsWith("io.github.furrymileon.overclocked.mixin.members.")) Members.apply(node);
        if (mixin.endsWith(".SlabCalls")) ModCalls.apply(node, true);
        if (mixin.endsWith("." + ModCalls.MARKER) && !shared.contains(target)) ModCalls.apply(node, false);
    }
    @Override public void postApply(String target, ClassNode node, String mixin, IMixinInfo info) {}
}
