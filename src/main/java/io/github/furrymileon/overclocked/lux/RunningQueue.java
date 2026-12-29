// SPDX-License-Identifier: LGPL-3.0-only
package io.github.furrymileon.overclocked.lux;

import ca.spottedleaf.starlight.common.light.StarLightInterface.LightQueue.ChunkTasks;

public interface RunningQueue {
    void overclocked$finished(ChunkTasks task);
}
