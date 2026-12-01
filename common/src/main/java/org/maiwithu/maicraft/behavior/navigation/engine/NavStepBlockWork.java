// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.behavior.interaction.AimAndInteract;
import org.maiwithu.maicraft.behavior.interaction.BlockBreaking;
import org.maiwithu.maicraft.behavior.interaction.NativeBlockBreaking;
import org.maiwithu.maicraft.behavior.navigation.FillerPlacement;
import org.maiwithu.maicraft.behavior.navigation.GroundSteering;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.util.BlockPassability;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.game.interaction.PendingInteraction;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.game.world.BlockGone;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 寻路单步的方块前置作业执行：负责执行 {@link NavMove} 中声明的许可内挖挡路格、
 * 木门/栅栏门/活板门交互开关，以及向前垫临时方块搭桥与原地柱跳垫高出坑。
 */
final class NavStepBlockWork {

    private static final double PILLAR_CENTER_TOLERANCE = 0.22;
    private static final double PILLAR_JUMP_PLACE_HEIGHT = 0.96;
    /** 垂直安全下挖前要求角色水平居中到此容差（格）以内，确保挖通后垂直落入目标格而不挂在格沿。 */
    static final double DIG_DOWN_CENTER_TOLERANCE = 0.24;
    /** 原地柱跳单次允许尝试的最大刻数：头顶受阻或无法对中时超时转重算，防止无限原地起跳。 */
    static final int PILLAR_MAX_TICKS = 40;
    private static final Direction[] HORIZONTAL = {
            Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST};

    /** 作业期间借用步进器的局部趋近与转头能力，避免两类重复写转向与投影公式。 */
    interface SteerControl {
        void steerToward(PlayerContext context, Player player, Vec3 target);
        void lookImmediate(PlayerContext context, Player player, Vec3 point);
    }

    private final NavWalkSeams.StepTools tools;
    private final SteerControl steer;

    private NavMove move;
    private int breakIndex;
    private int interactIndex;
    private int placeIndex;
    private int pillarTicks;
    private boolean pillarJumpArmed;

    private BlockBreaking activeDig;
    private BlockPos diggingCell;
    private String diggingBlockId;
    private AimAndInteract activeInteract;
    private Action activeHandSwap;
    private PendingInteraction activePillarPlace;
    private Problem lastProblem;

    NavStepBlockWork(NavWalkSeams.StepTools tools, SteerControl steer) {
        this.tools = Objects.requireNonNull(tools, "tools");
        this.steer = Objects.requireNonNull(steer, "steer");
    }

    void beginMove(NavMove nextMove) {
        stopAll();
        this.move = nextMove;
        this.breakIndex = 0;
        this.interactIndex = 0;
        this.placeIndex = 0;
        this.pillarTicks = 0;
        this.pillarJumpArmed = false;
        this.lastProblem = null;
    }

    void stopAll() {
        if (activeDig != null) {
            activeDig.close();
            activeDig = null;
        }
        diggingCell = null;
        diggingBlockId = null;
        clearInteract();
        clearHandSwap();
        activePillarPlace = null;
        pillarTicks = 0;
        pillarJumpArmed = false;
    }

    boolean isPillarJumpArmed() {
        return pillarJumpArmed;
    }

    /** 当前是否正占用背包或换槽界面将垫料移到主手，供装备协调件避让不误关界面。 */
    boolean isBusyWithHandSwap() {
        return activeHandSwap != null;
    }

    Problem lastProblem() {
        return lastProblem;
    }

    /** 判断安全下挖脚下方块前是否需要先将角色轻柔居中到出发格中心。 */
    static boolean needsDigDownCentering(NavMove move, BlockPos cell, double playerX, double playerZ, boolean onGround) {
        if (move == null || cell == null || !onGround) return false;
        if (move.kind() != NavMove.Kind.DIG_DOWN || !cell.equals(move.from().below())) return false;
        double dx = (move.from().getX() + 0.5) - playerX;
        double dz = (move.from().getZ() + 0.5) - playerZ;
        return Math.hypot(dx, dz) > DIG_DOWN_CENTER_TOLERANCE;
    }

    /** 判断本次放置是否属于原地柱跳脚下垫块。 */
    static boolean isPillarPlacement(NavMove move, BlockPos placePos) {
        if (move == null || placePos == null) return false;
        return move.kind() == NavMove.Kind.PILLAR_UP
                || (placePos.equals(move.from()) && move.to().equals(move.from().above()));
    }

