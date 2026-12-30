package io.github.furrymileon.overclocked.gpu;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.util.CubicSpline;
import net.minecraft.util.Interval;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DfRewriteRule;
import net.minecraft.world.level.levelgen.densityfunction.TilingMode;
import net.minecraft.world.level.levelgen.densityfunction.generator.ConstantFunction;
import net.minecraft.world.level.levelgen.densityfunction.generator.DistanceToPointFunction;
import net.minecraft.world.level.levelgen.densityfunction.generator.EndIslandFunction;
import net.minecraft.world.level.levelgen.densityfunction.generator.GradientFunction;
import net.minecraft.world.level.levelgen.densityfunction.generator.NoiseFunction;
import net.minecraft.world.level.levelgen.densityfunction.generator.ShiftNoiseFunction;
import net.minecraft.world.level.levelgen.densityfunction.generator.SimpleDensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.BinaryFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.BlendDensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.CacheFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.ClampFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.FindTopSurfaceFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.IntervalSelectFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.LerpFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.RangeChoiceFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.SliceFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.SplineFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.UnaryFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.upscale.UpscaleFunction;
import net.minecraft.world.level.levelgen.material.rule.OreVeinRule;
import net.minecraft.world.level.levelgen.synth.BlendedNoise;
import net.minecraft.world.level.levelgen.synth.NormalNoise;

import static net.minecraft.world.level.levelgen.densityfunction.DensityFunction.AXIS_X;
import static net.minecraft.world.level.levelgen.densityfunction.DensityFunction.AXIS_Y;
import static net.minecraft.world.level.levelgen.densityfunction.DensityFunction.AXIS_Z;
import static net.minecraft.world.level.levelgen.densityfunction.op.upscale.UpscaleFunction.Mode.INTERPOLATE_LINEAR;
import static net.minecraft.world.level.levelgen.densityfunction.op.upscale.UpscaleFunction.Mode.NEAREST_NEIGHBOR;

// Volume/point scheduling and spline table layout adapted from minecraft-terrain-cuda.
// Copyright (c) 2026 bonquifo, MIT (tools/terrain-prototype/LICENSE.bonquifo).
final class DensityBackend {
    private static final int MAX_CHANNELS = 16;
    private static final int SPLINE_ADDRESS = NoiseSeed.KNOTS;
    private static final int SPLINE_KNOT_BYTES = 24;
    private static final int MAX_SPLINE_KNOTS = 1024;
    private static final int MAX_SPLINE_DEPTH = 4;
    private static final int MAX_SPLINE_COORDINATES = 4;
    private static final ConstantFunction ZERO = new ConstantFunction(0.0f);

    private final TerrainModel model;
    private final DensityFunction density;
    private final DensityFunction[] climate;
    private final DensityFunction[] oreFields = new DensityFunction[2 * SurfaceBackend.ORE_SLOTS];
    private final DensityFunction[] queries = new DensityFunction[5 + SurfaceBackend.ORE_SLOTS];
    private final DensityFunction[] climateColumns = new DensityFunction[6];
    private final FindTopSurfaceFunction top;
    private final int topBottom;
    private final int xzStride;
    private final int yStride;
    private final int tallChannels;
    private final List<DensityFunction> channels;
    private final List<DensityFunction> corners;
    private final List<DensityFunction> columns;
    private final List<DensityFunction> probeColumns;
    private final Map<SplineFunction, SplinePlan> splines = new HashMap<>();
    private int knotCount;
    private BlendedNoise blended;

