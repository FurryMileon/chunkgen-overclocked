package io.github.furrymileon.overclocked.gpu;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.Noises;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.material.condition.AbovePreliminarySurfaceCondition;
import net.minecraft.world.level.levelgen.material.condition.BiomeCondition;
import net.minecraft.world.level.levelgen.material.condition.HoleCondition;
import net.minecraft.world.level.levelgen.material.condition.MaterialCondition;
import net.minecraft.world.level.levelgen.material.condition.NoiseThresholdCondition;
import net.minecraft.world.level.levelgen.material.condition.NotCondition;
import net.minecraft.world.level.levelgen.material.condition.SteepCondition;
import net.minecraft.world.level.levelgen.material.condition.StoneDepthCondition;
import net.minecraft.world.level.levelgen.material.condition.VerticalGradientCondition;
import net.minecraft.world.level.levelgen.material.condition.WaterCondition;
import net.minecraft.world.level.levelgen.material.condition.YCondition;
import net.minecraft.world.level.levelgen.material.rule.BandlandsRule;
import net.minecraft.world.level.levelgen.material.rule.BlockRule;
import net.minecraft.world.level.levelgen.material.rule.ConditionRule;
import net.minecraft.world.level.levelgen.material.rule.MaterialRule;
import net.minecraft.world.level.levelgen.material.rule.OreVeinRule;
import net.minecraft.world.level.levelgen.material.rule.SequenceRule;
import net.minecraft.world.level.levelgen.placement.CaveSurface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;

final class SurfaceBackend {
    private static final int NO_MATCH = -1, FALLBACK = -2;
    static final int ORE_SLOTS = 8;
    private static final int CHUNK = 0, X = 1, Y = 2, Z = 3, BIOME = 4, GX = 5, GZ = 6;
    private static final int ABOVE = 7, BELOW = 8, WATER = 9, DEPTH = 10, SECONDARY = 11, PRELIMINARY = 12;

    // The compact shader is preferable to hundreds of inlined noise stacks on pack graphs.
    private static final int INLINE_LIMIT = 512;
    private static final int RETURN = 1, BAND = 2, ORE = 3, SURFACE = 4, HOLE = 5, STEEP = 6,
            STONE = 7, WATER_LEVEL = 8, Y_LEVEL = 9, BIOME_SET = 10, THRESHOLD = 11, GRADIENT = 12;
    private static final Rule EMPTY = new Rule(fn -> {}, program -> {}, false);
    private static final Rule UNSUPPORTED = result(FALLBACK);

    private final Rule root;
    private final List<OreVeinRule> ores;
    private final int supportedRules;
    private final int totalRules;
    private final int prunedRules;
    final ByteBuffer table;

    SurfaceBackend(TerrainModel model) {
        MaterialRule rule = model.settings.materialRule().value();
        Planner planner = new Planner(model);
        int synthetic = 0;
        if (rule.getClass().getName().equals("terrablender.worldgen.surface.NamespacedSurfaceRuleSource")) {
            model.namespaced = true;
            try {
                var base = (MaterialRule) rule.getClass().getMethod("base").invoke(rule);
                var overrides = (Map<?, ?>) rule.getClass().getMethod("sources").invoke(rule);
                var sequence = new ArrayList<MaterialRule>();
                for (var entry : overrides.entrySet()) {
                    var group = model.biomes.stream().filter(b -> b.unwrapKey().orElseThrow().identifier()
                            .getNamespace().equals(entry.getKey())).toList();
                    sequence.add(new ConditionRule(new BiomeCondition(HolderSet.direct(group)), (MaterialRule) entry.getValue()));
                }
                sequence.add(base);
                rule = new SequenceRule(sequence);
                synthetic = overrides.size();
            } catch (ReflectiveOperationException | ClassCastException ex) {
                throw new IllegalArgumentException("unsupported namespaced material rule", ex);
            }
        }
        int inventory = planner.inventory(rule);
        totalRules = inventory - synthetic;
        root = planner.lower(rule);
        ores = List.copyOf(planner.ores);
        supportedRules = planner.supported - synthetic;
        prunedRules = planner.pruned;
        if (totalRules > INLINE_LIMIT) {
            var program = new Program(inventory + 1);
            root.encode.accept(program);
            program.append(RETURN, NO_MATCH);
            table = program.bytes.flip().asReadOnlyBuffer();
        } else table = null;
    }

