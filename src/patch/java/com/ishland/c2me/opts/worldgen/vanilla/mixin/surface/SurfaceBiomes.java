package com.ishland.c2me.opts.worldgen.vanilla.mixin.surface;

import net.minecraft.world.BiomeView;
import net.minecraft.world.gen.surfacebuilder.MaterialRuleContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(MaterialRuleContext.class)
public interface SurfaceBiomes {
    @Accessor("posToBiome") BiomeView c2me$surfaceBiomes();
}
