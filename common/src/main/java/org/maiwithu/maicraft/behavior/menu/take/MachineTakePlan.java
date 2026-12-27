// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.menu.take;

import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

import org.maiwithu.maicraft.behavior.menu.MenuClicks;
import org.maiwithu.maicraft.behavior.menu.MenuContent;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;

/**
 * 机器槽取物的一笔计划（纯计算，不含点击本身）：机器那一侧从前往后找第一格装着想要东西的格子，
 * 按左键拿起、放进背包那一格出点击序列（MenuClicks.exact：整份左键拿起、半份右键拿半堆、多余的退回原机器槽），
 * 序列里没有整堆快速移动——收东西的机器格（输入格、燃料格这类）上快速移动的去向是机器内部，
 * 东西会被塞回机器，取物变成投料。背包那一侧放不下这一笔（没有空格、同种东西的堆也装不下）时不给计划：
 * 宁可不拿也不硬点整堆，执行层照常收场。
 */
public final class MachineTakePlan {

    /** 一笔取物：拿几件，按顺序要点哪几下。 */
    public record Stroke(int amount, TransferRun.Move move) {
    }

    private MachineTakePlan() {
    }

    /**
     * 下一笔从机器哪一格拿几件。
     *
     * @param reading 界面此刻的分侧读数
     * @param wanted  什么样的槽位算想要的东西
     * @param needed  还缺几件；不缺时没有下一笔
     * @param what    这一笔是干什么的（写进没能确认的交代里）
     */
    public static Optional<Stroke> next(MenuContent.Reading reading, Predicate<SlotSnapshot> wanted, int needed,
            String what) {
        if (needed < 1) return Optional.empty();
        List<SlotSnapshot> machine = reading.containerSnapshots();
        for (int i = 0; i < machine.size(); i++) {
            SlotSnapshot snapshot = machine.get(i);
            if (snapshot.isEmpty() || !wanted.test(snapshot)) continue;
            return fromSlot(reading, reading.containerSlotIds().get(i), wanted, needed, what);
        }
        return Optional.empty();
    }

    /** 只拿指定格的东西，取装料后留下的空桶时不能从别的格拿同名物品抵数。 */
    public static Optional<Stroke> fromSlot(MenuContent.Reading reading, int slotId, Predicate<SlotSnapshot> wanted,
            int needed, String what) {
        SlotSnapshot snapshot = reading.containerSnapshot(slotId);
        if (needed < 1 || snapshot.isEmpty() || !wanted.test(snapshot)) return Optional.empty();
        int amount = Math.min(needed, snapshot.count());
        int targetIndex = roomyPlayerSlot(reading.playerSnapshots(), snapshot, amount);
        if (targetIndex < 0) return Optional.empty();
        return Optional.of(new Stroke(amount, new TransferRun.Move(
                MenuClicks.exact(slotId, reading.playerSlotIds().get(targetIndex), snapshot, amount),
                new TransferRun.Check.IntoBackpack(wanted, amount), what)));
    }

    // 背包那一侧放得下这几件的一格：先并进同种东西还没满的堆，再占空格；都没有给 -1。
    private static int roomyPlayerSlot(List<SlotSnapshot> player, SlotSnapshot item, int amount) {
        int max = item.stack().getMaxStackSize();
        int empty = -1;
        for (int i = 0; i < player.size(); i++) {
            SlotSnapshot slot = player.get(i);
            if (slot.isEmpty()) {
                if (empty < 0) empty = i;
            } else if (slot.sameIdentity(item) && slot.count() + amount <= max) {
                return i;
            }
        }
        return empty;
    }
}
