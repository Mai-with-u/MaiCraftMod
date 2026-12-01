// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.util.BlockPassability;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 寻路动作原语的逐刻步进器：委托 {@link NavStepBlockWork} 处理本步附带的挖掘、开门、下挖对中与垫块，
 * 并在前置方块作业完成后逐刻输出平滑前瞻视角、八向步行/疾跑、上坡、下落、跨沟跑酷跳、攀爬、游泳、
 * 柱跳落稳、安全下挖落稳、高空救援下落与喷气背包飞升输入。
 *
 * <p>仅依赖双端通用游戏与玩家行为接口，不触碰任何客户端、服务端实现或 Baritone 类型。
 */
final class NavMoveStepper implements NavWalkSeams.MoveStepDriver {

    private static final double ARRIVAL_XZ_TOLERANCE = 0.36;
    private static final double FINAL_STEP_XZ_TOLERANCE = 0.28;
    private static final double PARKOUR_JUMP_EDGE_OFFSET = 0.26;
    /** 喷气背包飞升需高过目标格顶面这么多再横向挪动，避免脚尖勾住高台边沿。 */
    static final double FLY_UP_CLEAR_ABOVE = 0.3;
    /** 喷气背包飞升接近目标格顶面下方微距且尚未对正时提前轻推向目标。 */
    static final double FLY_UP_EARLY_NUDGE_ABOVE = 0.2;
    /** 喷气背包飞升水平距离落点中心落在此阈值以内即松键悬停柔和下落。 */
    static final double FLY_UP_OVER_DEST = 0.3;

    /** 喷气背包飞升的纯函数控制结论，便于离线逐分支校验。 */
    enum FlyUpAction {
        /** 已踩稳目标格，本步完成。 */
        COMPLETED,
        /** 掉到起点下方或半空失去飞升装备，交回重算。 */
        NEEDS_REPLAN,
        /** 仍在地面且装备尚未开好，原地等待装备协调件开启。 */
        WAIT_GEAR,
        /** 高度不足且暂未到提前轻推区，纯按住跳跃垂直拉升。 */
        ASCEND_PURE,
        /** 高度接近目标格顶面且尚未对正，按住跳跃同时轻推向目标防勾沿。 */
        ASCEND_NUDGE,
        /** 已高过目标格顶面但尚未对正落点中心，朝目标水平移动。 */
        MOVE_HORIZONTAL,
        /** 已到目标正上方，松开全部方向键与潜行键悬停柔和下落。 */
        HOVER_DESCEND
    }

    private final NavStepBlockWork blockWork;
    private final NavCameraCourse cameraCourse = new NavCameraCourse();

    private NavLandingCoordinator landing;
    private Predicate<PlayerContext> flyUpReady;

    private NavMove currentMove;
    private NavMove nextMove;
    private List<BlockPos> routeWaypoints = List.of();
    private int nextWaypointIndex;
    private boolean finalStep;
    private int horizontalBlockedTicks;
    private boolean parkourJumped;

    NavMoveStepper(NavWalkSeams.StepTools tools) {
        this(tools, null, ctx -> false);
    }

    NavMoveStepper(NavWalkSeams.StepTools tools, NavLandingCoordinator landing,
                   Predicate<PlayerContext> flyUpReady) {
        Objects.requireNonNull(tools, "tools");
        this.landing = landing;
        this.flyUpReady = flyUpReady == null ? ctx -> false : flyUpReady;
        this.blockWork = new NavStepBlockWork(tools, new NavStepBlockWork.SteerControl() {
            @Override public void steerToward(PlayerContext context, Player player, Vec3 target) {
                NavMoveStepper.this.steerToward(context, player, target);
            }

            @Override public void lookImmediate(PlayerContext context, Player player, Vec3 point) {
                NavMoveStepper.this.lookToward(context, player, point, true);
            }
        });
    }

    @Override
    public void attachCoordinators(NavLandingCoordinator landingCoordinator,
                                   Predicate<PlayerContext> flyUpReadyCheck) {
        this.landing = landingCoordinator;
        this.flyUpReady = flyUpReadyCheck == null ? ctx -> false : flyUpReadyCheck;
    }

