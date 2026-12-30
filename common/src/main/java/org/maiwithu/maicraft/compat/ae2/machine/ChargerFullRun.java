// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.ae2.machine;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiFunction;

import net.minecraft.world.level.Level;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

import org.maiwithu.maicraft.ability.machine.spi.FullRun;
import org.maiwithu.maicraft.ability.machine.spi.RunRequest;
import org.maiwithu.maicraft.behavior.approach.ApproachTarget;
import org.maiwithu.maicraft.behavior.interaction.ApproachThenUse;
import org.maiwithu.maicraft.behavior.inventory.hands.StagesToMainhand;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 充能器整段运行动作（FullRun）：同时覆盖转化配方（如赛特斯石英变充能赛特斯石英）
 * 与任意随身未满电 AE2 带电工具补电。
 *
 * <p>执行顺序：清理槽 0 异物并正面捡回 → 备齐待充物品 → 手持右键放入 1 件 → 有外电时等其完成，
 * 无外电时按曲柄旋转节拍（rotation 小于 3，每约 16 刻一次）摇曲柄；满电或曲柄拒转立刻停摇绝不空摇销毁
 * → 空手右键弹出并在正面相邻格捡回，核对背包增量直至达到目标件数。
 */
final class ChargerFullRun implements FullRun {

    /** 充能器未工作多少刻后认为没有外部电网供电、开始找侧面木质曲柄手摇。C 玩家常识。 */
    static final int IDLE_BEFORE_CRANK_TICKS = 20;
    /** 木质曲柄每次转完 18 刻，rotation 小于 3 即第 16 刻可安全续摇下一圈。F 游戏事实。 */
    static final int CRANK_INTERVAL_TICKS = 16;
    /** 摇曲柄未旋转/被拒的连续安全试探上限（远低于 AE2 满电空摇超过 10 次无掉落毁曲柄的阈值）。F 游戏事实。 */
    static final int MAX_CONSECUTIVE_CRANK_REFUSALS = 2;

    enum Stage { INSPECT, PREPARE_ITEM, INSERT, WAIT_OR_CRANK, EJECT, DONE }

    /** 一圈只靠近、腾手、右键各一次，下一圈要先等曲柄转过冷却期。 */
    private enum CrankStep { APPROACH, EMPTY_HAND, TURN }

    private final BlockPos at;
    private final RunRequest request;
    private final Permissions permissions;
    private final Ae2MachineReads reads;
    private final PlayerServices services;

    private final List<String> notes = new ArrayList<>();
    private Stage stage = Stage.INSPECT;
    private Action step;
    private boolean toolRechargeMode;
    private String inputItemId;
    private int produced;
    private int idleTicks;
    private int crankCooldown;
    private int totalTicks;
    private Direction frontFace = Direction.NORTH;
    private BlockPos crankPos;
    private String foreignItem;
    private CrankStep crankStep = CrankStep.APPROACH;
    private int consecutiveCrankRefusals;

    ChargerFullRun(BlockPos at, RunRequest request, Permissions permissions,
            Ae2MachineReads reads, PlayerServices services) {
        this.at = at.immutable();
        this.request = Objects.requireNonNull(request, "request");
        this.permissions = Objects.requireNonNull(permissions, "permissions");
        this.reads = Objects.requireNonNull(reads, "reads");
        this.services = Objects.requireNonNull(services, "services");
    }

    @Override public int produced() { return produced; }

    @Override public boolean complete() { return produced >= targetCount(); }

    @Override public List<String> notes() { return List.copyOf(notes); }

    private int targetCount() { return Math.max(1, request.count()); }

    @Override public ActionStatus tick(TickContext tick) {
        PlayerContext player = tick.player();
        if (player == null || player.gameLevel() == null || player.player() == null) {
            return ActionStatus.failed(Problem.of(Problem.Kind.TARGET_GONE, "角色不在世界里，无法操作充能器"));
        }
        int maxTicks = Math.max(200, request.maxSeconds() > 0 ? request.maxSeconds() * 20 : 120 * 20);
        if (++totalTicks > maxTicks) {
            return ActionStatus.failed(Problem.of(Problem.Kind.STUCK,
                    "充能器运行超过等待时限（已完成 " + produced + "/" + targetCount() + "）"));
        }
        return switch (stage) {
            case INSPECT -> inspect(player);
            case PREPARE_ITEM -> prepareItem(tick);
            case INSERT -> insertItem(tick, player);
            case WAIT_OR_CRANK -> waitOrCrank(tick, services.interactions()::useBlock);
            case EJECT -> collect(tick);
            case DONE -> ActionStatus.done();
        };
    }

