package densitycheck;

import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.CubicSpline;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunctions;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.densityfunction.TilingMode;
import net.minecraft.world.level.levelgen.densityfunction.op.SplineFunction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.BooleanSupplier;

@Mixin(MinecraftServer.class)
abstract class Samples {
    @Unique private boolean sampled;

    @Inject(method = "tickChildren", at = @At("HEAD"))
    private void sampleDensities(BooleanSupplier more, CallbackInfo callback) throws Exception {
        if (sampled) return;
        sampled = true;
        var source = ((MinecraftServer) (Object) this).overworld().getChunkSource();
        var random = source.randomState();
        var router = ((NoiseBasedChunkGenerator) source.getGenerator()).generatorSettings().value().noiseRouter();
        DensityFunction x = DensityFunctions.gradient(Direction.Axis.X, TilingMode.CLAMP_TO_EDGE, -32, 32, -2f, 2f);
        DensityFunction y = DensityFunctions.gradient(Direction.Axis.Y, TilingMode.CLAMP_TO_EDGE, -16, 16, -1f, 1f);
        var cached = DensityFunctions.cache(x.add(y).mul(-0.875f));
        var spline = DensityFunctions.spline(CubicSpline.builder(new SplineFunction.Coordinate(x))
                .addPoint(-1f, 1f, 0.5f).addPoint(-0.5f, 0f, 0.75f).addPoint(0f, -0f)
                .addPoint(0.5f, 0.2f, -0.1f).addPoint(1f, -1f, 2f).build());
        var functions = List.of(router.temperature(), router.vegetation(), router.continents(), router.erosion(),
                router.depth(), router.ridges(), router.chunkSurfaceLevel(), router.finalDensity(), spline,
                cached.add(y).mul(cached).square().add(x).abs(), x.mul(-1f).add(-0f).mul(2f),
                DensityFunctions.constant(-0f).mul(2f).mul(x).add(-0f).mul(-1f),
                DensityFunctions.min(cached, y).add(DensityFunctions.max(cached, x)),
                DensityFunctions.rangeChoice(y, -1f, 1f, x.mul(1.125f), cached),
                DensityFunctions.rangeChoice(x, -2f, 2.5f, spline, cached));
        try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(Path.of("density.bin"))))) {
            for (var volume : List.of(new DensityVolume(5, 49, 5, -16, -64, -32, 4, 8, 4),
                    new DensityVolume(9, 17, 3, -32, -16, -5, 8, 2, 3),
                    new DensityVolume(4, 3, 4, 43963, -33, -36755, 4, 4, 4))) {
                var context = SamplerContext.builder().enableCaches().build();
                var data = DensityBuffer.createUnpooled(volume.size());
                for (var function : functions) {
                    var sampler = random.getSampler(function);
                    sampler.sampleVolume(context, data, volume);
                    for (int i = 0; i < volume.size(); i++) out.writeInt(Float.floatToRawIntBits(data.get(i)));
                    for (int i = 0; i < volume.sizeX(); i++) {
                        for (int j = 0; j < volume.sizeY(); j++) {
                            float value = sampler.sampleValue(SamplerContext.EMPTY_UNCACHED,
                                    volume.blockX(i), volume.blockY(j), volume.blockZ(0));
                            out.writeInt(Float.floatToRawIntBits(value));
                        }
                    }
                }
            }
        }
    }
}
