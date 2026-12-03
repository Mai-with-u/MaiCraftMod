// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import org.maiwithu.maicraft.behavior.landing.CatchesFall;
import org.maiwithu.maicraft.behavior.landing.spi.FallBrake;
import org.maiwithu.maicraft.behavior.navigation.spi.FlyUpGear;
import org.maiwithu.maicraft.behavior.navigation.spi.FlyUpGearSelector;
import org.maiwithu.maicraft.behavior.navigation.spi.MovingStructure;
import org.maiwithu.maicraft.behavior.navigation.spi.StowBeforeWalking;
import org.maiwithu.maicraft.game.interaction.InteractionSender;
import org.maiwithu.maicraft.game.menu.MenuActions;
import org.maiwithu.maicraft.game.menu.MenuConfirmation;
import org.maiwithu.maicraft.game.menu.PendingMenuAction;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 离线验证客户端寻路四个独立协调组件（{@link NavCameraCourse}、{@link NavMovingObstacleWait}、
 * {@link NavGearCoordinator} 与 {@link NavLandingCoordinator}）的纯数学、节律状态机与收场记账逻辑。
 */
class NavClientCoordinatorsTest {

    private static final BlockState AIR;
    private static final BlockState STONE;

    static {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        AIR = Blocks.AIR.defaultBlockState();
        STONE = Blocks.STONE.defaultBlockState();
    }

    @Test
    void 镜头俯仰在普通步行固定略低头潜泳按请求限幅() {
        for (float pitch : new float[]{80.0f, -30.0f, 8.0f, 90.0f, -90.0f}) {
            assertEquals(8.0f, NavCameraCourse.pitch(pitch, false));
            assertEquals(pitch, NavCameraCourse.pitch(pitch, true));
        }
        assertEquals(90.0f, NavCameraCourse.pitch(135.0f, true));
        assertEquals(-90.0f, NavCameraCourse.pitch(-120.0f, true));
    }

    @Test
    void 镜头第一刻直接对正且同刻重复请求不叠加转速() {
        NavCameraCourse course = new NavCameraCourse();
        course.target(0.0f, false, 1L);
        assertEquals(90.0f, course.target(90.0f, false, 1L));
        course.reset();
        assertEquals(0.0f, course.target(0.0f, false, 2L));
        assertEquals(9.0f, course.target(90.0f, false, 3L));
        for (int i = 0; i < 8; i++) {
            assertEquals(9.0f, course.target(90.0f, false, 3L));
        }
        assertEquals(-9.0f, course.target(-90.0f, false, 3L));
        assertEquals(-18.0f, course.target(-90.0f, false, 4L));
    }

    @Test
    void 镜头步行偏差超过二十五度转向并对正到一度以内() {
        NavCameraCourse course = new NavCameraCourse();
        course.target(0.0f, false, 1L);
        assertEquals(0.0f, course.target(20.0f, false, 2L));
        float yaw = 0.0f;
        for (long tick = 3L; tick < 20L; tick++) {
            yaw = course.target(40.0f, false, tick);
        }
        assertEquals(40.0f, yaw);
    }

    @Test
    void 镜头同侧持续偏移满十刻触发纠正左右交替摆动不晃头() {
        NavCameraCourse course = new NavCameraCourse();
        course.target(0.0f, false, 100L);
        for (long tick = 101L; tick < 110L; tick++) {
            assertEquals(0.0f, course.target(15.0f, false, tick));
        }
        float yaw = 0.0f;
        for (long tick = 110L; tick < 130L; tick++) {
            yaw = course.target(15.0f, false, tick);
        }
        assertEquals(15.0f, yaw);

        course.reset();
        course.target(0.0f, false, 200L);
        for (long tick = 201L; tick < 240L; tick++) {
            assertEquals(0.0f, course.target(tick % 2L == 0L ? 10.0f : -10.0f, false, tick));
        }
    }

    @Test
    void 镜头疾跑偏差超过五度即转且每刻上限十二度() {
        NavCameraCourse course = new NavCameraCourse();
        course.target(0.0f, true, 1L);
        assertEquals(0.0f, course.target(4.0f, true, 2L));
        assertEquals(7.0f, course.target(7.0f, true, 3L));
        assertEquals(19.0f, course.target(30.0f, true, 4L));
        assertEquals(30.0f, course.target(30.0f, true, 5L));
    }