    DensityBackend(TerrainModel model, List<OreVeinRule> ores) {
        this.model = model;
        var optimizer = new Optimizer();
        var router = model.settings.noiseRouter();
        density = optimizer.rewrite(router.finalDensity());
        climate = new DensityFunction[] {
            optimizer.rewrite(router.temperature()), optimizer.rewrite(router.vegetation()),
            optimizer.rewrite(router.continents()), optimizer.rewrite(router.erosion()),
            optimizer.rewrite(router.depth()), optimizer.rewrite(router.ridges())
        };
        for (int i = 0; i < ores.size(); i++) {
            var rule = ores.get(i);
            oreFields[2 * i] = optimizer.rewrite(rule.density());
            oreFields[2 * i + 1] = optimizer.rewrite(rule.richness());
            queries[5 + i] = optimizer.rewrite(rule.fillerGap());
        }
        Aquifer.Config aquifer = model.settings.aquifers().orElse(null);
        if (aquifer != null) {
            queries[0] = optimizer.rewrite(aquifer.barrierNoise());
            queries[1] = optimizer.rewrite(aquifer.fluidLevelFloodednessNoise());
            queries[2] = optimizer.rewrite(aquifer.fluidLevelSpreadNoise());
            queries[3] = optimizer.rewrite(aquifer.lavaNoise());
            queries[4] = optimizer.rewrite(aquifer.exclusion());
        }
        var surface = withoutYZeroSlice(optimizer.rewrite(router.chunkSurfaceLevel()));
        var aquiferSurface = aquifer == null ? null : withoutYZeroSlice(optimizer.rewrite(aquifer.surfaceLevel()));
        if (surface instanceof ConstantFunction constant && (aquiferSurface == null || surface.equals(aquiferSurface))
                && (double) constant.value() == (int) constant.value()) {
            top = null;
            topBottom = (int) constant.value();
        } else if (surface instanceof UpscaleFunction scale && linear(scale.x(), 16)
                && linear(scale.z(), 16) && vertexAxis(scale.y()) && scale.y().cellSize() == 1
                && withoutYZeroSlice(scale.input()) instanceof FindTopSurfaceFunction find) {
            if (aquiferSurface != null && !find.equals(aquiferSurface)) {
                throw unsupported("chunk and aquifer surface levels do not share a top probe");
            }
            var upperRange = find.upperBound().range();
            if (find.cellHeight() <= 0 || find.lowerBound() < Integer.MIN_VALUE + find.cellHeight()
                    || (double) upperRange.min() < Integer.MIN_VALUE + find.cellHeight()
                    || (double) upperRange.max() > Integer.MAX_VALUE) {
                throw unsupported("top probe bounds exceed the integer lattice");
            }
            top = find;
            topBottom = find.lowerBound();
        } else {
            throw unsupported("chunk surface level is not a constant or a 16x16 linear top probe");
        }
        probeColumns = top == null ? List.of() : columnCuts(List.of(top.density()), 3);
        for (int i = 0; i < climate.length; i++) {
            if (columnInvariant(climate[i])) {
                climateColumns[i] = effective(climate[i]);
            } else {
                var cuts = columnCuts(List.of(climate[i]), 1);
                if (!cuts.isEmpty()) climateColumns[i] = cuts.getFirst();
            }
        }

        var slots = new ArrayList<DensityFunction>();
        var seen = new HashSet<DensityFunction>();
        collectChannels(density, slots, seen);
        for (var root : oreFields) if (root != null) collectChannels(root, slots, seen);
        if (slots.size() > MAX_CHANNELS) throw unsupported("more than 16 interpolated density channels");
        var first = slots.isEmpty() ? null : (UpscaleFunction) slots.getFirst();
        xzStride = first == null ? 4 : first.x().cellSize();
        yStride = slots.stream().mapToInt(slot -> ((UpscaleFunction) slot).y().cellSize()).min().orElse(8);
        if (xzStride <= 0 || 16 % xzStride != 0 || yStride <= 0
                || model.minY % yStride != 0 || model.height % yStride != 0) {
            throw unsupported("density lattice does not align with chunk geometry");
        }
        int tall = 0;
        for (int i = 0; i < slots.size(); i++) {
            var scale = (UpscaleFunction) slots.get(i);
            if (linear(scale.y(), yStride * 2) && model.minY % (2 * yStride) == 0 && model.height % (2 * yStride) == 0) {
                tall |= 1 << i;
            }
            if (!linear(scale.x(), xzStride) || !linear(scale.z(), xzStride)
                    || (!linear(scale.y(), yStride) && (tall & (1 << i)) == 0)) {
                throw unsupported("incompatible density lattices: " + scale.x() + ", " + scale.y() + ", " + scale.z());
            }
        }
        tallChannels = tall;
        channels = List.copyOf(slots);
        corners = channels.stream().map(slot -> ((UpscaleFunction) slot).input()).toList();
        columns = columnCuts(corners, MAX_CHANNELS);
    }

    int xzStride() { return xzStride; }
    int yStride() { return yStride; }
    int tallChannels() { return tallChannels; }
    int channels() { return channels.size(); }
    int columns() { return columns.size(); }
    int topStride() { return top == null ? 1 : top.cellHeight(); }
    int topBottom() { return topBottom; }

