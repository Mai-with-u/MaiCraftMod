// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 验证地形改造许可、各类硬拦截保护规则（保护区/神圣格/禁挖/流体/落沙/工具）以及垫块与卡坑脱困。 */
class NavTerrainEditTest {

    private final NavPlanner planner = new NavPlanner();

    @Test
    void 挖挡路格严格遵循四档地形许可() {
        // 构造四周基岩封闭的单宽通道，在 x=3 处放人工建造墙（非天然块），确保唯一通行方式是挖墙。
        NavWorldSnapshot manMadeWall = sealedCorridorWithWall(false);
        GoalCompiler.Compiled target = GoalCompiler.standOn(new BlockPos(5, 1, 1));
        BlockPos start = new BlockPos(1, 1, 1);

        assertEquals(NavPlan.Status.UNREACHABLE,
                planner.plan(manMadeWall, NavPlanRequest.of(target, start, TerrainPermit.WALK_ONLY)).status());
        assertEquals(NavPlan.Status.UNREACHABLE,
                planner.plan(manMadeWall, NavPlanRequest.of(target, start, TerrainPermit.TEMPORARY)).status());
        assertEquals(NavPlan.Status.UNREACHABLE,
                planner.plan(manMadeWall, NavPlanRequest.of(target, start, TerrainPermit.NATURAL)).status());

        NavPlan anyPlan = planner.plan(manMadeWall, NavPlanRequest.of(target, start, TerrainPermit.ANY));
        assertEquals(NavPlan.Status.COMPLETE, anyPlan.status());
        assertTrue(anyPlan.moves().stream().anyMatch(m -> m.kind() == NavMove.Kind.DIG_AND_MOVE));

        // 天然土墙在 NATURAL 档允许挖通，在 TEMPORARY 档禁止挖。
        NavWorldSnapshot naturalWall = sealedCorridorWithWall(true);
        assertEquals(NavPlan.Status.UNREACHABLE,
                planner.plan(naturalWall, NavPlanRequest.of(target, start, TerrainPermit.TEMPORARY)).status());
        assertEquals(NavPlan.Status.COMPLETE,
                planner.plan(naturalWall, NavPlanRequest.of(target, start, TerrainPermit.NATURAL)).status());
    }

    @Test
    void 保护格神圣格禁挖格流体格落沙格与缺工具格一律禁止挖掘() {
        // 构造一条宽度 1 的隧道：仅 x=3 一格可走，分别施加各种硬禁挖标志验证全部被拦下。
        int[] blockingFlags = {
                NavCell.FLAG_PROTECTED,
                NavCell.FLAG_SACRED,
                NavCell.FLAG_DO_NOT_BREAK,
                NavCell.FLAG_BREAK_FLUID,
                NavCell.FLAG_BREAK_FALLING,
                NavCell.FLAG_DYNAMIC_OBSTACLE
        };
        GoalCompiler.Compiled target = GoalCompiler.standOn(new BlockPos(5, 1, 1));
        BlockPos start = new BlockPos(1, 1, 1);

        for (int flag : blockingFlags) {
            NavWorldSnapshot snapshot = sealedCorridorWithObstacle(flag, true);
            NavPlan plan = planner.plan(snapshot, NavPlanRequest.of(target, start, TerrainPermit.ANY));
            assertEquals(NavPlan.Status.UNREACHABLE, plan.status(), "标志 " + flag + " 必须拦截挖掘");
        }

        // 无合适工具（清除 FLAG_CAN_HARVEST）同样拒绝挖掘。
        NavWorldSnapshot noTool = sealedCorridorWithObstacle(0, false);
        assertEquals(NavPlan.Status.UNREACHABLE,
                planner.plan(noTool, NavPlanRequest.of(target, start, TerrainPermit.ANY)).status());
    }

