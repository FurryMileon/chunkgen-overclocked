package io.github.furrymileon.overclocked.gpu;

import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.synth.SimplexNoise;

import java.nio.ByteBuffer;

public final class EndHeight {
    private static final int PERMUTATION_OFFSET = NoiseSeed.END_PERMUTATION;

    private EndHeight() {}

    public static void fill(ByteBuffer seed, long worldSeed) {
        var random = new LegacyRandomSource(worldSeed);
        random.consumeCount(17292);
        new EndSimplex(random).writePermutation(seed);
    }

    private static final class EndSimplex extends SimplexNoise {
        private EndSimplex(LegacyRandomSource random) {
            super(random, true);
        }

        private void writePermutation(ByteBuffer seed) {
            seed.put(PERMUTATION_OFFSET, perms, 0, 256);
        }
    }
}