    List<OreVeinRule> ores() {
        return ores;
    }

    int supportedRules() {
        return supportedRules;
    }

    int totalRules() {
        return totalRules;
    }

    int prunedRules() { return prunedRules; }

    // Each forward-only instruction has one false edge and at most a 256-bit biome mask.
    private static final class Program {
        final ByteBuffer bytes;

        Program(int capacity) {
            bytes = ByteBuffer.allocate(Math.multiplyExact(capacity, 40)).order(ByteOrder.LITTLE_ENDIAN);
        }

        int append(int op, int... args) {
            int start = bytes.position();
            bytes.putInt(op).putInt(0);
            for (int v : args) bytes.putInt(v);
            bytes.position(start + 40);
            return start;
        }

        void when(Test test, Rule then) {
            int start = append(test.code, test.args);
            then.encode.accept(this);
            bytes.putInt(start + Integer.BYTES, bytes.position() / Integer.BYTES);
        }
    }

    void emit(Spirv module) {
        if (table != null) return;
        module.replace("material", fn -> {
            root.emit().accept(fn);
            if (!root.terminal()) fn.ret(fn.i(NO_MATCH));
        });
    }

    private record Rule(Consumer<Spirv.Fn> emit, Consumer<Program> encode, boolean terminal) {}

    private record Test(int code, ToIntFunction<Spirv.Fn> emit, int... args) {
        static final Test TRUE = new Test(0, null);
        static final Test FALSE = new Test(0, null);
        static final Test UNKNOWN = new Test(0, null);
    }

    private static Rule result(int state) {
        return new Rule(fn -> fn.ret(fn.i(state)), p -> p.append(RETURN, state), true);
    }

    private static final class Planner {
        private final TerrainModel model;
        private final int maxY;
        private final List<OreVeinRule> ores = new ArrayList<>(ORE_SLOTS);
        private final Set<DensityFunction> prefilledOreFields = new HashSet<>();
        private int supported, pruned;

        private Planner(TerrainModel model) {
            this.model = model;
            maxY = model.minY + model.height - 1;
        }

        private int inventory(MaterialRule rule) {
            return switch (rule) {
                case MaterialRule.HolderHolder(var holder) -> 1 + inventory(holder.value());
                case ConditionRule c -> 1 + inventory(c.thenRun());
                case SequenceRule s -> {
                    int count = 1;
                    for (MaterialRule child : s.sequence()) count += inventory(child);
                    yield count;
                }
                case OreVeinRule o -> {
                    prefilledOreFields.add(o.density());
                    prefilledOreFields.add(o.richness());
                    yield 1;
                }
                default -> 1;
            };
        }

        private Rule lower(MaterialRule rule) {
            Rule lowered;
            try {
                lowered = switch (rule) {
                    case MaterialRule.HolderHolder(var holder) -> lower(holder.value());
                    case ConditionRule c -> conditional(c);
                    case SequenceRule s -> sequence(s);
                    case BlockRule b -> result(model.block(b.resultState()));
                    case BandlandsRule b -> {
                        model.noise(Noises.CLAY_BANDS_OFFSET);
                        yield new Rule(fn -> fn.ret(fn.call("band", fn.param(X), fn.param(Y), fn.param(Z))),
                                p -> p.append(BAND), true);
                    }
                    case OreVeinRule o -> ore(o);
                    default -> UNSUPPORTED;
                };
            } catch (IllegalArgumentException unrepresentable) {
                return UNSUPPORTED;
            }
            if (lowered != UNSUPPORTED) supported++;
            return lowered;
        }

        private Rule sequence(SequenceRule sequence) {
            List<Rule> steps = new ArrayList<>();
            for (MaterialRule child : sequence.sequence()) {
                Rule step = lower(child);
                if (step != EMPTY) steps.add(step);
                if (step.terminal()) break;
            }
            if (steps.isEmpty()) return EMPTY;
            if (steps.size() == 1) return steps.getFirst();
            return new Rule(fn -> {
                for (Rule step : steps) step.emit().accept(fn);
            }, program -> {
                for (Rule step : steps) step.encode.accept(program);
            }, steps.getLast().terminal());
        }

