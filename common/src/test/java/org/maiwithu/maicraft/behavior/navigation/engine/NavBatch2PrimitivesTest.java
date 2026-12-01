// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.List;
import java.util.function.Consumer;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.navigation.HazardEscapePolicy;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证柱跳上高、安全下挖、高空落地救援与空中刹车、联动喷气背包飞升，
 * 以及耕地防踩塌与树冠禁落等规则在离线纯快照算路中的表现。
 */
class NavBatch2PrimitivesTest {

    private static final int BEDROCK = NavCell.pack(NavCell.SOLID, NavCell.FULL_TOP_SIXTEENTHS,
            NavCell.FLAG_CAN_WALK_ON | NavCell.FLAG_PLACE_SUPPORT, 15);

    private final NavPlanner planner = new NavPlanner();

    @BeforeAll
    static void bootMinecraft() {
        // 岩浆脱困策略测试需读取原版岩浆方块流体状态，引导一次原版注册表。
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void 柱跳上高拒绝矮半砖耕地活板门与水中起跳仅在全高实心支撑展开() {
        // 封闭 3 格深 1x1 基岩深井（井口地面脚位 y=4）：井底 (2,0,2) 换成半砖、耕地、上半活板门或脚下灌水时，禁止原地柱跳。
        GoalCompiler.Compiled top = GoalCompiler.standOn(new BlockPos(4, 4, 2));
        BlockPos start = new BlockPos(2, 1, 2);

        NavWorldSnapshot slabFloor = bedrockPitWithFloor(b -> b.setLowStep(2, 0, 2, 8));
        assertEquals(NavPlan.Status.UNREACHABLE, planner.plan(slabFloor,
                NavPlanRequest.of(top, start, TerrainPermit.TEMPORARY).withScaffoldBlocks(true)).status());

        NavWorldSnapshot farmlandFloor = bedrockPitWithFloor(b -> b.setFarmland(2, 0, 2));
        assertEquals(NavPlan.Status.UNREACHABLE, planner.plan(farmlandFloor,
                NavPlanRequest.of(top, start, TerrainPermit.TEMPORARY).withScaffoldBlocks(true)).status());

        NavWorldSnapshot trapdoorFloor = bedrockPitWithFloor(b -> b.setTrapdoor(2, 0, 2, true, false));
        assertEquals(NavPlan.Status.UNREACHABLE, planner.plan(trapdoorFloor,
                NavPlanRequest.of(top, start, TerrainPermit.TEMPORARY).withScaffoldBlocks(true)).status());

        // 井底灌水时应靠游泳上浮或不可柱跳，不能在水格内发出 PILLAR_UP。
        NavWorldSnapshot floodedPit = bedrockPitWithFloor(b -> b.setSolid(2, 0, 2).setWater(2, 1, 2));
        NavPlan waterPlan = planner.plan(floodedPit,
                NavPlanRequest.of(top, start, TerrainPermit.TEMPORARY).withScaffoldBlocks(true));
        assertTrue(waterPlan.moves().stream().noneMatch(m -> m.kind() == NavMove.Kind.PILLAR_UP));

        // 井底换成普通整格实心方块后，成功连续两步 PILLAR_UP 再一步上坡出井。
        NavWorldSnapshot solidFloor = bedrockPitWithFloor(b -> b.setSolid(2, 0, 2));
        NavPlan ok = planner.plan(solidFloor,
                NavPlanRequest.of(top, start, TerrainPermit.TEMPORARY).withScaffoldBlocks(true));
        assertEquals(NavPlan.Status.COMPLETE, ok.status());
        long pillars = ok.moves().stream().filter(m -> m.kind() == NavMove.Kind.PILLAR_UP).count();
        assertTrue(pillars >= 2L, "3 格深井至少需要连续两次柱跳上高");
        assertTrue(ok.moves().stream()
                .filter(m -> m.kind() == NavMove.Kind.PILLAR_UP)
                .allMatch(NavMove::placedSupportUnderDestination));
    }

    @Test
    void 安全下挖支持垂直下挖并在深渊岩浆耕地与侧方危险时严厉拒绝() {
        // 基岩外壳内，玩家站在 (2,4,2)，脚下 (2,3,2) 与 (2,2,2) 为天然石，底层 (2,1,2) 为基岩地板，
        // 目标 (2,2,2) 仅能靠垂直下挖两格安全到达。
        NavWorldSnapshot shaft = NavWorldSnapshot.builder(0, 0, 0, 5, 7, 5)
                .fillBox(0, 0, 0, 4, 6, 4, BEDROCK)
                .setAir(2, 4, 2).setAir(2, 5, 2)
                .setSolid(2, 3, 2).setSolid(2, 2, 2)
                .build();
        GoalCompiler.Compiled bottom = GoalCompiler.standOn(new BlockPos(2, 2, 2));
        BlockPos start = new BlockPos(2, 4, 2);

        // TEMPORARY 许可不允许挖方，必须不可达。
        assertEquals(NavPlan.Status.UNREACHABLE,
                planner.plan(shaft, NavPlanRequest.of(bottom, start, TerrainPermit.TEMPORARY)).status());

        // NATURAL 许可下连续两步 DIG_DOWN 到达井底。
        NavPlan dug = planner.plan(shaft, NavPlanRequest.of(bottom, start, TerrainPermit.NATURAL));
        assertEquals(NavPlan.Status.COMPLETE, dug.status());
        assertEquals(2, dug.moves().size());
        assertTrue(dug.moves().stream().allMatch(m -> m.kind() == NavMove.Kind.DIG_DOWN
                && m.fallDistance() == 1 && m.breakTargets().equals(List.of(m.to()))));

        // 脚下两格下方是空气（深渊）时绝不直挖。
        NavWorldSnapshot abyss = NavWorldSnapshot.builder(0, 0, 0, 5, 6, 5)
                .fillBox(0, 0, 0, 4, 5, 4, BEDROCK)
                .setAir(2, 3, 2).setAir(2, 4, 2)
                .setSolid(2, 2, 2)
                .setAir(2, 1, 2)
                .build();
        assertEquals(NavPlan.Status.UNREACHABLE, planner.plan(abyss,
                NavPlanRequest.of(GoalCompiler.standOn(new BlockPos(2, 2, 2)),
                        new BlockPos(2, 3, 2), TerrainPermit.ANY)).status());

        // 脚下两格下方是耕地时禁止下挖踩塌耕地。
        NavWorldSnapshot overFarmland = NavWorldSnapshot.builder(0, 0, 0, 5, 6, 5)
                .fillBox(0, 0, 0, 4, 5, 4, BEDROCK)
                .setAir(2, 3, 2).setAir(2, 4, 2)
                .setSolid(2, 2, 2)
                .setFarmland(2, 1, 2)
                .build();
        assertEquals(NavPlan.Status.UNREACHABLE, planner.plan(overFarmland,
                NavPlanRequest.of(GoalCompiler.standOn(new BlockPos(2, 2, 2)),
                        new BlockPos(2, 3, 2), TerrainPermit.ANY)).status());

        // 落点正交邻格存在危险格（如一侧岩浆）时禁止垂直下挖。
        NavWorldSnapshot sideLava = NavWorldSnapshot.builder(0, 0, 0, 5, 6, 5)
                .fillBox(0, 0, 0, 4, 5, 4, BEDROCK)
                .setAir(2, 3, 2).setAir(2, 4, 2)
                .setSolid(2, 2, 2)
                .setHazard(3, 2, 2)
                .build();
        assertEquals(NavPlan.Status.UNREACHABLE, planner.plan(sideLava,
                NavPlanRequest.of(GoalCompiler.standOn(new BlockPos(2, 2, 2)),
                        new BlockPos(2, 3, 2), TerrainPermit.ANY)).status());
    }

    @Test
    void 激活岩浆脱困策略时安全下挖仍拒绝直挖释放流体的脚下方块() {
        BlockPos start = new BlockPos(2, 3, 2);
        BlockPos lavaAt = new BlockPos(2, 4, 3);
        BlockGetter lavaView = new BlockGetter() {
            @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }
            @Override public BlockState getBlockState(BlockPos pos) {
                return pos.equals(lavaAt) ? Blocks.LAVA.defaultBlockState() : Blocks.AIR.defaultBlockState();
            }
            @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
            @Override public int getHeight() { return 16; }
            @Override public int getMinBuildHeight() { return 0; }
        };
        HazardEscapePolicy activeEscape = HazardEscapePolicy.detect(lavaView, start);
        assertTrue(activeEscape.active(), "起点邻近岩浆时应激活脱困策略");
        assertTrue(activeEscape.permitsBreakingBesideLava(start, 2, 2, 2),
                "脚下 (2,2,2) 严格比起点离岩浆更远，验证脱困策略本身已对该格放行");

        // 封闭基岩竖井：脚下 (2,2,2) 标记为释液格（FLAG_BREAK_FLUID），底部 (2,1,2) 为基岩地板；
        // 即使岩浆脱困策略激活且许可为 ANY，DIG_DOWN 也必须明确拒绝向下直挖释液格。
        NavWorldSnapshot fluidBelow = NavWorldSnapshot.builder(0, 0, 0, 5, 6, 5)
                .fillBox(0, 0, 0, 4, 5, 4, BEDROCK)
                .setAir(2, 3, 2).setAir(2, 4, 2)
                .setSolid(2, 2, 2)
                .addFlags(2, 2, 2, NavCell.FLAG_BREAK_FLUID)
                .hazardEscape(activeEscape)
                .build();
        NavPlan plan = planner.plan(fluidBelow,
                NavPlanRequest.of(GoalCompiler.standOn(new BlockPos(2, 2, 2)), start, TerrainPermit.ANY));
        assertEquals(NavPlan.Status.UNREACHABLE, plan.status());
        assertTrue(plan.moves().stream().noneMatch(m -> m.kind() == NavMove.Kind.DIG_DOWN));
    }

