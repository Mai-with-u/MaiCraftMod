// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.enderio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;

import org.junit.jupiter.api.Test;

/**
 * 电容检查的三条路径：有电容先装、没有去拿基础电容、拿不到 NEED_ITEM；装了就不用管。
 */
class CapacitorPlanTest {

    @Test
    void 电容槽空时三条路径各有各的走法() {
        assertEquals(Optional.of(CapacitorPlan.Path.INSTALL_FIRST),
                CapacitorPlan.decide(false, true, false), "身上有电容：先装");
        assertEquals(Optional.of(CapacitorPlan.Path.OBTAIN),
                CapacitorPlan.decide(false, false, true), "身上没有：去拿基础电容");
        assertEquals(Optional.of(CapacitorPlan.Path.NEED_ITEM),
                CapacitorPlan.decide(false, false, false), "拿不到：按缺东西结束");
    }

    @Test
    void 装了电容就不用再管() {
        assertEquals(Optional.empty(), CapacitorPlan.decide(true, false, false));
        assertEquals(Optional.empty(), CapacitorPlan.decide(true, true, true));
    }

    @Test
    void 每条路径都有能看懂的说明_缺电容那条写明不会干活() {
        assertTrue(CapacitorPlan.noteOf(CapacitorPlan.Path.INSTALL_FIRST).contains("电容槽"));
        assertTrue(CapacitorPlan.noteOf(CapacitorPlan.Path.OBTAIN).contains(CapacitorPlan.BASIC_CAPACITOR));
        assertTrue(CapacitorPlan.noteOf(CapacitorPlan.Path.NEED_ITEM).contains("没装电容不会干活"),
                "NEED_ITEM 的说明要写清为什么缺电容");
    }
}
