package io.github.furrymileon.overclocked.mixin.dh;

import com.seibel.distanthorizons.core.dataObjects.fullData.FullDataPointIdMap;
import com.seibel.distanthorizons.core.dataObjects.fullData.sources.FullDataSourceV2;
import io.github.furrymileon.overclocked.dh.ColumnRuns;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.core.dataObjects.fullData.sources.FullDataSourceV2", remap = false)
abstract class FullDataSourceMixin {
    @Shadow @Final private static ThreadLocal<FullDataPointIdMap> DATA_MAP_FOR_REMAPPING_REF;

    @Inject(method = "removeUnusedIdsAndRemap", at = @At("HEAD"), cancellable = true)
    private void chunkgen$compactPalette(CallbackInfo ci) {
        if (ColumnRuns.compact((FullDataSourceV2) (Object) this, DATA_MAP_FOR_REMAPPING_REF.get())) ci.cancel();
    }
}