    @Test
    void 有近处安全楼梯时优先走楼梯而非垂直下挖地板且不挖脚下梯子与活板门() {
        // 玩家在 (1,3,1) 二层平台，右侧经 (2,3,1) -> (3,2,1) -> (4,1,1) 可安全下楼走到 (1,1,1)。
        NavWorldSnapshot twoFloor = NavWorldSnapshot.builder(0, 0, 0, 6, 6, 4)
                .fillAir()
                .fillFloor(0)
                .setSolid(1, 2, 1).setSolid(2, 2, 1)
                .setSolid(3, 1, 1)
                .build();
        NavPlan stairsFirst = planner.plan(twoFloor, NavPlanRequest.of(
                GoalCompiler.standOn(new BlockPos(1, 1, 1)), new BlockPos(1, 3, 1), TerrainPermit.NATURAL));
        assertEquals(NavPlan.Status.COMPLETE, stairsFirst.status());
        assertTrue(stairsFirst.moves().stream().noneMatch(m -> m.kind() == NavMove.Kind.DIG_DOWN),
                "近处可安全下坡时应优先走安全路线，不应盲目下挖脚下地板");

        // 脚下是梯子或关闭活板门时，即使许可为 ANY 也走攀爬或开活板门，绝不垂直下挖拆毁设施。
        NavWorldSnapshot trapShaft = NavWorldSnapshot.builder(0, 0, 0, 5, 6, 5)
                .fillBox(0, 0, 0, 4, 5, 4, BEDROCK)
                .setAir(2, 3, 2).setAir(2, 4, 2)
                .setTrapdoor(2, 2, 2, true, false)
                .build();
        NavPlan openTrap = planner.plan(trapShaft, NavPlanRequest.of(
                GoalCompiler.standOn(new BlockPos(2, 2, 2)), new BlockPos(2, 3, 2), TerrainPermit.ANY));
        assertEquals(NavPlan.Status.COMPLETE, openTrap.status());
        assertTrue(openTrap.moves().stream().anyMatch(m -> m.kind() == NavMove.Kind.OPEN_PASSAGE));
        assertTrue(openTrap.moves().stream().noneMatch(m -> m.kind() == NavMove.Kind.DIG_DOWN));
    }