    @Test
    void 镜头前瞻点取四格外路点并在六格上限与空路线安全返回() {
        List<BlockPos> staircase = List.of(
                new BlockPos(0, 64, 0), new BlockPos(1, 64, 0), new BlockPos(2, 64, 1),
                new BlockPos(3, 64, 1), new BlockPos(4, 64, 2), new BlockPos(5, 64, 2), new BlockPos(6, 64, 3));
        Vec3 origin = new Vec3(0.5, 64.0, 0.5);
        assertEquals(Vec3.atBottomCenterOf(new BlockPos(4, 64, 2)),
                NavCameraCourse.lookAhead(staircase, 1, origin));

        List<BlockPos> pillar = List.of(
                new BlockPos(0, 64, 0), new BlockPos(0, 65, 0), new BlockPos(0, 66, 0),
                new BlockPos(0, 67, 0), new BlockPos(0, 68, 0), new BlockPos(0, 69, 0),
                new BlockPos(0, 70, 0), new BlockPos(0, 71, 0), new BlockPos(0, 72, 0));
        assertEquals(Vec3.atBottomCenterOf(new BlockPos(0, 70, 0)),
                NavCameraCourse.lookAhead(pillar, 1, origin));
        assertEquals(Vec3.atBottomCenterOf(new BlockPos(6, 64, 3)),
                NavCameraCourse.lookAhead(staircase, 99, origin));
        assertNull(NavCameraCourse.lookAhead(List.of(), 1, origin));
    }

    @Test
    void 镜头前瞻水平距离不足一格时维持当前偏航并写入导航通道() {
        NavCameraCourse course = new NavCameraCourse();
        StubInput input = new StubInput();
        Vec3 eye = new Vec3(0.5, 65.62, 0.5);
        // 锚点就在正上方：水平距离不足 1 格，维持当前偏航 42 度。
        course.applyToward(input, eye, 42.0f, new Vec3(0.5, 69.0, 0.5), false, false, 0.0f, 10L);
        assertEquals(1, input.navLookCount);
        assertEquals(42.0f, input.lastLookYaw);
        assertEquals(8.0f, input.lastLookPitch);
        assertEquals(10L, input.lastLookTick);

        // 潜泳状态向正南远处看（rawYaw = 0），保留潜泳俯仰角。
        course.reset();
        course.applyToward(input, eye, 42.0f, new Vec3(0.5, 64.0, 6.5), false, true, -35.0f, 11L);
        assertEquals(0.0f, input.lastLookYaw, 0.01f);
        assertEquals(-35.0f, input.lastLookPitch);
    }

    @Test
    void 移动结构过滤跳过承载角色与静止结构并为平移附加两刻前导盒() {
        AABB baseBox = new AABB(10, 64, 10, 11, 66, 12);
        MovingStructure still = new MovingStructure("still", List.of(baseBox), baseBox, true,
                new MovingStructure.Motion.Still(), null, false);
        MovingStructure carried = new MovingStructure("deck", List.of(baseBox), baseBox, true,
                new MovingStructure.Motion.Sliding(new Vec3(0, 0, 1)), null, true);
        MovingStructure sliding = new MovingStructure("train", List.of(baseBox), baseBox, true,
                new MovingStructure.Motion.Sliding(new Vec3(0, 0, 1.5)), null, false);
        MovingStructure turning = new MovingStructure("windmill", List.of(baseBox),
                new AABB(0, 64, 0, 3, 66, 1), true,
                new MovingStructure.Motion.Turning(new Vec3(0.5, 70.5, 0.5), Direction.Axis.Z, 5.0), null, false);

        List<AABB> boxes = NavMovingObstacleWait.collectMovingBoxes(List.of(still, carried, sliding, turning));
        assertEquals(2, boxes.size());
        // 平移速度 +1.5/刻，附加 2 刻前导后 Z 轴上界从 12 延伸到 15。
        assertEquals(new AABB(10, 64, 10, 11, 66, 15), boxes.get(0));
        // 旋转结构转换为绕 Z 轴半径 5 格的扫盘。
        assertEquals(new AABB(-4.5, 65.5, 0, 5.5, 75.5, 1), boxes.get(1));
    }

    @Test
    void 前方被移动结构挡住按十刻节律等待并在五秒超时后提示重算() {
        List<BlockPos> ahead = List.of(new BlockPos(0, 64, 0), new BlockPos(1, 64, 0), new BlockPos(2, 64, 0));
        List<AABB> train = List.of(new AABB(2, 64, -4, 3, 67, 4));
        NavMovingObstacleWait wait = new NavMovingObstacleWait();

        assertTrue(wait.holds(0L, ahead, train));
        assertTrue(wait.waiting());
        assertFalse(wait.timedOutNeedReplan());
        // 十刻检查窗口之间即使传入空列表也保持既有等待状态。
        assertTrue(wait.holds(5L, ahead, List.of()));
        // 到第 10 刻检查时障碍已离开：自动复位等待状态。
        assertFalse(wait.holds(10L, ahead, List.of()));
        assertFalse(wait.waiting());
        assertFalse(wait.timedOutNeedReplan());

        // 再次被持续挡住满 100 刻（5 秒）：超时放弃并暴露重算提示。
        assertTrue(wait.holds(20L, ahead, train));
        assertTrue(wait.holds(119L, ahead, train));
        assertFalse(wait.holds(120L, ahead, train));
        assertFalse(wait.waiting());
        assertTrue(wait.timedOutNeedReplan());

        // 障碍离开或主动重置后重算标记清零。
        wait.reset();
        assertFalse(wait.timedOutNeedReplan());
        assertTrue(wait.holds(125L, ahead, train));
    }

