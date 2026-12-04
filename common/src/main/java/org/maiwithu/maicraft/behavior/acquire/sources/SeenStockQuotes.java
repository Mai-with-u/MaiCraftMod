// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.sources;

import java.time.Duration;
import java.time.Instant;

import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;

/**
 * 按存货记忆问价的公共换算：记得有货的报成"这次要的数"（不超过要的），多久以前看到的拼成给 LLM 的一句话。
 * 记下的数只当线索：报价不超过这次要的件数，动手时以现场为准。
 * 各来源自己的代价、风险说明与"记得没有但近处再开一眼"的档位判断留在来源里，这里只收逐处相同的两步换算。
 */
public final class SeenStockQuotes {

    private SeenStockQuotes() {}

    /** 记得的存货报成这次的数：有多少报多少，但不超过这次要的。 */
    public static int withinRequest(long inStock, ItemRequest request) {
        long capped = Math.min(inStock, request.count());
        return capped > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) Math.max(0, capped);
    }

    /** 多久以前看到的：给 LLM 看的粗略说法，例如" 30 秒前"" 3 分钟前"。 */
    public static String ago(Instant seenAt, Instant now) {
        long seconds = Math.max(0, Duration.between(seenAt, now).getSeconds());
        return seconds < 60 ? " " + seconds + " 秒前" : " " + seconds / 60 + " 分钟前";
    }
}