    /** 切换至新的单步原语（兼容三参重载），清理上一步未结清的挖掘或交互动作。 */
    @Override
    public void beginMove(NavMove move, NavMove lookAhead, boolean isFinalStep) {
        beginMove(move, lookAhead, isFinalStep, List.of(), 0);
    }

    /** 切换至新的单步原语并更新当前路线路点，供平滑前瞻镜头沿路线预看。 */
    @Override
    public void beginMove(NavMove move, NavMove lookAhead, boolean isFinalStep,
                          List<BlockPos> waypoints, int nextWaypointIndex) {
        this.currentMove = Objects.requireNonNull(move, "move");
        this.nextMove = lookAhead;
        this.finalStep = isFinalStep;
        this.routeWaypoints = waypoints == null ? List.of() : waypoints;
        this.nextWaypointIndex = Math.max(0, nextWaypointIndex);
        this.horizontalBlockedTicks = 0;
        this.parkourJumped = false;
        this.blockWork.beginMove(move);
    }

    /** 主动停步或结束本趟运行时关闭全部进行中的挖掘、换手与交互动作。 */
    @Override
    public void stopSubActions() {
        blockWork.stopAll();
    }

    @Override
    public boolean isBusyWithHandSwap() {
        return blockWork.isBusyWithHandSwap();
    }

    @Override
    public void resetCourse() {
        cameraCourse.reset();
    }

    /** 失败时取回详细原因。 */
    @Override
    public Problem lastProblem() {
        return blockWork.lastProblem();
    }

    /** 当前是否处于不可安全骤停的空中跨越阶段（跨沟跳、柱跳、救援下落与喷气背包飞升半空）。 */
    @Override
    public boolean isMidAirUnsafe(PlayerContext context) {
        Player player = context == null ? null : context.player();
        if (player == null) return false;
        if (currentMove == null) {
            return !player.onGround() && !player.isInWater();
        }
        return isMoveMidAirUnsafe(currentMove.kind(), player.onGround(), player.isInWater(),
                player.onClimbable(), parkourJumped, blockWork.isPillarJumpArmed());
    }

    /** 纯函数判定给定原语在当前着地/涉水/攀爬状态下是否处于不可安全停稳的半空阶段。 */
    static boolean isMoveMidAirUnsafe(NavMove.Kind kind, boolean onGround, boolean inWater,
                                      boolean onClimbable, boolean parkourJumped, boolean pillarJumpArmed) {
        if (kind == null) {
            return !onGround && !inWater;
        }
        if (kind == NavMove.Kind.FLY_UP || kind == NavMove.Kind.RESCUE_FALL || kind == NavMove.Kind.PILLAR_UP) {
            return !onGround;
        }
        if (kind == NavMove.Kind.PARKOUR && parkourJumped && !onGround) {
            return true;
        }
        if (kind == NavMove.Kind.PLACE_AND_MOVE && pillarJumpArmed && !onGround) {
            return true;
        }
        return !onGround && !inWater && !onClimbable;
    }

    /** 纯函数判定喷气背包飞升当前刻应当采取的控制策略（绝不输出潜行）。 */
    static FlyUpAction decideFlyUp(BlockPos from, BlockPos to, BlockPos feet, Vec3 position,
                                   boolean onGround, boolean gearReady) {
        if (onGround && feet.equals(to)) {
            return FlyUpAction.COMPLETED;
        }
        if (feet.getY() < from.getY()) {
            return FlyUpAction.NEEDS_REPLAN;
        }
        if (!gearReady) {
            return onGround ? FlyUpAction.WAIT_GEAR : FlyUpAction.NEEDS_REPLAN;
        }
        double dx = (to.getX() + 0.5) - position.x;
        double dz = (to.getZ() + 0.5) - position.z;
        double toDest = Math.hypot(dx, dz);
        if (position.y < to.getY() + FLY_UP_CLEAR_ABOVE) {
            if (toDest > FLY_UP_OVER_DEST && position.y >= to.getY() + FLY_UP_EARLY_NUDGE_ABOVE) {
                return FlyUpAction.ASCEND_NUDGE;
            }
            return FlyUpAction.ASCEND_PURE;
        }
        if (toDest > FLY_UP_OVER_DEST) {
            return FlyUpAction.MOVE_HORIZONTAL;
        }
        return FlyUpAction.HOVER_DESCEND;
    }