    // 第一步先看充能器现场并确认用途：有转化配方走转化，否则看背包里有没有未满电的带电工具需要补电。
    private ActionStatus inspect(PlayerContext player) {
        Optional<Ae2MachineReads.ChargerView> found = reads.chargerAt(player.gameLevel(), at);
        if (found.isEmpty()) {
            return ActionStatus.failed(Problem.of(Problem.Kind.TARGET_GONE, "这里已经不是充能器"));
        }
        Ae2MachineReads.ChargerView view = found.get();
        frontFace = view.front() == null ? Direction.NORTH : view.front();

        Optional<Ae2MachineReads.ChargerRecipeView> recipe = reads.chargerRecipeForOutput(player.gameLevel(), request.item());
        if (recipe.isPresent()) {
            toolRechargeMode = false;
            inputItemId = recipe.get().inputItemId();
        } else {
            toolRechargeMode = true;
            inputItemId = request.item();
            if (!hasRechargeableTarget(player, view)) {
                return ActionStatus.failed(Problem.of(Problem.Kind.NEED_ITEM,
                        "既没有产出 " + request.item() + " 的充能配方，背包或充能器里也没有需要补电的 " + request.item()));
            }
        }
        return decideAfterInspect(view);
    }

    private ActionStatus decideAfterInspect(Ae2MachineReads.ChargerView view) {
        if (!view.slotEmpty()) {
            if (isDoneSlot(view)) {
                stage = Stage.EJECT;
                return ActionStatus.progressed();
            }
            if (view.slotItemId().equals(inputItemId)) {
                idleTicks = 0;
                crankCooldown = 0;
                stage = Stage.WAIT_OR_CRANK;
                return ActionStatus.progressed();
            }
            // 槽 0 占着无关异物：先空手弹出并在正面地面捡回，不强行顶掉。
            notes.add("充能器槽内先占着 " + view.slotItemId() + "，先弹出捡回再继续");
            foreignItem = view.slotItemId();
            stage = Stage.EJECT;
            return ActionStatus.progressed();
        }
        stage = Stage.PREPARE_ITEM;
        return ActionStatus.progressed();
    }

    // 备料：转化配方从拿东西引擎取原料；带电工具补电直接从身上切到主手，绝不另造新件。
    private ActionStatus prepareItem(TickContext tick) {
        if (step == null) {
            step = new StagesToMainhand(services, permissions, inputItemId, 1, "充能器充能原料",
                    toolRechargeMode ? "身上没有待补电的 " + inputItemId : null,
                    context -> context.player().getInventory());
        }
        ActionStatus status = step.tick(tick);
        if (status instanceof ActionStatus.Running) return status;
        finishStep();
        if (status instanceof ActionStatus.Failed failed) return failed;
        stage = Stage.INSERT;
        return ActionStatus.progressed();
    }

    private ActionStatus insertItem(TickContext tick, PlayerContext player) {
        if (step == null) {
            InteractionConfirmation inserted = ctx -> reads.chargerAt(ctx.gameLevel(), at)
                    .map(v -> v.slotEmpty()
                            ? InteractionConfirmation.Outcome.PENDING
                            : InteractionConfirmation.Outcome.APPLIED)
                    .orElse(InteractionConfirmation.Outcome.PENDING);
            step = new ApproachThenUse("靠近并右键 " + at.toShortString(), ApproachTarget.ofBlock(at),
                    permissions, services, () -> services.interactions().useBlock(at, inserted));
        }
        ActionStatus status = step.tick(tick);
        if (status instanceof ActionStatus.Running) return status;
        finishStep();
        if (status instanceof ActionStatus.Failed) return status;
        idleTicks = 0;
        crankCooldown = 0;
        stage = Stage.WAIT_OR_CRANK;
        return ActionStatus.progressed();
    }

