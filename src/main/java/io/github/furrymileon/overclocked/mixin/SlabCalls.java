package io.github.furrymileon.overclocked.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

@Pseudo
@Mixin(targets = "net.countered.terrainslabs.feature.generation.SlabFeature", remap = false)
abstract class SlabCalls {}