    @Test
    void 脚下当前格已被动态结构扫到时不原地等待且超出十六格不拦截() {
        List<BlockPos> ahead = List.of(new BlockPos(0, 64, 0), new BlockPos(1, 64, 0));
        assertFalse(new NavMovingObstacleWait().holds(0L, ahead, List.of(new AABB(-1, 64, -1, 2, 66, 2))));

        List<BlockPos> farAhead = List.of(new BlockPos(0, 64, 0), new BlockPos(17, 64, 0));
        assertFalse(new NavMovingObstacleWait().holds(0L, farAhead, List.of(new AABB(17, 64, -1, 18, 66, 1))));
    }

    @Test
    void 挡路界面无人使用时关界面刹车但方块作业中或界面正被使用时放行() {
        StubInput input = new StubInput();
        StubMenus inUseMenus = new StubMenus(true, true);
        NavGearCoordinator gear = new NavGearCoordinator(List::of, List::of, ctx -> true);
        assertEquals(NavGearCoordinator.State.FREE,
                gear.tick(new StubContext(input, inUseMenus, () -> 10L), false, false, false));
        assertEquals(0, inUseMenus.closeRequests);

        StubMenus strayMenus = new StubMenus(true, false);
        // 方块作业正在使用背包换槽时不误关界面。
        assertEquals(NavGearCoordinator.State.FREE,
                gear.tick(new StubContext(input, strayMenus, () -> 11L), false, false, true));
        assertEquals(0, strayMenus.closeRequests);

        // 非方块作业且无人使用：关界面并原地刹车。
        assertEquals(NavGearCoordinator.State.BUSY,
                gear.tick(new StubContext(input, strayMenus, () -> 12L), false, false, false));
        assertEquals(1, strayMenus.closeRequests);
        assertEquals(1, input.stoppedCount);
    }

    @Test
    void 飞升装备查询取最大可达高度并在着地飞升步拉起开关与处理失败() {
        AtomicBoolean highReady = new AtomicBoolean(false);
        ScriptedAction prepareOk = new ScriptedAction("打开高级喷气背包", List.of(
                ActionStatus.running(), ActionStatus.done()));
        FlyUpGear lowGear = new FlyUpGear() {
            @Override public Optional<Reach> reach(PlayerContext context) { return Optional.of(new Reach(6, 2.0)); }
            @Override public boolean ready(PlayerContext context) { return false; }
            @Override public Action prepare(PlayerContext context) {
                throw new AssertionError("应选择可达高度更高的装备");
            }
        };
        FlyUpGear highGear = new FlyUpGear() {
            @Override public Optional<Reach> reach(PlayerContext context) { return Optional.of(new Reach(18, 1.5)); }
            @Override public boolean ready(PlayerContext context) { return highReady.get(); }
            @Override public Action prepare(PlayerContext context) { return prepareOk; }
        };

        StubInput input = new StubInput();
        StubContext context = new StubContext(input, null, () -> 20L);
        NavGearCoordinator gear = new NavGearCoordinator(() -> List.of(lowGear, highGear), List::of, ctx -> true);

        assertEquals(Optional.of(new FlyUpGear.Reach(18, 1.5)),
                FlyUpGearSelector.bestReach(List.of(lowGear, highGear), context));
        assertFalse(gear.flyUpReady(context));
        assertFalse(gear.activeGearBusy());

        assertEquals(NavGearCoordinator.State.BUSY, gear.tick(context, true, false, false));
        assertTrue(gear.activeGearBusy());
        assertEquals(1, input.stoppedCount);

        highReady.set(true);
        assertEquals(NavGearCoordinator.State.FINISHED, gear.tick(context, true, false, false));
        assertFalse(gear.activeGearBusy());
        assertTrue(gear.flyUpReady(context));
        // 已就绪后再遇到飞升步直接放行。
        assertEquals(NavGearCoordinator.State.FREE, gear.tick(context, true, false, false));

        // 开启飞升装备失败时返回 FAILED 并记录卡住问题。
        highReady.set(false);
        ScriptedAction prepareFail = new ScriptedAction("开启失败", List.of(
                new ActionStatus.Failed(Problem.of(Problem.Kind.STUCK, "喷气背包开关无响应", null))));
        NavGearCoordinator failingGear = new NavGearCoordinator(() -> List.of(new FlyUpGear() {
            @Override public Optional<Reach> reach(PlayerContext ctx) { return Optional.of(new Reach(12, 2.0)); }
            @Override public boolean ready(PlayerContext ctx) { return false; }
            @Override public Action prepare(PlayerContext ctx) { return prepareFail; }
        }), List::of, ctx -> true);
        assertEquals(NavGearCoordinator.State.FAILED, failingGear.tick(context, true, false, false));
        assertNotNull(failingGear.problem());
        assertEquals(Problem.Kind.STUCK, failingGear.problem().kind());
        assertTrue(failingGear.problem().message().contains("喷气背包开关无响应"));
    }

