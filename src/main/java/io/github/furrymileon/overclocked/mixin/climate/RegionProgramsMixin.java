package io.github.furrymileon.overclocked.mixin.climate;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.furrymileon.overclocked.climate.RegionProgram;
import net.minecraft.world.level.levelgen.material.rule.MaterialRule;
import net.minecraft.world.level.levelgen.material.rule.RuleEvaluator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;

@Pseudo
@Mixin(targets = "terrablender.worldgen.surface.NamespacedSurfaceRuleSource", remap = false)
abstract class RegionProgramsMixin {
    @WrapOperation(method = {"compile", "lambda$compile$0"}, require = 2, at = @At(value = "INVOKE", target =
            "Lterrablender/worldgen/surface/MaterialRuleCompiler;compile(Lnet/minecraft/world/level/levelgen/material/rule/MaterialRule;)Lnet/minecraft/world/level/levelgen/material/rule/RuleEvaluator;"))
    private RuleEvaluator overclocked$region(@Coerce Object compiler, MaterialRule rule, Operation<RuleEvaluator> compile) {
        RuleEvaluator result = compile.call(compiler, rule);
        return result instanceof RegionProgram program
                ? (RuleEvaluator) program.overclocked$bind(((RuleContext) compiler).overclocked$context()) : result;
    }
}
