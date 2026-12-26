// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 可挤过障碍的算路偏好测试：动物格照常可走（围住也给得出穿过路线），有干净绕行时绕开密集羊群优先。 */
class NavSqueezableRoutePlanningTest {

    private final NavPlanner planner = new NavPlanner();

    /** 路线踏过的所有脚位格（不含起点）。 */
    private static Set<BlockPos> routeCells(NavPlan plan) {
        Set<BlockPos> cells = new HashSet<>();
        for (NavMove move : plan.moves()) {
            cells.add(move.to());
        }
        return cells;
    }

    @Test
    void 羊格不算墙被羊围住也判得出穿过路线() {
        // 单格宽走廊两侧是栅栏（跳不过去），整条走廊挤满羊（无可绕行）：
        // 可挤过的障碍不把路标死，算路照样穿过羊群到达。
        NavWorldSnapshot.Builder builder = NavWorldSnapshot.builder(0, 0, 0, 10, 5, 6)
                .fillAir().fillFloor(0);
        for (int x = 0; x <= 10; x++) {
            builder.setFence(x, 1, 1).setFence(x, 1, 3);
        }
        for (int x = 2; x <= 8; x++) {
            builder.addSqueezableCell(x, 1, 2);
        }
        NavPlan plan = planner.plan(builder.build(), NavPlanRequest.of(
                GoalCompiler.standOn(new BlockPos(8, 1, 2)), new BlockPos(1, 1, 2), TerrainPermit.WALK_ONLY));

        assertEquals(NavPlan.Status.COMPLETE, plan.status(), "被一圈羊围住时仍算得出穿过路线");
        assertTrue(routeCells(plan).contains(new BlockPos(4, 1, 2)), "路线穿过羊占据的格");
    }

    @Test
    void 有干净绕行时路线绕开羊群优先() {
        BlockPos start = new BlockPos(2, 1, 5);
        BlockPos goal = new BlockPos(13, 1, 5);
        NavWorldSnapshot.Builder plain = NavWorldSnapshot.builder(0, 0, 0, 15, 5, 11)
                .fillAir().fillFloor(0);
        NavPlan direct = planner.plan(plain.build(), NavPlanRequest.of(
                GoalCompiler.standOn(goal), start, TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.COMPLETE, direct.status());
        assertTrue(direct.totalCost() > 0);

        // 直路上挤着一排羊：能少走几步绕开时，路线不该再踏进羊占据的格。
        NavWorldSnapshot.Builder flock = NavWorldSnapshot.builder(0, 0, 0, 15, 5, 11)
                .fillAir().fillFloor(0);
        for (int x = 3; x <= 12; x++) {
            flock.addSqueezableCell(x, 1, 5);
        }
        NavPlan detour = planner.plan(flock.build(), NavPlanRequest.of(
                GoalCompiler.standOn(goal), start, TerrainPermit.WALK_ONLY));

        assertEquals(NavPlan.Status.COMPLETE, detour.status(), "绕不开时仍可穿过，这里绕行更近");
        Set<BlockPos> cells = routeCells(detour);
        for (int x = 4; x <= 11; x++) {
            assertTrue(!cells.contains(new BlockPos(x, 1, 5)),
                    "有干净绕行时路线不该踏进羊格 " + x);
        }
        assertTrue(direct.totalCost() < detour.totalCost(), "绕行付出的代价比照挤过整排羊群更高");
    }

    @Test
    void 绕行代价过高时仍从羊群里穿过去() {
        // 栅栏夹出的单格走廊里挤满羊，绕行要远出好几倍：照常穿过羊群到达，不判无路。
        NavWorldSnapshot.Builder builder = NavWorldSnapshot.builder(0, 0, 0, 14, 5, 8)
                .fillAir().fillFloor(0);
        for (int x = 0; x <= 14; x++) {
            builder.setFence(x, 1, 2);
            builder.setFence(x, 1, 4);
        }
        for (int x = 2; x <= 10; x++) {
            builder.addSqueezableCell(x, 1, 3);
        }
        NavPlan plan = planner.plan(builder.build(), NavPlanRequest.of(
                GoalCompiler.standOn(new BlockPos(10, 1, 3)), new BlockPos(1, 1, 3), TerrainPermit.WALK_ONLY));

        assertEquals(NavPlan.Status.COMPLETE, plan.status(), "绕不开或代价过高时允许付代价穿过");
    }
}