    @Test
    void 非飞升步自动收起误开装备且连飞间隙不收起关不掉不阻断走路() {
        AtomicInteger stowCalls = new AtomicInteger();
        ScriptedAction failingStow = new ScriptedAction("收起喷气背包", List.of(
                ActionStatus.running(),
                ActionStatus.failed(Problem.of(Problem.Kind.STUCK, "收起开关超时", null))));
        StowBeforeWalking stow = ctx -> {
            stowCalls.incrementAndGet();
            return Optional.of(failingStow);
        };
        StubInput input = new StubInput();
        StubContext context = new StubContext(input, null, () -> 30L);
        NavGearCoordinator gear = new NavGearCoordinator(List::of, () -> List.of(stow), ctx -> false);

        // 下一步还要飞升时不收起。
        assertEquals(NavGearCoordinator.State.FREE, gear.tick(context, false, true, false));
        assertEquals(0, stowCalls.get());
        // 正在空中飞升时也不收起。
        assertEquals(NavGearCoordinator.State.FREE, gear.tick(context, true, false, false));
        assertEquals(0, stowCalls.get());

        // 普通步行拉起收起动作，即使收起失败也只记日志、返回 FINISHED 不判失败。
        assertEquals(NavGearCoordinator.State.BUSY, gear.tick(context, false, false, false));
        assertTrue(gear.activeGearBusy());
        assertEquals(NavGearCoordinator.State.FINISHED, gear.tick(context, false, false, false));
        assertFalse(gear.activeGearBusy());
        assertNull(gear.problem());

        // 进行中的动作调用 drop 后立刻释放。
        NavGearCoordinator droppable = new NavGearCoordinator(List::of,
                () -> List.of(ctx -> Optional.of(new ScriptedAction("持续收起", List.of(ActionStatus.running())))),
                ctx -> true);
        assertEquals(NavGearCoordinator.State.BUSY, droppable.tick(context, false, false, false));
        assertTrue(droppable.activeGearBusy());
        droppable.drop();
        assertFalse(droppable.activeGearBusy());
    }

    @Test
    void 空中刹车只读探测无副作用且计划内下落优先使用空中刹车() {
        FakeRescue brakeRescue = new FakeRescue(false);
        brakeRescue.complete = false;
        brakeRescue.prepareReady = true;
        brakeRescue.touchedDown = false;
        AtomicInteger brakeQueries = new AtomicInteger();
        AtomicInteger planQueries = new AtomicInteger();
        FallBrake fallBrake = ctx -> {
            brakeQueries.incrementAndGet();
            return Optional.of(brakeRescue);
        };
        StubProbe probe = new StubProbe();
        probe.onGround = true;
        probe.standsAtTarget = true;
        probe.onPlanAidedFall = () -> {
            planQueries.incrementAndGet();
            return Optional.empty();
        };

        StubInput input = new StubInput();
        StubContext context = new StubContext(input, null, () -> 40L);
        NavLandingCoordinator coordinator = new NavLandingCoordinator(() -> List.of(fallBrake), cell -> false, probe);

        assertTrue(coordinator.hasFallBrakeAvailable(context));
        assertEquals(1, brakeQueries.get());
        assertEquals(0, brakeRescue.prepareCalls);
        assertEquals(0, brakeRescue.tickCalls);
        assertFalse(coordinator.inProgress());

        // 计划内高空下落站在出发点：直接采用空中刹车，不触发翻背包找水桶。
        NavLandingCoordinator.Step step = coordinator.beforeStep(
                context, new BlockPos(0, 80, 0), new BlockPos(0, 64, 0), true, true, LongSets.emptySet());
        assertEquals(NavLandingCoordinator.Step.ENGINE, step);
        assertEquals(0, planQueries.get());
        assertTrue(coordinator.inProgress());
        assertEquals(1, brakeRescue.prepareCalls);
    }

