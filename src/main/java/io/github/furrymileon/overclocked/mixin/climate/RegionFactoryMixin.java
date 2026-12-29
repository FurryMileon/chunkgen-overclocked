package io.github.furrymileon.overclocked.mixin.climate;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.furrymileon.overclocked.climate.RegionalArea;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;

@Pseudo
@Mixin(targets = "terrablender.worldgen.noise.LayeredNoiseUtil", remap = false)
abstract class RegionFactoryMixin {
    @Coerce
    @WrapOperation(method = "finalUniqueness", at = @At(value = "INVOKE", target =
            "Lterrablender/worldgen/noise/LayeredNoiseUtil;createZoomedArea(JILterrablender/worldgen/noise/AreaTransformer0;)Lterrablender/worldgen/noise/Area;"))
    private static Object overclocked$separateRegions(long seed, int zooms, @Coerce Object initial, Operation<Object> build) {
        RegionalArea area = (RegionalArea) build.call(seed, zooms, initial);
        if (initial.getClass().getName().equals("terrablender.worldgen.noise.InitialLayer")) {
            area.overclocked$partition(() -> (RegionalArea) build.call(seed, zooms, initial));
        }
        return area;
    }
}
