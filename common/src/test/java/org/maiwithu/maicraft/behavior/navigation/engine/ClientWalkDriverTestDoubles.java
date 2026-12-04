// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import org.maiwithu.maicraft.behavior.navigation.NavigationObstacles;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.landing.CatchesFall;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.WalkRun;
import org.maiwithu.maicraft.behavior.navigation.spi.FlyUpGear;
import org.maiwithu.maicraft.behavior.navigation.spi.StowBeforeWalking;
import org.maiwithu.maicraft.game.interaction.InteractionSender;
import org.maiwithu.maicraft.game.menu.MenuActions;
import org.maiwithu.maicraft.game.player.FallDamage;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.kernel.event.TaskEventSink;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/** 客户端走路驱动测试（ClientWalkDriverTest）的离线测试台：可控传感器、步进替身与输入替身都从这里拿。 */
final class ClientWalkDriverTestDoubles {

    static Action twoTickAction(Runnable onFinish, boolean succeed) {
        return new Action() {
            private int ticks;
            @Override public ActionStatus tick(TickContext tick) {
                if (++ticks < 2) return ActionStatus.running();
                onFinish.run();
                return succeed
                        ? ActionStatus.done()
                        : ActionStatus.failed(Problem.of(Problem.Kind.STUCK, "装备开关无响应", null));
            }
            @Override public String describe() { return "切换喷气背包"; }
        };
    }

    /** 离线测试用可编程落地救援替身：备料两刻、空中两刻、落地收回一刻并留下一格方块记账。 */
    static final class StubCatchesFall implements CatchesFall {
        private final String itemId;
        private final BlockPos leftBlock;
        private final boolean leavesBlock;
        private int prepareTicks;
        private int activeTicks;
        private boolean complete;
        private final List<Change> changes = new ArrayList<>();

        StubCatchesFall(String itemId, BlockPos leftBlock, boolean leavesBlock) {
            this.itemId = itemId;
            this.leftBlock = leftBlock;
            this.leavesBlock = leavesBlock;
        }

        @Override public boolean prepare(PlayerContext context) {
            return ++prepareTicks >= 2;
        }

        @Override public void tick(PlayerContext context) {
            activeTicks++;
            if (activeTicks == 2 && leavesBlock) {
                changes.add(new Change(leftBlock, null, null));
            }
            if (activeTicks >= 3) {
                complete = true;
            }
        }

        @Override public PlayerInput.Movement steering(PlayerContext context, float yaw) {
            return PlayerInput.Movement.STOPPED;
        }

        @Override public boolean complete() { return complete; }
        @Override public boolean failed() { return false; }
        @Override public boolean touchedDown(PlayerContext context) { return activeTicks >= 2; }
        @Override public String itemId() { return itemId; }
        @Override public BlockPos landingFeet() { return leftBlock; }
        @Override public String detail() { return "垫块接住，无摔伤"; }
        @Override public List<Change> drainChanges() {
            List<Change> drained = List.copyOf(changes);
            changes.clear();
            return drained;
        }
        @Override public void stop(PlayerContext context, String reason) { complete = true; }
    }

    /** 客户端驱动离线测试台：通过可控传感器、步进替身与协调器完整跑通 ClientWalkDriver 状态机。 */
    static final class ClientRig {
        final StubInput input = new StubInput();
        final AtomicInteger captureCount = new AtomicInteger();
        final ClientWalkDriver driver;

        BlockPos feet;
        Vec3 position;
        boolean onGround = true;
        boolean hasScaffold = true;
        NavPlanRequest.FlyUpCapability flyUpCapability = NavPlanRequest.FlyUpCapability.NONE;
        NavPlanRequest.LandingCapability landingCapability = NavPlanRequest.LandingCapability.NONE;
        List<FlyUpGear> flyUpGears = List.of();
        List<StowBeforeWalking> stowGears = List.of();
        Supplier<Optional<CatchesFall>> plannedRescueFactory = Optional::empty;
        long gameTick = 1L;

