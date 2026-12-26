// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import org.maiwithu.maicraft.behavior.experience.ActionCosts.Activity;

/** 出行步行报价按维度分开：在别处学到的路况不改当前维度的报价，同一段只按实际记录一次。 */
class RouteCostDimensionTest {
    @Test
    void 另一维度的步行经历不改当前维度报价_同维度实测才更新() {
        long[] now = {1000};
        var history = new ActionExperience(() -> now[0], () -> {}, new ExperienceModel());
        var collector = new AttemptCollector(history, AttemptLog.NONE, () -> now[0], ExperienceMode.APPLY);
        var costs = new ActionCosts(() -> now[0], () -> {}, collector);
        BlockPos from = new BlockPos(0, 64, 0);
        BlockPos to = new BlockPos(32, 64, 0);
        RouteCost over = RouteCost.of(Activity.TRAVEL, "minecraft:overworld", "WALK", from, to, 100);
        RouteCost nether = RouteCost.of(Activity.TRAVEL, "minecraft:the_nether", "WALK", from, to, 100);
        double netherBefore = nether.price(costs);
        double overBefore = over.price(costs);
        over.finish(costs, 400, false);
        assertEquals(netherBefore, nether.price(costs), 1e-9, "另一维度的经历不改本维度报价");
        assertTrue(over.price(costs) > overBefore, "同维度实测慢于报价后应抬高预测");
        assertTrue(history.size() >= 1);
    }
}
