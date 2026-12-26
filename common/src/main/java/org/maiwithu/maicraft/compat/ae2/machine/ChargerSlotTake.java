// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.ae2.machine;

import java.util.Objects;
import java.util.Optional;

import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;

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

/**
 * 从充能器槽里直接收出点名的物品：充能器没有界面，点不开也弹不出（空手右键弹出现场证实不生效），
 * 走到跟前由服务端读实现一次完成"核对点名 → 移出槽 → 放进背包"，再复核槽确实空了、背包确实多了才算拿到。
 * 跟随原版右键弹出的语义：不管充能进行中还是已充能，槽里是什么就取什么，只按点名的物品过滤；
 * 槽里只有一件，要的多件时收出这一件，剩下的按部分完成由上层按背包清点结算。
 */
final class ChargerSlotTake implements Action {

    /** 走到跟前、读槽、收出、复核的总期限（刻，含走路）：到点如实收场，不在一台充能器上耗死。 */
    private static final int GIVE_UP_TICKS = 20 * 20;

    private enum Stage { APPROACH, READ, TAKE, CONFIRM }

    private final BlockPos at;
    private final String itemId;
    private final Ae2MachineReads reads;
    private final PlayerServices services;
    private final Permissions permissions;

    private Stage stage = Stage.APPROACH;
    private Action step;
    private int waited;
    /** 读槽时背包里点名的物品有几件：复核"确实进了背包"按它与收出后的差算。 */
    private int carriedBefore = -1;

    ChargerSlotTake(BlockPos at, String itemId, Ae2MachineReads reads, PlayerServices services,
            Permissions permissions) {
        this.at = at.immutable();
        this.itemId = Objects.requireNonNull(itemId, "itemId");
        this.reads = Objects.requireNonNull(reads, "reads");
        this.services = Objects.requireNonNull(services, "services");
        this.permissions = Objects.requireNonNull(permissions, "permissions");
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
            case APPROACH -> approach(tick);
            case READ -> read(player);
            case TAKE -> take(player);
            case CONFIRM -> confirm(player);
        };
    }

    // 走到充能器跟前：直取也是走到机器旁边动手，走不到按够不着结束。
    private ActionStatus approach(TickContext tick) {
        if (step == null) {
            step = services.approach().toward(ApproachTarget.ofBlock(at), permissions);
        }
        ActionStatus status = step.tick(tick);
        if (status instanceof ActionStatus.Running) return status;
        finishStep();
        if (status instanceof ActionStatus.Failed failed) {
            return ActionStatus.failed(Problem.of(Problem.Kind.UNREACHABLE,
                    "走不到充能器跟前：" + failed.problem().message()));
        }
        stage = Stage.READ;
        return ActionStatus.progressed();
    }

    // 先读一遍槽给准确的说法：槽空或槽里是别的东西都按机器里没有结束，不动槽；
    // 充能进度不拦取（跟随原版右键弹出语义，充能中的也取），点名的物品对不上才不取。
    private ActionStatus read(PlayerContext player) {
        Optional<Ae2MachineReads.ChargerView> found = reads.chargerAt(player.gameLevel(), at);
        if (found.isEmpty()) {
            return ActionStatus.failed(Problem.of(Problem.Kind.TARGET_GONE, "这里已经不是充能器"));
        }
        Ae2MachineReads.ChargerView view = found.get();
        if (view.slotEmpty()) {
            return ActionStatus.failed(Problem.of(Problem.Kind.NOT_FOUND,
                    "充能器的槽里现在是空的，没有 " + itemId));
        }
        if (!view.slotItemId().equals(itemId)) {
            return ActionStatus.failed(Problem.of(Problem.Kind.NOT_FOUND,
                    "充能器的槽里是 " + view.slotItemId() + "，不是点名的 " + itemId));
        }
        carriedBefore = services.carriedMatching(new WantedItem(itemId));
        stage = Stage.TAKE;
        return ActionStatus.progressed();
    }

    // 服务端读实现一次收出并放进背包：背包放不下时读实现已把那件放回槽里并给空，这里复核现场给出准确原因，
    // 绝不把"这一侧写不了方块实体"冒充成已经拿到。
    private ActionStatus take(PlayerContext player) {
        Optional<ItemStack> taken = reads.takeChargerItem(player.gameLevel(), at, itemId, player.player());
        if (taken.isEmpty()) {
            Optional<String> cause = readFailure(player);
            return cause.isEmpty()
                    ? ActionStatus.failed(Problem.of(Problem.Kind.TARGET_GONE, "这里已经不是充能器"))
                    : ActionStatus.failed(Problem.of(Problem.Kind.NOT_FOUND, cause.get()));
        }
        stage = Stage.CONFIRM;
        return ActionStatus.progressed();
    }

    // 收出给空时的现场复核：区分槽空、槽里是别的东西与"这一侧动不了"三种情况各给一句实话；不是充能器了给空。
    private Optional<String> readFailure(PlayerContext player) {
        Optional<Ae2MachineReads.ChargerView> found = reads.chargerAt(player.gameLevel(), at);
        if (found.isEmpty()) return Optional.empty();
        Ae2MachineReads.ChargerView view = found.get();
        if (view.slotEmpty()) {
            return Optional.of("充能器的槽里现在是空的，没有 " + itemId);
        }
        if (!view.slotItemId().equals(itemId)) {
            return Optional.of("充能器的槽里是 " + view.slotItemId() + "，不是点名的 " + itemId);
        }
        return Optional.of("充能器的槽只在服务端世界里收得出，这一侧动不了；右键弹出在这里也不生效");
    }

    // 复核：槽里不再是点名的物品且背包里确实多了点名的物品才算拿到；两边对不上都如实报，不靠收出那一下的返回值。
    private ActionStatus confirm(PlayerContext player) {
        Optional<Ae2MachineReads.ChargerView> found = reads.chargerAt(player.gameLevel(), at);
        boolean slotCleared = found.isEmpty() || found.get().slotEmpty()
                || !found.get().slotItemId().equals(itemId);
        boolean carried = services.carriedMatching(new WantedItem(itemId)) > carriedBefore;
        if (!slotCleared || !carried) {
            return ActionStatus.failed(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE,
                    "充能器槽里的 " + itemId + " 收出了但没能确认进背包（槽 "
                            + (slotCleared ? "已空" : "还有东西") + "），不冒充拿到"));
        }
        return ActionStatus.done();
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
        return "从充能器槽里收出 " + itemId;
    }
}