    /** 当前正在等待处理的前置阻挡格；全部前置作业已完成时返回 null。 */
    BlockPos activeTargetCell() {
        if (move == null) return null;
        if (interactIndex < move.interactTargets().size()) return move.interactTargets().get(interactIndex);
        if (breakIndex < move.breakTargets().size()) return move.breakTargets().get(breakIndex);
        if (placeIndex < move.placeTargets().size()) return move.placeTargets().get(placeIndex);
        return null;
    }

    /**
     * 若本步仍有未完成的挖掘、开门或垫块前置作业则推进一刻并返回对应结论；
     * 全部前置作业已完成时返回 null，交由步进器继续物理移动。
     */
    NavWalkSeams.StepResult stepIfPending(TickContext tick, TerrainPermit permit, LongSet sacred,
                                            List<BlockPos> placedSink, List<String> brokenSink) {
        if (move == null) return NavWalkSeams.StepResult.NEEDS_REPLAN;
        if (breakIndex < move.breakTargets().size()) {
            return stepBreaking(tick, permit, sacred, brokenSink);
        }
        if (interactIndex < move.interactTargets().size()) {
            return stepOpeningPassage(tick);
        }
        if (placeIndex < move.placeTargets().size()) {
            return stepPlacement(tick, permit, sacred, placedSink);
        }
        return null;
    }

    // 许可内挖开挡路格：先做保护区与硬禁挖兜底校验，再由原生挖掘器自动挑正确工具挖通。
    private NavWalkSeams.StepResult stepBreaking(TickContext tick, TerrainPermit permit, LongSet sacred,
                                                   List<String> brokenSink) {
        PlayerContext context = tick.player();
        Player player = context.player();
        Level level = context.gameLevel();
        BlockPos cell = move.breakTargets().get(breakIndex);

        if (!level.isLoaded(cell) || BlockGone.gone(level, cell)) {
            finishCurrentDig(brokenSink);
            breakIndex++;
            return NavWalkSeams.StepResult.WORKING;
        }
        if (!permit.changes().digsBeyondOwn() || isProtectedOrForbiddenBreak(level, cell, sacred)) {
            stopAll();
            return NavWalkSeams.StepResult.NEEDS_REPLAN;
        }
        // 安全下挖脚下方块前先轻柔对中到出发格中心，确保挖穿瞬间垂直落进下方目标格而非卡在边缘。
        if (needsDigDownCentering(move, cell, player.getX(), player.getZ(), player.onGround())) {
            steer.steerToward(context, player,
                    new Vec3(move.from().getX() + 0.5, move.from().getY(), move.from().getZ() + 0.5));
            return NavWalkSeams.StepResult.WORKING;
        }
        if (player.getEyePosition().distanceToSqr(Vec3.atCenterOf(cell)) > 16.0) {
            steer.steerToward(context, player, Vec3.atCenterOf(cell));
            return NavWalkSeams.StepResult.MOVING;
        }
        context.input().halt(player);
        if (activeDig == null || !cell.equals(diggingCell)) {
            if (activeDig != null) activeDig.close();
            if (context.interactionSender() == null || context.menuActions() == null) {
                return NavWalkSeams.StepResult.NEEDS_REPLAN;
            }
            diggingCell = cell;
            diggingBlockId = BuiltInRegistries.BLOCK.getKey(level.getBlockState(cell).getBlock()).toString();
            activeDig = new NativeBlockBreaking(context.interactionSender(), context.menuActions(), tools.digTools());
            activeDig.aimAt(cell);
            activeDig.wantsDrop(true);
        }
        ActionStatus status = activeDig.tick(tick);
        if (status instanceof ActionStatus.Failed failed) {
            lastProblem = failed.problem();
            stopAll();
            return NavWalkSeams.StepResult.FAILED;
        }
        if (BlockGone.gone(level, cell)
                || (status instanceof ActionStatus.Running running && running.progressed())) {
            finishCurrentDig(brokenSink);
            breakIndex++;
        }
        return NavWalkSeams.StepResult.WORKING;
    }

    private void finishCurrentDig(List<String> brokenSink) {
        if (diggingCell != null && diggingBlockId != null) {
            brokenSink.add(diggingCell.toShortString() + " 的 " + diggingBlockId);
        }
        if (activeDig != null) {
            activeDig.close();
            activeDig = null;
        }
        diggingCell = null;
        diggingBlockId = null;
    }