    void emit(Spirv module) {
        module.replace("columns", f -> {
            var e = new Emitter(f, false, xzStride, yStride, true, false, false);
            e.outputs(columns, 3);
        });
        module.replace("corners", f -> {
            var e = new Emitter(f, false, xzStride, yStride, false, true, false);
            e.bind(columns, 5);
            e.outputs(corners, 6);
        });
        module.replace("blockDensity", f -> {
            var e = new Emitter(f, false, 1, 1, false, false, true);
            e.bind(channels, 3);
            f.put(5, 0, e.sample(density));
        });
        module.replace("oreFields", f -> {
            var e = new Emitter(f, false, 1, 1, false, false, false);
            e.bind(channels, 3);
            e.outputs(oreFields, 4);
        });
        module.replace("climateColumns", f -> new Emitter(f, false, 4, 4, true, false, false).outputs(climateColumns, 3));
        module.replace("climatePoint", f -> new Emitter(f, true, 4, 4, false, false, false).outputs(climate, 3));
        module.replace("climate", f -> {
            var e = new Emitter(f, false, 4, 4, false, false, false);
            for (int i = 0; i < climateColumns.length; i++) e.bind(climateColumns[i], i, 3);
            e.outputs(climate, 4);
        });
        module.replace("volumeUpper", f -> emitUpper(f, false));
        module.replace("pointUpper", f -> emitUpper(f, true));
        module.replace("probeDensity", f -> {
            var e = new Emitter(f, true, 1, topStride(), false, false, false);
            e.bind(probeColumns, 3);
            f.put(4, 0, e.sample(top == null ? ZERO : top.density()));
        });
        module.replace("volumeExclusion", f -> f.ret(new Emitter(f, false, 4, 1, false, false, false)
                .sample(tallChannels == 0 ? ZERO : queries[4])));
        for (int i = 0; i < queries.length; i++) {
            DensityFunction root = queries[i];
            module.replace("query" + i, f -> f.ret(new Emitter(f, true, 1, 1, false, false, false).sample(root)));
        }
    }

    private void emitUpper(Spirv.Fn f, boolean point) {
        var e = new Emitter(f, point, 1, 1, true, false, false);
        f.put(3, 0, top == null ? f.f(topBottom) : e.sample(top.upperBound()));
        for (int i = 0; i < 3; i++) f.put(3, i + 1, i < probeColumns.size() ? e.sample(probeColumns.get(i)) : f.f(0.0f));
    }

    private static DensityFunction withoutYZeroSlice(DensityFunction node) {
        node = effective(node);
        while (node instanceof SliceFunction s && s.axis() == Direction.Axis.Y && s.coordinate() == 0) {
            node = effective(s.input());
        }
        return node;
    }

    private static DensityFunction effective(DensityFunction node) {
        while (true) {
            var next = switch (node) {
                case PreparedCache c -> c.input();
                case BlendDensityFunction b -> b.input();
                case BinaryFunction b -> prunedBinary(b);
                case LerpFunction l -> {
                    Float alpha = literal(l.alpha());
                    yield alpha == null ? l : alpha == 0.0f ? l.first() : alpha == 1.0f ? l.second() : l;
                }
                case RangeChoiceFunction r -> {
                    Float value = literal(r.input());
                    yield value == null ? r : value >= r.minInclusive() && value < r.maxExclusive() ? r.whenInRange() : r.whenOutOfRange();
                }
                default -> node;
            };
            if (next == node) return node;
            node = next;
        }
    }

    private static Float literal(DensityFunction node) {
        return switch (effective(node)) {
            case ConstantFunction c -> c.value();
            case SimpleDensityFunction.BLEND_ALPHA -> 1.0f;
            case SimpleDensityFunction.BLEND_OFFSET -> 0.0f;
            default -> null;
        };
    }

    private static DensityFunction prunedBinary(BinaryFunction node) {
        return switch (node.type()) {
            case MIN -> {
                var a = node.left().range();
                var b = node.right().range();
                yield a.max() < b.min() ? node.left() : b.max() < a.min() ? node.right() : node;
            }
            case MAX -> {
                var a = node.left().range();
                var b = node.right().range();
                yield a.min() > b.max() ? node.left() : b.min() > a.max() ? node.right() : node;
            }
            default -> node;
        };
    }

    private static void children(DensityFunction node, Consumer<DensityFunction> visitor) {
        if (node instanceof SplineFunction s) {
            s.spline().forEachCoordinate(c -> visitor.accept(c.function()));
        } else {
            node.rewriteChildren(child -> {
                visitor.accept(child);
                return child;
            });
        }
    }

    private static void collectChannels(DensityFunction node, List<DensityFunction> result, Set<DensityFunction> seen) {
        node = effective(node);
        if (!seen.add(node)) return;
        if (node instanceof UpscaleFunction scale && !nearest(scale)) result.add(scale);
        else children(node, child -> collectChannels(child, result, seen));
    }

