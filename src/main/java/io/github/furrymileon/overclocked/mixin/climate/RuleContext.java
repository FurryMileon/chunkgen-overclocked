package io.github.furrymileon.overclocked.mixin.climate;

import net.minecraft.world.level.levelgen.material.MaterialRuleContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.gen.Accessor;

@Pseudo
@Mixin(targets = "terrablender.worldgen.surface.MaterialRuleCompiler", remap = false)
public interface RuleContext {
    @Accessor("context") MaterialRuleContext overclocked$context();
}
