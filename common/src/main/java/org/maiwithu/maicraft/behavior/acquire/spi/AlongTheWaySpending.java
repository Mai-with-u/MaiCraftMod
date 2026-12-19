// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.spi;

/**
 * 一次拿东西任务里顺路采集的预算账：主线最初还要多久、整段顺手采已经花掉多少刻。
 * 账归最外层那次拿东西所有，跟着它活一辈子——重新问价、被打断回来都是同一本账，不重新领预算。
 * 只记账与给数，采不采由顺路采集的取舍判断按数决定；主任务永远不因为这本账失败。
 */
public final class AlongTheWaySpending {

    /** 主线最初还要多久（刻）；估不出来为 null，那样顺路采集一律不采。 */
    private final Long mainRemainingTicks;
    /** 整段顺手采已经花掉的刻。 */
    private long usedTicks;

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
}
