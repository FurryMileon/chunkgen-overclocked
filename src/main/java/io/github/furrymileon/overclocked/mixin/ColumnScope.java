package io.github.furrymileon.overclocked.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import io.github.furrymileon.overclocked.calls.GenerationCalls;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import org.spongepowered.asm.mixin.Mixin;

import java.util.List;

@Mixin(ChunkGenerator.class)
abstract class ColumnScope {
    @WrapMethod(method = "createStructuresForSets")
    private ChunkAccess overclocked$starts(List<Holder<StructureSet>> sets, HolderGetter.Provider registry,
            ChunkGeneratorStructureState state, StructureManager manager, ChunkAccess chunk,
            StructureTemplateManager templates, ResourceKey<Level> level, Operation<ChunkAccess> original) {
        return GenerationCalls.inChunk(() -> original.call(sets, registry, state, manager, chunk, templates, level));
    }

    @WrapMethod(method = "applyBiomeDecoration")
    private void overclocked$features(WorldGenLevel level, ChunkAccess chunk, StructureManager manager,
                                      Operation<Void> original) {
        GenerationCalls.inChunk(() -> original.call(level, chunk, manager));
    }
}