    /** 返回当前步最可能卡住的阻挡格坐标，供停滞记忆登记临时障碍。 */
    @Override
    public BlockPos suspectedBlockedCell() {
        BlockPos pendingWork = blockWork.activeTargetCell();
        if (pendingWork != null) return pendingWork;
        return currentMove == null ? null : currentMove.to();
    }

    /** 逐刻驱动当前单步原语：先完成挖掘、开门或垫块前置作业，再输出物理移动与平滑视角指令。 */
    @Override
    public NavWalkSeams.StepResult step(TickContext tick, TerrainPermit permit, LongSet sacred, boolean sprintAllowed,
                                        boolean urgentBreathAscent, List<BlockPos> placedSink,
                                        List<String> brokenSink) {
        PlayerContext context = tick.player();
        Player player = context.player();
        Level level = context.gameLevel();
        if (currentMove == null || player == null || level == null) {
            return NavWalkSeams.StepResult.NEEDS_REPLAN;
        }
        if (urgentBreathAscent && player.isEyeInFluid(FluidTags.WATER)) {
            // 水下氧气告急时优先按跳跃垂直上浮换气，暂停当前横游步骤。
            context.input().applyMovement(new PlayerInput.Movement(0.0f, 0.0f, true, false, false), context.gameTick());
            return NavWalkSeams.StepResult.WORKING;
        }
        NavWalkSeams.StepResult workResult = blockWork.stepIfPending(tick, permit, sacred, placedSink, brokenSink);
        if (workResult != null) {
            return workResult;
        }
        return driveMovement(context, player, level, sprintAllowed);
    }

    private NavWalkSeams.StepResult driveMovement(PlayerContext context, Player player, Level level, boolean sprintAllowed) {
        if (reachedMoveDestination(player, level)) {
            return NavWalkSeams.StepResult.COMPLETED;
        }
        return switch (currentMove.kind()) {
            case WALK, OPEN_PASSAGE, DIG_AND_MOVE, PLACE_AND_MOVE, PILLAR_UP ->
                    driveGroundMove(context, player, level, sprintAllowed);
            case DIG_DOWN -> driveDigDown(context, player);
            case STEP_UP -> driveStepUp(context, player, level);
            case FLY_UP -> driveFlyUp(context, player, level);
            case DESCEND -> driveDescend(context, player);
            case RESCUE_FALL -> driveRescueFall(context, player);
            case PARKOUR -> driveParkour(context, player);
            case CLIMB_UP -> driveClimbUp(context, player, level);
            case CLIMB_DOWN -> driveClimbDown(context, player, level);
            case SWIM -> driveSwim(context, player, level);
        };
    }

    private NavWalkSeams.StepResult driveGroundMove(PlayerContext context, Player player, Level level, boolean sprintAllowed) {
        BlockPos to = currentMove.to();
        Vec3 target = Vec3.atBottomCenterOf(to);
        double dx = target.x - player.getX();
        double dz = target.z - player.getZ();
        double dist = Math.hypot(dx, dz);
        boolean sprint = shouldSprintGround(player, sprintAllowed, dist);

        // 挖阶梯上坡或柱跳后脚底尚未升到目标高度时，按上坡补跳一次避免顶脚卡住；身处水中时持续按跳上浮。
        double targetSurfaceY = surfaceYOf(level, to);
        boolean jump = false;
        if (player.isInWater() && targetSurfaceY > player.getY() + 0.1) {
            jump = true;
            sprint = false;
        } else if (player.onGround() && targetSurfaceY - player.getY() > NavTerrainRules.MAX_STEP_UP_HEIGHT + 0.05
                && dist <= 1.25) {
            jump = true;
            sprint = false;
        } else if (player.onGround() && player.horizontalCollision && ++horizontalBlockedTicks >= 3
                && targetSurfaceY > player.getY() + 0.05) {
            jump = true;
            horizontalBlockedTicks = 0;
        } else if (!player.horizontalCollision) {
            horizontalBlockedTicks = 0;
        }

        if (currentMove.kind() != NavMove.Kind.PILLAR_UP) {
            lookAlongCourse(context, player, sprint);
        }
        applyDirectedMovement(context, player, dx, dz, jump, false, sprint, finalStep || currentMove.kind() == NavMove.Kind.PILLAR_UP);
        return NavWalkSeams.StepResult.MOVING;
    }

