// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;

import com.mojang.authlib.GameProfile;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Sheep;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.navigation.NavigationObstacles;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.WalkReport;
import org.maiwithu.maicraft.behavior.navigation.WalkRun;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.game.interaction.InteractionSender;
import org.maiwithu.maicraft.game.menu.MenuActions;
import org.maiwithu.maicraft.game.player.FallDamage;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 引擎跑动级可挤过障碍行为测试：路点被静止的羊占住先原地等它走开、动物走开放行到达；
 * 被羊群顶着烧满临时障碍名额时如实失败，说明点名被动物挡住与大概几只，无动物挡路时维持原话。
 */
class NavSqueezableRunBehaviorTest {

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** 离线步行角色替身：站着不动、踩在地上，只提供身份与占位实现。 */
    private static final class OfflineWalker extends Player {
        OfflineWalker(Level level) {
            super(level, BlockPos.ZERO, 0.0F, new GameProfile(UUID.randomUUID(), "walker"));
            setOnGround(true);
        }

        @Override public void readAdditionalSaveData(CompoundTag tag) {}
        @Override public void addAdditionalSaveData(CompoundTag tag) {}
        @Override public boolean isCreative() { return false; }
        @Override public boolean isSpectator() { return false; }
    }

    /** 记下每刻收到的移动指令，等待协调件停步与否都从这里断言。 */
    private static final class RecordingInput implements PlayerInput {
        final List<PlayerInput.Movement> movements = new ArrayList<>();
        int releasedCount;

        @Override public boolean automationOwnsControls() { return true; }
        @Override public void applyMovement(Movement movement, long requestTick) { movements.add(movement); }
        @Override public void requestLook(float yaw, float pitch, long requestTick) {}
        @Override public void clearLook() {}
        @Override public void releaseAll() { releasedCount++; }
        @Override public void lookAt(Player player, Vec3 point) {}
        @Override public void halt(Player player) {}
    }

    /** 带角色与世界的角色上下文替身：等待协调件与失败说明都经它读真实玩家与世界。 */
    private static final class ContextDouble implements PlayerContext {
        private final RecordingInput input;
        private final OfflineWalker walker;
        private final NavOfflineLevelDouble level;
        private final LongSupplier tickSupplier;

        ContextDouble(RecordingInput input, OfflineWalker walker, NavOfflineLevelDouble level, LongSupplier tickSupplier) {
            this.input = input;
            this.walker = walker;
            this.level = level;
            this.tickSupplier = tickSupplier;
        }

        @Override public PlayerInput input() { return input; }
        @Override public InteractionSender interactionSender() { return null; }
        @Override public MenuActions menuActions() { return null; }
        @Override public boolean isCurrent() { return true; }
        @Override public boolean canInteractThisTick() { return true; }
        @Override public boolean tryClaimInteraction() { return true; }
        @Override public long gameTick() { return tickSupplier.getAsLong(); }
        @Override public Player player() { return walker; }
        @Override public Level gameLevel() { return level; }
    }

    /** 停在格中心、上一刻坐标冻结的羊：满足"静止占格"判据。 */
    private static Sheep parkedSheep(Level level, double x, double y, double z) {
        Sheep sheep = new Sheep(EntityType.SHEEP, level);
        sheep.setPos(x, y, z);
        sheep.xo = x;
        sheep.yo = y;
        sheep.zo = z;
        return sheep;
    }

    /** 跑动级替身座架：脚位可推进、步进器按测试脚本返回结果、快照来自标好临时障碍的平地网格。 */
    private static final class RunRig {
        final RecordingInput input = new RecordingInput();
        final NavOfflineLevelDouble level;
        final OfflineWalker walker;
        long gameTick = 1L;
        BlockPos feet = new BlockPos(1, 1, 1);
        Vec3 position = Vec3.atBottomCenterOf(feet);
        /** 步进器置真后走到哪格就把脚位挪到哪格并报完成；为假时原地空转，模拟被顶不开。 */
        boolean stepsSucceed;
        private final ServerWalkDriver driver;
        private NavMove currentMove;