        private NavMove currentMove;
        private NavLandingCoordinator activeLanding;
        private Predicate<PlayerContext> activeFlyUpReady = ctx -> false;

        ClientRig(BlockPos startFeet, SnapshotFactory factory) {
            this.feet = startFeet;
            this.position = Vec3.atBottomCenterOf(startFeet);
            AtomicReference<PlayerContext> contextRef = new AtomicReference<>();

            NavWalkApi.WalkPlayerSensor sensor = new NavWalkApi.WalkPlayerSensor() {
                @Override public BlockPos feet(PlayerContext ctx) { return feet; }
                @Override public Vec3 position(PlayerContext ctx) { return position; }
                @Override public boolean onGround(PlayerContext ctx) { return onGround; }
                @Override public boolean inWater(PlayerContext ctx) { return false; }
                @Override public boolean eyeInWater(PlayerContext ctx) { return false; }
                @Override public int airSupply(PlayerContext ctx) { return NavPlanRequest.DEFAULT_FULL_AIR; }
                @Override public boolean hasScaffoldBlocks(PlayerContext ctx, ItemsToKeep keep) { return hasScaffold; }
                @Override public FallDamage fallDamage(PlayerContext ctx) { return NavPlanRequest.DEFAULT_FALL_DAMAGE; }
                @Override public float maxHealth(PlayerContext ctx) { return NavPlanRequest.DEFAULT_MAX_HEALTH; }
                @Override public NavPlanRequest.FlyUpCapability flyUpCapability(PlayerContext ctx) { return flyUpCapability; }
                @Override public NavPlanRequest.LandingCapability landingCapability(PlayerContext ctx, boolean mayUse) {
                    return landingCapability;
                }
            };

            NavWalkApi.SnapshotCapturer capturer = (ctx, center, sacred, obstacles) -> {
                captureCount.incrementAndGet();
                return factory.build(center, sacred, obstacles);
            };

            NavLandingCoordinator.LandingProbe probe = new NavLandingCoordinator.LandingProbe() {
                @Override public boolean onGround(PlayerContext ctx) { return onGround; }
                @Override public boolean isPassenger(PlayerContext ctx) { return false; }
                @Override public float yaw(PlayerContext ctx) { return 0.0f; }
                @Override public boolean standsAt(PlayerContext ctx, BlockPos cell) { return feet.equals(cell); }
                @Override public Optional<CatchesFall> planAidedFall(PlayerContext ctx, BlockPos from, BlockPos to,
                                                                     boolean mayUse, Predicate<BlockPos> prot,
                                                                     LongSet noEntry) {
                    return plannedRescueFactory.get();
                }
                @Override public boolean emergencyNeeded(PlayerContext ctx) { return false; }
                @Override public Optional<CatchesFall> findEmergencyRescue(PlayerContext ctx, Predicate<BlockPos> prot,
                                                                           LongSet noEntry) {
                    return Optional.empty();
                }
            };

            NavWalkApi.MoveStepDriver stepDriver = new NavWalkApi.MoveStepDriver() {
                private int rescueAirTicks;

                @Override public void beginMove(NavMove move, NavMove lookAhead, boolean isFinalStep) {
                    currentMove = move;
                    rescueAirTicks = 0;
                }

                @Override public void attachCoordinators(NavLandingCoordinator landing,
                                                         Predicate<PlayerContext> flyUpReady) {
                    activeLanding = landing;
                    activeFlyUpReady = flyUpReady;
                }

                @Override public NavWalkApi.StepResult step(TickContext tick, TerrainPermit permit, LongSet sacred,
                                                              boolean sprintAllowed, boolean urgentBreathAscent,
                                                              List<BlockPos> placedSink, List<String> brokenSink) {
                    if (currentMove == null) return NavWalkApi.StepResult.NEEDS_REPLAN;
                    if (currentMove.kind() == NavMove.Kind.FLY_UP) {
                        if (!activeFlyUpReady.test(tick.player())) {
                            return onGround ? NavWalkApi.StepResult.WORKING : NavWalkApi.StepResult.NEEDS_REPLAN;
                        }
                        feet = currentMove.to();
                        position = Vec3.atBottomCenterOf(feet);
                        onGround = true;
                        return NavWalkApi.StepResult.COMPLETED;
                    }
                    if (currentMove.kind() == NavMove.Kind.RESCUE_FALL) {
                        if (rescueAirTicks == 0) {
                            // 迈出高台边缘进入空中下落阶段，移交空中救援。
                            onGround = false;
                            rescueAirTicks++;
                            position = position.add(0.5, -2.0, 0.0);
                            return NavWalkApi.StepResult.MOVING;
                        }
                        if (activeLanding != null && activeLanding.inProgress()) {
                            position = position.add(0.0, -3.0, 0.0);
                            return NavWalkApi.StepResult.MOVING;
                        }
                        feet = currentMove.to();
                        position = Vec3.atBottomCenterOf(feet);
                        onGround = true;
                        return NavWalkApi.StepResult.COMPLETED;
                    }
                    feet = currentMove.to();
                    position = Vec3.atBottomCenterOf(feet);
                    onGround = true;
                    return NavWalkApi.StepResult.COMPLETED;
                }

                @Override public boolean isMidAirUnsafe(PlayerContext ctx) { return !onGround; }
                @Override public BlockPos suspectedBlockedCell() { return currentMove == null ? null : currentMove.to(); }
                @Override public Problem lastProblem() { return null; }
                @Override public void stopSubActions() { currentMove = null; }
            };

            AtomicReference<ClientWalkDriver> driverRef = new AtomicReference<>();
            this.driver = new ClientWalkDriver(
                    contextRef::get,
                    new NavPlanner(),
                    NavPlanPool.inlineScheduler(),
                    () -> ItemsToKeep.NOTHING,
                    sensor,
                    capturer,
                    () -> stepDriver,
                    () -> new NavRunCoordinators(
                            new NavGearCoordinator(() -> flyUpGears, () -> stowGears, ctx -> onGround),
                            new NavLandingCoordinator(List::of, cell -> false, probe),
                            new NavMovingObstacleWait(),
                            () -> new NavigationObstacles(),
                            () -> driverRef.get().currentSuicideWayOut(),
                            () -> driverRef.get().currentEventSink(),
                            true));
            driverRef.set(this.driver);
            contextRef.set(new StubPlayerContext(input, () -> gameTick));
        }