    // 右键交互切换挡路的木门、栅栏门或活板门，绝不破坏门本体。
    private NavWalkSeams.StepResult stepOpeningPassage(TickContext tick) {
        PlayerContext context = tick.player();
        Player player = context.player();
        Level level = context.gameLevel();
        BlockPos passagePos = move.interactTargets().get(interactIndex);
        if (!level.isLoaded(passagePos) || isPassageAlreadyClear(level, passagePos, move.from())) {
            clearInteract();
            interactIndex++;
            return NavWalkSeams.StepResult.WORKING;
        }
        if (player.getEyePosition().distanceToSqr(Vec3.atCenterOf(passagePos)) > 12.25) {
            steer.steerToward(context, player, Vec3.atCenterOf(passagePos));
            return NavWalkSeams.StepResult.MOVING;
        }
        if (activeInteract == null) {
            BlockPos approachFrom = move.from();
            InteractionConfirmation opened = ctx -> isPassageAlreadyClear(ctx.gameLevel(), passagePos, approachFrom)
                    ? InteractionConfirmation.Verdict.APPLIED
                    : InteractionConfirmation.Verdict.PENDING;
            activeInteract = tools.interactions().useBlock(passagePos, opened);
        }
        ActionStatus status = activeInteract.tick(tick);
        if (status instanceof ActionStatus.Done) {
            clearInteract();
            interactIndex++;
            return NavWalkSeams.StepResult.WORKING;
        }
        if (status instanceof ActionStatus.Failed) {
            clearInteract();
            return NavWalkSeams.StepResult.NEEDS_REPLAN;
        }
        return NavWalkSeams.StepResult.WORKING;
    }

    // 许可内垫临时方块：区分原地柱跳出坑与向前垫块搭桥，并将确认落地的坐标记入账本。
    private NavWalkSeams.StepResult stepPlacement(TickContext tick, TerrainPermit permit, LongSet sacred,
                                                    List<BlockPos> placedSink) {
        PlayerContext context = tick.player();
        Player player = context.player();
        Level level = context.gameLevel();
        BlockPos placePos = move.placeTargets().get(placeIndex);

        if (!level.isLoaded(placePos)) {
            return NavWalkSeams.StepResult.NEEDS_REPLAN;
        }
        if (!BlockPassability.isReplaceableForPlacement(level, placePos)) {
            recordPlacedOnce(placedSink, placePos);
            clearPlacementState();
            placeIndex++;
            return NavWalkSeams.StepResult.WORKING;
        }
        if (!permit.mayChangeTerrain() || isProtectedOrSacred(level, placePos, sacred)) {
            clearPlacementState();
            return NavWalkSeams.StepResult.NEEDS_REPLAN;
        }
        NavWalkSeams.StepResult handStep = ensureScaffoldInMainhand(tick, player);
        if (handStep != null) {
            return handStep;
        }
        boolean pillarSelf = isPillarPlacement(move, placePos);
        return pillarSelf
                ? stepPillarPlacement(context, player, level, placePos, placedSink)
                : stepForwardPlacement(tick, level, placePos, placedSink);
    }

    private NavWalkSeams.StepResult ensureScaffoldInMainhand(TickContext tick, Player player) {
        if (activeHandSwap != null) {
            return pollHandSwap(tick);
        }
        List<String> fillers = FillerPlacement.carriedFillers(player, tools.itemsToKeep().get());
        if (fillers.isEmpty()) {
            return NavWalkSeams.StepResult.NEEDS_REPLAN;
        }
        String heldId = BuiltInRegistries.ITEM.getKey(player.getMainHandItem().getItem()).toString();
        if (fillers.contains(heldId)) {
            return null;
        }
        Optional<Action> swap = tools.movesToMainhand().moveToMainhand(fillers.getFirst());
        if (swap.isEmpty()) {
            return NavWalkSeams.StepResult.NEEDS_REPLAN;
        }
        activeHandSwap = swap.get();
        return pollHandSwap(tick);
    }

    private NavWalkSeams.StepResult pollHandSwap(TickContext tick) {
        ActionStatus status = activeHandSwap.tick(tick);
        if (status instanceof ActionStatus.Done) {
            clearHandSwap();
            return null;
        }
        if (status instanceof ActionStatus.Failed) {
            clearHandSwap();
            return NavWalkSeams.StepResult.NEEDS_REPLAN;
        }
        return NavWalkSeams.StepResult.WORKING;
    }

