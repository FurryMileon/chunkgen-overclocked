// SPDX-License-Identifier: LGPL-3.0-only
package io.github.furrymileon.overclocked.mixin.lux;

import ca.spottedleaf.starlight.common.light.SkyStarLightEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(SkyStarLightEngine.class)
public interface InitialSky {
    @Invoker("checkNullSection") boolean overclocked$checkNull(int x, int y, int z, boolean extrude);
}