    @Test
    void 计划内高空下落无可用救援时返回阻断绝不盲目跳崖() {
        StubProbe probe = new StubProbe();
        probe.onGround = true;
        probe.standsAtTarget = true;
        StubContext context = new StubContext(new StubInput(), null, () -> 50L);
        NavLandingCoordinator coordinator = new NavLandingCoordinator(List::of, cell -> false, probe);

        NavLandingCoordinator.Step step = coordinator.beforeStep(
                context, new BlockPos(0, 80, 0), new BlockPos(0, 64, 0), true, true, LongSets.emptySet());
        assertEquals(NavLandingCoordinator.Step.BLOCKED, step);
        assertNotNull(coordinator.blockedReason());
        assertFalse(coordinator.blockedReason().isBlank());
        assertFalse(coordinator.inProgress());
    }

    @Test
    void 计划内高空下落完整经历备料离地空中转向落地收回与收场记账() {
        BlockPos from = new BlockPos(0, 80, 0);
        BlockPos to = new BlockPos(1, 64, 0);
        FakeRescue planned = new FakeRescue(false);
        planned.complete = false;
        planned.prepareReady = false;
        planned.touchedDown = false;
        planned.airborneMove = new PlayerInput.Movement(1.0f, 0.0f, false, true, false);

        StubProbe probe = new StubProbe();
        probe.onGround = true;
        probe.standsAtTarget = true;
        probe.onPlanAidedFall = () -> Optional.of(planned);

        StubInput input = new StubInput();
        long[] tick = {60L};
        StubContext context = new StubContext(input, null, () -> tick[0]);
        NavLandingCoordinator coordinator = new NavLandingCoordinator(List::of, cell -> false, probe);

        // 出发点备料未好：保持 HOLD。
        assertEquals(NavLandingCoordinator.Step.HOLD,
                coordinator.beforeStep(context, from, to, true, true, LongSets.emptySet()));
        assertTrue(coordinator.inProgress());
        assertFalse(coordinator.steersAirborne());

        // 备好后放行起跳。
        tick[0] = 61L;
        planned.prepareReady = true;
        assertEquals(NavLandingCoordinator.Step.ENGINE,
                coordinator.beforeStep(context, from, to, true, true, LongSets.emptySet()));

        // 离地后空中转向由救援接管。
        tick[0] = 62L;
        probe.onGround = false;
        assertEquals(NavLandingCoordinator.Step.ENGINE,
                coordinator.beforeStep(context, from, to, true, true, LongSets.emptySet()));
        assertTrue(coordinator.steersAirborne());
        assertEquals(planned.airborneMove, coordinator.airborneMovement(context, 0.0f));
        assertEquals(1, planned.tickCalls);

        // 落地收回阶段持住身体返回 HOLD。
        tick[0] = 63L;
        probe.onGround = true;
        planned.touchedDown = true;
        planned.placed(to);
        assertEquals(NavLandingCoordinator.Step.HOLD,
                coordinator.beforeStep(context, from, to, true, true, LongSets.emptySet()));

        // 收回完成：返回 ENGINE 并写入经过且抵消已收回格子。
        tick[0] = 64L;
        planned.collected(to);
        planned.complete = true;
        assertEquals(NavLandingCoordinator.Step.ENGINE,
                coordinator.beforeStep(context, from, to, true, true, LongSets.emptySet()));
        assertFalse(coordinator.inProgress());
        assertFalse(coordinator.steersAirborne());
        assertEquals(1, coordinator.notes().size());
        assertEquals(List.of(), coordinator.leftInPlace());
    }

    @Test
    void 出发前路线变化取消备料而备料失败则阻断起跳() {
        BlockPos from = new BlockPos(0, 80, 0);
        BlockPos to = new BlockPos(1, 64, 0);
        FakeRescue cancelled = new FakeRescue(false);
        cancelled.complete = false;
        cancelled.prepareReady = false;

        StubProbe probe = new StubProbe();
        probe.onGround = true;
        probe.standsAtTarget = true;
        probe.onPlanAidedFall = () -> Optional.of(cancelled);

        StubContext context = new StubContext(new StubInput(), null, () -> 70L);
        NavLandingCoordinator coordinator = new NavLandingCoordinator(List::of, cell -> false, probe);

        assertEquals(NavLandingCoordinator.Step.HOLD,
                coordinator.beforeStep(context, from, to, true, true, LongSets.emptySet()));
        // 路线变更：取消本次救援，不写失败账。
        assertEquals(NavLandingCoordinator.Step.ENGINE,
                coordinator.beforeStep(context, from, new BlockPos(2, 64, 0), true, true, LongSets.emptySet()));
        assertEquals(List.of("路线换了，不从这里跳"), cancelled.stoppedWith);
        assertFalse(coordinator.inProgress());
        assertEquals(0, coordinator.notes().size());

        // 备料失败：阻断起跳并入账。
        FakeRescue failedPrep = new FakeRescue(true);
        failedPrep.complete = false;
        failedPrep.prepareReady = false;
        probe.onPlanAidedFall = () -> Optional.of(failedPrep);
        assertEquals(NavLandingCoordinator.Step.BLOCKED,
                coordinator.beforeStep(context, from, to, true, true, LongSets.emptySet()));
        assertNotNull(coordinator.blockedReason());
        assertTrue(coordinator.blockedReason().contains("出发前没备好"));
        assertEquals(1, coordinator.notes().size());
        assertTrue(coordinator.notes().getFirst().startsWith("落地救援没成"));
    }