    // 每刻复核槽位和曲柄。右键已经发出时先等游戏确认，不能一边等确认一边开始下一圈。
    ActionStatus waitOrCrank(TickContext tick, BiFunction<BlockPos, InteractionConfirmation, Action> useCrank) {
        Level level = tick.player().gameLevel();
        Optional<Ae2MachineReads.ChargerView> found = reads.chargerAt(level, at);
        if (found.isEmpty()) {
            return ActionStatus.failed(Problem.of(Problem.Kind.TARGET_GONE, "充能器中途消失"));
        }
        Ae2MachineReads.ChargerView view = found.get();
        if (view.slotEmpty()) {
            return ActionStatus.failed(Problem.of(Problem.Kind.TARGET_GONE, "充能器里的物品中途不见了"));
        }
        if (isDoneSlot(view)) {
            stopCranking();
            stage = Stage.EJECT;
            return ActionStatus.progressed();
        }
        if (crankStep == CrankStep.TURN && interruptibility() == Interruptibility.UNSAFE_TO_STOP) {
            return advanceCrank(tick);
        }
        if (crankCooldown > 0) crankCooldown--;
        if (view.working()) {
            stopCranking();
            idleTicks = 0;
            consecutiveCrankRefusals = 0;
            return ActionStatus.running();
        }
        if (++idleTicks < IDLE_BEFORE_CRANK_TICKS || crankCooldown > 0) return ActionStatus.running();
        // 走近、腾手和瞄准期间都只认原来那只曲柄，换了附着的机器就停手重新找。
        if (crankPos == null) crankPos = findAttachedCrank(level).orElse(null);
        if (crankPos == null) return ActionStatus.running();
        var crank = reads.crankAt(level, crankPos).filter(v -> at.equals(v.attachedTo()));
        if (crank.isEmpty() || !shouldTurnCrank(view, crank.get(), crankCooldown, consecutiveCrankRefusals)) {
            stopCranking();
            return ActionStatus.running();
        }
        return crankOnce(tick, crank.get(), useCrank);
    }

    private ActionStatus crankOnce(TickContext tick, Ae2MachineReads.CrankView crank,
            BiFunction<BlockPos, InteractionConfirmation, Action> useCrank) {
        // 腾手后若又捡到东西或被生存动作切了物品，先重新腾手，不能拿着物品点曲柄。
        var player = tick.player().player();
        if (crankStep == CrankStep.TURN && player != null && !player.getMainHandItem().isEmpty()) {
            finishStep();
            crankStep = CrankStep.EMPTY_HAND;
        }
        if (step == null) {
            step = switch (crankStep) {
                case APPROACH -> services.approach().toward(ApproachTarget.ofBlock(crankPos), permissions);
                case EMPTY_HAND -> services.toMainhand().emptyMainhand().orElse(null);
                case TURN -> useCrank.apply(crankPos, rotationCheck(crankPos, crank.visibleRotation()));
            };
            if (step == null) {
                // 快捷栏和背包都满时留着槽里的物品，交给玩家安排空间。
                return ActionStatus.failed(Problem.of(Problem.Kind.INVENTORY_FULL,
                        "腾不出空手摇木质曲柄，物品留在充能器里"));
            }
        }
        return advanceCrank(tick);
    }

    private ActionStatus advanceCrank(TickContext tick) {
        ActionStatus status = step.tick(tick);
        if (status instanceof ActionStatus.Running) return status;
        // 主手原本已空时，选中当前格也会完成一次腾手。成功后直接瞄准，不重新申请腾手。
        if (crankStep != CrankStep.TURN) {
            finishStep();
            if (status instanceof ActionStatus.Failed) return status;
            crankStep = crankStep == CrankStep.APPROACH ? CrankStep.EMPTY_HAND : CrankStep.TURN;
            return ActionStatus.progressed();
        }
        stopCranking();
        crankCooldown = CRANK_INTERVAL_TICKS;
        // 只有尝试右键后未转才计入拒转次数，避免满电时反复空摇损坏曲柄。
        if (status instanceof ActionStatus.Failed) {
            if (++consecutiveCrankRefusals >= MAX_CONSECUTIVE_CRANK_REFUSALS) {
                return ActionStatus.failed(Problem.of(Problem.Kind.REFUSED_BY_GAME,
                        "木质曲柄连续 " + consecutiveCrankRefusals
                                + " 次未能旋转（充能器可能已满电或拒转），为防空摇销毁曲柄已立刻停止"));
            }
        } else {
            consecutiveCrankRefusals = 0;
        }
        return ActionStatus.progressed();
    }

