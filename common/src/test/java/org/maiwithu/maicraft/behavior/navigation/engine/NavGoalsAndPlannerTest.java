// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.List;

import it.unimi.dsi.fastutil.longs.LongSets;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.calc.NavGoal;
import org.maiwithu.maicraft.behavior.navigation.calc.StandingDry;
import org.maiwithu.maicraft.behavior.navigation.calc.ThreatField;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 验证全部关键导航目标家族、干地到达口径、长途半截路、封闭不可达与节点预算保护。 */
class NavGoalsAndPlannerTest {

    private final NavPlanner planner = new NavPlanner();

    @Test
    void 支持基础坐标列高度球形环形距离带与地面接近目标() {
        NavWorldSnapshot flat = NavWorldSnapshot.builder(0, 0, 0, 14, 6, 14)
                .fillAir().fillFloor(0).build();
        BlockPos start = new BlockPos(2, 1, 2);

        // Exact 起点即到达。
        NavPlan already = planner.plan(flat, NavPlanRequest.of(
                GoalCompiler.standOn(start), start, TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.ALREADY_AT_GOAL, already.status());

        // Column（无视 Y 高度）。
        NavPlan column = planner.plan(flat, NavPlanRequest.of(
                new GoalCompiler.Compiled(NavGoal.column(8, 6), LongSets.emptySet()), start, TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.COMPLETE, column.status());
        assertEquals(8, column.end().getX());
        assertEquals(6, column.end().getZ());

        // Near 与 NearGround。
        NavPlan near = planner.plan(flat, NavPlanRequest.of(
                new GoalCompiler.Compiled(NavGoal.near(new BlockPos(10, 1, 2), 2.0), LongSets.emptySet()),
                start, TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.COMPLETE, near.status());
        assertTrue(near.end().distSqr(new BlockPos(10, 1, 2)) <= 4.0);

        NavPlan nearGround = planner.plan(flat, NavPlanRequest.of(
                GoalCompiler.near(new BlockPos(10, 1, 2), 2.0), start, TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.COMPLETE, nearGround.status());

        // Ring：起点离中心太近（距离 1）时向外退到 [4, 6] 环带内。
        NavPlan ring = planner.plan(flat, NavPlanRequest.of(
                new GoalCompiler.Compiled(NavGoal.ring(new BlockPos(6, 1, 6), 4.0, 6.0), LongSets.emptySet()),
                new BlockPos(6, 1, 5), TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.COMPLETE, ring.status());
        double dist = Math.hypot(ring.end().getX() - 6, ring.end().getZ() - 6);
        assertTrue(dist >= 4.0 && dist <= 6.0);

        // DistanceBand：三维距离带 [2.5, 4.0]。
        NavPlan band = planner.plan(flat, NavPlanRequest.of(
                GoalCompiler.band(new Vec3(10.5, 1.0, 2.5), 2.5, 4.0), start, TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.COMPLETE, band.status());
        double d3 = Vec3.atBottomCenterOf(band.end()).distanceTo(new Vec3(10.5, 1.0, 2.5));
        assertTrue(d3 >= 2.5 && d3 <= 4.0);

        // YLevel：沿楼梯爬到目标高度 y=3。
        NavWorldSnapshot stairs = NavWorldSnapshot.builder(0, 0, 0, 8, 6, 4)
                .fillAir().fillFloor(0)
                .setSolid(3, 1, 1)
                .setSolid(4, 1, 1).setSolid(4, 2, 1)
                .build();
        NavPlan yLevel = planner.plan(stairs, NavPlanRequest.of(
                new GoalCompiler.Compiled(NavGoal.yLevel(3), LongSets.emptySet()),
                new BlockPos(1, 1, 1), TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.COMPLETE, yLevel.status());
        assertEquals(3, yLevel.end().getY());
    }

    @Test
    void 支持贴块交互相邻采矿站位矿柱与组合目标() {
        NavWorldSnapshot world = NavWorldSnapshot.builder(0, 0, 0, 10, 6, 10)
                .fillAir().fillFloor(0)
                .setSolid(6, 1, 5)
                .setSolid(6, 3, 2)
                .build();
        BlockPos start = new BlockPos(1, 1, 5);

        // Adjacent 与 GetToBlock。
        NavPlan adj = planner.plan(world, NavPlanRequest.of(
                GoalCompiler.standAdjacent(new BlockPos(6, 1, 5)), start, TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.COMPLETE, adj.status());
        assertTrue(NavGoal.adjacent(new BlockPos(6, 1, 5)).isAt(adj.end()));

        NavPlan getTo = planner.plan(world, NavPlanRequest.of(
                GoalCompiler.interact(new BlockPos(6, 1, 5)), start, TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.COMPLETE, getTo.status());
        assertTrue(NavGoal.getToBlock(new BlockPos(6, 1, 5)).isAt(getTo.end()));

        // MineStance：不允许踩在矿石正上方。
        NavPlan mineStance = planner.plan(world, NavPlanRequest.of(
                new GoalCompiler.Compiled(NavGoal.mineStance(new BlockPos(6, 1, 5)), LongSets.emptySet()),
                start, TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.COMPLETE, mineStance.status());
        assertFalse(mineStance.end().equals(new BlockPos(6, 2, 5)));

        // MineColumn：站到头顶矿石 (6,3,2) 正下方 (6,1,2)。
        NavPlan mineCol = planner.plan(world, NavPlanRequest.of(
                new GoalCompiler.Compiled(NavGoal.mineColumn(new BlockPos(6, 3, 2), 2), LongSets.emptySet()),
                start, TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.COMPLETE, mineCol.status());
        assertEquals(new BlockPos(6, 1, 2), mineCol.end());

        // Composite：第一个目标被基岩封死，自动挑选第二个可达目标。
        NavWorldSnapshot compositeWorld = NavWorldSnapshot.builder(0, 0, 0, 10, 5, 10)
                .fillAir().fillFloor(0)
                .fillBox(1, 1, 7, 3, 3, 9, NavCell.pack(NavCell.SOLID, NavCell.FULL_TOP_SIXTEENTHS,
                        NavCell.FLAG_CAN_WALK_ON, 15))
                .setAir(2, 1, 8).setAir(2, 2, 8)
                .build();
        NavPlan comp = planner.plan(compositeWorld, NavPlanRequest.of(
                GoalCompiler.anyStance(List.of(new BlockPos(2, 1, 8), new BlockPos(7, 1, 2)), List.of()),
                new BlockPos(1, 1, 2), TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.COMPLETE, comp.status());
        assertEquals(new BlockPos(7, 1, 2), comp.end());
    }

    @Test
    void 支持持续远离避险撤离与绕怪接近目标() {
        NavWorldSnapshot arena = NavWorldSnapshot.builder(0, 0, 0, 16, 5, 16)
                .fillAir().fillFloor(0).build();

        // RunAway：永不判到达，沿当前高度向外走出最远部分路径。
        NavPlan runAway = planner.plan(arena, NavPlanRequest.of(
                new GoalCompiler.Compiled(NavGoal.runAway(new BlockPos(8, 1, 8), 1), LongSets.emptySet()),
                new BlockPos(8, 1, 8), TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.PARTIAL, runAway.status());
        assertTrue(runAway.end().distSqr(new BlockPos(8, 1, 8)) >= 25.0);

        // AwayFromThreats：离开威胁脱身圈。
        List<ThreatField.Threat> threats = List.of(new ThreatField.Threat(8.5, 1.0, 8.5, 4.0, 5.0));
        NavPlan flee = planner.plan(arena, NavPlanRequest.of(
                GoalCompiler.awayFrom(threats), new BlockPos(7, 1, 8), TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.COMPLETE, flee.status());
        assertTrue(Math.hypot(flee.end().getX() + 0.5 - 8.5, flee.end().getZ() + 0.5 - 8.5) >= 5.0);

        // ApproachAvoiding：走向目标且绕开位于中路的威胁。
        List<ThreatField.Threat> midThreat = List.of(new ThreatField.Threat(8.5, 1.0, 8.5, 3.0, 3.0));
        NavPlan approach = planner.plan(arena, NavPlanRequest.of(
                GoalCompiler.approachAvoiding(GoalCompiler.standOn(new BlockPos(14, 1, 8)), midThreat),
                new BlockPos(2, 1, 8), TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.COMPLETE, approach.status());
        assertEquals(new BlockPos(14, 1, 8), approach.end());
        assertTrue(approach.waypoints().stream().noneMatch(p -> p.equals(new BlockPos(8, 1, 8))));
    }

    @Test
    void 干地到达目标不在浅水中结算必须走上干地() {
        // x=1..4 全宽均为浅水（脚在静水，脚下有实心底），x=5 为干地；Near(3,1,1, 3.0) 套 StandingDry 必须上岸到 x=5。
        NavWorldSnapshot shore = NavWorldSnapshot.builder(0, 0, 0, 8, 5, 4)
                .fillAir().fillFloor(0)
                .fillBox(0, 1, 0, 4, 1, 3, NavCell.pack(NavCell.WATER_STILL, 0, NavCell.FLAG_REPLACEABLE, 0))
                .build();
        NavGoal dryGoal = new StandingDry(NavGoal.near(new BlockPos(3, 1, 1), 3.0));
        NavPlan plan = planner.plan(shore, NavPlanRequest.of(
                new GoalCompiler.Compiled(dryGoal, LongSets.emptySet()),
                new BlockPos(2, 1, 1), TerrainPermit.WALK_ONLY));

        assertEquals(NavPlan.Status.COMPLETE, plan.status());
        assertEquals(new BlockPos(5, 1, 1), plan.end());
        assertFalse(NavCell.isWater(shore.cell(plan.end())));
    }

    @Test
    void 长途超快照返回最优半截路封闭房间明确报不可达并受节点上限保护() {
        // 目标在快照范围之外（x=40），快照只到 x=12：应返回推进至边缘的 PARTIAL 路径。
        NavWorldSnapshot corridor = NavWorldSnapshot.builder(0, 0, 0, 12, 4, 4)
                .fillAir().fillFloor(0).build();
        NavPlan partial = planner.plan(corridor, NavPlanRequest.of(
                GoalCompiler.standOn(new BlockPos(40, 1, 1)), new BlockPos(1, 1, 1), TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.PARTIAL, partial.status());
        assertTrue(partial.end().getX() >= 10);

        // 周围基岩完全封闭的房间：目标在墙外时明确判 UNREACHABLE(ENCLOSED)。
        NavWorldSnapshot room = NavWorldSnapshot.builder(0, 0, 0, 8, 5, 8)
                .fillBox(0, 0, 0, 7, 4, 7, NavCell.pack(NavCell.SOLID, NavCell.FULL_TOP_SIXTEENTHS,
                        NavCell.FLAG_CAN_WALK_ON, 15))
                .fillBox(2, 1, 2, 4, 2, 4, NavWorldSnapshot.Builder.defaultAir())
                .build();
        NavPlan enclosed = planner.plan(room, NavPlanRequest.of(
                GoalCompiler.standOn(new BlockPos(20, 1, 3)), new BlockPos(3, 1, 3), TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.UNREACHABLE, enclosed.status());
        assertEquals(NavPlan.FailureReason.ENCLOSED, enclosed.failureReason());

        // 起点不在快照内：明确报 START_OUT_OF_SNAPSHOT。
        NavPlan outOfBounds = planner.plan(corridor, NavPlanRequest.of(
                GoalCompiler.standOn(new BlockPos(5, 1, 1)), new BlockPos(99, 1, 1), TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.UNREACHABLE, outOfBounds.status());
        assertEquals(NavPlan.FailureReason.START_OUT_OF_SNAPSHOT, outOfBounds.failureReason());

        // 节点上限严格生效：最多展开 5 个节点不超限。
        NavPlan capped = planner.plan(corridor, NavPlanRequest.of(
                        GoalCompiler.standOn(new BlockPos(40, 1, 1)), new BlockPos(1, 1, 1), TerrainPermit.WALK_ONLY)
                .withLimits(5, 500L));
        assertTrue(capped.expandedNodes() <= 5);
    }
}