    @Test
    void 下落禁止踩塌耕地且高空救援严格区分空中刹车与水桶维度及保护区() {
        // 场景 A：3 格安全高度下落，下方落点全是耕地，禁止直接跳落踩塌耕地。
        NavWorldSnapshot dropToFarmland = NavWorldSnapshot.builder(0, 0, 0, 5, 7, 5)
                .fillAir()
                .setFarmland(2, 1, 2)
                .setSolid(1, 3, 2)
                .build();
        assertEquals(NavPlan.Status.UNREACHABLE, planner.plan(dropToFarmland,
                NavPlanRequest.of(GoalCompiler.standOn(new BlockPos(2, 2, 2)),
                        new BlockPos(1, 4, 2), TerrainPermit.WALK_ONLY)).status());

        // 场景 B：35 格深悬崖（超过原 24 格上限、位于 48 格救援上限内）。
        NavWorldSnapshot highCliff = NavWorldSnapshot.builder(0, 0, 0, 5, 42, 4)
                .fillAir()
                .fillFloor(1)
                .setSolid(1, 36, 2)
                .build();
        GoalCompiler.Compiled bottom = GoalCompiler.standOn(new BlockPos(2, 2, 2));
        BlockPos cliffTop = new BlockPos(1, 37, 2);

        // 无救援能力：不可达。
        assertEquals(NavPlan.Status.UNREACHABLE,
                planner.plan(highCliff, NavPlanRequest.of(bottom, cliffTop, TerrainPermit.NATURAL)).status());

        // 穿戴空中刹车：即使 WALK_ONLY（禁放落地道具），依然可安全 RESCUE_FALL。
        NavPlanRequest.LandingCapability brakeOnly =
                new NavPlanRequest.LandingCapability(true, false, false, false, false);
        NavPlan brakePlan = planner.plan(highCliff,
                NavPlanRequest.of(bottom, cliffTop, TerrainPermit.WALK_ONLY).withLanding(brakeOnly));
        assertEquals(NavPlan.Status.COMPLETE, brakePlan.status());
        assertTrue(brakePlan.moves().stream().anyMatch(m -> m.kind() == NavMove.Kind.RESCUE_FALL
                && m.fallDistance() == 35));

        // 仅携带水桶：主世界 + permit 允许落地办法时可行；WALK_ONLY 或下界蒸发维度时拒绝。
        NavPlanRequest.LandingCapability waterOverworld =
                new NavPlanRequest.LandingCapability(false, true, false, false, false);
        NavPlanRequest.LandingCapability waterNether =
                new NavPlanRequest.LandingCapability(false, true, false, false, true);
        NavPlanRequest.LandingCapability waterAndBlockNether =
                new NavPlanRequest.LandingCapability(false, true, true, false, true);

        NavPlan waterPlan = planner.plan(highCliff,
                NavPlanRequest.of(bottom, cliffTop, TerrainPermit.TEMPORARY).withLanding(waterOverworld));
        assertEquals(NavPlan.Status.COMPLETE, waterPlan.status());
        assertTrue(waterPlan.moves().stream().anyMatch(m -> m.kind() == NavMove.Kind.RESCUE_FALL));
        assertTrue(brakePlan.totalCost() < waterPlan.totalCost(), "空中刹车代价应低于放水落地救援");

        assertEquals(NavPlan.Status.UNREACHABLE, planner.plan(highCliff,
                NavPlanRequest.of(bottom, cliffTop, TerrainPermit.WALK_ONLY).withLanding(waterOverworld)).status());
        assertEquals(NavPlan.Status.UNREACHABLE, planner.plan(highCliff,
                NavPlanRequest.of(bottom, cliffTop, TerrainPermit.TEMPORARY).withLanding(waterNether)).status());
        assertEquals(NavPlan.Status.COMPLETE, planner.plan(highCliff,
                NavPlanRequest.of(bottom, cliffTop, TerrainPermit.TEMPORARY).withLanding(waterAndBlockNether)).status());

        // 落点格受保护时：放水道具救援被拦截，但空中刹车不改方块仍可放行。
        NavWorldSnapshot protectedLanding = NavWorldSnapshot.builder(0, 0, 0, 5, 42, 4)
                .fillAir()
                .fillFloor(1)
                .setSolid(1, 36, 2)
                .setProtected(2, 2, 2)
                .setProtected(1, 2, 1)
                .setProtected(1, 2, 3)
                .setProtected(0, 2, 2)
                .build();
        assertEquals(NavPlan.Status.UNREACHABLE, planner.plan(protectedLanding,
                NavPlanRequest.of(bottom, cliffTop, TerrainPermit.TEMPORARY).withLanding(waterOverworld)).status());
        assertEquals(NavPlan.Status.COMPLETE, planner.plan(protectedLanding,
                NavPlanRequest.of(bottom, cliffTop, TerrainPermit.WALK_ONLY).withLanding(brakeOnly)).status());
    }