        private Rule conditional(ConditionRule rule) {
            var test = condition(rule.ifTrue());
            if (test == Test.UNKNOWN) return UNSUPPORTED;
            if (test == Test.FALSE) {
                pruned += inventory(rule.thenRun());
                return EMPTY;
            }
            Rule then = lower(rule.thenRun());
            if (test == Test.TRUE || then == EMPTY) return then;
            return new Rule(fn -> fn.when(test.emit.applyAsInt(fn), () -> then.emit().accept(fn)),
                    p -> p.when(test, then), false);
        }

        private Rule ore(OreVeinRule ore) {
            // Vanilla shares ore getters by density function, including their prefilled values.
            if (prefilledOreFields.contains(ore.fillerGap())) return UNSUPPORTED;
            int slot = 0;
            while (slot < ores.size()) {
                OreVeinRule other = ores.get(slot);
                if (other.density().equals(ore.density()) && other.richness().equals(ore.richness())
                        && other.fillerGap().equals(ore.fillerGap())) break;
                slot++;
            }
            if (slot == ORE_SLOTS) return UNSUPPORTED;
            int normal = model.block(ore.oreBlock());
            int raw = model.block(ore.rawOreBlock());
            int filler = model.block(ore.fillerBlock());
            if (slot == ores.size()) ores.add(ore);
            int kind = slot;
            return new Rule(fn -> {
                int state = fn.call("ore", fn.i(kind), fn.param(X), fn.param(Y), fn.param(Z), fn.param(CHUNK),
                        fn.i(normal), fn.i(raw), fn.i(filler), fn.f(ore.rawOreChance()));
                fn.when(fn.ne(state, fn.i(NO_MATCH)), () -> fn.ret(state));
            }, p -> p.append(ORE, kind, normal, raw, filler, Float.floatToRawIntBits(ore.rawOreChance())), false);
        }

        private Test condition(MaterialCondition condition) {
            return switch (condition) {
                case MaterialCondition.HolderHolder(var holder) -> condition(holder.value());
                case NotCondition n -> negate(condition(n.target()));
                case AbovePreliminarySurfaceCondition a -> new Test(SURFACE, fn -> fn.ge(fn.param(Y), fn.param(PRELIMINARY)));
                case BiomeCondition b -> biome(b);
                case HoleCondition h -> new Test(HOLE, fn -> fn.le(fn.param(DEPTH), fn.i(0)));
                case NoiseThresholdCondition n -> threshold(n);
                case SteepCondition s -> new Test(STEEP,
                        fn -> fn.or(fn.le(fn.param(GX), fn.i(-4)), fn.ge(fn.param(GZ), fn.i(4))));
                case StoneDepthCondition s -> new Test(STONE, fn -> stoneDepth(fn, s), s.offset(),
                        s.addSurfaceDepth() ? 1 : 0, s.secondaryDepthRange(), s.surfaceType() == CaveSurface.CEILING ? 1 : 0);
                case VerticalGradientCondition g -> gradient(g);
                case WaterCondition w -> new Test(WATER_LEVEL, fn -> water(fn, w), w.offset(),
                        w.surfaceDepthMultiplier(), w.addStoneDepth() ? 1 : 0);
                case YCondition y -> yAbove(y);
                default -> Test.UNKNOWN;
            };
        }

        private Test biome(BiomeCondition condition) {
            long[] mask = new long[NoiseSeed.MAX_BIOMES / Long.SIZE];
            int matches = 0;
            for (Holder<Biome> biome : model.biomes) {
                if (!condition.biomes().contains(biome)) continue;
                int id = model.biome(biome);
                mask[id >>> 6] |= 1L << (id & 63);
                matches++;
            }
            if (matches == 0) return Test.FALSE;
            if (matches == model.biomes.size()) return Test.TRUE;
            int[] words = new int[8];
            for (int i = 0; i < mask.length; i++) {
                words[2 * i] = (int) mask[i];
                words[2 * i + 1] = (int) (mask[i] >>> 32);
            }
            return new Test(BIOME_SET, fn -> fn.call("inBiome", fn.param(BIOME),
                    fn.u64(mask[0]), fn.u64(mask[1]), fn.u64(mask[2]), fn.u64(mask[3])), words);
        }