        RunRig(NavOfflineLevelDouble level, boolean liveCoordinators) {
            this.level = level;
            this.walker = new OfflineWalker(level);
            ContextDouble context = new ContextDouble(input, walker, level, () -> this.gameTick);
            NavWalkApi.WalkPlayerSensor sensor = new NavWalkApi.WalkPlayerSensor() {
                @Override public BlockPos feet(PlayerContext ctx) { return feet; }
                @Override public Vec3 position(PlayerContext ctx) { return position; }
                @Override public boolean onGround(PlayerContext ctx) { return true; }
                @Override public boolean inWater(PlayerContext ctx) { return false; }
                @Override public boolean eyeInWater(PlayerContext ctx) { return false; }
                @Override public int airSupply(PlayerContext ctx) { return NavPlanRequest.DEFAULT_FULL_AIR; }
                @Override public boolean hasScaffoldBlocks(PlayerContext ctx, ItemsToKeep keep) { return false; }
                @Override public FallDamage fallDamage(PlayerContext ctx) { return NavPlanRequest.DEFAULT_FALL_DAMAGE; }
                @Override public float maxHealth(PlayerContext ctx) { return NavPlanRequest.DEFAULT_MAX_HEALTH; }
            };
            NavWalkApi.SnapshotCapturer capturer = (ctx, center, sacred, temporaryObstacles) -> {
                NavWorldSnapshot.Builder builder = NavWorldSnapshot.builder(-4, -1, -4, 20, 5, 6)
                        .fillAir().fillFloor(0);
                // 真实快照会把停滞链记下的临时障碍标成不可入格，绕行靠它推进。
                for (long key : temporaryObstacles) {
                    BlockPos cell = BlockPos.of(key);
                    builder.addFlags(cell.getX(), cell.getY(), cell.getZ(), NavCell.FLAG_DYNAMIC_OBSTACLE);
                }
                return builder.build();
            };
            NavWalkApi.MoveStepDriver stepDriver = new NavWalkApi.MoveStepDriver() {
                @Override public void beginMove(NavMove move, NavMove lookAhead, boolean isFinalStep) {
                    currentMove = move;
                }

                @Override public NavWalkApi.StepResult step(TickContext tick, TerrainPermit permit, LongSet sacred,
                                                              boolean sprintAllowed, boolean urgentBreathAscent,
                                                              List<BlockPos> placedSink, List<String> brokenSink) {
                    if (currentMove == null) return NavWalkApi.StepResult.NEEDS_REPLAN;
                    if (!stepsSucceed) return NavWalkApi.StepResult.MOVING;
                    feet = currentMove.to();
                    position = Vec3.atBottomCenterOf(feet);
                    return NavWalkApi.StepResult.COMPLETED;
                }

                @Override public boolean isMidAirUnsafe(PlayerContext ctx) { return false; }
                @Override public BlockPos suspectedBlockedCell() { return currentMove == null ? null : currentMove.to(); }
                @Override public Problem lastProblem() { return null; }
                @Override public void stopSubActions() { currentMove = null; }
            };
            if (liveCoordinators) {
                // 启用原版协调器组合：先等后顶开的等待协调件挂在每刻步进前的协调链里。
                this.driver = new ServerWalkDriver(() -> context, new NavPlanner(), NavPlanPool.inlineScheduler(),
                        () -> ItemsToKeep.NOTHING, sensor, capturer, () -> stepDriver,
                        () -> NavRunCoordinators.vanilla(() -> null, () -> Set.of(),
                                () -> new NavigationObstacles(), () -> context));
            } else {
                this.driver = new ServerWalkDriver(() -> context, new NavPlanner(), NavPlanPool.inlineScheduler(),
                        () -> ItemsToKeep.NOTHING, sensor, capturer, () -> stepDriver);
            }
        }

        ActionStatus tick(WalkRun run) {
            gameTick++;
            return run.tick(TickContext.of(gameTick, contextOf()));
        }

