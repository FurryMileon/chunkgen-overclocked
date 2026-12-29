package com.ishland.c2me.opts.worldgen.general.mixin.providers;

import com.ishland.c2me.opts.worldgen.general.common.cave.PerlinLayers;
import com.ishland.c2me.opts.worldgen.general.common.regionnoise.NoisePlane;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.noise.NoiseSampler;
import net.minecraft.world.gen.stateprovider.AbstractNoiseBlockStateProvider;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(AbstractNoiseBlockStateProvider.class)
abstract class MixinNoiseProvider {
    @Unique private final ThreadLocal<NoisePlane> c2me$samples = ThreadLocal.withInitial(NoisePlane::new);

    @WrapOperation(method = "getNoiseValue", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/util/math/noise/NoiseSampler;sample(DDD)F"))
    private float c2me$sample(NoiseSampler noise, double x, double y, double z, Operation<Float> original,
                               @Local(argsOnly = true) BlockPos pos) {
        if (!PerlinLayers.stock(noise) || !(noise instanceof PerlinLayers.Stack stack)
                || stack.c2me$plainLayers() == null || pos.getClass() != BlockPos.class && pos.getClass() != BlockPos.Mutable.class)
            return original.call(noise, x, y, z);
        return c2me$samples.get().sample(((pos.getX() & 3) << 2) | (pos.getZ() & 3), noise, x, y, z, original);
    }
}
