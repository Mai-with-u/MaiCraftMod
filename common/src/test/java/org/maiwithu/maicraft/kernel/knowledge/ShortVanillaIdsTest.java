// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.knowledge;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 原版 ID 短名写法：剥 {@code minecraft:} 前缀裸写、模组前缀保留、同一份响应里撞名回全名；
 * 歧义集从整篇文本与整棵 JSON 两个口径都能算。
 */
class ShortVanillaIdsTest {

    @Test
    void 原版ID裸写_模组ID与非ID字符串原样() {
        Set<String> nothingAmbiguous = Set.of();
        assertEquals("iron_ingot", ShortVanillaIds.shorten("minecraft:iron_ingot", nothingAmbiguous));
        assertEquals("create:gearbox", ShortVanillaIds.shorten("create:gearbox", nothingAmbiguous),
                "模组前缀是语义，剥掉就认不出是哪家模组的");
        assertEquals("minecraft:iron_ingot", ShortVanillaIds.shorten("minecraft:iron_ingot", Set.of("iron_ingot")),
                "裸名在歧义集里时保留全名");
        assertEquals("施工", ShortVanillaIds.shorten("施工", nothingAmbiguous), "不是 ID 的字符串原样放行");
        assertNull(ShortVanillaIds.shorten(null, nothingAmbiguous));
    }

    @Test
    void 歧义集从文本里认出撞名的裸名_认不出无关片段() {
        Set<String> ambiguous = ShortVanillaIds.ambiguousInText(
                "手持 create:iron_ingot；箱子里有 minecraft:iron_ingot；第 10:30 刻");
        assertTrue(ambiguous.contains("iron_ingot"), "原版与模组同时叫这个裸名，算歧义");
        assertFalse(ambiguous.contains("30"), "时间戳的零碎片段沾不上原版裸名，不算歧义");
    }

    @Test
    void 只有原版叫的裸名不算歧义() {
        Set<String> ambiguous = ShortVanillaIds.ambiguousInText("看到 minecraft:andesite 和 minecraft:stone");
        assertTrue(ambiguous.isEmpty(), "只有原版叫这个名的，裸写不会认错");
    }

    @Test
    void JSON树里字符串值与对象键名都进歧义判断() {
        JsonObject stack = new JsonObject();
        stack.addProperty("item", "mymod:iron_ingot");
        JsonObject tree = new JsonObject();
        tree.addProperty("minecraft:iron_ingot", "minecraft:dirt");
        tree.add("stack", stack);

        Set<String> ambiguous = ShortVanillaIds.ambiguousIn(tree);

        assertTrue(ambiguous.contains("iron_ingot"), "键名里的原版 ID 与嵌套值里的模组 ID 撞名");
        assertFalse(ambiguous.contains("dirt"), "只有原版叫的裸名不算歧义");
    }
}