    /** 柱跳放置终态判别（纯函数）：确认放上或目标格已实体化为成功，服务端拒绝或未放上则立即转重算。 */
    static NavWalkSeams.StepResult evaluatePillarTerminal(PendingInteraction.Status status, boolean cellStillReplaceable) {
        if (status == PendingInteraction.Status.CONFIRMED_APPLIED || !cellStillReplaceable) {
            return NavWalkSeams.StepResult.WORKING;
        }
        return NavWalkSeams.StepResult.NEEDS_REPLAN;
    }

    /** 柱跳计时是否超出单次重试上限。 */
    static boolean isPillarTimedOut(int elapsedTicks) {
        return elapsedTicks > PILLAR_MAX_TICKS;
    }

    // 原地柱跳出坑：先站中并低头瞄向脚下支撑顶面，起跳升过格顶瞬间在脚下放块并稳落块顶；超时或遭拒绝立即转重算。
    private NavWalkSeams.StepResult stepPillarPlacement(PlayerContext context, Player player, Level level,
                                                          BlockPos placePos, List<BlockPos> placedSink) {
        if (isPillarTimedOut(++pillarTicks)) {
            clearPlacementState();
            return NavWalkSeams.StepResult.NEEDS_REPLAN;
        }
        if (activePillarPlace != null) {
            PendingInteraction updated = context.interactionSender().poll(context, activePillarPlace);
            if (!updated.terminal()) return NavWalkSeams.StepResult.WORKING;
            activePillarPlace = null;
            boolean stillReplaceable = BlockPassability.isReplaceableForPlacement(level, placePos);
            if (evaluatePillarTerminal(updated.status(), stillReplaceable) == NavWalkSeams.StepResult.NEEDS_REPLAN) {
                clearPlacementState();
                return NavWalkSeams.StepResult.NEEDS_REPLAN;
            }
            recordPlacedOnce(placedSink, placePos);
            placeIndex++;
            clearPlacementState();
            return NavWalkSeams.StepResult.WORKING;
        }
        double targetX = placePos.getX() + 0.5;
        double targetZ = placePos.getZ() + 0.5;
        double dx = targetX - player.getX();
        double dz = targetZ - player.getZ();
        if (Math.hypot(dx, dz) > PILLAR_CENTER_TOLERANCE && player.onGround()) {
            steer.steerToward(context, player, new Vec3(targetX, placePos.getY(), targetZ));
            return NavWalkSeams.StepResult.WORKING;
        }

        Vec3 hitPoint = new Vec3(targetX, placePos.getY(), targetZ);
        steer.lookImmediate(context, player, hitPoint);
        NavWalkSeams.StepResult submittedResult = trySubmitPillarBlock(context, player, level, placePos, hitPoint, placedSink);
        if (submittedResult != null) {
            return submittedResult;
        }
        boolean jump = player.onGround();
        if (jump) pillarJumpArmed = true;
        PlayerInput.Movement centering = GroundSteering.keys(dx * 0.5, dz * 0.5, player.getYRot(), jump);
        context.input().applyMovement(centering, context.gameTick());
        return NavWalkSeams.StepResult.WORKING;
    }

    private NavWalkSeams.StepResult trySubmitPillarBlock(PlayerContext context, Player player, Level level,
                                                         BlockPos placePos, Vec3 hitPoint, List<BlockPos> placedSink) {
        if (player.onGround() || player.getY() < placePos.getY() + PILLAR_JUMP_PLACE_HEIGHT
                || context.interactionSender() == null || !context.canInteractThisTick()) {
            return null;
        }
        BlockHitResult hit = new BlockHitResult(hitPoint, Direction.UP, placePos.below(), false);
        InteractionConfirmation confirm = filledConfirmation(placePos);
        PendingInteraction submitted = context.interactionSender().useBlock(
                context, InteractionHand.MAIN_HAND, hit, confirm, 10);
        if (submitted == null) return null;
        if (!submitted.terminal()) {
            activePillarPlace = submitted;
            return NavWalkSeams.StepResult.WORKING;
        }
        boolean stillReplaceable = BlockPassability.isReplaceableForPlacement(level, placePos);
        if (evaluatePillarTerminal(submitted.status(), stillReplaceable) == NavWalkSeams.StepResult.NEEDS_REPLAN) {
            clearPlacementState();
            return NavWalkSeams.StepResult.NEEDS_REPLAN;
        }
        recordPlacedOnce(placedSink, placePos);
        placeIndex++;
        clearPlacementState();
        return NavWalkSeams.StepResult.WORKING;
    }

