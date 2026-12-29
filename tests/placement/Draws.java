package drawcheck;

import net.minecraft.world.level.levelgen.WorldgenRandom;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

@Mixin(WorldgenRandom.class)
abstract class Draws {
    @Unique private ByteBuffer record;

    @Inject(method = "setDecorationSeed", at = @At("RETURN"))
    private void trace(long seed, int x, int z, CallbackInfoReturnable<Long> result) {
        record = x == Integer.getInteger("probe.x") && z == Integer.getInteger("probe.z") ? ByteBuffer.allocate(8) : null;
    }

    @Inject(method = "next", at = @At("RETURN"))
    private void draw(int bits, CallbackInfoReturnable<Integer> result) throws IOException {
        if (record == null) return;
        record.putInt(0, bits).putInt(4, result.getReturnValueI());
        Files.write(Path.of("draws.bin"), record.array(), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }
}
