package io.github.furrymileon.overclocked.climate;

import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensitySamplerSet;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.DfRewriteRule;
import net.minecraft.world.level.levelgen.densityfunction.generator.ConstantFunction;
import net.minecraft.world.level.levelgen.densityfunction.generator.NoiseFunction;
import net.minecraft.world.level.levelgen.densityfunction.generator.ShiftNoiseFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.BinaryFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.CacheFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.ClampFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.UnaryFunction;

import java.util.Map;

public final class ResolverVolumes implements DensitySamplerSet {
    private final DensitySamplerSet original;
    private DensityVolume volume;
    private Map<DensityFunction, ?> values;

    public ResolverVolumes(DensitySamplerSet original) {
        this.original = original;
    }

    @Override public DensitySampler.Bound get(DensityFunction function) {
        return original.get(function);
    }

    public Map<DensityFunction, ?> get(DensityVolume requested) {
        return requested == volume ? values : null;
    }

    public void bind(DensityVolume requested, Map<DensityFunction, ?> result) {
        if (volume == null) {
            volume = requested;
            var check = new Repeatable();
            for (DensityFunction function : result.keySet()) check.rewrite(function);
            if (check.valid) values = result;
        }
    }

    private static final class Repeatable implements DfRewriteRule {
        boolean valid = true;

        @Override public DensityFunction rewrite(DensityFunction node) {
            if (!valid) return node;
            DensityFunction resolved = INLINE_REFERENCE.rewrite(node);
            if (resolved != node) rewrite(resolved);
            else if (node instanceof ConstantFunction || node instanceof NoiseFunction
                    || node instanceof ShiftNoiseFunction.ShiftA || node instanceof ShiftNoiseFunction.ShiftB
                    || node instanceof BinaryFunction || node instanceof UnaryFunction
                    || node instanceof CacheFunction || node instanceof ClampFunction
                    || node.getClass().getName().equals("dev.worldgen.lithostitched.impl.worldgen.densityfunction.FastNoiseFunction")) {
                node.rewriteChildren(this);
            } else valid = false;
            return node;
        }
    }
}