    // 脚下方块挖通后温柔对中落点中心，让角色垂直落稳进目标格而不偏移到边缘。
    private NavWalkSeams.StepResult driveDigDown(PlayerContext context, Player player) {
        Vec3 target = Vec3.atBottomCenterOf(currentMove.to());
        applyDirectedMovement(context, player, target.x - player.getX(), target.z - player.getZ(),
                false, false, false, true);
        return NavWalkSeams.StepResult.MOVING;
    }

    private NavWalkSeams.StepResult driveStepUp(PlayerContext context, Player player, Level level) {
        BlockPos to = currentMove.to();
        Vec3 target = Vec3.atBottomCenterOf(to);
        double dx = target.x - player.getX();
        double dz = target.z - player.getZ();
        double dist = Math.hypot(dx, dz);
        double targetSurfaceY = surfaceYOf(level, to);
        double rise = targetSurfaceY - player.getY();

        // 楼梯与半砖高差不超一步迈高时自然走上去；整格台阶或撞到台阶侧壁时起跳，身处水中持续按跳上浮翻岸。
        BlockState supportState = level.getBlockState(to.below());
        boolean naturalStep = rise <= NavTerrainRules.MAX_STEP_UP_HEIGHT + 0.05;
        boolean stairsDirect = supportState.getBlock() instanceof StairBlock && !player.horizontalCollision;
        boolean jump = false;
        if (player.isInWater() && rise > 0.1) {
            jump = true;
        } else if (player.onGround() && !naturalStep && dist <= 1.25) {
            if (!stairsDirect || ++horizontalBlockedTicks >= 2) {
                jump = true;
            }
        } else if (!player.horizontalCollision) {
            horizontalBlockedTicks = 0;
        }

        lookAlongCourse(context, player, false);
        applyDirectedMovement(context, player, dx, dz, jump, false, false, finalStep);
        return NavWalkSeams.StepResult.MOVING;
    }

    // 喷气背包垂直飞升：未高过落点按跳拉升，临近顶沿轻推防勾边，高过后横移，到正上方松键悬停柔和下落（绝不潜行）。
    private NavWalkSeams.StepResult driveFlyUp(PlayerContext context, Player player, Level level) {
        BlockPos to = currentMove.to();
        BlockPos feet = BlockPassability.playerFeet(level, player.getX(), player.getY(), player.getZ());
        FlyUpAction action = decideFlyUp(currentMove.from(), to, feet, player.position(),
                player.onGround(), flyUpReady.test(context));
        Vec3 destCenter = Vec3.atBottomCenterOf(to);
        double dx = destCenter.x - player.getX();
        double dz = destCenter.z - player.getZ();
        return switch (action) {
            case COMPLETED -> NavWalkSeams.StepResult.COMPLETED;
            case NEEDS_REPLAN -> NavWalkSeams.StepResult.NEEDS_REPLAN;
            case WAIT_GEAR -> {
                context.input().halt(player);
                yield NavWalkSeams.StepResult.WORKING;
            }
            case ASCEND_PURE -> {
                context.input().applyMovement(new PlayerInput.Movement(0.0f, 0.0f, true, false, false),
                        context.gameTick());
                yield NavWalkSeams.StepResult.MOVING;
            }
            case ASCEND_NUDGE -> {
                applyDirectedMovement(context, player, dx, dz, true, false, false, true);
                yield NavWalkSeams.StepResult.MOVING;
            }
            case MOVE_HORIZONTAL -> {
                lookToward(context, player, new Vec3(destCenter.x, player.getEyeY(), destCenter.z), false);
                boolean boost = player.getY() < to.getY() + FLY_UP_CLEAR_ABOVE;
                applyDirectedMovement(context, player, dx, dz, boost, false, false, true);
                yield NavWalkSeams.StepResult.MOVING;
            }
            case HOVER_DESCEND -> {
                // 到达落点正上方后松开全部方向键与潜行键，靠悬停柔和下落，避免下坠过快触发坠落防护。
                context.input().applyMovement(PlayerInput.Movement.STOPPED, context.gameTick());
                yield NavWalkSeams.StepResult.MOVING;
            }
        };
    }

