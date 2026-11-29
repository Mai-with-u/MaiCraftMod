// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.game.player.FallDamage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 验证第一批动作原语：八向平走、防切角、楼梯半砖上坡、安全下落、跑酷开关、开门优先、攀爬与游泳上岸。 */
class NavMovesTest {

    private final NavPlanner planner = new NavPlanner();

    @Test
    void 开阔平地优先走斜线并严格防切角绕开墙角与危险块() {
        NavWorldSnapshot open = NavWorldSnapshot.builder(0, 0, 0, 8, 4, 8)
                .fillAir().fillFloor(0).build();
        NavPlan diagonal = planner.plan(open, NavPlanRequest.of(
                GoalCompiler.standOn(new BlockPos(5, 1, 5)), new BlockPos(1, 1, 1), TerrainPermit.WALK_ONLY));

        assertEquals(NavPlan.Status.COMPLETE, diagonal.status());
        assertEquals(4, diagonal.moves().size());

        // 在 (2,1,1) 放墙阻挡斜走夹角，角色必须绕正交步而不是斜向切墙角。
        NavWorldSnapshot cornerWall = NavWorldSnapshot.builder(0, 0, 0, 6, 4, 6)
                .fillAir().fillFloor(0)
                .setSolid(2, 1, 1).setSolid(2, 2, 1)
                .build();
        NavPlan noCut = planner.plan(cornerWall, NavPlanRequest.of(
                GoalCompiler.standOn(new BlockPos(2, 1, 2)), new BlockPos(1, 1, 1), TerrainPermit.WALK_ONLY));

        assertEquals(NavPlan.Status.COMPLETE, noCut.status());
        assertTrue(noCut.moves().size() >= 2);
        for (NavMove move : noCut.moves()) {
            int dx = Math.abs(move.to().getX() - move.from().getX());
            int dz = Math.abs(move.to().getZ() - move.from().getZ());
            if (move.from().equals(new BlockPos(1, 1, 1))) {
                assertFalse(dx == 1 && dz == 1, "单侧有墙时绝不能切角斜走");
            }
        }

        // 在夹角 (2,1,1) 放仙人掌危险块时同样禁止斜走擦边。
        NavWorldSnapshot cornerHazard = NavWorldSnapshot.builder(0, 0, 0, 6, 4, 6)
                .fillAir().fillFloor(0)
                .setHazard(2, 1, 1)
                .build();
        NavPlan avoidCornerHazard = planner.plan(cornerHazard, NavPlanRequest.of(
                GoalCompiler.standOn(new BlockPos(2, 1, 2)), new BlockPos(1, 1, 1), TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.COMPLETE, avoidCornerHazard.status());
        assertTrue(avoidCornerHazard.moves().size() >= 2);
    }

    @Test
    void 半砖矮平顶免跳上坡且拦截一点五格栅栏与矮天花板() {
        // 顶部 y=3 封死导致无法起跳上整格，但经下半砖 (2,1,1) 高度差仅 0.5 可免跳走上 (3,2,1)。
        NavWorldSnapshot slabStairs = NavWorldSnapshot.builder(0, 0, 0, 6, 6, 4)
                .fillAir().fillFloor(0)
                .setSolid(1, 3, 1)
                .setLowStep(2, 1, 1, 8)
                .setSolid(3, 1, 1)
                .build();
        NavPlan viaSlab = planner.plan(slabStairs, NavPlanRequest.of(
                GoalCompiler.standOn(new BlockPos(3, 2, 1)), new BlockPos(1, 1, 1), TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.COMPLETE, viaSlab.status());
        assertEquals(new BlockPos(3, 2, 1), viaSlab.end());

        // 1.5 格栅栏围住四周时无法直接一格跳上。
        NavWorldSnapshot fenced = NavWorldSnapshot.builder(0, 0, 0, 6, 5, 6)
                .fillAir().fillFloor(0)
                .setFence(2, 1, 1).setFence(0, 1, 1).setFence(1, 1, 2).setFence(1, 1, 0)
                .build();
        NavPlan blocked = planner.plan(fenced, NavPlanRequest.of(
                GoalCompiler.standOn(new BlockPos(4, 1, 1)), new BlockPos(1, 1, 1), TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.UNREACHABLE, blocked.status());
    }

    @Test
    void 安全下落复用摔落伤害模型拒绝致命高空并接受干草与静水缓冲() {
        // 18 格高台跳下到普通石头会掉 15 点血（低于半血），必须拒绝。
        NavWorldSnapshot highCliff = NavWorldSnapshot.builder(0, 0, 0, 6, 22, 4)
                .fillAir()
                .fillFloor(0)
                .setSolid(1, 18, 1)
                .build();
        NavPlan rejected = planner.plan(highCliff, NavPlanRequest.of(
                GoalCompiler.standOn(new BlockPos(2, 1, 1)), new BlockPos(1, 19, 1), TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.UNREACHABLE, rejected.status());

        // 同一 18 格高台落点换成干草块：净伤害缩为 20%，保留远超半血，允许下落。
        NavWorldSnapshot hayLanding = NavWorldSnapshot.builder(0, 0, 0, 6, 22, 4)
                .fillAir()
                .fillFloor(0)
                .setCushionFloor(2, 0, 1)
                .setSolid(1, 18, 1)
                .build();
        NavPlan ontoHay = planner.plan(hayLanding, NavPlanRequest.of(
                GoalCompiler.standOn(new BlockPos(2, 1, 1)), new BlockPos(1, 19, 1), TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.COMPLETE, ontoHay.status());
        assertEquals(NavMove.Kind.DESCEND, ontoHay.moves().getFirst().kind());

        // 高台四周落点全是岩浆或流动水时，即使仅 2 格低台也必须全部拒绝。
        NavWorldSnapshot hazardBelow = NavWorldSnapshot.builder(0, 0, 0, 6, 6, 4)
                .fillAir().fillFloor(0)
                .setSolid(1, 2, 1)
                .setHazard(2, 1, 1)
                .setHazard(0, 1, 1)
                .setFlowingWater(1, 1, 0)
                .setFlowingWater(1, 1, 2)
                .build();
        NavPlan noLavaDrop = planner.plan(hazardBelow, NavPlanRequest.of(
                GoalCompiler.standOn(new BlockPos(2, 1, 1)), new BlockPos(1, 3, 1),
                TerrainPermit.WALK_ONLY.withoutParkour()));
        assertEquals(NavPlan.Status.UNREACHABLE, noLavaDrop.status());

        // 满血低落差 2 格直接安全下落；若血量极低且落差 4 格会导致低于半血同样拒绝。
        NavWorldSnapshot fourDrop = NavWorldSnapshot.builder(0, 0, 0, 6, 8, 4)
                .fillAir().fillFloor(0)
                .setSolid(1, 4, 1)
                .build();
        FallDamage lowHp = new FallDamage(6.0f, 0.0f, 3.0f, 1.0, 0.0f, 0, 0, 0, 0.08, 0.0f, false);
        NavPlan lowHpRejected = planner.plan(fourDrop, NavPlanRequest.of(
                        GoalCompiler.standOn(new BlockPos(2, 1, 1)), new BlockPos(1, 5, 1), TerrainPermit.WALK_ONLY)
                .withFallDamage(lowHp, 20.0f));
        assertEquals(NavPlan.Status.UNREACHABLE, lowHpRejected.status());
    }

    @Test
    void 跨沟跑酷跳受地形许可开关控制且支持一至三格沟壑() {
        // 构造宽 3 格的沟壑：x=1 为起跳台，x=2..4 下方悬空，x=5 为对岸。
        NavWorldSnapshot gap3 = NavWorldSnapshot.builder(0, 0, 0, 7, 5, 4)
                .fillAir()
                .setSolid(1, 0, 1)
                .setSolid(5, 0, 1)
                .build();

        NavPlan withParkour = planner.plan(gap3, NavPlanRequest.of(
                GoalCompiler.standOn(new BlockPos(5, 1, 1)), new BlockPos(1, 1, 1), TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.COMPLETE, withParkour.status());
        assertEquals(NavMove.Kind.PARKOUR, withParkour.moves().getFirst().kind());
        assertEquals(new BlockPos(5, 1, 1), withParkour.end());

        // 关闭跑酷开关后绝不生成跨沟跳。
        NavPlan withoutParkour = planner.plan(gap3, NavPlanRequest.of(
                GoalCompiler.standOn(new BlockPos(5, 1, 1)), new BlockPos(1, 1, 1),
                TerrainPermit.WALK_ONLY.withoutParkour()));
        assertEquals(NavPlan.Status.UNREACHABLE, withoutParkour.status());
    }

    @Test
    void 面对关闭木门与栅栏门优先开门而不拆旁边天然墙() {
        // x=3 是一整堵可挖天然土墙，但 (3,1,3) 有一扇关闭木门。即使给 NATURAL 许可，也必须走门绝不凿墙。
        NavWorldSnapshot house = NavWorldSnapshot.builder(0, 0, 0, 7, 5, 7)
                .fillAir().fillFloor(0)
                .fillBox(3, 1, 0, 3, 3, 6, NavWorldSnapshot.Builder.defaultSolid(true))
                .setDoor(3, 1, 3, true, false)
                .build();

        NavPlan plan = planner.plan(house, NavPlanRequest.of(
                GoalCompiler.standOn(new BlockPos(5, 1, 1)), new BlockPos(1, 1, 1), TerrainPermit.NATURAL));

        assertEquals(NavPlan.Status.COMPLETE, plan.status());
        assertTrue(plan.moves().stream().anyMatch(m -> m.kind() == NavMove.Kind.OPEN_PASSAGE
                && m.interactTargets().contains(new BlockPos(3, 1, 3))));
        assertTrue(plan.moves().stream().noneMatch(m -> m.kind() == NavMove.Kind.DIG_AND_MOVE));

        // 栅栏门同样优先右键打开通行。
        NavWorldSnapshot gateYard = NavWorldSnapshot.builder(0, 0, 0, 6, 4, 4)
                .fillAir().fillFloor(0)
                .fillBox(3, 1, 0, 3, 2, 3, NavWorldSnapshot.Builder.defaultSolid(true))
                .setFenceGate(3, 1, 1, false)
                .setAir(3, 2, 1)
                .build();
        NavPlan throughGate = planner.plan(gateYard, NavPlanRequest.of(
                GoalCompiler.standOn(new BlockPos(5, 1, 1)), new BlockPos(1, 1, 1), TerrainPermit.NATURAL));
        assertEquals(NavPlan.Status.COMPLETE, throughGate.status());
        assertTrue(throughGate.moves().stream().anyMatch(m -> m.interactTargets().contains(new BlockPos(3, 1, 1))));
    }

    @Test
    void 沿梯子上下攀爬并可在井口打开活板门出入() {
        NavWorldSnapshot shaft = NavWorldSnapshot.builder(0, 0, 0, 6, 8, 4)
                .fillAir().fillFloor(0)
                .setClimbable(2, 1, 1)
                .setClimbable(2, 2, 1)
                .setClimbable(2, 3, 1)
                .setClimbable(2, 4, 1)
                .setTrapdoor(2, 5, 1, false, false)
                .setSolid(3, 4, 1)
                .setSolid(4, 4, 1)
                .build();

        NavPlan climbUp = planner.plan(shaft, NavPlanRequest.of(
                GoalCompiler.standOn(new BlockPos(4, 5, 1)), new BlockPos(1, 1, 1), TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.COMPLETE, climbUp.status());
        assertTrue(climbUp.moves().stream().anyMatch(m -> m.kind() == NavMove.Kind.CLIMB_UP));
        assertTrue(climbUp.moves().stream().anyMatch(m -> m.interactTargets().contains(new BlockPos(2, 5, 1))));

        // 从高台向下打开活板门沿梯子安全下到一楼。
        NavPlan climbDown = planner.plan(shaft, NavPlanRequest.of(
                GoalCompiler.standOn(new BlockPos(1, 1, 1)), new BlockPos(4, 5, 1), TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.COMPLETE, climbDown.status());
        assertTrue(climbDown.moves().stream().anyMatch(m -> m.kind() == NavMove.Kind.CLIMB_DOWN));
    }

    @Test
    void 水底上浮上岸与低氧气预算拦截继续深潜() {
        // 深度 4 格水池：x=1..3, y=1..4 为静水，x=4 为高到 y=4 的石岸（脚位 y=5）。
        NavWorldSnapshot pool = NavWorldSnapshot.builder(0, 0, 0, 7, 8, 4)
                .fillAir().fillFloor(0)
                .fillBox(1, 1, 1, 3, 4, 1, NavCell.pack(NavCell.WATER_STILL, 0, NavCell.FLAG_REPLACEABLE, 0))
                .fillBox(4, 1, 1, 5, 4, 1, NavWorldSnapshot.Builder.defaultSolid(true))
                .build();

        NavPlan swimOut = planner.plan(pool, NavPlanRequest.of(
                GoalCompiler.standOn(new BlockPos(5, 5, 1)), new BlockPos(1, 1, 1), TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.COMPLETE, swimOut.status());
        assertTrue(swimOut.crossedWater());
        assertTrue(swimOut.moves().stream().anyMatch(m -> m.kind() == NavMove.Kind.SWIM));

        // 构造封闭的水下加顶板隧道：仅 x=1 上方有透气口，x=2..6 被顶板封住，低氧气（50）时拒绝钻入深水隧道。
        NavWorldSnapshot underwaterTunnel = NavWorldSnapshot.builder(0, 0, 0, 8, 6, 3)
                .fillBox(0, 0, 0, 7, 5, 2, NavCell.pack(NavCell.SOLID, NavCell.FULL_TOP_SIXTEENTHS,
                        NavCell.FLAG_CAN_WALK_ON, 15))
                .fillBox(1, 1, 1, 6, 2, 1, NavCell.pack(NavCell.WATER_STILL, 0, NavCell.FLAG_REPLACEABLE, 0))
                .setAir(1, 3, 1)
                .setAir(1, 4, 1)
                .build();
        NavPlan lowAirRefused = planner.plan(underwaterTunnel, NavPlanRequest.of(
                        GoalCompiler.standOn(new BlockPos(6, 1, 1)), new BlockPos(1, 1, 1), TerrainPermit.WALK_ONLY)
                .withAirBudget(50, 1.0));
        assertEquals(NavPlan.Status.UNREACHABLE, lowAirRefused.status());
    }

    @Test
    void 禁止把藤蔓当实心块上坡或跑酷且允许安全步入与落入梯井() {
        // 沟壑中央只有一格藤蔓 (3,0,1)，对岸是 (5,0,1)：不能靠踩藤蔓顶面跑酷或上坡。
        NavWorldSnapshot vineGap = NavWorldSnapshot.builder(0, 0, 0, 7, 5, 3)
                .fillBox(0, 0, 0, 6, 4, 2, NavCell.pack(NavCell.SOLID, NavCell.FULL_TOP_SIXTEENTHS,
                        NavCell.FLAG_CAN_WALK_ON, 15))
                .fillBox(1, 1, 1, 5, 3, 1, NavWorldSnapshot.Builder.defaultAir())
                .setAir(2, 0, 1).setClimbable(3, 0, 1).setAir(4, 0, 1)
                .build();
        // 目标 (3,1,1) 正下方只有藤蔓，不构成实心落脚地，不能靠跑酷落到藤蔓顶面。
        NavPlan noParkourOnVine = planner.plan(vineGap, NavPlanRequest.of(
                GoalCompiler.standOn(new BlockPos(3, 1, 1)), new BlockPos(1, 1, 1), TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.UNREACHABLE, noParkourOnVine.status());

        // 平地上正前方 (2,1,1) 是一格藤蔓，(3,1,1) 是高 1 格平台但 (2,1,1) 上方 (2,2,1) 绝不通过 STEP_UP 踩藤蔓顶面到达。
        NavWorldSnapshot vineStep = NavWorldSnapshot.builder(0, 0, 0, 6, 5, 3)
                .fillBox(0, 0, 0, 5, 4, 2, NavCell.pack(NavCell.SOLID, NavCell.FULL_TOP_SIXTEENTHS,
                        NavCell.FLAG_CAN_WALK_ON, 15))
                .fillBox(1, 1, 1, 4, 3, 1, NavWorldSnapshot.Builder.defaultAir())
                .setClimbable(2, 1, 1)
                .setSolid(3, 1, 1)
                .build();
        NavPlan climbNotStepUp = planner.plan(vineStep, NavPlanRequest.of(
                GoalCompiler.standOn(new BlockPos(3, 2, 1)), new BlockPos(1, 1, 1), TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.COMPLETE, climbNotStepUp.status());
        assertTrue(climbNotStepUp.moves().stream().noneMatch(m -> m.kind() == NavMove.Kind.STEP_UP
                && m.to().equals(new BlockPos(2, 2, 1))));

        // 从 15 格高台直接落入下方梯子格 (2,1,1)：梯子缓冲零摔伤，顺利到达一楼 (3,1,1)。
        NavWorldSnapshot highLadderDrop = NavWorldSnapshot.builder(0, 0, 0, 6, 19, 3)
                .fillAir().fillFloor(0)
                .setSolid(1, 15, 1)
                .setClimbable(2, 1, 1)
                .build();
        NavPlan dropIntoLadder = planner.plan(highLadderDrop, NavPlanRequest.of(
                GoalCompiler.standOn(new BlockPos(3, 1, 1)), new BlockPos(1, 16, 1),
                TerrainPermit.WALK_ONLY.withoutParkour()));
        assertEquals(NavPlan.Status.COMPLETE, dropIntoLadder.status());
        assertTrue(dropIntoLadder.moves().stream().anyMatch(m -> m.kind() == NavMove.Kind.DESCEND
                && m.to().equals(new BlockPos(2, 1, 1)) && m.fallDistance() == 0));
    }

    @Test
    void 矮顶水洞禁止穿顶爬上高一格岸边() {
        // 1 格高封闭水洞：(1,1,1) 为静水，正上方 (1,2,1) 为实心顶板，(1,3,1) 为空气；
        // 旁侧 (2,1,1) 为实心岸、(2,2,1) 与 (2,3,1) 为空气，禁止穿顶从 (1,1,1) 爬上 (2,2,1)。
        NavWorldSnapshot lowCeilingWater = NavWorldSnapshot.builder(0, 0, 0, 5, 5, 3)
                .fillBox(0, 0, 0, 4, 4, 2, NavCell.pack(NavCell.SOLID, NavCell.FULL_TOP_SIXTEENTHS,
                        NavCell.FLAG_CAN_WALK_ON, 15))
                .setWater(1, 1, 1)
                .setAir(1, 3, 1)
                .setAir(2, 2, 1)
                .setAir(2, 3, 1)
                .build();

        NavPlan blockedByCeiling = planner.plan(lowCeilingWater, NavPlanRequest.of(
                GoalCompiler.standOn(new BlockPos(2, 2, 1)), new BlockPos(1, 1, 1), TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.UNREACHABLE, blockedByCeiling.status());
    }

    @Test
    void 浅水池爬高一格岸沿必须走游泳原语而非陆地上坡() {
        // 1 格深浅水池：y=0 为池底，x=1..3, y=1 为静水，x=4, y=1 为实心石岸（岸顶脚位 y=2）。
        NavWorldSnapshot shallowPool = NavWorldSnapshot.builder(0, 0, 0, 7, 5, 3)
                .fillAir().fillFloor(0)
                .fillBox(1, 1, 1, 3, 1, 1, NavCell.pack(NavCell.WATER_STILL, 0, NavCell.FLAG_REPLACEABLE, 0))
                .fillBox(4, 1, 1, 5, 1, 1, NavWorldSnapshot.Builder.defaultSolid(true))
                .build();

        NavPlan climbShore = planner.plan(shallowPool, NavPlanRequest.of(
                GoalCompiler.standOn(new BlockPos(5, 2, 1)), new BlockPos(2, 1, 1), TerrainPermit.WALK_ONLY));
        assertEquals(NavPlan.Status.COMPLETE, climbShore.status());
        assertTrue(climbShore.moves().stream().anyMatch(m -> m.kind() == NavMove.Kind.SWIM
                && m.to().equals(new BlockPos(4, 2, 1))));
        assertTrue(climbShore.moves().stream().noneMatch(m -> m.kind() == NavMove.Kind.STEP_UP));
    }
}
