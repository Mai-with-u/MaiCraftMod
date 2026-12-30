// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.ae2.machine;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.maiwithu.maicraft.behavior.inventory.drops.PicksUpDrops;
import org.maiwithu.maicraft.behavior.menu.take.OutputLook;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;

import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.approach.ApproachTarget;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;

/** 充能器没有界面。走近后腾空主手，按点名核对槽位，再右键弹出并捡回这一件。 */
final class ChargerSlotTake implements OutputLook {

    private static final int GIVE_UP_TICKS = 20 * 20;
    /** 拾取包和背包格子可能分开到，给格子同步留出时间。 */
    private static final int SYNC_TICKS = 20;
    private enum Stage { APPROACH, EMPTY_HAND, EJECT, PICKUP, CONFIRM }

    private final BlockPos at;
    private final String itemId;
    private final Ae2MachineReads reads;
    private final PlayerServices services;
    private final Permissions permissions;

    private final Function<InteractionConfirmation, Action> use;
    private Stage stage = Stage.APPROACH;
    private Action step;
    private int waited;
    private int carriedBefore;
    private int seen;
    private int taken;
    private int syncTicks;
    private PicksUpDrops.Scope scope;
    private Set<Integer> previous;
    private Problem pickupProblem;

    ChargerSlotTake(BlockPos at, String itemId, Ae2MachineReads reads, PlayerServices services,
            Permissions permissions) {
        this(at, itemId, reads, services, permissions, check -> services.interactions().useBlock(at, check));
    }

    /** 右键动作单独传入，离线可按首次点击后的真实顺序回放槽同步、掉落实体与背包变化。 */
    ChargerSlotTake(BlockPos at, String itemId, Ae2MachineReads reads, PlayerServices services,
            Permissions permissions, Function<InteractionConfirmation, Action> use) {
        this.at = at.immutable();
        this.itemId = Objects.requireNonNull(itemId, "itemId");
        this.reads = Objects.requireNonNull(reads, "reads");
        this.services = Objects.requireNonNull(services, "services");
        this.permissions = Objects.requireNonNull(permissions, "permissions");
        this.use = use;
    }

    @Override public ActionStatus tick(TickContext tick) {
        if (++waited > GIVE_UP_TICKS) {
            return ActionStatus.failed(Problem.of(Problem.Kind.STUCK, "从充能器收出 " + itemId + " 超时"));
        }
        PlayerContext player = tick.player();
        if (player == null) {
            return ActionStatus.failed(Problem.of(Problem.Kind.TARGET_GONE, "角色不在世界里，动不了充能器"));
        }
        return switch (stage) {
            case APPROACH -> {
                if (step == null) step = services.approach().toward(ApproachTarget.ofBlock(at), permissions);
                yield advance(tick, Stage.EMPTY_HAND);
            }
            case EMPTY_HAND -> {
                // 主手原本为空也会得到一个立即完成的动作；腾手做完才能开始右键。
                if (step == null) step = services.toMainhand().emptyMainhand().orElse(null);
                yield step == null
                        ? ActionStatus.failed(Problem.of(Problem.Kind.INVENTORY_FULL, "腾不出空手取充能器里的物品"))
                        : advance(tick, Stage.EJECT);
            }
            case EJECT -> eject(tick, player);
            case PICKUP, CONFIRM -> collect(tick);
        };
    }

    private ActionStatus advance(TickContext tick, Stage next) {
        ActionStatus status = step.tick(tick);
        if (status instanceof ActionStatus.Running) return status;
        finishStep();
        if (status instanceof ActionStatus.Failed) return status;
        stage = next;
        return ActionStatus.progressed();
    }

    private ActionStatus eject(TickContext tick, PlayerContext player) {
        if (step == null) {
            Optional<Ae2MachineReads.ChargerView> found = reads.chargerAt(player.gameLevel(), at);
            if (found.isEmpty()) {
                return ActionStatus.failed(Problem.of(Problem.Kind.TARGET_GONE, "这里已经不是充能器"));
            }
            var view = found.get();
            if (view.slotEmpty() || !view.slotItemId().equals(itemId)) {
                return ActionStatus.failed(Problem.of(Problem.Kind.NOT_FOUND,
                        "充能器的槽里" + (view.slotEmpty() ? "是空的" : "是 " + view.slotItemId()) + "，没有 " + itemId));
            }
            // 只取放在充能器正面的新掉落。备料与靠近都已完成，这时再留底，避免把路上拾到的同类算进来。
            Direction front = view.front() == null ? Direction.NORTH : view.front();
            scope = PicksUpDrops.Scope.aroundInteraction(at.relative(front)).forItem(itemId);
            previous = services.drops() == null ? Set.of() : services.drops().nearby(scope);
            seen = 1;
            carriedBefore = carried();
            step = use.apply(InteractionConfirmation.requiringBlockAcknowledgement(ctx ->
                    reads.chargerAt(ctx.gameLevel(), at).filter(Ae2MachineReads.ChargerView::slotEmpty).isPresent()
                            ? InteractionConfirmation.Outcome.APPLIED : InteractionConfirmation.Outcome.PENDING));
        }
        return advance(tick, Stage.PICKUP);
    }

    private int carried() {
        return services.carriedMatching(new WantedItem(itemId));
    }

    private ActionStatus collect(TickContext tick) {
        // 刚好站在落点时，可能尚未走动就已经吸进背包。背包变化也可能比拾取动作的结论晚几刻。
        if (carried() > carriedBefore) {
            // 充能器只有这一件。附近同时捡到的同类物品不能多算成机器的产物。
            taken = 1;
            finishStep();
            return ActionStatus.done();
        }
        if (stage == Stage.PICKUP) {
            if (step == null) {
                step = services.drops() == null
                        ? services.approach().toward(ApproachTarget.ofBlock(scope.anchor()), permissions)
                        : services.drops().pickUpNewSince(previous, scope);
            }
            ActionStatus status = step.tick(tick);
            if (status instanceof ActionStatus.Running) return status;
            if (status instanceof ActionStatus.Failed failed) pickupProblem = failed.problem();
            finishStep();
            stage = Stage.CONFIRM;
            return ActionStatus.progressed();
        }
        if (++syncTicks <= SYNC_TICKS) return ActionStatus.running();
        // 附近有漏斗也不能断言它收走了这件物品。保留实际落点与拾取失败的依据。
        return ActionStatus.failed(Problem.of(pickupProblem == null ? Problem.Kind.NOT_POSSIBLE_HERE : pickupProblem.kind(),
                "充能器槽已空，" + itemId + " 弹向 " + scope.anchor().toShortString() + "，没能确认进背包"
                        + (pickupProblem == null ? "" : "：" + pickupProblem.message())));
    }

    @Override public int seen() { return seen; }
    @Override public int taken() { return taken; }
    @Override public List<String> notes() { return List.of(); }

    private void finishStep() {
        if (step != null) {
            step.close();
            step = null;
        }
    }

    @Override public boolean stopSafely() { return step != null && step.stopSafely(); }

    @Override public boolean stoppedSafely() { return step == null || step.stoppedSafely(); }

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
        return "从充能器槽里收出 " + itemId;
    }
}