    @Test
    void 不允许挖塌目标脚下地板且不破坏目标编译声明的神圣格() {
        // 终点 (3,2,1) 脚下地板是 (3,1,1)；即使允许 ANY 挖格，也绝不能挖掉 (3,1,1)。
        NavWorldSnapshot snapshot = NavWorldSnapshot.builder(0, 0, 0, 6, 5, 4)
                .fillAir().fillFloor(0)
                .setSolid(3, 1, 1)
                .build();
        NavPlan plan = planner.plan(snapshot, NavPlanRequest.of(
                GoalCompiler.standOn(new BlockPos(3, 2, 1)), new BlockPos(1, 1, 1), TerrainPermit.ANY));

        assertEquals(NavPlan.Status.COMPLETE, plan.status());
        assertTrue(plan.moves().stream().noneMatch(m -> m.breakTargets().contains(new BlockPos(3, 1, 1))));

        // GoalCompiler.interact(3,1,1) 将 (3,1,1) 写入 Compiled.sacred，即使快照未预先标位也不得挖它。
        NavWorldSnapshot chestHall = NavWorldSnapshot.builder(0, 0, 0, 6, 5, 4)
                .fillAir().fillFloor(0)
                .setSolid(3, 1, 1)
                .build();
        NavPlan interactPlan = planner.plan(chestHall, NavPlanRequest.of(
                GoalCompiler.interact(new BlockPos(3, 1, 1)), new BlockPos(1, 1, 1), TerrainPermit.ANY));
        assertEquals(NavPlan.Status.COMPLETE, interactPlan.status());
        assertTrue(interactPlan.moves().stream().noneMatch(m -> m.breakTargets().contains(new BlockPos(3, 1, 1))));
    }

    @Test
    void 垫临时方块需要备料标志且支持连续搭路跨宽沟() {
        // 宽 4 格沟壑（超出 3 格跑酷上限）：x=1 为起点，x=2..5 悬空，x=6 为对岸。
        NavWorldSnapshot wideGap = NavWorldSnapshot.builder(0, 0, 0, 8, 5, 4)
                .fillAir()
                .setSolid(1, 0, 1)
                .setSolid(6, 0, 1)
                .build();
        GoalCompiler.Compiled target = GoalCompiler.standOn(new BlockPos(6, 1, 1));
        BlockPos start = new BlockPos(1, 1, 1);

        // 无可用垫块时绝不凭空垫路。
        assertEquals(NavPlan.Status.UNREACHABLE,
                planner.plan(wideGap, NavPlanRequest.of(target, start, TerrainPermit.TEMPORARY)
                        .withScaffoldBlocks(false)).status());

        // 禁跑酷 + 有可用垫块且许可为 TEMPORARY 时连续垫 4 格跨过宽沟。
        NavPlan bridged = planner.plan(wideGap, NavPlanRequest.of(target, start,
                TerrainPermit.TEMPORARY.withoutParkour()).withScaffoldBlocks(true));
        assertEquals(NavPlan.Status.COMPLETE, bridged.status());
        long placeSteps = bridged.moves().stream().filter(m -> m.kind() == NavMove.Kind.PLACE_AND_MOVE).count();
        assertEquals(4L, placeSteps);

        // 允许跑酷时仅垫 1 格即可接 3 格跨沟跳，省去多余垫块。
        NavPlan hybrid = planner.plan(wideGap, NavPlanRequest.of(target, start, TerrainPermit.TEMPORARY)
                .withScaffoldBlocks(true));
        assertEquals(NavPlan.Status.COMPLETE, hybrid.status());
        assertTrue(hybrid.moves().stream().anyMatch(m -> m.kind() == NavMove.Kind.PLACE_AND_MOVE));
        assertTrue(hybrid.moves().stream().anyMatch(m -> m.kind() == NavMove.Kind.PARKOUR));
    }

