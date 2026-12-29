package com.ishland.c2me.opts.dfc.common;

import com.ishland.c2me.base.common.util.WorldgenMixins;
import com.ishland.c2me.opts.dfc.common.gen.jvm.support.SplineSupport;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Spline;
import net.minecraft.util.math.noise.SamplingRegion;
import net.minecraft.world.gen.densityfunction.DensityFunction;
import net.minecraft.world.gen.densityfunction.SplineDensityFunction;
import net.minecraft.world.gen.sampler.SampleBuffer;
import net.minecraft.world.gen.sampler.Sampler;
import net.minecraft.world.gen.sampler.SamplingContext;

public final class CurveKernel implements Sampler {
    private static final boolean PLAIN = WorldgenMixins.unmodified(SplineDensityFunction.class,
            SplineDensityFunction.Sampler.class, Spline.Implementation.class, Spline.FixedFloatFunction.class);
    private final Sampler coordinate;
    private final float[] x, y, derivatives;

    private CurveKernel(Sampler coordinate, float[] x, float[] y, float[] derivatives) {
        this.coordinate = coordinate;
        this.x = x;
        this.y = y;
        this.derivatives = derivatives;
    }

    public static Sampler bind(Spline<SplineDensityFunction.DensityFunctionWrapper> spline, DensityFunction.CompileContext context) {
        if (!PLAIN || !(spline instanceof Spline.Implementation<SplineDensityFunction.DensityFunctionWrapper> curve)) return null;
        var knots = curve.values();
        for (int i = 0; i < knots.size(); i++) {
            if (!(knots.get(i) instanceof Spline.FixedFloatFunction<?>)) return null;
            if (i != 0 && !(curve.locations()[i] > curve.locations()[i - 1])) return null;
        }
        float[] values = new float[knots.size()];
        for (int i = 0; i < values.length; i++) values[i] = ((Spline.FixedFloatFunction<?>) knots.get(i)).value();
        return new CurveKernel(curve.locationFunction().function().compile(context), curve.locations(), values, curve.derivatives());
    }

    @Override public float sample(SamplingContext context, int x, int y, int z) {
        return at(coordinate.sample(context, x, y, z));
    }

    @Override public void fill(SamplingContext context, SampleBuffer output, SamplingRegion region) {
        coordinate.fill(context, output, region);
        for (int i = 0; i < output.count(); i++) output.set(i, at(output.get(i)));
    }

    private float at(float point) {
        if (Float.isNaN(point)) return Float.NaN;
        int last = x.length - 1;
        if (point <= x[0]) return SplineSupport.sampleOutsideRange(point, x, y[0], derivatives, 0);
        if (point >= x[last]) return SplineSupport.sampleOutsideRange(point, x, y[last], derivatives, last);
        int low = last == 1 ? 0 : SplineSupport.findRangeForLocation(x, point);
        int high = low + 1;
        float width = x[high] - x[low];
        float height = y[high] - y[low];
        float t = (point - x[low]) / width;
        float a = derivatives[low] * width - height;
        float b = -derivatives[high] * width + height;
        return MathHelper.lerp(t, y[low], y[high]) + t * (1.0F - t) * MathHelper.lerp(t, a, b);
    }
}
