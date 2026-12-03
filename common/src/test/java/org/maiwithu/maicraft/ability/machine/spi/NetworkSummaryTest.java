// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine.spi;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 网络汇总的读数拼串：逐项"名字=值"、全角逗号隔开，没有读数时给空串。 */
class NetworkSummaryTest {

    @Test
    void 读数拼成名字等于值的逐项文本() {
        Map<String, Object> readings = new LinkedHashMap<>();
        readings.put("stored_amount", 90000.0);
        readings.put("powered", true);
        readings.put("note_text", "abc");
        NetworkSummary summary = new NetworkSummary("me@1,2,3", true, readings, "");

        // 汇总内部不保读数顺序，逐项集合对得上即可。
        String[] want = {"stored_amount=90000.0", "powered=true", "note_text=abc"};
        String[] got = summary.readingsAsText().split("，");
        assertEquals(Set.of(want), Set.of(got));
        assertEquals(want.length, got.length);
    }

    @Test
    void 没有读数时拼串给空串() {
        assertEquals("", NetworkSummary.unreadable("me@1,2,3", "读不到").readingsAsText());
    }
}
