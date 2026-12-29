package com.ishland.c2me.opts.dfc.common;

import io.github.furrymileon.overclocked.compiler.Kernels;
import com.ishland.c2me.base.common.theinterface.ITerrainMinimum;
import com.ishland.c2me.base.common.util.WorldgenMixins;
import com.ishland.c2me.opts.dfc.common.ast.AstNode;
import com.ishland.c2me.opts.dfc.common.ast.binary.AddNode;
import com.ishland.c2me.opts.dfc.common.ast.binary.MaxShortF32Node;
import com.ishland.c2me.opts.dfc.common.ast.binary.MinShortF32Node;
import com.ishland.c2me.opts.dfc.common.ast.binary.MulNode;
import com.ishland.c2me.opts.dfc.common.ast.misc.ClampF32Node;
import com.ishland.c2me.opts.dfc.common.ast.misc.ConstantF32Node;
import com.ishland.c2me.opts.dfc.common.ast.misc.RangeChoiceF32Node;
import com.ishland.c2me.opts.dfc.common.ast.unary.AbsNode;
import com.ishland.c2me.opts.dfc.common.ast.unary.CubeNode;
import com.ishland.c2me.opts.dfc.common.ast.unary.NegateNode;
import com.ishland.c2me.opts.dfc.common.ast.unary.SquareNode;
import com.ishland.c2me.opts.dfc.common.gen.jvm.BytecodeGen;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.world.gen.densityfunction.BinaryOperationDensityFunction.*;
import net.minecraft.world.gen.densityfunction.ClampDensityFunction;
import net.minecraft.world.gen.densityfunction.ConstantDensityFunction;
import net.minecraft.world.gen.densityfunction.GradientDensityFunction;
import net.minecraft.world.gen.densityfunction.RangeChoiceDensityFunction;
import net.minecraft.world.gen.densityfunction.SliceDensityFunction;
import net.minecraft.world.gen.densityfunction.UnaryOperationDensityFunction.*;
import net.minecraft.world.gen.sampler.CachingSampler;
import net.minecraft.world.gen.sampler.Sampler;
import net.minecraft.world.gen.sampler.SamplerCache;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;

import java.util.IdentityHashMap;

public final class VolumeCompiler {
    private static final ScopedValue<BytecodeGen.Context> ACTIVE = ScopedValue.newInstance();
    private static final boolean PLAIN = WorldgenMixins.unmodified(AddSampler.class, MultiplySampler.class,
            OffsetSampler.class, ScaleSampler.class, AbsSampler.class, CubeSampler.class, SquareSampler.class,
            NegateSampler.class, ClampDensityFunction.Sampler.class, ConstantDensityFunction.Sampler.class,
            Min.class, Max.class, RangeChoiceDensityFunction.ConstantSampler.class, RangeChoiceDensityFunction.VariableSampler.class,
            SliceDensityFunction.SamplerY.class, SliceDensityFunction.SamplerXz.class, GradientDensityFunction.ClampToEdgeSampler.class);

    private final IdentityHashMap<Sampler, VolumeInput> caches = new IdentityHashMap<>();
    private int operations;

    private VolumeCompiler() {}

    public static Sampler compile(SamplerCache cache, Sampler original) {
        if (!PLAIN) return original;
        if (original instanceof AddSampler sum && sum.left() instanceof ITerrainMinimum) return original;
        if (original instanceof RangeChoiceDensityFunction.VariableSampler choice) {
            Bounds range = bounds(choice.input());
            if (range != null) {
                if (range.min >= choice.minInclusive() && range.max < choice.maxExclusive())
                    return compile(cache, choice.whenInRange());
                if (range.max < choice.minInclusive() || range.min >= choice.maxExclusive())
                    return compile(cache, choice.whenOutOfRange());
            }
        }
        if (original instanceof SliceDensityFunction.SamplerY plane) {
            Sampler inner = compile(cache, plane.input());
            return inner == plane.input() ? original : new SliceDensityFunction.SamplerY(inner, plane.y());
        }
        var compiler = new VolumeCompiler();
        AstNode root = compiler.lower(original);
        if (root instanceof ConstantF32Node c) return new ConstantDensityFunction.Sampler(c.getValue());
        if (compiler.operations < 2 || root instanceof VolumeInput) return original;
        var context = BytecodeGen.newContext(cache, 1536);
        context.registerRoot("volume", root);
        return ScopedValue.where(ACTIVE, context).call(() -> context.finish().getRootsUnsafe()[0]);
    }

