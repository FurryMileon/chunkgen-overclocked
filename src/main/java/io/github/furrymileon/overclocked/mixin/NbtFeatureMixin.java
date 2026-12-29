package io.github.furrymileon.overclocked.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

import java.util.function.Consumer;

@Pseudo
@Mixin(targets = "com.telepathicgrunt.repurposedstructures.world.features.NbtFeature", remap = false)
abstract class NbtFeatureMixin {
    @ModifyExpressionValue(method = "place", require = 2, allow = 2, at = @At(value = "FIELD", target =
            "Lcom/telepathicgrunt/repurposedstructures/world/features/NbtFeature;placementSettings:Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructurePlaceSettings;"))
    private StructurePlaceSettings overclocked$settings(StructurePlaceSettings prototype,
            @Share("placement") LocalRef<StructurePlaceSettings> local) {
        if (local.get() == null) local.set(prototype.copy());
        return local.get();
    }

    @ModifyArg(method = "place", at = @At(value = "INVOKE", target = "Ljava/util/Optional;ifPresent(Ljava/util/function/Consumer;)V"))
    private Consumer<StructureProcessorList> overclocked$processors(Consumer<StructureProcessorList> original,
            @Share("placement") LocalRef<StructurePlaceSettings> local) {
        StructurePlaceSettings settings = local.get();
        return processors -> processors.list().forEach(settings::addProcessor);
    }
}
