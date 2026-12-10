// SPDX-License-Identifier: GPL-3.0-only
package baritone.pathing.movement.movements;

import static baritone.api.pathing.movement.ActionCosts.COST_INF;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import baritone.pathing.movement.MovementHelper;

/**
 * 1 格正跳登上耕地的代价比对：无跳跃提升时回落高度小于半格不会踩塌耕地，按两倍耕地行走惩罚放行；
 * 带有跳跃提升效果时回落会踩塌耕地，仍按不可走拒绝；普通实心方块上坡不附带耕地惩罚。
 */
class MovementAscendFarmlandTest {

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void 无跳跃提升时一格正跳上耕地给有限高惩罚_不直接封死() {
        double farmlandPenalty = MovementAscend.farmlandAscendPenalty(false, Blocks.FARMLAND.defaultBlockState());
        double stonePenalty = MovementAscend.farmlandAscendPenalty(false, Blocks.STONE.defaultBlockState());
        assertEquals(0.0, stonePenalty);
        assertTrue(farmlandPenalty < COST_INF, "无跳跃提升时上耕地应放行而非不可达");
        assertTrue(farmlandPenalty >= MovementHelper.FARMLAND_WALK_PENALTY * 2.0,
                "上耕地惩罚应显著高于普通方块：" + farmlandPenalty);
    }

    @Test
    void 带有跳跃提升时一格正跳上耕地仍返回不可达() {
        assertEquals(COST_INF, MovementAscend.farmlandAscendPenalty(true, Blocks.FARMLAND.defaultBlockState()));
    }
}