    private NavWalkSeams.StepResult driveDescend(PlayerContext context, Player player) {
        Vec3 target = Vec3.atBottomCenterOf(currentMove.to());
        lookAlongCourse(context, player, false);
        // 空中下落时温柔收拢水平位置对准落点中心，避免过冲坠落下一级。
        applyDirectedMovement(context, player, target.x - player.getX(), target.z - player.getZ(),
                false, false, false, true);
        return NavWalkSeams.StepResult.MOVING;
    }

    // 高空救援下落：离地前沿出发点边沿常规迈出；进入空中救援阶段后移交转向与潜行给落地救援协调件。
    private NavWalkSeams.StepResult driveRescueFall(PlayerContext context, Player player) {
        if (landing != null && landing.steersAirborne()) {
            context.input().applySteering(yaw -> landing.airborneMovement(context, yaw),
                    player.getYRot(), context.gameTick());
            return NavWalkSeams.StepResult.MOVING;
        }
        return driveDescend(context, player);
    }

    private NavWalkSeams.StepResult driveParkour(PlayerContext context, Player player) {
        BlockPos from = currentMove.from();
        BlockPos to = currentMove.to();
        Vec3 target = Vec3.atBottomCenterOf(to);
        double dirX = to.getX() - from.getX();
        double dirZ = to.getZ() - from.getZ();
        double dirLen = Math.hypot(dirX, dirZ);
        double progressFromCenter = dirLen > 1.0e-4
                ? ((player.getX() - (from.getX() + 0.5)) * dirX + (player.getZ() - (from.getZ() + 0.5)) * dirZ) / dirLen
                : 0.0;

        boolean jump = false;
        if (player.onGround() && progressFromCenter >= PARKOUR_JUMP_EDGE_OFFSET) {
            jump = true;
            parkourJumped = true;
        } else if (!player.onGround()) {
            parkourJumped = true;
        }
        // 跨沟跑酷即使外部关掉常规疾跑也必须疾跑助跑，否则宽沟跃不过去。
        lookToward(context, player, new Vec3(target.x, player.getEyeY(), target.z), false);
        applyDirectedMovement(context, player, target.x - player.getX(), target.z - player.getZ(),
                jump, false, true, false);
        return NavWalkSeams.StepResult.MOVING;
    }

    private NavWalkSeams.StepResult driveClimbUp(PlayerContext context, Player player, Level level) {
        BlockPos to = currentMove.to();
        Vec3 anchor = climbAnchor(level, currentMove.from());
        lookToward(context, player, new Vec3(to.getX() + 0.5, to.getY() + 1.2, to.getZ() + 0.5), false);
        applyDirectedMovement(context, player, anchor.x - player.getX(), anchor.z - player.getZ(),
                true, false, false, true);
        return NavWalkSeams.StepResult.MOVING;
    }

    private NavWalkSeams.StepResult driveClimbDown(PlayerContext context, Player player, Level level) {
        BlockPos to = currentMove.to();
        Vec3 anchor = climbAnchor(level, to);
        lookToward(context, player, new Vec3(to.getX() + 0.5, to.getY() + 0.5, to.getZ() + 0.5), false);
        applyDirectedMovement(context, player, anchor.x - player.getX(), anchor.z - player.getZ(),
                false, false, false, true);
        return NavWalkSeams.StepResult.MOVING;
    }

    private NavWalkSeams.StepResult driveSwim(PlayerContext context, Player player, Level level) {
        BlockPos to = currentMove.to();
        Vec3 target = Vec3.atBottomCenterOf(to);
        boolean destIsDry = !BlockPassability.isWater(level, to);
        boolean climbShore = destIsDry && to.getY() > currentMove.from().getY();
        boolean ascend = to.getY() > currentMove.from().getY()
                || (player.isInWater() && player.getY() < to.getY() + 0.15)
                || climbShore;

        lookAlongCourse(context, player, false);
        // 水中向岸沿或水面游动时按住跳跃触发上浮与贴岸翻越；下潜时不按跳跃。
        applyDirectedMovement(context, player, target.x - player.getX(), target.z - player.getZ(),
                ascend, false, false, finalStep && !climbShore);
        return NavWalkSeams.StepResult.MOVING;
    }