    @Test
    void 意外坠落优先用空中刹车并按五刻节流就地搜索() {
        AtomicInteger emergencyFindCalls = new AtomicInteger();
        FakeRescue emergencyRescue = new FakeRescue(false);
        emergencyRescue.complete = false;
        emergencyRescue.touchedDown = false;

        StubProbe probe = new StubProbe();
        probe.onGround = false;
        probe.emergencyNeeded = true;
        probe.onEmergencyFind = () -> {
            int count = emergencyFindCalls.incrementAndGet();
            return count >= 2 ? Optional.of(emergencyRescue) : Optional.empty();
        };

        long[] tick = {100L};
        StubContext context = new StubContext(new StubInput(), null, () -> tick[0]);
        NavLandingCoordinator coordinator = new NavLandingCoordinator(List::of, cell -> false, probe);

        // 第 100 刻首次搜索未找到落点，记下节流起点。
        assertEquals(NavLandingCoordinator.Step.ENGINE,
                coordinator.beforeStep(context, null, null, false, true, LongSets.emptySet()));
        assertEquals(1, emergencyFindCalls.get());
        assertFalse(coordinator.inProgress());

        // 间隔未满 5 刻时不重复扫描。
        tick[0] = 104L;
        assertEquals(NavLandingCoordinator.Step.ENGINE,
                coordinator.beforeStep(context, null, null, false, true, LongSets.emptySet()));
        assertEquals(1, emergencyFindCalls.get());

        // 满 5 刻后再次搜索命中并立即空中接管。
        tick[0] = 105L;
        assertEquals(NavLandingCoordinator.Step.ENGINE,
                coordinator.beforeStep(context, null, null, false, true, LongSets.emptySet()));
        assertEquals(2, emergencyFindCalls.get());
        assertTrue(coordinator.inProgress());
        assertTrue(coordinator.steersAirborne());
        assertEquals(1, emergencyRescue.tickCalls);

        // 有空中刹车时意外坠落优先走刹车，不触发就地扫描。
        FakeRescue brake = new FakeRescue(false);
        brake.complete = false;
        brake.touchedDown = false;
        AtomicInteger skippedFind = new AtomicInteger();
        probe.onEmergencyFind = () -> {
            skippedFind.incrementAndGet();
            return Optional.empty();
        };
        NavLandingCoordinator withBrake = new NavLandingCoordinator(
                () -> List.of(ctx -> Optional.of(brake)), cell -> false, probe);
        tick[0] = 120L;
        assertEquals(NavLandingCoordinator.Step.ENGINE,
                withBrake.beforeStep(context, null, null, false, true, LongSets.emptySet()));
        assertEquals(0, skippedFind.get());
        assertTrue(withBrake.inProgress());
        assertTrue(withBrake.steersAirborne());
    }

    @Test
    void 落地救援收场抵消先放后收的方块并兼容矮方块出发脚位识别() {
        NavLandingCoordinator coordinator = new NavLandingCoordinator(List::of, cell -> false);
        FakeRescue rescue = new FakeRescue(false);
        BlockPos recovered = new BlockPos(1, 63, 2);
        BlockPos unrecovered = new BlockPos(4, 63, 5);
        rescue.placed(recovered);
        rescue.collected(recovered);
        rescue.placed(unrecovered);
        coordinator.attachForTest(rescue);

        coordinator.stop(null, "走路结束");
        assertEquals(List.of(unrecovered), coordinator.leftInPlace());
        assertEquals(1, coordinator.notes().size());
        assertTrue(coordinator.notes().getFirst().contains("落地救援（minecraft:water_bucket，落点 1, 63, 2）：测试接住"));
        // 重复 stop 不重复写账。
        coordinator.stop(null, "再次停止");
        assertEquals(1, coordinator.notes().size());

        FlatBlockView world = new FlatBlockView();
        world.put(new BlockPos(0, 64, 0), Blocks.SOUL_SAND.defaultBlockState());
        world.put(new BlockPos(2, 64, 0), Blocks.STONE_SLAB.defaultBlockState());
        world.put(new BlockPos(4, 64, 0), Blocks.FARMLAND.defaultBlockState());
        world.put(new BlockPos(6, 64, 0), STONE);
        assertTrue(NavLandingCoordinator.standsAt(world, new Vec3(0.5, 64.875, 0.5), new BlockPos(0, 65, 0)));
        assertTrue(NavLandingCoordinator.standsAt(world, new Vec3(2.5, 64.5, 0.5), new BlockPos(2, 65, 0)));
        assertTrue(NavLandingCoordinator.standsAt(world, new Vec3(4.5, 64.9375, 0.5), new BlockPos(4, 65, 0)));
        assertTrue(NavLandingCoordinator.standsAt(world, new Vec3(6.5, 65.0, 0.5), new BlockPos(6, 65, 0)));
        assertFalse(NavLandingCoordinator.standsAt(world, new Vec3(6.5, 65.0, 0.5), new BlockPos(7, 65, 0)));
    }