        private Test threshold(NoiseThresholdCondition condition) {
            double min = condition.minThreshold(), max = condition.maxThreshold();
            if (Double.isNaN(min) || Double.isNaN(max) || min > max) return Test.FALSE;
            int id = model.noise(condition.noise());
            long lo = Double.doubleToRawLongBits(min), hi = Double.doubleToRawLongBits(max);
            return new Test(THRESHOLD, fn -> fn.call("threshold", fn.i(id), fn.param(X),
                    condition.is3d() ? fn.param(Y) : fn.i(0), fn.param(Z), fn.d(min), fn.d(max)),
                    id, condition.is3d() ? 1 : 0, (int) lo, (int) (lo >>> 32), (int) hi, (int) (hi >>> 32));
        }

        private Test gradient(VerticalGradientCondition condition) {
            int lower = condition.trueAtAndBelow().resolveY(model.anchors);
            int upper = condition.falseAtAndAbove().resolveY(model.anchors);
            if (lower >= maxY) return Test.TRUE;
            if (model.minY > lower && model.minY >= upper) return Test.FALSE;
            if ((long) lower + 1 >= upper)
                return new Test(GRADIENT, fn -> fn.le(fn.param(Y), fn.i(lower)), 0, lower, upper);
            int id = model.gradient(condition.randomName());
            return new Test(GRADIENT, fn -> fn.call("vertical", fn.i(id), fn.param(X),
                    fn.param(Y), fn.param(Z), fn.i(lower), fn.i(upper)), id, lower, upper);
        }

        private Test yAbove(YCondition condition) {
            int anchor = condition.anchor().resolveY(model.anchors);
            int multiplier = condition.surfaceDepthMultiplier();
            if (multiplier == 0 && !condition.addStoneDepth()) {
                if (anchor <= model.minY) return Test.TRUE;
                if (anchor > maxY) return Test.FALSE;
            }
            return new Test(Y_LEVEL, fn -> fn.ge(stoneAdjustedY(fn, condition.addStoneDepth()),
                    depthAdjusted(fn, fn.i(anchor), multiplier)), anchor, multiplier, condition.addStoneDepth() ? 1 : 0);
        }
    }

    private static Test negate(Test test) {
        if (test == Test.TRUE) return Test.FALSE;
        if (test == Test.FALSE) return Test.TRUE;
        if (test == Test.UNKNOWN) return test;
        return new Test(-test.code, fn -> fn.not(test.emit.applyAsInt(fn)), test.args);
    }

    private static int water(Spirv.Fn fn, WaterCondition condition) {
        int water = fn.param(WATER);
        int level = condition.offset() == 0 ? water : fn.add(water, fn.i(condition.offset()));
        return fn.or(fn.eq(water, fn.i(Integer.MIN_VALUE)),
                fn.ge(stoneAdjustedY(fn, condition.addStoneDepth()), depthAdjusted(fn, level, condition.surfaceDepthMultiplier())));
    }

    private static int stoneAdjustedY(Spirv.Fn fn, boolean addStoneDepth) {
        int y = fn.param(Y);
        return addStoneDepth ? fn.add(y, fn.param(ABOVE)) : y;
    }

    private static int depthAdjusted(Spirv.Fn fn, int base, int multiplier) {
        if (multiplier == 0) return base;
        int depth = fn.param(DEPTH);
        return fn.add(base, multiplier == 1 ? depth : fn.mul(depth, fn.i(multiplier)));
    }

    private static int stoneDepth(Spirv.Fn fn, StoneDepthCondition condition) {
        int limit = depthAdjusted(fn, fn.i(1 + condition.offset()), condition.addSurfaceDepth() ? 1 : 0);
        if (condition.secondaryDepthRange() != 0) {
            int alpha = fn.mul(fn.add(fn.param(SECONDARY), fn.d(1.0)), fn.d(0.5));
            int secondary = fn.mul(alpha, fn.d(condition.secondaryDepthRange()));
            int clamped = fn.clamp(secondary, fn.d(Integer.MIN_VALUE), fn.d(Integer.MAX_VALUE));
            limit = fn.add(limit, fn.asInt(fn.select(fn.eq(secondary, secondary), clamped, fn.d(0.0))));
        }
        return fn.le(fn.param(condition.surfaceType() == CaveSurface.CEILING ? BELOW : ABOVE), limit);
    }
}