    private boolean reachedMoveDestination(Player player, Level level) {
        BlockPos to = currentMove.to();
        double tol = finalStep ? FINAL_STEP_XZ_TOLERANCE : ARRIVAL_XZ_TOLERANCE;
        double dx = Math.abs(player.getX() - (to.getX() + 0.5));
        double dz = Math.abs(player.getZ() - (to.getZ() + 0.5));
        BlockPos feet = BlockPassability.playerFeet(level, player.getX(), player.getY(), player.getZ());

        return switch (currentMove.kind()) {
            case CLIMB_UP -> dx <= 0.45 && dz <= 0.45 && player.getY() >= to.getY() - 0.08;
            case CLIMB_DOWN -> dx <= 0.45 && dz <= 0.45 && player.getY() <= to.getY() + 0.25;
            case SWIM -> reachedSwimDestination(player, level, to, feet, dx, dz);
            case DESCEND, PARKOUR -> dx <= tol && dz <= tol
                    && (player.onGround() || player.isInWater() || player.onClimbable())
                    && Math.abs(feet.getY() - to.getY()) <= 1
                    && player.getY() <= to.getY() + 0.65 && player.getY() >= to.getY() - 0.6;
            case RESCUE_FALL -> (landing == null || !landing.inProgress())
                    && dx <= tol && dz <= tol
                    && (player.onGround() || player.isInWater() || player.onClimbable())
                    && Math.abs(feet.getY() - to.getY()) <= 1
                    && player.getY() <= to.getY() + 0.65 && player.getY() >= to.getY() - 0.6;
            case STEP_UP -> dx <= tol && dz <= tol && player.onGround()
                    && (feet.equals(to) || player.getY() >= surfaceYOf(level, to) - 0.12);
            case PILLAR_UP -> dx <= tol && dz <= tol && player.onGround()
                    && (feet.equals(to) || player.getY() >= to.getY() - 0.12);
            case DIG_DOWN -> dx <= tol && dz <= tol && player.onGround() && feet.equals(to);
            case FLY_UP -> player.onGround() && feet.equals(to);
            default -> dx <= tol && dz <= tol
                    && (feet.equals(to) || Math.abs(player.getY() - surfaceYOf(level, to)) <= 0.65);
        };
    }

    private boolean reachedSwimDestination(Player player, Level level, BlockPos to, BlockPos feet,
                                           double dx, double dz) {
        if (BlockPassability.isWater(level, to)) {
            return dx <= 0.48 && dz <= 0.48 && Math.abs(feet.getY() - to.getY()) <= 1
                    && player.getY() >= to.getY() - 0.35;
        }
        // 上岸步必须真正踏上干地并站实，不把贴着岸边水里漂浮误判为上岸完成。
        return dx <= 0.42 && dz <= 0.42 && player.onGround()
                && !player.isInWater()
                && (feet.equals(to) || player.getY() >= to.getY() - 0.08);
    }

    private boolean shouldSprintGround(Player player, boolean sprintAllowed, double distToStep) {
        if (!sprintAllowed || finalStep || player.isInWater() || player.getFoodData().getFoodLevel() <= 6) {
            return false;
        }
        if (currentMove.kind() != NavMove.Kind.WALK) return false;
        if (nextMove == null || nextMove.kind() != NavMove.Kind.WALK) {
            return distToStep > 0.8;
        }
        int dx1 = currentMove.to().getX() - currentMove.from().getX();
        int dz1 = currentMove.to().getZ() - currentMove.from().getZ();
        int dx2 = nextMove.to().getX() - nextMove.from().getX();
        int dz2 = nextMove.to().getZ() - nextMove.from().getZ();
        return dx1 * dx2 + dz1 * dz2 > 0;
    }

    private void steerToward(PlayerContext context, Player player, Vec3 target) {
        lookToward(context, player, target, false);
        applyDirectedMovement(context, player, target.x - player.getX(), target.z - player.getZ(),
                false, false, false, true);
    }

