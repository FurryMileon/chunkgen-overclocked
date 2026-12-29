package com.ishland.c2me.opts.worldgen.general.common.regionnoise;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.util.math.noise.NoiseSampler;

public final class NoisePlane {
    private final long[] xs = new long[16], ys = new long[16], zs = new long[16];
    private final float[] values = new float[16];
    private int filled;

    public float sample(int i, NoiseSampler noise, double x, double y, double z, Operation<Float> original) {
        long a = Double.doubleToRawLongBits(x), b = Double.doubleToRawLongBits(y), c = Double.doubleToRawLongBits(z);
        if ((filled & 1 << i) != 0 && xs[i] == a && ys[i] == b && zs[i] == c) return values[i];
        float value = original.call(noise, x, y, z);
        xs[i] = a;
        ys[i] = b;
        zs[i] = c;
        values[i] = value;
        filled |= 1 << i;
        return value;
    }
}
