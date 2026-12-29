// SPDX-License-Identifier: LGPL-3.0-only
package com.ishland.c2me.opts.worldgen.vanilla.common.ore;

import com.ishland.c2me.base.common.util.ReviewedMixin;
import com.ishland.c2me.base.common.util.WorldgenMixins;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.SlabBlock;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.gen.feature.OreFeature;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

record OreSlabs(MethodHandle lookup, MethodHandle generated) {
    static final String MIXIN = "net.countered.terrainslabs.mixin.generation.MixinOreFeature";

    static OreSlabs bind() {
        if (!WorldgenMixins.applied(OreFeature.class, MIXIN)
                || !ReviewedMixin.matches(MIXIN, "eaba1592aef102bbc399bf9a62392d2fd56647445a6cb8d915ce86c173a1679a")) return null;
        try {
            var loader = OreSlabs.class.getClassLoader();
            var map = Class.forName("net.countered.terrainslabs.block.ModSlabsMap", false, loader);
            var slab = Class.forName("net.countered.terrainslabs.block.customslabs.CustomSlab", false, loader);
            var handles = MethodHandles.publicLookup();
            return new OreSlabs(handles.findStatic(map, "getSlabForBlock", MethodType.methodType(Block.class, Block.class)),
                    handles.findStatic(slab, "markGenerated", MethodType.methodType(BlockState.class, BlockState.class)));
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            return null;
        }
    }

    Block replacement(BlockState ore) {
        try {
            return (Block) lookup.invokeExact(ore.getBlock());
        } catch (RuntimeException | Error failure) {
            throw failure;
        } catch (Throwable failure) {
            throw new IllegalStateException("Terrain Slabs lookup failed", failure);
        }
    }

    void replace(ChunkSection section, int x, int y, int z, Block slab) {
        if (section == null) return;
        BlockState current = section.getBlockState(x, y, z);
        if (!(current.getBlock() instanceof SlabBlock) || current.is(slab)) return;
        BlockState next = slab.getDefaultState().with(SlabBlock.TYPE, current.get(SlabBlock.TYPE));
        try {
            next = (BlockState) generated.invokeExact(next);
        } catch (RuntimeException | Error failure) {
            throw failure;
        } catch (Throwable failure) {
            throw new IllegalStateException("Terrain Slabs generation marker failed", failure);
        }
        section.setBlockState(x, y, z, next.with(SlabBlock.WATERLOGGED, current.get(SlabBlock.WATERLOGGED)), false);
    }
}
