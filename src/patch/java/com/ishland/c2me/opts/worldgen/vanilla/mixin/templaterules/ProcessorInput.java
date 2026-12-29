package com.ishland.c2me.opts.worldgen.vanilla.mixin.templaterules;

import net.minecraft.structure.processor.StructureProcessorRule;
import net.minecraft.structure.rule.RuleTest;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(StructureProcessorRule.class)
public interface ProcessorInput {
    @Accessor("inputPredicate") RuleTest c2me$input();
}