    @Test
    void 船落兜底救援拦截神圣格保护区与禁止落地办法许可() {
        BlockPos landing = new BlockPos(10, 64, 12);
        BlockPos other = new BlockPos(11, 64, 12);
        LongSet sacredLanding = LongSets.singleton(landing.asLong());
        LongSet sacredOther = LongSets.singleton(other.asLong());

        // 许可允许且落点既不受保护也不在神圣格内时放行放船。
        assertTrue(NavLandingCoordinator.mayPlaceBoatAt(true, landing, cell -> false, LongSets.emptySet()));
        assertTrue(NavLandingCoordinator.mayPlaceBoatAt(true, landing, cell -> false, sacredOther));
        assertTrue(NavLandingCoordinator.mayPlaceBoatAt(true, landing, null, null));

        // 落点位于目标神圣格（noEntryCells）时必须拦截船落回退。
        assertFalse(NavLandingCoordinator.mayPlaceBoatAt(true, landing, cell -> false, sacredLanding));
        // 落点位于保护区、关闭落地办法许可或目标格为空时同样拦截。
        assertFalse(NavLandingCoordinator.mayPlaceBoatAt(true, landing, landing::equals, LongSets.emptySet()));
        assertFalse(NavLandingCoordinator.mayPlaceBoatAt(false, landing, cell -> false, LongSets.emptySet()));
        assertFalse(NavLandingCoordinator.mayPlaceBoatAt(true, null, cell -> false, LongSets.emptySet()));
    }

    private static final class ScriptedAction implements Action {
        private final String description;
        private final List<ActionStatus> steps;
        private int cursor;

        ScriptedAction(String description, List<ActionStatus> steps) {
            this.description = description;
            this.steps = steps;
        }

        @Override public ActionStatus tick(TickContext context) {
            int index = Math.min(cursor++, steps.size() - 1);
            return steps.get(index);
        }

        @Override public String describe() {
            return description;
        }
    }

    private static final class FakeRescue implements CatchesFall {
        final List<Change> changes = new ArrayList<>();
        final List<String> stoppedWith = new ArrayList<>();
        final boolean failed;
        boolean complete = true;
        boolean prepareReady = true;
        boolean touchedDown = true;
        int prepareCalls;
        int tickCalls;
        PlayerInput.Movement airborneMove = PlayerInput.Movement.STOPPED;

        FakeRescue(boolean failed) {
            this.failed = failed;
        }

        void placed(BlockPos cell) {
            changes.add(new Change(cell, AIR, STONE));
        }

        void collected(BlockPos cell) {
            changes.add(new Change(cell, STONE, AIR));
        }

        @Override public boolean prepare(PlayerContext context) {
            prepareCalls++;
            return prepareReady;
        }

        @Override public void tick(PlayerContext context) {
            tickCalls++;
        }

        @Override public boolean complete() { return complete; }
        @Override public boolean failed() { return failed; }
        @Override public String detail() { return "测试接住"; }
        @Override public String itemId() { return "minecraft:water_bucket"; }
        @Override public BlockPos landingFeet() { return new BlockPos(1, 63, 2); }
        @Override public boolean touchedDown(PlayerContext context) { return touchedDown; }
        @Override public PlayerInput.Movement steering(PlayerContext context, float yaw) { return airborneMove; }
        @Override public void stop(PlayerContext context, String reason) { stoppedWith.add(reason); }

        @Override public List<Change> drainChanges() {
            List<Change> drained = new ArrayList<>(changes);
            changes.clear();
            return drained;
        }
    }

    private static final class StubProbe implements NavLandingCoordinator.LandingProbe {
        boolean onGround;
        boolean passenger;
        float yaw;
        boolean standsAtTarget;
        boolean emergencyNeeded;
        Supplier<Optional<CatchesFall>> onPlanAidedFall = Optional::empty;
        Supplier<Optional<CatchesFall>> onEmergencyFind = Optional::empty;

