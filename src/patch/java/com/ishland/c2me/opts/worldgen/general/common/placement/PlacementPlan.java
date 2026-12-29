package com.ishland.c2me.opts.worldgen.general.common.placement;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.random.Random;
import net.minecraft.world.gen.feature.Feature;
import net.minecraft.world.gen.feature.FeaturePlacementContext;
import net.minecraft.world.gen.placementmodifier.*;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

public final class PlacementPlan {
    public interface Owner {
        PlacementPlan c2me$plan(List<PlacementModifier> modifiers);
    }

    private static final byte COUNT = 1, SQUARE = 2, RANGE = 3, MAP = 4, BIOME = 5, FILTER = 6, MULTI = 7;
    private final List<PlacementModifier> source;
    private final byte[] code;

    public PlacementPlan(List<PlacementModifier> source) {
        this.source = source;
        code = new byte[source.size()];
        for (int i = 0; i < code.length; i++) {
            code[i] = switch (source.get(i)) {
                case AbstractCountPlacementModifier ignored -> COUNT;
                case SquarePlacementModifier ignored -> SQUARE;
                case HeightRangePlacementModifier ignored -> RANGE;
                case HeightmapPlacementModifier ignored -> MAP;
                case BiomePlacementModifier ignored -> BIOME;
                case AbstractConditionalPlacementModifier ignored -> FILTER;
                default -> MULTI;
            };
        }
    }

    public boolean boundTo(List<PlacementModifier> chain) { return source == chain; }

    public static final class Cursor implements Consumer<BlockPos> {
        private final ArrayList<BlockPos> pending = new ArrayList<>();
        @Override public void accept(BlockPos pos) { pending.add(pos); }
    }

    public boolean place(Cursor cursor, SectionBiomeAgreement biomes, FeaturePlacementContext context,
                         Feature feature, Random random, BlockPos start, int index) {
        int x = start.getX(), y = start.getY(), z = start.getZ();
        BlockPos pos = start;
        for (; index < code.length; index++) {
            PlacementModifier modifier = source.get(index);
            switch (code[index]) {
                case SQUARE -> {
                    x += random.nextInt(16);
                    z += random.nextInt(16);
                    pos = null;
                }
                case RANGE -> {
                    y = ((HeightRangePlacementModifier) modifier).height().get(random, context.verticalAnchorContext());
                    pos = null;
                }
                case MAP -> {
                    y = context.getTopY(((HeightmapPlacementModifier) modifier).heightmap(), x, z);
                    if (y <= context.getBottomY()) return false;
                    pos = null;
                }
                case COUNT -> {
                    if (pos == null) pos = new BlockPos(x, y, z);
                    int count = ((AbstractCountPlacementModifier) modifier).getCount(random, pos);
                    boolean any = false;
                    for (int i = 0; i < count; i++) any |= place(cursor, biomes, context, feature, random, pos, index + 1);
                    return any;
                }
                case BIOME, FILTER -> {
                    if (code[index] == BIOME) {
                        int decision = biomes.test(context, x, y, z);
                        if (decision == SectionBiomeAgreement.NONE) return false;
                        if (decision == SectionBiomeAgreement.ALL) continue;
                    }
                    if (pos == null) pos = new BlockPos(x, y, z);
                    if (!((AbstractConditionalPlacementModifier) modifier).shouldPlace(context, random, pos)) return false;
                }
                case MULTI -> {
                    if (pos == null) pos = new BlockPos(x, y, z);
                    int first = cursor.pending.size();
                    modifier.modify(context, random, pos, cursor);
                    int end = cursor.pending.size();
                    boolean any = false;
                    for (int i = first; i < end; i++) {
                        any |= place(cursor, biomes, context, feature, random, cursor.pending.get(i), index + 1);
                    }
                    while (cursor.pending.size() > first) cursor.pending.removeLast();
                    return any;
                }
            }
        }
        return feature.generate(context.world(), context.generator(), random, pos == null ? new BlockPos(x, y, z) : pos);
    }
}
