package io.github.furrymileon.overclocked.mixin.climate;

import io.github.furrymileon.overclocked.climate.RegionalArea;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.function.Supplier;

@Pseudo
@Mixin(targets = "terrablender.worldgen.noise.Area", remap = false)
abstract class AreaMixin implements RegionalArea {
    @Unique private ThreadLocal<RegionalArea> overclocked$regions;

    @Override
    public void overclocked$partition(Supplier<RegionalArea> factory) {
        overclocked$regions = ThreadLocal.withInitial(factory);
    }

    @Inject(method = "get", at = @At("HEAD"), cancellable = true)
    private void overclocked$localRegion(int x, int z, CallbackInfoReturnable<Integer> result) {
        if (overclocked$regions != null) result.setReturnValue(overclocked$regions.get().get(x, z));
    }
}