        private PlayerContext contextOf() {
            return new ContextDouble(input, walker, level, () -> gameTick);
        }

        ServerWalkDriver driver() {
            return driver;
        }
    }

    @Test
    void 路点被静止的羊占住先原地等它走开再继续走到() {
        NavOfflineLevelDouble level = NavOfflineLevelDouble.empty();
        RunRig rig = new RunRig(level, true);
        Sheep blocker = parkedSheep(level, 2.5, 1.0, 1.5);
        level.entities.add(blocker);
        WalkRun run = rig.driver().start(GoalCompiler.standOn(new BlockPos(3, 1, 1)), TerrainPermit.WALK_ONLY);
        rig.tick(run); // 第 1 刻算路完成并进入行走。

        // 羊还占着下一格：等待协调件持续停步，等待不算停滞，不能转成失败。
        for (int i = 0; i < NavSqueezableObstacleWait.MAX_WAIT_TICKS; i++) {
            rig.tick(run);
            assertEquals(WalkReport.State.ON_THE_WAY, run.report().state());
        }
        int held = 0;
        for (PlayerInput.Movement movement : rig.input.movements) {
            if (PlayerInput.Movement.STOPPED.equals(movement)) held++;
        }
        assertTrue(held >= NavSqueezableObstacleWait.MAX_WAIT_TICKS - 1,
                "等待期间应持续停步，实际停步 " + held + " 刻");

        // 羊自己溜达开了：立即放行，接着把剩下的路走完到达。
        level.entities.remove(blocker);
        rig.stepsSucceed = true;
        for (int i = 0; i < 30 && !run.report().state().equals(WalkReport.State.ARRIVED); i++) {
            rig.tick(run);
        }
        assertEquals(WalkReport.State.ARRIVED, run.report().state());
        assertEquals(new BlockPos(3, 1, 1), run.report().feet());
    }

    @Test
    void 被羊群顶不开收场时如实失败并点名被动物挡住() {
        NavOfflineLevelDouble level = NavOfflineLevelDouble.empty();
        RunRig rig = new RunRig(level, false);
        // 平地上挤满羊：角色顶不开也绕不开（被标出的羊格把四周围死），走不通收场时点名被动物挡住。
        for (int x = 0; x <= 20; x++) {
            for (int z = -4; z <= 6; z++) {
                level.entities.add(parkedSheep(level, x + 0.5, 1.0, z + 0.5));
            }
        }
        WalkRun run = rig.driver().start(GoalCompiler.standOn(new BlockPos(10, 1, 1)), TerrainPermit.WALK_ONLY);
        for (int i = 0; i < 8000 && run.report().state() != WalkReport.State.FAILED; i++) {
            rig.tick(run);
        }

        assertEquals(WalkReport.State.FAILED, run.report().state(), "顶不开也绕不开时如实失败");
        String message = run.report().problem().message();
        assertTrue(message.contains("被动物挡住"), "失败说明要点名被动物挡住：" + message);
        // 只数是全部挡路格上动物的并集：整片羊群围住时不能只报最后一格的一只。
        int reported = Integer.parseInt(message.substring(message.indexOf("约 ") + 2, message.indexOf(" 只")));
        assertTrue(reported >= 2, "说明里的只数应是整群规模（≥2），实际 " + reported + "：" + message);
    }

    @Test
    void 烧满障碍名额但不是动物挡路时维持原话() {
        NavOfflineLevelDouble level = NavOfflineLevelDouble.empty();
        RunRig rig = new RunRig(level, false);
        WalkRun run = rig.driver().start(GoalCompiler.standOn(new BlockPos(10, 1, 1)), TerrainPermit.WALK_ONLY);
        for (int i = 0; i < 8000 && run.report().state() != WalkReport.State.FAILED; i++) {
            rig.tick(run);
        }

        assertEquals(WalkReport.State.FAILED, run.report().state());
        assertTrue(!run.report().problem().message().contains("被动物挡住"),
                "无动物挡路时维持原来的收场说明：" + run.report().problem().message());
    }
}