    private static List<DensityFunction> columnCuts(List<DensityFunction> roots, int capacity) {
        var result = new ArrayList<DensityFunction>();
        var seen = new HashSet<DensityFunction>();
        for (var root : roots) collectColumns(root, result, seen, capacity);
        return List.copyOf(result);
    }

    private static void collectColumns(DensityFunction node, List<DensityFunction> result, Set<DensityFunction> seen, int capacity) {
        if (result.size() == capacity) return;
        node = effective(node);
        if (!seen.add(node)) return;
        if (node instanceof SliceFunction s && s.axis() == Direction.Axis.Y && s.domainAxes() != DensityFunction.NO_AXES) {
            result.add(s);
        } else if (!(node instanceof UpscaleFunction) && !(node instanceof SliceFunction)) {
            children(node, child -> collectColumns(child, result, seen, capacity));
        }
    }

    private static boolean columnInvariant(DensityFunction node) {
        return (effective(node).domainAxes() & AXIS_Y) == 0;
    }

    private static boolean nearest(UpscaleFunction node) {
        return node.x().mode() == NEAREST_NEIGHBOR && node.y().mode() == NEAREST_NEIGHBOR && node.z().mode() == NEAREST_NEIGHBOR;
    }

    private static boolean linear(UpscaleFunction.Axis axis, int size) {
        return axis.cellSize() == size && (axis.mode() == INTERPOLATE_LINEAR || size == 1 && vertexAxis(axis));
    }

    private static boolean vertexAxis(UpscaleFunction.Axis axis) {
        return axis.mode() != UpscaleFunction.Mode.B_SPLINE_CUBIC;
    }

    private static IllegalArgumentException unsupported(String reason) {
        return new IllegalArgumentException("GPU density: " + reason);
    }

    private static final class Optimizer {
        private final Map<DensityFunction, DensityFunction> inlined = new HashMap<>();
        private final Map<DensityFunction, PreparedCache> caches = new HashMap<>();
        private final DfRewriteRule rule = DfRewriteRule.sequence(this::inline, DfRewriteRule.SLICE_UNIFORM_AXES);

        DensityFunction rewrite(DensityFunction node) {
            return rule.rewrite(node);
        }

        private DensityFunction inline(DensityFunction node) {
            var cached = inlined.get(node);
            if (cached != null) return cached;
            var unwrapped = DfRewriteRule.INLINE_REFERENCE.rewrite(node);
            DensityFunction result;
            if (unwrapped instanceof CacheFunction c) {
                var prepared = caches.get(c.input());
                if (prepared == null) {
                    prepared = new PreparedCache(rewrite(c.input()));
                    caches.put(c.input(), prepared);
                }
                result = prepared;
            } else {
                result = unwrapped.rewriteChildren(this::inline);
            }
            inlined.put(node, result);
            return result;
        }
    }

    private record PreparedCache(DensityFunction input) implements DensityFunction {
        @Override public Interval range() { return input.range(); }
        @Override public int domainAxes() { return input.domainAxes(); }
        @Override public DensityFunction rewriteChildren(DfRewriteRule rule) { return this; }
        @Override public DensitySampler compileSampler(CompileContext context) { throw new UnsupportedOperationException(); }
        @Override public MapCodec<? extends DensityFunction> codec() { throw new UnsupportedOperationException(); }
    }

    private record Slot(int param, int index) {}
    private record SampleKey(DensityFunction node, int x, int y, int z) {}
    private record Coordinate(int id, int alignment, Integer constant) {
        boolean aligned(int period) {
            return period > 0 && (constant == null ? alignment % period == 0 : constant % period == 0);
        }
    }

    private record Position(Coordinate x, Coordinate y, Coordinate z) {
        Coordinate at(Direction.Axis axis) {
            return switch (axis) { case X -> x; case Y -> y; case Z -> z; };
        }

        Position with(Direction.Axis axis, Coordinate value) {
            return switch (axis) {
                case X -> new Position(value, y, z);
                case Y -> new Position(x, value, z);
                case Z -> new Position(x, y, value);
            };
        }

        SampleKey key(DensityFunction node) {
            int axes = node.domainAxes();
            return new SampleKey(node, (axes & AXIS_X) == 0 ? 0 : x.id(),
                (axes & AXIS_Y) == 0 ? 0 : y.id(), (axes & AXIS_Z) == 0 ? 0 : z.id());
        }
    }