    private NavWalkSeams.StepResult stepForwardPlacement(TickContext tick, Level level,
                                                           BlockPos placePos, List<BlockPos> placedSink) {
        if (activeInteract == null) {
            SupportFace support = findPlaceSupport(level, placePos, move.from().below());
            if (support == null) return NavWalkSeams.StepResult.NEEDS_REPLAN;
            activeInteract = tools.interactions().useBlockFace(
                    support.supportPos(), support.face(), filledConfirmation(placePos));
        }
        ActionStatus status = activeInteract.tick(tick);
        if (status instanceof ActionStatus.Done) {
            clearInteract();
            recordPlacedOnce(placedSink, placePos);
            placeIndex++;
            return NavWalkSeams.StepResult.WORKING;
        }
        if (status instanceof ActionStatus.Failed) {
            clearInteract();
            return NavWalkSeams.StepResult.NEEDS_REPLAN;
        }
        return NavWalkSeams.StepResult.WORKING;
    }

    private static InteractionConfirmation filledConfirmation(BlockPos placePos) {
        return ctx -> !ctx.gameLevel().isLoaded(placePos)
                ? InteractionConfirmation.Verdict.PENDING
                : (BlockPassability.isReplaceableForPlacement(ctx.gameLevel(), placePos)
                ? InteractionConfirmation.Verdict.PENDING : InteractionConfirmation.Verdict.APPLIED);
    }

    private void clearInteract() {
        if (activeInteract != null) {
            activeInteract.close();
            activeInteract = null;
        }
    }

    private void clearHandSwap() {
        if (activeHandSwap != null) {
            activeHandSwap.close();
            activeHandSwap = null;
        }
    }

    private void clearPlacementState() {
        clearInteract();
        clearHandSwap();
        activePillarPlace = null;
        pillarTicks = 0;
        pillarJumpArmed = false;
    }

    private boolean isPassageAlreadyClear(Level level, BlockPos passagePos, BlockPos fromPos) {
        BlockState state = level.getBlockState(passagePos);
        if (state.isAir()) return true;
        if (state.getBlock() instanceof TrapDoorBlock) return BlockPassability.isDoorOpen(state);
        if (state.getBlock() instanceof DoorBlock || state.getBlock() instanceof FenceGateBlock) {
            return BlockPassability.isDoorwayPassable(level, passagePos, fromPos);
        }
        return BlockPassability.canWalkThrough(level, passagePos);
    }

    private boolean isProtectedOrForbiddenBreak(Level level, BlockPos pos, LongSet sacred) {
        return isProtectedOrSacred(level, pos, sacred)
                || !BlockPassability.isBreakable(level, pos)
                || BlockPassability.shouldAvoidBreaking(level, pos);
    }

    private boolean isProtectedOrSacred(Level level, BlockPos pos, LongSet sacred) {
        if (sacred != null && sacred.contains(pos.asLong())) return true;
        Protection protection = tools.protection();
        if (protection == null) return false;
        WorldPosition wp = new WorldPosition(pos.getX(), pos.getY(), pos.getZ(),
                level.dimension().location().toString());
        return protection.blockProtected(wp, null, tools.protectedLandmarks().get())
                || protection.structureBlockAt(wp).protects();
    }

    private record SupportFace(BlockPos supportPos, Direction face) {}

    private SupportFace findPlaceSupport(Level level, BlockPos targetPos, BlockPos preferredSupport) {
        List<BlockPos> candidates = new ArrayList<>(6);
        if (preferredSupport != null && preferredSupport.distManhattan(targetPos) == 1) {
            candidates.add(preferredSupport);
        }
        candidates.add(targetPos.below());
        for (Direction dir : HORIZONTAL) {
            candidates.add(targetPos.relative(dir));
        }
        candidates.add(targetPos.above());
        for (BlockPos support : candidates) {
            if (!level.isLoaded(support)) continue;
            Direction face = Direction.getNearest(
                    targetPos.getX() - support.getX(),
                    targetPos.getY() - support.getY(),
                    targetPos.getZ() - support.getZ());
            if (BlockPassability.canPlaceAgainst(level, support, face)) {
                return new SupportFace(support.immutable(), face);
            }
        }
        return null;
    }

    private static void recordPlacedOnce(List<BlockPos> placedSink, BlockPos pos) {
        BlockPos immutable = pos.immutable();
        if (!placedSink.contains(immutable)) {
            placedSink.add(immutable);
        }
    }
}
