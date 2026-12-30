package io.github.furrymileon.overclocked.climate;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.NoiseBiomeResolver;

public final class QuartPoints implements NoiseBiomeResolver {
    private final NoiseBiomeResolver original;
    private final Climate.Sampler sampler;
    private final int minX, minY, minZ, width, height, length;
    private final Climate.TargetPoint[] points;

    public QuartPoints(NoiseBiomeResolver original, Climate.Sampler sampler, int x, int y, int z, int w, int h, int l) {
        this.original = original;
        this.sampler = sampler;
        minX = x;
        minY = y;
        minZ = z;
        width = w;
        height = h;
        length = l;
        points = new Climate.TargetPoint[w * h * l];
    }

    public Climate.TargetPoint sample(Climate.Sampler source, int x, int y, int z) {
        int dx = x - minX, dy = y - minY, dz = z - minZ;
        if (source != sampler || (dx | dy | dz) < 0 || dx >= width || dy >= height || dz >= length)
            return source.sample(x, y, z);
        int index = (dx * length + dz) * height + dy;
        var point = points[index];
        if (point == null) points[index] = point = source.sample(x, y, z);
        return point;
    }

    @Override public Holder<Biome> getNoiseBiome(int x, int y, int z) {
        return original.getNoiseBiome(x, y, z);
    }
}