    private final class Emitter {
        private final Spirv.Fn f;
        private final boolean point;
        private final boolean lattice;
        private final boolean beard;
        private final Position origin;
        private final Map<DensityFunction, Slot> bindings = new HashMap<>();
        private final Map<SampleKey, Integer> values = new HashMap<>();

        Emitter(Spirv.Fn f, boolean point, int horizontal, int vertical, boolean atYZero, boolean lattice, boolean beard) {
            this.f = f;
            this.point = point;
            this.lattice = lattice;
            this.beard = beard;
            origin = new Position(new Coordinate(f.param(0), horizontal, null),
                atYZero ? at(0) : new Coordinate(f.param(1), vertical, null), new Coordinate(f.param(2), horizontal, null));
        }

        void bind(DensityFunction node, int index, int param) {
            if (node != null) bindings.putIfAbsent(effective(node), new Slot(param, index));
        }

        void bind(List<DensityFunction> nodes, int param) {
            for (int i = 0; i < nodes.size(); i++) bind(nodes.get(i), i, param);
        }

        void outputs(List<DensityFunction> nodes, int param) {
            for (int i = 0; i < nodes.size(); i++) f.put(param, i, sample(nodes.get(i)));
        }

        void outputs(DensityFunction[] nodes, int param) {
            for (int i = 0; i < nodes.length; i++) f.put(param, i, sample(nodes[i]));
        }

        int sample(DensityFunction node) {
            return sample(node == null ? ZERO : node, origin);
        }

        private Coordinate at(int value) { return new Coordinate(f.i(value), 1, value); }

        private int sample(DensityFunction node, Position p) {
            node = effective(node);
            var key = p.key(node);
            Integer id = values.get(key);
            if (id != null) return id;
            Slot slot = bindings.get(node);
            int value = slot != null && key.equals(origin.key(node)) ? f.get(slot.param(), slot.index()) : compute(node, p);
            values.put(key, value);
            return value;
        }

        private int compute(DensityFunction node, Position p) {
            return switch (node) {
                case ConstantFunction c -> f.f(c.value());
                case SimpleDensityFunction s -> switch (s) {
                    case BLEND_ALPHA -> f.f(1.0f);
                    case BLEND_OFFSET -> f.f(0.0f);
                    case BEARDIFIER -> {
                        if (beard && p.equals(origin)) yield f.param(4);
                        model.needsEmptyBeard = true;
                        yield f.f(0.0f);
                    }
                };
                case GradientFunction g -> gradient(g, p);
                case NoiseFunction n -> noise(n, p);
                case ShiftNoiseFunction.ShiftA s -> offset(s.offsetNoise(), p.x().id(), p.y().id(), p.z().id(), 0.0);
                case ShiftNoiseFunction.ShiftB s -> offset(s.offsetNoise(), p.z().id(), p.x().id(), f.i(0), 0.25);
                case ShiftNoiseFunction.Shift s -> offset(s.offsetNoise(), p.x().id(), p.y().id(), p.z().id(), 0.25);
                case BlendedNoise b -> blend(b, p);
                case EndIslandFunction ignored -> f.call("endIsland", p.x().id(), p.z().id());
                case DistanceToPointFunction d -> distance(d, p);
                case BinaryFunction b -> binary(b, p);
                case UnaryFunction u -> unary(u, p);
                case ClampFunction c -> clamp(sample(c.input(), p), c.min(), c.max());
                case LerpFunction l -> lerp(l, p);
                case RangeChoiceFunction r -> {
                    int x = sample(r.input(), p);
                    int test = f.and(f.ge(x, f.f(r.minInclusive())), f.lt(x, f.f(r.maxExclusive())));
                    yield f.select(test, sample(r.whenInRange(), p), sample(r.whenOutOfRange(), p));
                }
                case IntervalSelectFunction i -> intervals(i, p);
                case SliceFunction s -> sample(s.input(), p.with(s.axis(), at(s.coordinate())));
                case SplineFunction s -> spline(s, p);
                case UpscaleFunction u -> upscale(u, p);
                default -> throw unsupported("density function " + node.getClass().getName());
            };
        }

        private int floorDiv(int x, int divisor) {
            if (divisor == 1) return x;
            if (divisor == -1) return f.neg(x);
            int d = f.i(divisor);
            int q = f.div(x, d);
            int rem = f.sub(x, f.mul(q, d));
            int adjust = divisor > 0 ? f.lt(rem, f.i(0)) : f.gt(rem, f.i(0));
            return f.select(adjust, f.sub(q, f.i(1)), q);
        }

