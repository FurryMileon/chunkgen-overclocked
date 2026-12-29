package io.github.furrymileon.overclocked.mixin.climate;

import com.llamalad7.mixinextras.sugar.Local;
import io.github.furrymileon.overclocked.climate.SequenceCompiler;
import net.minecraft.world.level.levelgen.material.rule.MaterialRule;
import net.minecraft.world.level.levelgen.material.rule.RuleEvaluator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Pseudo
@Mixin(targets = "terrablender.worldgen.surface.MaterialRuleCompiler", remap = false)
abstract class MaterialSequencesMixin {
    @SuppressWarnings("unchecked")
    @ModifyVariable(method = "compile", index = 2, at = @At(value = "STORE", ordinal = 3))
    private RuleEvaluator overclocked$sequence(RuleEvaluator result, MaterialRule rule,
                                               @Local(index = 5) RuleEvaluator[] children) {
        if (rule instanceof SequenceCompiler<?> compiler && result.getClass().isHidden()
                && result.getClass().getNestHost() == getClass()) {
            return ((SequenceCompiler<RuleEvaluator>) compiler).overclocked$sequence(children, result);
        }
        return result;
    }
}
