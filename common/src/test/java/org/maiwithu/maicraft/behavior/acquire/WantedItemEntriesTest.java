// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import com.google.gson.JsonParser;
import com.google.gson.JsonObject;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.acquire.engine.ReadsItemRegistry;

/**
 * items 参数共用读法：形状写错、项数超限、单项写坏都是攒齐一次报全；重复项按声明合并；
 * 物品 ID 存在性校验按声明开关。注册表用替身，不碰游戏。
 */
class WantedItemEntriesTest {

    /** 替身：登记了圆石与火把；标签只有 minecraft:planks 下面真有东西。 */
    private static final ReadsItemRegistry REGISTRY = new ReadsItemRegistry() {
        @Override public boolean itemExists(String itemId) {
            return itemId.equals("minecraft:cobblestone") || itemId.equals("minecraft:torch");
        }

        @Override public boolean tagHasItems(String tagId) {
            return tagId.equals("minecraft:planks");
        }

        @Override public String missing(String itemIdOrTag) {
            return "物品 " + itemIdOrTag + " 不存在";
        }
    };

    /** 默认声明：最多 3 项、件数在 count、重复项后写的算数、要验物品 ID。 */
    private static final WantedItemEntries.Declaration DECL = new WantedItemEntries.Declaration(
            3, "count", WantedItemEntries.Duplicates.KEEP_LAST, REGISTRY, false, false, null, null);

    private record Read(List<WantedItemEntries.Entry> entries, List<String> problems) {}

    private static Read read(String json, WantedItemEntries.Declaration declaration) {
        List<String> problems = new ArrayList<>();
        List<WantedItemEntries.Entry> entries = WantedItemEntries.read(
                JsonParser.parseString(json), declaration,
                WantedItemEntries.ItemKeys.ITEM_KEY, problems);
        return new Read(entries, problems);
    }

    private static Read read(String json) {
        return read(json, DECL);
    }

    @Test
    void 不是数组_整体记一句_没有条目() {
        Read read = read("{\"item\": \"minecraft:torch\"}");
        assertTrue(read.entries().isEmpty());
        assertTrue(read.problems().getFirst().contains("items 必须是数组"), read.problems().toString());
    }

    @Test
    void 每项读出item与件数_没写件数的标注没写() {
        Read read = read("[{\"item\": \"minecraft:torch\", \"count\": 2}, {\"item\": \"#minecraft:planks\"}]");
        assertTrue(read.problems().isEmpty(), read.problems().toString());
        assertEquals(2, read.entries().size());
        assertEquals("minecraft:torch", read.entries().get(0).specifier());
        assertEquals(2, read.entries().get(0).value());
        assertTrue(read.entries().get(0).valueGiven());
        assertEquals("#minecraft:planks", read.entries().get(1).specifier());
        assertFalse(read.entries().get(1).valueGiven());
    }

    @Test
    void 重复项按声明合并_件数相加或后写算数() {
        Read last = read("[{\"item\": \"minecraft:torch\", \"count\": 2}, {\"item\": \"minecraft:torch\", \"count\": 5}]");
        assertEquals(1, last.entries().size());
        assertEquals(5, last.entries().getFirst().value(), "后写的算数");

        WantedItemEntries.Declaration add = new WantedItemEntries.Declaration(
                3, "count", WantedItemEntries.Duplicates.ADD, REGISTRY, false, false, null, null);
        Read summed = read("[{\"item\": \"minecraft:torch\", \"count\": 2}, {\"item\": \"minecraft:torch\", \"count\": 5}]", add);
        assertEquals(1, summed.entries().size());
        assertEquals(7, summed.entries().getFirst().value(), "件数相加");
    }

    @Test
    void 超过项数上限_记一句但立得住的项照常读出来() {
        Read read = read("[{\"item\": \"minecraft:torch\"}, {\"item\": \"minecraft:torch\"}, "
                + "{\"item\": \"minecraft:torch\"}, {\"item\": \"minecraft:cobblestone\"}]");
        assertTrue(read.problems().getFirst().contains("items 最多 3 项，这次写了 4 项"));
        assertEquals(2, read.entries().size());
    }

    @Test
    void 单项写坏攒齐一次报全_立得住的项不受影响() {
        Read read = read("[{\"count\": 2}, \"minecraft:torch\", {\"item\": 3}, "
                + "{\"item\": \"minecraft:toch\", \"count\": 1}, {\"item\": \"minecraft:torch\", \"count\": 0}]");
        String all = String.join("；", read.problems());
        assertTrue(all.contains("items 第 1 项缺少 item"), all);
        assertTrue(all.contains("items 第 2 项必须是对象"), all);
        assertTrue(all.contains("items 第 3 项缺少 item"), all);
        assertTrue(all.contains("minecraft:toch 不存在"), all);
        assertTrue(all.contains("items 第 5 项的 count 至少为 1"), all);
        assertTrue(read.entries().isEmpty());
    }

