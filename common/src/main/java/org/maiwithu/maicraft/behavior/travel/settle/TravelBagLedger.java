// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.settle;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.result.Change;

/** 出行途中的背包账：逐刻比较份数记下捡到与用掉，并分清拴绳回了背包是手动解绳还是断绳。 */
final class TravelBagLedger {

    /** 上一刻的背包份数：与这一刻比，多出来的是路上捡的，少下去的是路上用掉的。 */
    private Map<String, Integer> lastTick;
    /** 上一刻的拴绳份数：这一刻变多了就是手动解绳，拴绳回到了背包。 */
    private int leadBeforeThisTick;

    /**
     * 记这一刻的背包份数：先把变化交给记账口，再留一份给下一刻比。
     * 拴绳基线在这之前取上一刻的份数，供同一刻稍后的牵行判断分清解绳与断绳。
     */
    void observe(PlayerContext player, String leadItem, Consumer<Change> recordChange) {
        if (player == null || player.backpack() == null) return;
        Map<String, Integer> now = new HashMap<>();
        for (BackpackStack stack : player.backpack().stacks()) {
            now.merge(stack.itemId(), stack.count(), Integer::sum);
        }
        leadBeforeThisTick = lastTick == null ? 0 : lastTick.getOrDefault(leadItem, 0);
        if (lastTick != null) {
            bagChanges(lastTick, now).forEach(recordChange);
        }
        lastTick = now;
    }

    /** 这一刻背包里比上一刻多没多出拴绳：手动解绳时解下的拴绳回到角色身上。 */
    boolean leadGained(PlayerContext player, String leadItem) {
        if (player == null || player.backpack() == null) return false;
        int now = 0;
        for (BackpackStack stack : player.backpack().stacks()) {
            if (leadItem.equals(stack.itemId())) {
                now += stack.count();
            }
        }
        return now > leadBeforeThisTick;
    }

    /** 纯函数：背包两份份数快照的差——多出的算捡到，少掉的算用掉，测试直接喂快照。 */
    static List<Change> bagChanges(Map<String, Integer> before, Map<String, Integer> after) {
        List<Change> changes = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : after.entrySet()) {
            int gained = entry.getValue() - before.getOrDefault(entry.getKey(), 0);
            if (gained > 0) {
                changes.add(new Change(Change.Kind.ITEM_GAINED, entry.getKey(), gained,
                        "路上顺带捡进背包"));
            }
        }
        for (Map.Entry<String, Integer> entry : before.entrySet()) {
            int consumed = entry.getValue() - after.getOrDefault(entry.getKey(), 0);
            if (consumed > 0) {
                changes.add(new Change(Change.Kind.ITEM_CONSUMED, entry.getKey(), consumed,
                        "出行期间从背包用掉（垫路、吃喝等）"));
            }
        }
        return changes;
    }
}
