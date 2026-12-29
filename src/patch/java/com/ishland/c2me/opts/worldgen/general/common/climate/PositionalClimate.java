// SPDX-License-Identifier: LGPL-3.0-only
package com.ishland.c2me.opts.worldgen.general.common.climate;

import com.ishland.c2me.base.common.util.ReviewedMixin;
import com.ishland.c2me.base.common.util.WorldgenMixins;
import net.minecraft.world.biome.source.MultiNoiseBiomeSource;
import net.minecraft.world.biome.source.util.MultiNoiseUtil.Entries;
import net.minecraft.world.biome.source.util.MultiNoiseUtil.NoiseValuePoint;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

final class PositionalClimate {
    static final String SOURCE = "terrablender.mixin.MixinMultiNoiseBiomeSource";
    static final String PARAMETERS = "terrablender.mixin.MixinParameterList";
    private static final MethodHandle LOOKUP = bind();

    private PositionalClimate() {}

    private static MethodHandle bind() {
        if (!WorldgenMixins.applied(MultiNoiseBiomeSource.class, SOURCE)
                || !ReviewedMixin.matches(SOURCE, "8e80c81377f7217cb2c6feebd9381df500306dbd5d28e6581aecea568f20f0cd")
                || !ReviewedMixin.matches(PARAMETERS, "598fa9e9e64d3676c0b4a860f63616ab69a765e2370adb24d0d3076b5a3f3a36")) return null;
        try {
            return MethodHandles.publicLookup().findVirtual(Entries.class, "findValuePositional",
                    MethodType.methodType(Object.class, NoiseValuePoint.class, int.class, int.class, int.class));
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            return null;
        }
    }

    static boolean active() {
        return LOOKUP != null;
    }

    @SuppressWarnings("unchecked")
    static <T> T find(Entries<T> entries, NoiseValuePoint target, int x, int y, int z) {
        try {
            return (T) LOOKUP.invokeExact(entries, target, x, y, z);
        } catch (RuntimeException | Error failure) {
            throw failure;
        } catch (Throwable failure) {
            throw new IllegalStateException("TerraBlender regional lookup failed", failure);
        }
    }
}
