// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.observe;

import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;

/**
 * 决策旁路记录的出口：每开始一次最外层拿东西决策时开一条记录轨迹，收场或中断时交给它写一条。
 * 默认关闭（{@link #NONE}），只观测不改任何动作；写不进去也不影响拿东西。
 */
public interface DecisionLog {

    DecisionLog NONE = (request, carriedAtStart) -> DecisionTrace.NONE;

    /**
     * 开一条决策轨迹。
     *
     * @param request        这次要多拿的东西与件数
     * @param carriedAtStart 开始前身上已有几件（只用于算这次净新增，不记整份背包）
     */
    DecisionTrace begin(ItemRequest request, int carriedAtStart);
}