        private Coordinate floorVertex(Coordinate c, int size) {
            if (c.aligned(size)) return c;
            if (size <= 0) throw unsupported("nonpositive upscale cell size");
            if (c.constant() != null) return at(Math.floorDiv(c.constant(), size) * size);
            return new Coordinate(f.mul(floorDiv(c.id(), size), f.i(size)), size, null);
        }

        private int upscale(UpscaleFunction scale, Position p) {
            if (nearest(scale)) {
                return sample(scale.input(), new Position(floorVertex(p.x(), scale.x().cellSize()),
                    floorVertex(p.y(), scale.y().cellSize()), floorVertex(p.z(), scale.z().cellSize())));
            }
            if (vertexAxis(scale.x()) && p.x().aligned(scale.x().cellSize())
                    && vertexAxis(scale.y()) && p.y().aligned(scale.y().cellSize())
                    && vertexAxis(scale.z()) && p.z().aligned(scale.z().cellSize())) {
                return sample(scale.input(), p);
            }
            throw unsupported("upscale off its lattice outside a density channel: " + scale.x() + ", " + scale.y() + ", " + scale.z());
        }

        private int distance(DistanceToPointFunction d, Position p) {
            var center = d.point();
            int x = f.asFloat(f.sub(f.i(center.getX()), p.x().id()));
            int y = f.asFloat(f.sub(f.i(center.getY()), p.y().id()));
            int z = f.asFloat(f.sub(f.i(center.getZ()), p.z().id()));
            return switch (d.metric()) {
                case EUCLIDEAN, EUCLIDEAN_SQUARED -> {
                    int squared = f.add(f.add(f.mul(x, x), f.mul(y, y)), f.mul(z, z));
                    yield d.metric() == net.minecraft.world.level.levelgen.densityfunction.DistanceMetric.EUCLIDEAN
                        ? f.call("densitySqrt", squared) : squared;
                }
                case MANHATTAN -> f.add(f.add(f.abs(x), f.abs(y)), f.abs(z));
                case CHEBYSHEV -> f.max(f.max(f.abs(x), f.abs(y)), f.abs(z));
            };
        }

        private int gradient(GradientFunction g, Position p) {
            int from = coordinate(g.fromCoordinate());
            int to = coordinate(g.toCoordinate());
            if (from == to) to = from + 1;
            int span = to - from;
            int coord = p.at(g.axis()).id();
            int offset = switch (g.tiling()) {
                case CLAMP_TO_EDGE -> f.sub(f.clamp(coord, f.i(Math.min(from, to)), f.i(Math.max(from, to))), f.i(from));
                case REPEAT, MIRRORED_REPEAT -> {
                    int delta = f.sub(coord, f.i(from));
                    int q = floorDiv(delta, span);
                    int rem = f.sub(delta, f.mul(q, f.i(span)));
                    if (g.tiling() == TilingMode.REPEAT) yield rem;
                    int odd = f.ne(q, f.mul(f.div(q, f.i(2)), f.i(2)));
                    yield f.select(odd, f.sub(f.i(span), rem), rem);
                }
            };
            float step = (g.toValue() - g.fromValue()) / (float) span;
            return f.add(f.f(g.fromValue()), f.mul(f.asFloat(offset), f.f(step)));
        }

        private int coordinate(GradientFunction.Coordinate c) {
            if (c instanceof GradientFunction.Coordinate.Absolute a) return a.coordinate();
            if (c instanceof GradientFunction.Coordinate.YAnchor a) return a.anchor().resolveY(model.anchors);
            throw unsupported("gradient coordinate " + c.getClass().getName());
        }

        private int stack(Holder<NormalNoise> noise) {
            return model.noise(noise.unwrapKey().orElseThrow(() -> unsupported("unregistered noise")));
        }

        private int offset(Holder<NormalNoise> noise, int x, int y, int z, double verticalScale) {
            int id = f.i(stack(noise));
            int value = point
                ? f.call("pointSample", id, scaled(x, 0.25), scaled(y, verticalScale), scaled(z, 0.25))
                : f.call("volumeSample", id, x, y, z, f.d(0.25), f.d(verticalScale));
            return f.mul(value, f.f(4.0f));
        }

        private int scaled(int coordinate, double scale) { return f.mul(f.asDouble(coordinate), f.d(scale)); }

        private int shifted(int coordinate, double scale, DensityFunction shift, Position p) {
            return f.add(scaled(coordinate, scale), f.asDouble(sample(shift, p)));
        }