    private AstNode lower(Sampler sampler) {
        if (sampler instanceof ConstantDensityFunction.Sampler c) return new ConstantF32Node(c.value());
        if (sampler instanceof CachingSampler) return caches.computeIfAbsent(sampler, VolumeInput::new);
        operations++;
        return switch (sampler) {
            case OffsetSampler s -> add(lower(s.left()), new ConstantF32Node(s.right()));
            case ScaleSampler s -> multiply(lower(s.left()), new ConstantF32Node(s.right()));
            case AddSampler s -> add(lower(s.left()), lower(s.right()));
            case MultiplySampler s -> {
                AstNode left = lower(s.left()), right = lower(s.right());
                // A scalar zero product returns +0 even when the volume result is -0.
                if (left instanceof ConstantF32Node || right instanceof ConstantF32Node) yield new VolumeInput(s);
                yield new MulNode(left, right);
            }
            case AbsSampler s -> new AbsNode(lower(s.input()));
            case NegateSampler s -> new NegateNode(lower(s.input()));
            case SquareSampler s -> new SquareNode(lower(s.input()));
            case CubeSampler s -> new CubeNode(lower(s.input()));
            case ClampDensityFunction.Sampler s -> new ClampF32Node(lower(s.input()), s.min(), s.max());
            case Min s -> {
                Bounds a = bounds(s.left()), b = bounds(s.right());
                if (a != null && b != null) {
                    if (a.max < b.min) yield lower(s.left());
                    if (b.max < a.min && a.min > s.rightMinValue()) yield lower(s.right());
                }
                yield new MinShortF32Node(lower(s.left()), lower(s.right()), s.rightMinValue());
            }
            case Max s -> {
                Bounds a = bounds(s.left()), b = bounds(s.right());
                if (a != null && b != null) {
                    if (a.min > b.max) yield lower(s.left());
                    if (b.min > a.max && a.max < s.rightMaxValue()) yield lower(s.right());
                }
                yield new MaxShortF32Node(lower(s.left()), lower(s.right()), s.rightMaxValue());
            }
            case RangeChoiceDensityFunction.ConstantSampler s -> {
                AstNode input = lower(s.input());
                if (input instanceof ConstantF32Node c) {
                    yield new ConstantF32Node(c.getValue() >= s.minInclusive() && c.getValue() < s.maxExclusive()
                            ? s.whenInRange() : s.whenOutOfRange());
                }
                yield new RangeChoiceF32Node(input, s.minInclusive(), s.maxExclusive(),
                        new ConstantF32Node(s.whenInRange()), new ConstantF32Node(s.whenOutOfRange()));
            }
            default -> {
                operations--;
                yield new VolumeInput(sampler);
            }
        };
    }

    private record Bounds(float min, float max) {
        static Bounds between(float a, float b) {
            return Float.isFinite(a) && Float.isFinite(b) ? new Bounds(Math.min(a, b), Math.max(a, b)) : null;
        }
    }

    private static Bounds bounds(Sampler sampler) {
        return switch (sampler) {
            case ConstantDensityFunction.Sampler c -> Bounds.between(c.value(), c.value());
            case SliceDensityFunction.SamplerXz slice -> bounds(slice.input());
            case SliceDensityFunction.SamplerY slice -> bounds(slice.input());
            case GradientDensityFunction.ClampToEdgeSampler g -> {
                if ((long) g.minCoordinate() - g.fromCoordinate() < Integer.MIN_VALUE
                        || (long) g.maxCoordinate() - g.fromCoordinate() > Integer.MAX_VALUE) yield null;
                yield Bounds.between(g.sample(g.minCoordinate()), g.sample(g.maxCoordinate()));
            }
            case ScaleSampler s -> {
                Bounds a = bounds(s.left());
                yield a == null ? null : Bounds.between(a.min * s.right(), a.max * s.right());
            }
            case OffsetSampler s -> {
                Bounds a = bounds(s.left());
                yield a == null ? null : Bounds.between(a.min + s.right(), a.max + s.right());
            }
            case ClampDensityFunction.Sampler s -> bounds(s.input()) != null && s.min() <= s.max()
                    ? Bounds.between(s.min(), s.max()) : null;
            default -> null;
        };
    }

    private static AstNode add(AstNode left, AstNode right) {
        if (left instanceof ConstantF32Node a && right instanceof ConstantF32Node b)
            return new ConstantF32Node(a.getValue() + b.getValue());
        return new AddNode(left, right);
    }

    private static AstNode multiply(AstNode left, ConstantF32Node right) {
        if (left instanceof ConstantF32Node c) return new ConstantF32Node(c.getValue() * right.getValue());
        return new MulNode(left, right);
    }

    public static boolean defining(Object context) {
        return ACTIVE.isBound() && ACTIVE.get() == context;
    }

    public static Class<?> share(String name, byte[] bytes, Operation<Class<?>> define) {
        String canonical = "com/ishland/c2me/opts/dfc/common/gen/jvm/generated/Volume";
        var writer = new ClassWriter(0);
        new ClassReader(bytes).accept(new ClassRemapper(writer, new Remapper(Opcodes.ASM9) {
            @Override public String map(String type) {
                return type.equals(name) ? canonical : type;
            }
        }), 0);
        byte[] code = writer.toByteArray();
        return Kernels.share(code, body -> define.call(canonical, body));
    }
}