        ActionStatus tick(WalkRun run) {
            long tickNow = gameTick++;
            PlayerContext ctx = new StubPlayerContext(input, () -> tickNow);
            return run.tick(new SimpleTick(tickNow, ctx));
        }
    }

    @FunctionalInterface
    interface SnapshotFactory {
        NavWorldSnapshot build(BlockPos center, LongSet sacred, LongSet temporaryObstacles);
    }

    record SimpleTick(long gameTick, PlayerContext player) implements TickContext {}

    static final class StubPlayerContext implements PlayerContext {
        private final PlayerInput input;
        private final LongSupplier tickSupplier;

        StubPlayerContext(PlayerInput input, LongSupplier tickSupplier) {
            this.input = input;
            this.tickSupplier = tickSupplier;
        }

        @Override public PlayerInput input() { return input; }
        @Override public InteractionSender interactionSender() { return null; }
        @Override public MenuActions menuActions() { return null; }
        @Override public long gameTick() { return tickSupplier.getAsLong(); }
        @Override public boolean isCurrent() { return true; }
        @Override public boolean canInteractThisTick() { return true; }
        @Override public boolean tryClaimInteraction() { return true; }
    }

    static final class StubInput implements PlayerInput {
        int releasedCount;

        @Override public boolean automationOwnsControls() { return true; }
        @Override public void applyMovement(Movement movement, long requestTick) {}
        @Override public void requestLook(float yaw, float pitch, long requestTick) {}
        @Override public void clearLook() {}
        @Override public void releaseAll() { releasedCount++; }
        @Override public void lookAt(Player player, Vec3 point) {}
        @Override public void halt(Player player) {}
    }
}
