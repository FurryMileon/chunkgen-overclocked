package io.github.furrymileon.overclocked;

import com.bawnorton.mixinsquared.canceller.MixinCancellerRegistrar;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

public final class Plugin implements IMixinConfigPlugin {
    @Override public void onLoad(String mixinPackage) {
        var cancelled = Overclocked.REGISTRY.cancelled;
        if (!cancelled.isEmpty()) MixinCancellerRegistrar.register((targets, name) -> cancelled.contains(name));
        var mixins = Overclocked.REGISTRY.mixins;
        if (mixins.stream().anyMatch(name -> name.startsWith("c2me.") || name.startsWith("members."))) {
            Members.installObserver();
        }
    }

    @Override public List<String> getMixins() {
        return Overclocked.REGISTRY.mixins.stream()
                .filter(name -> !name.contains(".sync_entities.") || PatchOptions.syncEntityManager).toList();
    }
    @Override public boolean shouldApplyMixin(String target, String mixin) { return true; }
    @Override public String getRefMapperConfig() { return null; }
    @Override public void acceptTargets(Set<String> mine, Set<String> others) {}
    @Override public void preApply(String target, ClassNode node, String mixin, IMixinInfo info) {
        if (mixin.startsWith("io.github.furrymileon.overclocked.mixin.members.")) Members.apply(node);
    }
    @Override public void postApply(String target, ClassNode node, String mixin, IMixinInfo info) {}
}