    @Test
    void 卡坑脱困支持原地连续垫高与先挖盖顶再垫高以及无料挖阶梯() {
        // 深 2 格的 1x1 封闭石坑：玩家在 (2,1,2)，四周 y=1..2 为天然墙，y=3 地面开阔。
        NavWorldSnapshot pit = NavWorldSnapshot.builder(0, 0, 0, 6, 7, 6)
                .fillAir()
                .fillBox(0, 0, 0, 5, 2, 5, NavWorldSnapshot.Builder.defaultSolid(true))
                .setAir(2, 1, 2)
                .setAir(2, 2, 2)
                .build();
        GoalCompiler.Compiled out = GoalCompiler.standOn(new BlockPos(4, 3, 2));
        BlockPos start = new BlockPos(2, 1, 2);

        // 只垫不挖 + 有垫块：原地连续垫两格脱困上地面（柱跳原语为 PILLAR_UP）。
        NavPlan pillarOut = planner.plan(pit, NavPlanRequest.of(out, start, TerrainPermit.TEMPORARY)
                .withScaffoldBlocks(true));
        assertEquals(NavPlan.Status.COMPLETE, pillarOut.status());
        assertTrue(pillarOut.moves().stream().anyMatch(m -> m.kind() == NavMove.Kind.PILLAR_UP
                && m.to().equals(new BlockPos(2, 2, 2))
                && m.placedSupportUnderDestination()));

        // 坑顶 (2,3,2) 被一块天然石盖住：NATURAL + 有垫块时先挖盖顶再原地垫起。
        NavWorldSnapshot cappedPit = NavWorldSnapshot.builder(0, 0, 0, 6, 7, 6)
                .fillAir()
                .fillBox(0, 0, 0, 5, 2, 5, NavWorldSnapshot.Builder.defaultSolid(true))
                .setAir(2, 1, 2)
                .setAir(2, 2, 2)
                .setSolid(2, 3, 2)
                .build();
        NavPlan capOut = planner.plan(cappedPit, NavPlanRequest.of(out, start, TerrainPermit.NATURAL)
                .withScaffoldBlocks(true));
        assertEquals(NavPlan.Status.COMPLETE, capOut.status());
        assertTrue(capOut.moves().stream().anyMatch(m -> m.breakTargets().contains(new BlockPos(2, 3, 2))));

        // 无垫块 + NATURAL：靠挖阶梯走出坑。
        NavPlan digOut = planner.plan(pit, NavPlanRequest.of(out, start, TerrainPermit.NATURAL)
                .withScaffoldBlocks(false));
        assertEquals(NavPlan.Status.COMPLETE, digOut.status());
        assertTrue(digOut.moves().stream().anyMatch(m -> m.kind() == NavMove.Kind.DIG_AND_MOVE));
        assertTrue(digOut.moves().stream().noneMatch(m -> m.kind() == NavMove.Kind.PILLAR_UP));
        assertTrue(digOut.moves().stream().noneMatch(m -> m.kind() == NavMove.Kind.PLACE_AND_MOVE));
    }