        private int noise(NoiseFunction n, Position p) {
            int stack = stack(n.noise());
            boolean shifted = !ZERO.equals(n.shiftX()) || !ZERO.equals(n.shiftY()) || !ZERO.equals(n.shiftZ());
            if (shifted) {
                int y = ZERO.equals(n.shiftY()) ? scaled(p.y().id(), n.yScale()) : shifted(p.y().id(), n.yScale(), n.shiftY(), p);
                return f.call("pointSample", f.i(stack), shifted(p.x().id(), n.xzScale(), n.shiftX(), p),
                    y, shifted(p.z().id(), n.xzScale(), n.shiftZ(), p));
            }
            if (point) {
                return f.call("pointSample", f.i(stack), scaled(p.x().id(), n.xzScale()), scaled(p.y().id(), n.yScale()),
                    scaled(p.z().id(), n.xzScale()));
            }
            if (lattice && p.key(n).equals(origin.key(n))) {
                return f.call("axisNoise", f.i(model.axisSite(stack, n.xzScale(), n.yScale())), f.param(3), f.param(4));
            }
            return f.call("volumeSample", f.i(stack), p.x().id(), p.y().id(), p.z().id(), f.d(n.xzScale()), f.d(n.yScale()));
        }

        private int blend(BlendedNoise b, Position p) {
            if (!lattice || !p.equals(origin)) throw unsupported("blended noise outside the corner lattice");
            if (blended == null) {
                model.blended(b);
                blended = b;
            } else if (!blended.equals(b)) {
                throw unsupported("multiple blended noise configurations");
            }
            double xs = 684.412 * b.xzScale();
            double ys = 684.412 * b.yScale();
            int main = model.axisSite(-1, xs / b.xzFactor(), ys / b.yFactor());
            int min = model.axisSite(-2, xs, ys);
            int max = model.axisSite(-3, xs, ys);
            return f.call("blendNoise", f.i(main), f.i(min), f.i(max), f.param(3), f.param(4));
        }

        private int divide(int a, int b) { return f.asFloat(f.div(f.asDouble(a), f.asDouble(b))); }

        private int binary(BinaryFunction b, Position p) {
            var left = b.left();
            var right = b.right();
            boolean leftConstant = left instanceof ConstantFunction;
            boolean rightConstant = right instanceof ConstantFunction;
            int a = sample(left, p);
            if (b.type() == BinaryFunction.Type.DIV && !leftConstant && right instanceof ConstantFunction c) {
                return f.mul(a, f.f(1.0f / c.value()));
            }
            int r = sample(right, p);
            return switch (b.type()) {
                case ADD -> leftConstant ? f.add(r, a) : f.add(a, r);
                case SUB -> !leftConstant && right instanceof ConstantFunction c ? f.add(a, f.f(-c.value())) : f.sub(a, r);
                case MUL, DIV -> {
                    int value = b.type() == BinaryFunction.Type.DIV ? divide(a, r) : leftConstant ? f.mul(r, a) : f.mul(a, r);
                    yield point && !leftConstant && !rightConstant ? f.select(f.eq(a, f.f(0.0f)), f.f(0.0f), value) : value;
                }
                case MIN, MAX -> {
                    boolean min = b.type() == BinaryFunction.Type.MIN;
                    int first = leftConstant ? r : a;
                    int second = leftConstant ? a : r;
                    int value = point ? pointExtreme(min, first, second) : min ? f.min(first, second) : f.max(first, second);
                    if (point && !leftConstant && !rightConstant) {
                        int bound = f.f(min ? right.range().min() : right.range().max());
                        value = f.select(min ? f.le(a, bound) : f.ge(a, bound), a, value);
                    }
                    yield value;
                }
            };
        }

        private int pointExtreme(boolean min, int a, int b) {
            int signedZero = min ? f.neg(f.add(f.neg(a), f.neg(b))) : f.add(a, b);
            int bothZero = f.and(f.eq(a, f.f(0.0f)), f.eq(b, f.f(0.0f)));
            int ordinary = min ? f.min(a, b) : f.max(a, b);
            return f.select(f.not(f.eq(b, b)), f.select(f.eq(a, a), b, a), f.select(bothZero, signedZero, ordinary));
        }

        private int clamp(int x, float min, float max) {
            if (Float.isNaN(min) || Float.isNaN(max) || Float.compare(min, max) > 0) {
                throw unsupported("invalid clamp bounds");
            }
            int lo = f.f(min), hi = f.f(max);
            int below = Float.floatToRawIntBits(min) == 0 ? f.le(x, lo) : f.lt(x, lo);
            int above = Float.floatToRawIntBits(max) == Integer.MIN_VALUE ? f.ge(x, hi) : f.gt(x, hi);
            return f.select(below, lo, f.select(above, hi, x));
        }

