package com.ishland.c2me.opts.worldgen.vanilla.mixin.templaterules;

import com.google.common.collect.ImmutableList;
import com.ishland.c2me.base.common.util.WorldgenMixins;
import it.unimi.dsi.fastutil.objects.Reference2LongOpenHashMap;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.structure.StructurePlacementData;
import net.minecraft.structure.StructureTemplate.StructureBlockInfo;
import net.minecraft.structure.processor.RuleStructureProcessor;
import net.minecraft.structure.processor.StructureProcessorRule;
import net.minecraft.structure.rule.BlockMatchRuleTest;
import net.minecraft.structure.rule.BlockStateMatchRuleTest;
import net.minecraft.structure.rule.RandomBlockMatchRuleTest;
import net.minecraft.structure.rule.RandomBlockStateMatchRuleTest;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.random.Random;
import net.minecraft.world.WorldView;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(RuleStructureProcessor.class)
abstract class MixinRuleProcessor {
    @Shadow @Final private ImmutableList<StructureProcessorRule> rules;
    @Unique private Reference2LongOpenHashMap<Block> c2me$candidates;
    @Unique private long c2me$other;
    @Unique private static final boolean c2me$plain = WorldgenMixins.unmodified(RuleStructureProcessor.class,
            StructureProcessorRule.class, BlockMatchRuleTest.class, BlockStateMatchRuleTest.class,
            RandomBlockMatchRuleTest.class, RandomBlockStateMatchRuleTest.class)
            && WorldgenMixins.unmodified(BlockState.class, "getBlock", "is");

    @Inject(method = "<init>", at = @At("RETURN"))
    private void c2me$index(CallbackInfo ci) {
        if (!c2me$plain || rules.size() > Long.SIZE) return;
        var index = new Reference2LongOpenHashMap<Block>();
        for (int i = 0; i < rules.size(); i++) {
            StructureProcessorRule rule = rules.get(i);
            Block block = rule.getClass() != StructureProcessorRule.class ? null : switch (((ProcessorInput) rule).c2me$input()) {
                case BlockMatchRuleTest match -> match.block();
                case RandomBlockMatchRuleTest match -> match.block();
                case BlockStateMatchRuleTest match -> match.blockState().getBlock();
                case RandomBlockStateMatchRuleTest match -> match.blockState().getBlock();
                default -> null;
            };
            if (block == null) c2me$other |= 1L << i;
            else index.put(block, index.getLong(block) | 1L << i);
        }
        if (!index.isEmpty()) c2me$candidates = index;
    }

    @Inject(method = "process", at = @At("HEAD"), cancellable = true)
    private void c2me$select(WorldView world, BlockPos origin, BlockPos pivot, BlockPos local,
                             StructureBlockInfo info, StructurePlacementData settings,
                             CallbackInfoReturnable<StructureBlockInfo> result) {
        if (c2me$candidates == null) return;
        long possible = c2me$other | c2me$candidates.getLong(info.state().getBlock());
        if (possible != 0) {
            Random random = Random.create(MathHelper.hashCode(info.pos()));
            while (possible != 0) {
                var rule = rules.get(Long.numberOfTrailingZeros(possible));
                if (rule.test(world, info.state(), local, info.pos(), pivot, random)) {
                    result.setReturnValue(new StructureBlockInfo(info.pos(), rule.getOutputState(), rule.getOutputNbt(random, info.nbt())));
                    return;
                }
                possible &= possible - 1;
            }
        }
        result.setReturnValue(info);
    }
}