        @Override public boolean onGround(PlayerContext context) { return onGround; }
        @Override public boolean isPassenger(PlayerContext context) { return passenger; }
        @Override public float yaw(PlayerContext context) { return yaw; }
        @Override public boolean standsAt(PlayerContext context, BlockPos cell) { return standsAtTarget; }

        @Override public Optional<CatchesFall> planAidedFall(PlayerContext context, BlockPos from, BlockPos to,
                                                             boolean mayUseLandingAids,
                                                             Predicate<BlockPos> protectedCell,
                                                             LongSet noEntryCells) {
            return onPlanAidedFall.get();
        }

        @Override public boolean emergencyNeeded(PlayerContext context) { return emergencyNeeded; }

        @Override public Optional<CatchesFall> findEmergencyRescue(PlayerContext context,
                                                                   Predicate<BlockPos> protectedCell,
                                                                   LongSet noEntryCells) {
            return onEmergencyFind.get();
        }
    }

    private static final class StubMenus implements MenuActions {
        private final boolean blocks;
        private final boolean inUse;
        int closeRequests;

        StubMenus(boolean blocks, boolean inUse) {
            this.blocks = blocks;
            this.inUse = inUse;
        }

        @Override public boolean blocksWorld(PlayerContext context) { return blocks; }
        @Override public boolean screenInUse(PlayerContext context) { return inUse; }
        @Override public boolean ensureWorldVisible(PlayerContext context) {
            closeRequests++;
            return false;
        }
        @Override public boolean hasPendingTransaction() { return false; }
        @Override public boolean ensureVisible(PlayerContext context) { return true; }
        @Override public void interactionSubmitted(PlayerContext context) {}
        @Override public PendingMenuAction click(PlayerContext context, int slot, int button, ClickType clickType,
                                                 MenuConfirmation confirmation, int timeoutTicks) { return null; }
        @Override public PendingMenuAction swapInventoryToHotbar(PlayerContext context, int sourceInventorySlot,
                                                                 int hotbarSlot, int timeoutTicks) { return null; }
        @Override public PendingMenuAction placeRecipe(PlayerContext context, RecipeHolder<?> recipe, boolean shift,
                                                       MenuConfirmation confirmation, int timeoutTicks) { return null; }
        @Override public PendingMenuAction close(PlayerContext context, int timeoutTicks) { return null; }
        @Override public PendingMenuAction closeForTaskBoundary(PlayerContext context, int timeoutTicks,
                                                                String boundaryReason) { return null; }
        @Override public PendingMenuAction poll(PlayerContext context, PendingMenuAction pending) { return pending; }
    }

    private static final class StubContext implements PlayerContext {
        private final PlayerInput input;
        private final MenuActions menus;
        private final LongSupplier tickSupplier;

        StubContext(PlayerInput input, MenuActions menus, LongSupplier tickSupplier) {
            this.input = input;
            this.menus = menus;
            this.tickSupplier = tickSupplier;
        }

        @Override public PlayerInput input() { return input; }
        @Override public InteractionSender interactionSender() { return null; }
        @Override public MenuActions menuActions() { return menus; }
        @Override public long gameTick() { return tickSupplier.getAsLong(); }
        @Override public boolean isCurrent() { return true; }
        @Override public boolean canInteractThisTick() { return true; }
        @Override public boolean tryClaimInteraction() { return true; }
    }

    private static final class StubInput implements PlayerInput {
        int stoppedCount;
        int navLookCount;
        float lastLookYaw;
        float lastLookPitch;
        long lastLookTick;

        @Override public boolean automationOwnsControls() { return true; }

        @Override public void applyMovement(Movement movement, long requestTick) {
            if (Movement.STOPPED.equals(movement)) stoppedCount++;
        }

        @Override public void requestLook(float yaw, float pitch, long requestTick) {}

        @Override public void requestNavigationLook(float yaw, float pitch, long requestTick) {
            navLookCount++;
            lastLookYaw = yaw;
            lastLookPitch = pitch;
            lastLookTick = requestTick;
        }

        @Override public void clearLook() {}
        @Override public void releaseAll() {}
        @Override public void lookAt(Player player, Vec3 point) {}
        @Override public void halt(Player player) {}
    }

    private static final class FlatBlockView implements BlockGetter {
        private final Map<BlockPos, BlockState> blocks = new HashMap<>();

        void put(BlockPos pos, BlockState state) {
            blocks.put(pos.immutable(), state);
        }

        @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }
        @Override public BlockState getBlockState(BlockPos pos) { return blocks.getOrDefault(pos, AIR); }
        @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
        @Override public int getHeight() { return 384; }
        @Override public int getMinBuildHeight() { return -64; }
    }
}
