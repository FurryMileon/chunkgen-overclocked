// SPDX-License-Identifier: LGPL-3.0-only
package io.github.furrymileon.overclocked.mixin.lux;

import ca.spottedleaf.starlight.common.light.SWMRNibbleArray;
import ca.spottedleaf.starlight.common.util.SaveUtil;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(SaveUtil.class)
abstract class SkyReloadMixin {
    @WrapWithCondition(method = "loadVanillaLightHookReal", at = @At(value = "INVOKE",
            target = "Lca/spottedleaf/starlight/common/light/SWMRNibbleArray;setNonNull()V"))
    private static boolean overclocked$needsZero(SWMRNibbleArray nibble, Level level, SerializableChunkData data,
                                                ChunkAccess chunk, @Local(name = "i") int i) {
        LevelChunkSection[] sections = chunk.getSections();
        return overclocked$hasBlocks(sections, i) || overclocked$hasBlocks(sections, i - 1)
                || overclocked$hasBlocks(sections, i - 2);
    }

    @Unique
    private static boolean overclocked$hasBlocks(LevelChunkSection[] sections, int i) {
        return i >= 0 && i < sections.length && sections[i] != null && !sections[i].hasOnlyAir();
    }
}
