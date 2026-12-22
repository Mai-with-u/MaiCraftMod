// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import org.maiwithu.maicraft.behavior.acquire.spi.AlongTheWaySpending;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.inventory.ReadsReserveShortages;
import org.maiwithu.maicraft.behavior.inventory.ReserveShortage;
import org.maiwithu.maicraft.kernel.ability.GoalEstimate;

/**
 * 顺路采集的引擎侧：为主需求启动一步采掘时，把同一张要货单里还缺的几样连同预留还差的几样
 * 拼成缺口清单交给采掘来源，并按主需求自己的估算（与执行共用同一份报价）记一本预算账。
 * 只在最外层主需求这一步用：备料的里层不掺进来，一次绕行不生成第二次。
 */
final class AlongTheWay {

    private final ReadsReserveShortages reserveShortages;

    AlongTheWay(ReadsReserveShortages reserveShortages) {
        this.reserveShortages = reserveShortages;
    }

    /**
     * 缺口清单加预留还差的几样：写明件数、身上还没留够的才算；单子里已经有的一样不重复加
     * （顺手采进包的以身上的重新清点为准，两份欠账记在同一个背包上）。
     */
    List<ItemRequest> gapsForMining(ItemRequest main, List<ItemRequest> orderGaps) {
        Set<String> known = new HashSet<>();
        known.add(main.wanted().specifier());
        for (ItemRequest gap : orderGaps) known.add(gap.wanted().specifier());
        List<ItemRequest> merged = new ArrayList<>(orderGaps);
        for (ReserveShortage reserve : reserveShortages.shortNow()) {
            if (known.add(reserve.wanted().specifier())) {
                merged.add(new ItemRequest(reserve.wanted(), reserve.missing(), "顺路补预留还差的"));
            }
        }
        return merged;
    }

    /**
     * 一次拿东西的预算账会话：第一次要看时按主需求自己的估算定下主线剩余耗时（估不出来记 null，
     * 之后顺路采集一律不采），此后整场一本账——重新问价、被打断回来都是同一本，不重新领预算。
     */
    static final class Session {

        private final Supplier<GoalEstimate> estimate;
        private AlongTheWaySpending spending;
        private boolean decided;

        /** @param estimate 主需求此刻还要多大功夫的估算（只问价不拿） */
        Session(Supplier<GoalEstimate> estimate) {
            this.estimate = estimate;
        }

        AlongTheWaySpending get() {
            if (!decided) {
                decided = true;
                GoalEstimate estimate = this.estimate.get();
                Long mainRemaining = estimate.roughSeconds() == null ? null : estimate.roughSeconds() * 20L;
                spending = new AlongTheWaySpending(mainRemaining);
            }
            return spending;
        }
    }
}