    @Test
    void 喷气背包飞升优先于多层柱跳并拒绝落在树冠或穿透头顶障碍() {
        // 5 格高悬崖：角色在 (1,1,2)，x=2 为 5 格高平台（顶面 y=5，脚位 y=6），目标在 (3,6,2)。
        NavWorldSnapshot cliff = NavWorldSnapshot.builder(0, 0, 0, 6, 12, 5)
                .fillAir()
                .fillFloor(0)
                .fillBox(2, 1, 0, 5, 5, 4, NavWorldSnapshot.Builder.defaultSolid(true))
                .build();
        GoalCompiler.Compiled highGoal = GoalCompiler.standOn(new BlockPos(3, 6, 2));
        BlockPos start = new BlockPos(1, 1, 2);

        // 同时给垫块和喷气背包（maxBlocks=10, ticksPerBlock=3.0）：高差 5 格时应一步 FLY_UP 而非 5 次柱跳。
        NavPlanRequest.FlyUpCapability jetpack = new NavPlanRequest.FlyUpCapability(10, 3.0);
        NavPlan flyPlan = planner.plan(cliff, NavPlanRequest.of(highGoal, start, TerrainPermit.TEMPORARY)
                .withScaffoldBlocks(true).withFlyUp(jetpack));
        assertEquals(NavPlan.Status.COMPLETE, flyPlan.status());
        assertTrue(flyPlan.moves().stream().anyMatch(m -> m.kind() == NavMove.Kind.FLY_UP
                && m.from().equals(new BlockPos(1, 1, 2)) && m.to().equals(new BlockPos(2, 6, 2))));
        assertTrue(flyPlan.moves().stream().noneMatch(m -> m.kind() == NavMove.Kind.PILLAR_UP));

        // 超过 maxBlocks 上限（maxBlocks=4，高差 5 格）时不产生 FLY_UP。
        NavPlan tooHigh = planner.plan(cliff, NavPlanRequest.of(highGoal, start, TerrainPermit.WALK_ONLY)
                .withFlyUp(new NavPlanRequest.FlyUpCapability(4, 3.0)));
        assertEquals(NavPlan.Status.UNREACHABLE, tooHigh.status());

        // 整片起飞区上方 y=4 均有实心屋檐且高台占满全宽，任何位置都无法穿顶飞升。
        NavWorldSnapshot roofBlocked = NavWorldSnapshot.builder(0, 0, 0, 6, 12, 5)
                .fillAir()
                .fillFloor(0)
                .fillBox(2, 1, 0, 6, 5, 5, NavWorldSnapshot.Builder.defaultSolid(true))
                .fillBox(0, 4, 0, 1, 4, 5, BEDROCK)
                .build();
        assertEquals(NavPlan.Status.UNREACHABLE, planner.plan(roofBlocked,
                NavPlanRequest.of(highGoal, start, TerrainPermit.WALK_ONLY).withFlyUp(jetpack)).status());

        // 树冠高台（顶层 y=5 为 LEAVES）：禁止借助喷气背包飞上树冠；换成实心高台立即飞升成功。
        NavWorldSnapshot treeCanopy = NavWorldSnapshot.builder(0, 0, 0, 6, 13, 5)
                .fillAir()
                .setSolid(1, 0, 2)
                .setLeaves(2, 5, 2)
                .build();
        NavPlan canopyPlan = planner.plan(treeCanopy,
                NavPlanRequest.of(GoalCompiler.standOn(new BlockPos(2, 6, 2)),
                        start, TerrainPermit.WALK_ONLY).withFlyUp(jetpack));
        assertEquals(NavPlan.Status.UNREACHABLE, canopyPlan.status());
        assertTrue(canopyPlan.moves().stream().noneMatch(m -> m.kind() == NavMove.Kind.FLY_UP));

        NavWorldSnapshot solidPerch = NavWorldSnapshot.builder(0, 0, 0, 6, 13, 5)
                .fillAir()
                .setSolid(1, 0, 2)
                .setSolid(2, 5, 2)
                .build();
        NavPlan perchPlan = planner.plan(solidPerch,
                NavPlanRequest.of(GoalCompiler.standOn(new BlockPos(2, 6, 2)),
                        start, TerrainPermit.WALK_ONLY).withFlyUp(jetpack));
        assertEquals(NavPlan.Status.COMPLETE, perchPlan.status());
        assertTrue(perchPlan.moves().stream().anyMatch(m -> m.kind() == NavMove.Kind.FLY_UP));

        // 能力模型边界：maxBlocks < 2 或 ticksPerBlock == 0 视作不可用。
        assertFalse(NavPlanRequest.FlyUpCapability.NONE.available());
        assertFalse(new NavPlanRequest.FlyUpCapability(1, 3.0).available());
        assertFalse(new NavPlanRequest.FlyUpCapability(5, 0.0).available());
        assertTrue(jetpack.available());
    }

    // 构造 3 格深 1x1 基岩封闭井，允许调用方自定义井底格 (2,0,2) 与起跳环境。
    private static NavWorldSnapshot bedrockPitWithFloor(Consumer<NavWorldSnapshot.Builder> customizer) {
        NavWorldSnapshot.Builder builder = NavWorldSnapshot.builder(0, 0, 0, 6, 8, 6)
                .fillAir()
                .fillBox(0, 0, 0, 5, 3, 5, BEDROCK)
                .setAir(2, 1, 2)
                .setAir(2, 2, 2)
                .setAir(2, 3, 2);
        customizer.accept(builder);
        return builder.build();
    }
}