    // 沿路线平滑前瞻（最多 4 格/6 路点），避免逐格点头与疾跑抖动；潜泳时保留实际水下俯仰角。
    private void lookAlongCourse(PlayerContext context, Player player, boolean sprinting) {
        boolean submerged = player.isEyeInFluid(FluidTags.WATER);
        float submergedPitch = submerged ? pitchToward(player.getEyePosition(), Vec3.atCenterOf(currentMove.to()))
                : NavCameraCourse.LEVEL_WALK_PITCH;
        if (!routeWaypoints.isEmpty()) {
            cameraCourse.applyAlongRoute(context, player, routeWaypoints, nextWaypointIndex,
                    sprinting, submerged, submergedPitch);
            return;
        }
        BlockPos focusPos = (nextMove != null && !finalStep && nextMove.kind() == NavMove.Kind.WALK)
                ? nextMove.to() : currentMove.to();
        cameraCourse.applyToward(context.input(), player.getEyePosition(), player.getYRot(),
                Vec3.atBottomCenterOf(focusPos), sprinting, submerged, submergedPitch, context.gameTick());
    }

    private static float pitchToward(Vec3 eye, Vec3 point) {
        Vec3 delta = point.subtract(eye);
        double horiz = Math.sqrt(delta.x * delta.x + delta.z * delta.z);
        return (float) -(Mth.atan2(delta.y, horiz) * (double) Mth.RAD_TO_DEG);
    }

    private void lookToward(PlayerContext context, Player player, Vec3 point, boolean immediate) {
        Vec3 delta = point.subtract(player.getEyePosition());
        if (delta.lengthSqr() < 1.0e-6) return;
        double horiz = Math.sqrt(delta.x * delta.x + delta.z * delta.z);
        float yaw = (float) (Mth.atan2(delta.z, delta.x) * (double) Mth.RAD_TO_DEG) - 90.0f;
        float pitch = (float) -(Mth.atan2(delta.y, horiz) * (double) Mth.RAD_TO_DEG);
        if (immediate) {
            context.input().alignLook(yaw, pitch, context.gameTick());
        } else {
            context.input().requestNavigationLook(yaw, pitch, context.gameTick());
        }
    }

    // 按当前角色真实偏航把世界方向 (dx, dz) 投影为 (forward, strafe)，并按需启用疾跑与终点柔和减速。
    private void applyDirectedMovement(PlayerContext context, Player player, double dx, double dz,
                                       boolean jump, boolean sneak, boolean sprint, boolean dampNearTarget) {
        context.input().applySteering(yaw -> {
            double len = Math.hypot(dx, dz);
            if (len < 1.0e-4) {
                return new PlayerInput.Movement(0.0f, 0.0f, jump, sneak, false);
            }
            double scale = dampNearTarget ? Math.min(1.0, len / 0.45) / len : 1.0 / len;
            double rad = Math.toRadians(yaw);
            float forward = (float) Mth.clamp((-dx * Math.sin(rad) + dz * Math.cos(rad)) * scale, -1.0, 1.0);
            float strafe = (float) Mth.clamp((dx * Math.cos(rad) + dz * Math.sin(rad)) * scale, -1.0, 1.0);
            boolean canSprint = sprint && !sneak && forward > 0.6f;
            return new PlayerInput.Movement(forward, strafe, jump, sneak, canSprint);
        }, player.getYRot(), context.gameTick());
    }

    private Vec3 climbAnchor(Level level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (state.getBlock() instanceof LadderBlock && state.hasProperty(LadderBlock.FACING)) {
            Direction wall = state.getValue(LadderBlock.FACING).getOpposite();
            return new Vec3(pos.getX() + 0.5 + wall.getStepX() * 0.25, pos.getY(),
                    pos.getZ() + 0.5 + wall.getStepZ() * 0.25);
        }
        return Vec3.atBottomCenterOf(pos);
    }

    private double surfaceYOf(Level level, BlockPos feetPos) {
        BlockPos support = feetPos.below();
        if (!level.isLoaded(support)) return feetPos.getY();
        BlockState state = level.getBlockState(support);
        double halfTop = BlockPassability.halfHighTop(level, support, state);
        if (!Double.isNaN(halfTop)) {
            return support.getY() + halfTop;
        }
        var shape = state.getCollisionShape(level, support);
        if (shape.isEmpty()) return feetPos.getY();
        return support.getY() + shape.max(Direction.Axis.Y);
    }
}
