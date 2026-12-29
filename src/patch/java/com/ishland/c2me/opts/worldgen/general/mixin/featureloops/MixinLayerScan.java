package com.ishland.c2me.opts.worldgen.general.mixin.featureloops;

import com.ishland.c2me.base.common.util.WorldgenMixins;
import com.ishland.c2me.opts.worldgen.general.common.region.FeatureReads;
import com.ishland.c2me.opts.worldgen.general.common.region.RegionView;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.ChunkRegion;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.ProtoChunk;
import net.minecraft.world.gen.feature.FeaturePlacementContext;
import net.minecraft.world.gen.placementmodifier.CountMultilayerPlacementModifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(CountMultilayerPlacementModifier.class)
abstract class MixinLayerScan {
    @Unique private static final boolean c2me$plainLayers = WorldgenMixins.unmodified(
            CountMultilayerPlacementModifier.class, FeaturePlacementContext.class);

    @Shadow private static boolean blocksSpawn(BlockState state) { throw new AssertionError(); }

    @Inject(method = "findPos", at = @At("HEAD"), cancellable = true)
    private static void c2me$scan(FeaturePlacementContext context, int x, int y, int z, int layer,
                                  CallbackInfoReturnable<Integer> result) {
        if (!c2me$plainLayers || !FeatureReads.PLAIN || context.world().getClass() != ChunkRegion.class
                || !(context.world() instanceof RegionView region)) return;
        ProtoChunk chunk = region.c2me$featureChunk(x >> 4, z >> 4);
        int bottom = context.getBottomY();
        if (chunk == null || y <= bottom || y - 1 > chunk.getTopYInclusive() || bottom != chunk.getBottomY()) return;
        boolean open = blocksSpawn(context.getBlockState(new BlockPos(x, y, z)));
        int lx = x & 15, lz = z & 15;
        while (y > bottom) {
            ChunkSection section = chunk.getSection(chunk.getSectionIndex(y - 1));
            if (section.getClass() != ChunkSection.class) return;
            int limit = Math.max(bottom, (y - 1) & ~15);
            if (section.isEmpty()) {
                open = true;
                y = limit;
                continue;
            }
            do {
                BlockState here = section.getBlockState(lx, --y & 15, lz);
                boolean next = blocksSpawn(here);
                if (open && !next && !here.is(Blocks.BEDROCK) && layer-- == 0) {
                    result.setReturnValue(y + 1);
                    return;
                }
                open = next;
            } while (y > limit);
        }
        result.setReturnValue(Integer.MAX_VALUE);
    }
}
