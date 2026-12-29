package com.ishland.c2me.opts.dfc.common;

import net.minecraft.world.gen.densityfunction.CacheDensityFunction;
import net.minecraft.world.gen.densityfunction.DensityFunction;
import net.minecraft.world.gen.densityfunction.DensityFunctionVisitor;

import java.util.IdentityHashMap;

public final class DensityBudget implements DensityFunctionVisitor {
    public interface Owner {
        void c2me$enableVolumeCompiler();
    }

    private static final int LARGE_GRAPH = 32;
    private final IdentityHashMap<DensityFunction, Boolean> seen = new IdentityHashMap<>();
    private int caches;

    private DensityBudget() {}

    public static boolean worthwhile(DensityFunction density) {
        var budget = new DensityBudget();
        budget.visit(density);
        return budget.caches >= LARGE_GRAPH;
    }

    @Override public DensityFunction visit(DensityFunction node) {
        if (caches >= LARGE_GRAPH) return node;
        DensityFunction resolved = INLINING.visit(node);
        if (seen.put(resolved, Boolean.TRUE) == null) {
            if (resolved instanceof CacheDensityFunction) caches++;
            if (resolved.getClass().getPackageName().startsWith(DensityFunction.class.getPackageName()))
                resolved.accept(this);
        }
        return node;
    }
}
