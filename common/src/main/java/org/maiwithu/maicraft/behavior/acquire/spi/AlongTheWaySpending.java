// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.spi;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一次拿东西任务里顺路采集的预算账：主线最初还要多久、整段顺手采已经花掉多少刻，
 * 同一片矿这次拿东西里试过几次也记在这里——预算与次数都归「一次拿东西」，账本一次拿东西一本。
 * 账归最外层那次拿东西所有，跟着它活一辈子——重新问价、被打断回来都是同一本账，不重新领预算。
 * 只记账与给数，采不采由顺路采集的取舍判断按数决定；主任务永远不因为这本账失败。
 */
public final class AlongTheWaySpending {

    /** 主线最初还要多久（刻）；估不出来为 null，那样顺路采集一律不采。 */
    private final Long mainRemainingTicks;
    /** 整段顺手采已经花掉的刻。 */
    private long usedTicks;
    /** 这一次拿东西里每种「试过的办法」收场过几次：结果里同样的原因合并成一条、带次数。 */
    private final Map<String, Integer> triedCounts = new LinkedHashMap<>();

    /** @param mainRemainingTicks 主线最初还要多久（刻）；估不出来传 null */
    public AlongTheWaySpending(Long mainRemainingTicks) {
        this.mainRemainingTicks = mainRemainingTicks;
    }

    /** 主线最初还要多久（刻）；估不出来为 null。 */
    public Long mainRemainingTicks() {
        return mainRemainingTicks;
    }

    /** 整段顺手采已经花掉多少刻。 */
    public long usedTicks() {
        return usedTicks;
    }

    /** 这一趟顺手采收场后把多付的刻记上账：花超没超由取舍判断在采之前算，这里只记账。 */
    public void spend(long ticks) {
        if (ticks > 0) usedTicks += ticks;
    }

    /**
     * 收场记一次「试过的办法」，回它在这本书里是第几次：同一次拿东西里重试合并计数，
     * 换一次拿东西换了新账本，从头数。
     */
    public int recordTry(String tried) {
        return triedCounts.merge(tried, 1, Integer::sum);
    }
}
