package com.ishland.c2me.opts.worldgen.general.mixin.featureloops;

import com.ishland.c2me.opts.worldgen.general.common.region.FeatureReads;
import com.ishland.c2me.opts.worldgen.general.common.region.RegionView;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.block.BlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.ChunkRegion;
import net.minecraft.world.WorldAccess;
import net.minecraft.world.chunk.ProtoChunk;
import net.minecraft.world.gen.blockpredicate.OffsetPredicate;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = OffsetPredicate.class, priority = 1101)
abstract class MixinPredicate {
    @WrapOperation(method = "test(Lnet/minecraft/world/WorldAccess;Lnet/minecraft/util/math/BlockPos;)Z", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/WorldAccess;getBlockState(Lnet/minecraft/util/math/BlockPos;)Lnet/minecraft/block/BlockState;"))
    private BlockState c2me$read(WorldAccess level, BlockPos pos, Operation<BlockState> original) {
        if (FeatureReads.PLAIN && level.getClass() == ChunkRegion.class && level instanceof RegionView region
                && (pos.getClass() == BlockPos.class || pos.getClass() == BlockPos.Mutable.class)) {
            ProtoChunk chunk = region.c2me$featureChunk(pos.getX() >> 4, pos.getZ() >> 4);
            if (chunk != null) return chunk.getBlockState(pos);
        }
        return original.call(level, pos);
    }
}
