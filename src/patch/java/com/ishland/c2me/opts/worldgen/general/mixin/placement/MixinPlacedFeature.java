/*
 * SPDX-License-Identifier: LGPL-3.0-only
 *
 * This file is a part of Concurrent Chunk Management Engine,
 * a mod designed to improve the chunk performance of Minecraft.
 *
 * Copyright (c) 2021-2026 ishland
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as
 * published by the Free Software Foundation, version 3 only.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.ishland.c2me.opts.worldgen.general.mixin.placement;

import com.ishland.c2me.opts.worldgen.general.common.placement.PlacementPlan;
import net.minecraft.world.gen.placementmodifier.PlacementModifier;
import java.util.List;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.world.gen.feature.PlacedFeature;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(value = PlacedFeature.class, priority = 1000)
public abstract class MixinPlacedFeature implements PlacementPlan.Owner {
    @Unique private volatile PlacementPlan c2me$plan;

    @Override public PlacementPlan c2me$plan(List<PlacementModifier> chain) {
        var plan = c2me$plan;
        if (plan == null || !plan.boundTo(chain)) c2me$plan = plan = new PlacementPlan(chain);
        return plan;
    }
    @Unique private int c2me$hash;

    @WrapMethod(method = "hashCode", require = 0, expect = 0)
    private int c2me$hashOnce(Operation<Integer> original) {
        int hash = c2me$hash;
        if (hash == 0) c2me$hash = hash = original.call();
        return hash;
    }
}