    @Test
    void 件数必须是整数() {
        Read read = read("[{\"item\": \"minecraft:torch\", \"count\": 1.5}]");
        assertTrue(read.problems().getFirst().contains("的 count 必须是整数"));
    }

    @Test
    void 写岔的标签带注册表的说法_写法的毛病也点出来() {
        Read read = read("[{\"item\": \"#minecraft:nothing_here\"}, {\"item\": \" \"}]");
        assertTrue(read.problems().getFirst().contains("#minecraft:nothing_here 不存在"));
        assertTrue(read.problems().get(1).contains("写法不对"));
    }

    @Test
    void 不验物品ID的声明_写岔的照常读出来() {
        WantedItemEntries.Declaration noCheck = new WantedItemEntries.Declaration(
                3, "count", WantedItemEntries.Duplicates.KEEP_LAST, null, false, false, null, null);
        Read read = read("[{\"item\": \"minecraft:toch\", \"count\": 1}]", noCheck);
        assertTrue(read.problems().isEmpty());
        assertEquals("minecraft:toch", read.entries().getFirst().specifier());
    }

    @Test
    void 认直接写物品ID的字符串项_没有件数() {
        WantedItemEntries.Declaration bare = new WantedItemEntries.Declaration(
                3, "count", WantedItemEntries.Duplicates.KEEP_LAST, REGISTRY, true, true, null, null);
        Read read = read("[\"minecraft:torch\", {\"item\": \"minecraft:cobblestone\", \"count\": 4}]", bare);
        assertTrue(read.problems().isEmpty(), read.problems().toString());
        assertEquals(2, read.entries().size());
        assertFalse(read.entries().get(0).valueGiven());
        assertEquals(4, read.entries().get(1).value());
    }

    @Test
    void 空数组按声明记一句() {
        assertTrue(read("[]").problems().isEmpty());
        assertTrue(read("[]", withEmptyRejected()).problems().getFirst().contains("items 是空的"));
    }

    @Test
    void 不认识的字段与写成count的件数各记一句() {
        WantedItemEntries.Declaration reserve = new WantedItemEntries.Declaration(
                3, "at_least", WantedItemEntries.Duplicates.KEEP_LAST, REGISTRY, true, true,
                Set.of("item", "at_least"), "的件数写 at_least（身上留够几件），不是 count");
        Read read = read("[{\"item\": \"minecraft:torch\", \"count\": 2, \"potion\": 1}]", reserve);
        String all = String.join("；", read.problems());
        assertTrue(all.contains("的件数写 at_least（身上留够几件），不是 count"), all);
        assertTrue(all.contains("有不认识的字段 potion：只认 item、at_least"), all);
    }

    @Test
    void 没有第二键的声明_件数不看() {
        WantedItemEntries.Declaration noValue = new WantedItemEntries.Declaration(
                3, null, WantedItemEntries.Duplicates.KEEP_LAST, REGISTRY, true, true,
                Set.of("item", "at_least"), "的件数写 at_least（身上留够几件），不是 count");
        Read read = read("[\"minecraft:torch\", {\"item\": \"minecraft:cobblestone\", \"at_least\": 4}]", noValue);
        assertTrue(read.problems().isEmpty(), read.problems().toString());
        assertEquals(2, read.entries().size());
        assertFalse(read.entries().get(0).valueGiven());
        assertFalse(read.entries().get(1).valueGiven());
    }

    /** 默认读法只认字符串的 item 键：缺了或写成别的类型记一句、给 null。 */
    @Test
    void 默认读法只认字符串的item键() {
        List<String> problems = new ArrayList<>();
        JsonObject wrong = JsonParser.parseString("{\"item\": 3}").getAsJsonObject();
        assertNull(WantedItemEntries.ItemKeys.ITEM_KEY.specifier(wrong, "items 第 1 项", problems));
        assertTrue(problems.getFirst().contains("items 第 1 项缺少 item"));
        problems.clear();
        JsonObject right = JsonParser.parseString("{\"item\": \"minecraft:torch\"}").getAsJsonObject();
        WantedItemEntries.ItemKeys.Named named = WantedItemEntries.ItemKeys.ITEM_KEY.specifier(right, "", problems);
        assertEquals("minecraft:torch", named.specifier());
        assertFalse(named.checked(), "默认读法不做校验，交给注册表");
        assertTrue(problems.isEmpty());
    }

    private static WantedItemEntries.Declaration withEmptyRejected() {
        return new WantedItemEntries.Declaration(3, "count", WantedItemEntries.Duplicates.KEEP_LAST,
                REGISTRY, false, true, null, null);
    }
}
