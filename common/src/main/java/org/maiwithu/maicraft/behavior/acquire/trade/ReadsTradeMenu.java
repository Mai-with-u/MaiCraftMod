// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.trade;

import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import org.maiwithu.maicraft.behavior.acquire.engine.ReadsItemTags;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;

/**
 * 交易界面的只读读取接口：现在点开的界面里同步过来的报价与三格现状。
 * 点开的不是交易界面、报价还没同步完时读不到，调用方按没读到来等，不把没同步当成空列表。
 */
public interface ReadsTradeMenu {

    /** 现在开着的交易界面的报价列表；没开着交易界面或还没同步完时给空。 */
    Optional<List<TradeOffers.View>> offers();

    /**
     * 付款格与结果格现在的样子：index 是交易界面容器侧的槽位号；哪几格是付款、哪格是结果，
     * 以界面布局判断（MenuLayout）对交易界面的分侧结论为准，这里不另记一份槽号。
     * 没开着交易界面时给空。
     */
    Optional<TradeOffers.SlotContent> slot(int index);

    /**
     * 背包里哪一格放得下这一份货：结果格里的货（光标空着时）或光标上拿着的货（刚从结果格拿起来时），
     * 先找同样东西还装得下的一堆，再找空格；返回交易界面里的格号，哪儿都放不下给空。
     */
    OptionalInt stashSlot();

    /** 结果格现在装着的是不是想要的东西：付款照报价给，只有结果格要跟想要的对。 */
    default Optional<Boolean> resultMatches(ItemRequest request, ReadsItemTags tags) {
        return slot(2).map(content -> !content.isEmpty()
                && request.wanted().matches(content.itemId(), tags.tagsOf(content.itemId())));
    }
}
