// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.sources;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;

/**
 * 按存货记忆问价的公共换算：记得的存货报成这次的数（有多少报多少，不超过要的），
 * 多久以前看到的给一句给 LLM 看的粗略说法。
 */
class SeenStockQuotesTest {

    @Test
    void 记得的存货报价不超过这次要的() {
        ItemRequest wantTen = new ItemRequest(WantedItem.ofItem("minecraft:torch"), 10, "按需要拿取");
        assertEquals(7, SeenStockQuotes.withinRequest(7, wantTen));
        assertEquals(10, SeenStockQuotes.withinRequest(40, wantTen));
        assertEquals(0, SeenStockQuotes.withinRequest(0, wantTen));
    }

    @Test
    void 多久以前给一句粗略说法() {
        Instant now = Instant.parse("2026-01-01T12:00:00Z");
        assertEquals(" 30 秒前", SeenStockQuotes.ago(now.minusSeconds(30), now));
        assertEquals(" 3 分钟前", SeenStockQuotes.ago(now.minusSeconds(180), now));
    }
}