    @Test
    void 深基岩井带天然盖顶可连续挖顶垫高脱困且支持水平挖入后原地垫高() {
        // 场景 A：4 格深 1x1 基岩井（井口地面脚位 y=5），(2,1,2) 与 (2,2,2) 为空气，(2,3,2) 为天然石盖顶，
        // 需要第 1 步挖顶垫到 y=2、第 2 步穿过刚挖空的 y=3 垫到 y=3、第 3 步在刚挖空的 y=3 放垫块垫到 y=4 再跳出井口。
        int bedrock = NavCell.pack(NavCell.SOLID, NavCell.FULL_TOP_SIXTEENTHS,
                NavCell.FLAG_CAN_WALK_ON | NavCell.FLAG_PLACE_SUPPORT, 15);
        NavWorldSnapshot deepCappedShaft = NavWorldSnapshot.builder(0, 0, 0, 6, 9, 6)
                .fillAir()
                .fillBox(0, 0, 0, 5, 4, 5, bedrock)
                .setAir(2, 1, 2)
                .setAir(2, 2, 2)
                .setSolid(2, 3, 2)
                .setAir(2, 4, 2)
                .build();
        NavPlan deepEscape = planner.plan(deepCappedShaft, NavPlanRequest.of(
                GoalCompiler.standOn(new BlockPos(4, 5, 2)), new BlockPos(2, 1, 2), TerrainPermit.NATURAL)
                .withScaffoldBlocks(true));
        assertEquals(NavPlan.Status.COMPLETE, deepEscape.status());
        assertTrue(deepEscape.moves().stream().anyMatch(m -> m.breakTargets().contains(new BlockPos(2, 3, 2))));
        long pillarSteps = deepEscape.moves().stream().filter(m -> m.kind() == NavMove.Kind.PILLAR_UP).count();
        assertTrue(pillarSteps >= 3L, "4 格深井应连续柱跳垫高至少 3 次脱困");

        // 场景 B：水平挖开 (2,1,1) 与 (2,2,1) 进入井底，再从刚挖空的 (2,1,1) 直接原地柱跳垫高踏上 (3,2,1)。
        NavWorldSnapshot digThenPillar = NavWorldSnapshot.builder(0, 0, 0, 6, 6, 3)
                .fillBox(0, 0, 0, 5, 5, 2, bedrock)
                .setAir(1, 1, 1).setAir(1, 2, 1)
                .setSolid(2, 1, 1).setSolid(2, 2, 1)
                .setAir(2, 3, 1)
                .setAir(3, 2, 1).setAir(3, 3, 1)
                .build();
        NavPlan dugAndPillared = planner.plan(digThenPillar, NavPlanRequest.of(
                GoalCompiler.standOn(new BlockPos(3, 2, 1)), new BlockPos(1, 1, 1), TerrainPermit.NATURAL)
                .withScaffoldBlocks(true));
        assertEquals(NavPlan.Status.COMPLETE, dugAndPillared.status());
        assertTrue(dugAndPillared.moves().stream().anyMatch(m -> m.kind() == NavMove.Kind.DIG_AND_MOVE
                && m.to().equals(new BlockPos(2, 1, 1))));
        assertTrue(dugAndPillared.moves().stream().anyMatch(m -> m.kind() == NavMove.Kind.PILLAR_UP
                && m.from().equals(new BlockPos(2, 1, 1)) && m.to().equals(new BlockPos(2, 2, 1))));
    }

    // 构造一条四壁基岩封死的单宽隧道，在 x=3 放置两格高天然或人工障碍墙。
    private static NavWorldSnapshot sealedCorridorWithWall(boolean natural) {
        NavWorldSnapshot.Builder b = NavWorldSnapshot.builder(0, 0, 0, 7, 5, 3)
                .fillBox(0, 0, 0, 6, 4, 2, NavCell.pack(NavCell.SOLID, NavCell.FULL_TOP_SIXTEENTHS,
                        NavCell.FLAG_CAN_WALK_ON | NavCell.FLAG_PLACE_SUPPORT, 15));
        for (int x = 1; x <= 5; x++) {
            b.setAir(x, 1, 1);
            b.setAir(x, 2, 1);
        }
        if (natural) {
            b.setSolid(3, 1, 1).setSolid(3, 2, 1);
        } else {
            b.setManMadeSolid(3, 1, 1).setManMadeSolid(3, 2, 1);
        }
        return b.build();
    }

    // 构造一条四壁基岩封死的单宽隧道，只在 (3,1,1) 放置一块待测障碍。
    private static NavWorldSnapshot sealedCorridorWithObstacle(int extraFlag, boolean canHarvest) {
        NavWorldSnapshot.Builder b = NavWorldSnapshot.builder(0, 0, 0, 7, 5, 3)
                .fillBox(0, 0, 0, 6, 4, 2, NavCell.pack(NavCell.SOLID, NavCell.FULL_TOP_SIXTEENTHS,
                        NavCell.FLAG_CAN_WALK_ON | NavCell.FLAG_PLACE_SUPPORT, 15));
        for (int x = 1; x <= 5; x++) {
            b.setAir(x, 1, 1);
            b.setAir(x, 2, 1);
        }
        b.setSolid(3, 1, 1);
        if (extraFlag != 0) b.addFlags(3, 1, 1, extraFlag);
        if (!canHarvest) b.removeFlags(3, 1, 1, NavCell.FLAG_CAN_HARVEST);
        return b.build();
    }
}