    private void stopCranking() {
        finishStep();
        crankPos = null;
        crankStep = CrankStep.APPROACH;
    }

    /** 纯判断：给定当前充能器与曲柄快照、节拍冷却与连续拒转次数，这一刻是否允许安全摇动曲柄。 */
    static boolean shouldTurnCrank(Ae2MachineReads.ChargerView charger, Ae2MachineReads.CrankView crank,
            int crankCooldown) {
        return shouldTurnCrank(charger, crank, crankCooldown, 0);
    }

    /** 纯判断：同时把连续未旋转/拒转次数纳入防毁曲柄红线。 */
    static boolean shouldTurnCrank(Ae2MachineReads.ChargerView charger, Ae2MachineReads.CrankView crank,
            int crankCooldown, int consecutiveRefusals) {
        if (charger == null || crank == null || crankCooldown > 0) return false;
        if (consecutiveRefusals >= MAX_CONSECUTIVE_CRANK_REFUSALS) return false;
        if (charger.slotEmpty() || charger.fullyCharged()) return false;
        return crank.canTurn();
    }

    // 开始右键时记下角度，确认窗内始终未转按拒转处理，避免误把腾手期间的角度变化当成这次摇动。
    private InteractionConfirmation rotationCheck(BlockPos targetCrank, float rotationBefore) {
        return InteractionConfirmation.expiresAsNotApplied(
                ctx -> reads.crankAt(ctx.gameLevel(), targetCrank)
                        .map(v -> Math.abs(v.visibleRotation() - rotationBefore) > 0.1f
                                ? InteractionConfirmation.Outcome.APPLIED
                                : InteractionConfirmation.Outcome.PENDING)
                        .orElse(InteractionConfirmation.Outcome.PENDING));
    }

    // 清理旧物和收成品都与单独取出一样，复核当前槽内物并捡回后才允许投下一件。
    private ActionStatus collect(TickContext tick) {
        if (step == null) {
            String item = foreignItem == null ? request.item() : foreignItem;
            step = new ChargerSlotTake(at, item, reads, services, permissions);
        }
        ActionStatus status = step.tick(tick);
        if (status instanceof ActionStatus.Running) return status;
        finishStep();
        if (status instanceof ActionStatus.Failed) return status;
        if (foreignItem != null) {
            foreignItem = null;
        } else if (++produced >= targetCount()) {
            stage = Stage.DONE;
            return ActionStatus.done();
        }
        stage = Stage.PREPARE_ITEM;
        return ActionStatus.progressed();
    }

    private boolean isDoneSlot(Ae2MachineReads.ChargerView view) {
        if (view.slotEmpty()) return false;
        if (toolRechargeMode) {
            return view.slotItemId().equals(request.item()) && view.fullyCharged();
        }
        return view.slotItemId().equals(request.item());
    }

    private boolean hasRechargeableTarget(PlayerContext player, Ae2MachineReads.ChargerView view) {
        if (!view.slotEmpty() && view.slotItemId().equals(request.item()) && view.chargeable()) {
            return true;
        }
        Inventory inv = player.player().getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (stack.isEmpty()) continue;
            if (!BuiltInRegistries.ITEM.getKey(stack.getItem()).toString().equals(request.item())) continue;
            Optional<Ae2MachineReads.ItemPowerView> power = reads.itemPower(stack);
            if (power.isPresent() && !power.get().full()) return true;
        }
        return false;
    }

    private Optional<BlockPos> findAttachedCrank(Level level) {
        for (Direction side : Direction.values()) {
            if (side == frontFace) continue;
            BlockPos candidate = at.relative(side);
            Optional<Ae2MachineReads.CrankView> crank = reads.crankAt(level, candidate);
            if (crank.isPresent() && at.equals(crank.get().attachedTo())) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    private void finishStep() {
        if (step != null) {
            step.close();
            step = null;
        }
    }

    @Override public void pause() {
        if (step != null) step.pause();
    }

    @Override public void close() {
        finishStep();
    }

    @Override public Interruptibility interruptibility() {
        return step != null ? step.interruptibility() : Interruptibility.WORKING;
    }

    @Override public String describe() {
        return "使用充能器充能 " + request.item() + "（" + produced + "/" + targetCount() + "）";
    }
}