        private int unary(UnaryFunction u, Position p) {
            int x = sample(u.input(), p);
            int zero = f.f(0.0f);
            return switch (u.type()) {
                case ABS -> f.abs(x);
                case SQUARE -> f.mul(x, x);
                case CUBE -> f.mul(f.mul(x, x), x);
                case SQRT -> f.call("densitySqrt", x);
                case HALF_NEGATIVE -> f.select(f.gt(x, zero), x, f.mul(x, f.f(0.5f)));
                case QUARTER_NEGATIVE -> f.select(f.gt(x, zero), x, f.mul(x, f.f(0.25f)));
                case RECIPROCAL -> divide(f.f(1.0f), x);
                case NEGATE -> f.neg(x);
                case SQUEEZE -> f.call("squeeze", x);
                case SIGN -> f.select(f.lt(x, zero), f.f(-1.0f), f.select(f.gt(x, zero), f.f(1.0f), x));
                case LOG -> throw unsupported("logarithmic density function");
            };
        }

        private int lerp(LerpFunction l, Position p) {
            int t = sample(l.alpha(), p), a = sample(l.first(), p), b = sample(l.second(), p);
            return f.select(f.eq(t, f.f(0.0f)), a, f.select(f.eq(t, f.f(1.0f)), b, f.call("lp", t, a, b)));
        }

        private int intervals(IntervalSelectFunction i, Position p) {
            int v = sample(i.input(), p);
            int end = i.thresholds().size();
            int selected = sample(i.functions().get(end), p);
            for (int j = end - 1; j >= 0; j--) {
                selected = f.select(f.lt(v, f.f(i.thresholds().getFloat(j))), sample(i.functions().get(j), p), selected);
            }
            return selected;
        }

        private int spline(SplineFunction spline, Position p) {
            var plan = splines.computeIfAbsent(spline, DensityBackend.this::packSpline);
            var knot = plan.root();
            if (knot.child() < 0) return f.f(knot.value());
            var coords = plan.coordinates();
            int[] args = new int[3 + MAX_SPLINE_COORDINATES];
            args[0] = f.i(knot.child());
            args[1] = f.i(knot.count());
            args[2] = f.i(knot.coordinate());
            for (int i = 0; i < MAX_SPLINE_COORDINATES; i++) {
                args[3 + i] = i < coords.size() ? sample(coords.get(i), p) : f.f(0.0f);
            }
            return f.call("splineValue", args);
        }
    }

    private record Knot(int child, int count, int coordinate, float value) {}
    private record SplinePlan(Knot root, List<DensityFunction> coordinates) {}

    private SplinePlan packSpline(SplineFunction spline) {
        var coords = new LinkedHashMap<DensityFunction, Integer>();
        var root = packSpline(spline.spline(), coords, 0);
        return new SplinePlan(root, List.copyOf(coords.keySet()));
    }

    private Knot packSpline(CubicSpline<SplineFunction.Coordinate> spline, Map<DensityFunction, Integer> coords, int depth) {
        if (spline instanceof CubicSpline.Constant<SplineFunction.Coordinate> constant) {
            return new Knot(-1, 0, 0, constant.value());
        }
        if (!(spline instanceof CubicSpline.Multipoint<SplineFunction.Coordinate> points)) {
            throw unsupported("spline type " + spline.getClass().getName());
        }
        if (depth == MAX_SPLINE_DEPTH) throw unsupported("spline nesting exceeds four levels");
        int coordinate = coords.computeIfAbsent(points.coordinate().function(), ignored -> coords.size());
        if (coordinate == MAX_SPLINE_COORDINATES) throw unsupported("spline uses more than four coordinates");
        int start = knotCount;
        int count = points.values().size();
        knotCount += count;
        if (count == 0 || knotCount > MAX_SPLINE_KNOTS) throw unsupported("spline knot table capacity exceeded");
        for (int i = 0; i < count; i++) {
            Knot child = packSpline(points.values().get(i), coords, depth + 1);
            int offset = SPLINE_ADDRESS + (start + i) * SPLINE_KNOT_BYTES;
            model.seed.putInt(offset, child.child());
            model.seed.putInt(offset + 4, child.count());
            model.seed.putInt(offset + 8, child.coordinate());
            model.seed.putFloat(offset + 12, child.value());
            model.seed.putFloat(offset + 16, points.locations()[i]);
            model.seed.putFloat(offset + 20, points.derivatives()[i]);
        }
        return new Knot(start, count, coordinate, 0.0f);
    }
}
