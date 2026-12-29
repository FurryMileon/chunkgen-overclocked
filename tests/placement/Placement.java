package placementcheck;

import com.mojang.datafixers.util.Pair;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.BooleanSupplier;

@Mixin(MinecraftServer.class)
abstract class Placement {
    @Unique private boolean checked;

    @Inject(method = "tickChildren", at = @At("HEAD"))
    private void checkPlacement(BooleanSupplier more, CallbackInfo ci) throws Exception {
        if (checked || !Files.exists(Path.of("bench.start"))) return;
        checked = true;
        var world = ((MinecraftServer) (Object) this).overworld();
        var pos = new BlockPos(8, 304, 8);
        world.setBlock(pos.above(), Blocks.AIR.defaultBlockState(), 2);
        for (int i = 0; i < 3; i++) world.setBlock(pos.below(i), Blocks.STONE.defaultBlockState(), 2);
        var type = Class.forName("com.telepathicgrunt.repurposedstructures.world.features.NbtFeature");
        var settings = type.getDeclaredField("placementSettings");
        settings.setAccessible(true);
        var prototype = (StructurePlaceSettings) settings.get(null);
        var pending = prototype.getProcessors().iterator();
        var before = List.copyOf(prototype.getProcessors());
        var processor = Identifier.withDefaultNamespace("mossify_10_percent");
        var entries = List.of(Pair.of(Identifier.withDefaultNamespace("bastion/blocks/gold"), 1));
        var feature = (Feature) type.getConstructor(boolean.class, int.class, List.class, Identifier.class)
                .newInstance(true, 0, entries, processor);
        if (!feature.place(world, world.getChunkSource().getGenerator(), RandomSource.create(32L), pos))
            throw new AssertionError("Feature rejected fixture");
        if (!world.getBlockState(pos).is(Blocks.JIGSAW))
            throw new AssertionError("Unexpected template result: " + world.getBlockState(pos));
        if (pending.next() != before.getFirst() || !prototype.getProcessors().equals(before))
            throw new AssertionError("Template processors leaked into another placement");
        Files.writeString(Path.of("placement.ok"), "Independent processors\n");
    }
}
