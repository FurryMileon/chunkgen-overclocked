package io.github.furrymileon.overclocked.mixin.climate;

import net.minecraft.world.level.levelgen.material.MaterialRuleContext;
import net.minecraft.world.level.levelgen.material.condition.ConditionEvaluator;
import net.minecraft.world.level.levelgen.material.condition.MaterialCondition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

@Pseudo
@Mixin(targets = {"dev.worldgen.lithostitched.impl.worldgen.material.condition.AllOfCondition",
        "dev.worldgen.lithostitched.impl.worldgen.material.condition.AnyOfCondition"}, remap = false)
abstract class ConditionListMixin {
    @Unique private MaterialCondition[] overclocked$terms;
    @Unique private boolean overclocked$all;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void overclocked$plan(List<MaterialCondition> conditions, CallbackInfo ci) {
        if (conditions.getClass() == List.of().getClass() || conditions.getClass() == List.of(1).getClass()
                || conditions instanceof com.google.common.collect.ImmutableList<?>) {
            overclocked$terms = conditions.toArray(MaterialCondition[]::new);
            overclocked$all = getClass().getSimpleName().equals("AllOfCondition");
        }
    }

    @Inject(method = "compile", at = @At("HEAD"), cancellable = true)
    private void overclocked$bind(MaterialRuleContext context, CallbackInfoReturnable<ConditionEvaluator> result) {
        var terms = overclocked$terms;
        if (terms == null) return;
        var predicates = new ConditionEvaluator[terms.length];
        for (int i = 0; i < terms.length; i++) predicates[i] = terms[i].compile(context);
        boolean all = overclocked$all;
        result.setReturnValue(() -> {
            for (ConditionEvaluator predicate : predicates) if (predicate.test() != all) return !all;
            return all;
        });
    }
}
