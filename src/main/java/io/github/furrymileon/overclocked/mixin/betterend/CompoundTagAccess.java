package io.github.furrymileon.overclocked.mixin.betterend;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.Map;

@Mixin(CompoundTag.class)
public interface CompoundTagAccess {
    @Accessor("tags") Map<String, Tag> chunkgen$tags();

    @Invoker("<init>")
    static CompoundTag chunkgen$create(Map<String, Tag> tags) { throw new AssertionError(); }
}
