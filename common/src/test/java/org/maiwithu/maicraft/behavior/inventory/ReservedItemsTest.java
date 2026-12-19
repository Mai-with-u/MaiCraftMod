// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.inventory;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.acquire.FakeTags;
import org.maiwithu.maicraft.behavior.acquire.engine.ReadsItemTags;
import org.maiwithu.maicraft.kernel.result.Change;

/** 预留：留够几件按身上总数算、标签按合计、全都留着；下令的目标动了预留的从预留里扣，跟着世界存。 */
class ReservedItemsTest {

    private final FakeTags tags = new FakeTags();
    private final Map<String, Integer> carriedNow = new HashMap<>();
    private final ReservedItems reserved = new ReservedItems(tags, () -> Map.copyOf(carriedNow));

    /** 存预留的替身：记下最后一次写进去的那一份。 */
    private static final class Saved implements ReservedItems.Storage {
        List<ReservedItems.Reservation> stored = new ArrayList<>();

        @Override public List<ReservedItems.Reservation> load() {
            return List.copyOf(stored);
        }

        @Override public void save(List<ReservedItems.Reservation> reservations) {
            stored = new ArrayList<>(reservations);
        }
    }

    private static ReservedItems.Reservation keep(String item, Integer atLeast) {
        return new ReservedItems.Reservation(item, atLeast);
    }

    @Test
    void 点名物品留够写下的件数_没预留的不留() {
        reserved.set(List.of(keep("minecraft:oak_planks", 40)));
        assertEquals(40, reserved.keep("minecraft:oak_planks"));
        assertEquals(0, reserved.keep("minecraft:cobblestone"));
    }

    @Test
    void 不写件数就是全都留着() {
        reserved.set(List.of(keep("minecraft:diamond", null)));
        assertEquals(ItemsToKeep.ALL, reserved.keep("minecraft:diamond"));
    }

    @Test
    void 标签按合计留_别的几种身上有多少这一种就少留多少() {
        tags.put("minecraft:oak_planks", "minecraft:planks");
        tags.put("minecraft:spruce_planks", "minecraft:planks");
        reserved.set(List.of(keep("#minecraft:planks", 40)));
        carriedNow.put("minecraft:oak_planks", 35);
        carriedNow.put("minecraft:spruce_planks", 30);

        assertEquals(10, reserved.keep("minecraft:oak_planks"), "云杉已有 30，橡木只要留 10");
        assertEquals(5, reserved.keep("minecraft:spruce_planks"));
        assertEquals(65, reserved.carriedFor(reserved.list().get(0)), "身上件数按合计");
    }

    @Test
    void 几条重叠时取最严的那条() {
        tags.put("minecraft:oak_planks", "minecraft:planks");
        reserved.set(List.of(keep("#minecraft:planks", 10), keep("minecraft:oak_planks", 20)));
        assertEquals(20, reserved.keep("minecraft:oak_planks"));
    }

    @Test
    void 写入件数的预留没留够时算缺口_留够了就不欠() {
        reserved.set(List.of(keep("minecraft:iron_ingot", 4)));
        assertTrue(reserved.shortOf("minecraft:iron_ingot"));
        carriedNow.put("minecraft:iron_ingot", 4);
        assertTrue(!reserved.shortOf("minecraft:iron_ingot"));
        assertEquals(false, reserved.shortOf("minecraft:coal"), "没预留的东西不算缺口");
    }

    @Test
    void 预留差几件_不欠就是零_没预留的也是零() {
        reserved.set(List.of(keep("minecraft:iron_ingot", 9)));
        assertEquals(9, reserved.shortBy("minecraft:iron_ingot"), "身上一件没有，差 9 件");
        carriedNow.put("minecraft:iron_ingot", 2);
        assertEquals(7, reserved.shortBy("minecraft:iron_ingot"));
        carriedNow.put("minecraft:iron_ingot", 12);
        assertEquals(0, reserved.shortBy("minecraft:iron_ingot"), "留够了不欠");
        assertEquals(0, reserved.shortBy("minecraft:coal"), "没预留的东西不算缺口");
    }

    @Test
    void 预留差几件_几条重叠取最严的那条_全都留着的不参与() {
        reserved.set(List.of(keep("minecraft:iron_ingot", 4), keep("minecraft:iron_ingot", 10),
                keep("minecraft:diamond", null)));
        assertEquals(10, reserved.shortBy("minecraft:iron_ingot"), "写明件数的几条里取最严的");
        assertEquals(0, reserved.shortBy("minecraft:diamond"), "全都留着的说不出差几件，不算缺口");
    }

    @Test
    void 预留差几件_标签按合计_别的几种身上有多少这一种就少差多少() {
        tags.put("minecraft:oak_planks", "minecraft:planks");
        tags.put("minecraft:spruce_planks", "minecraft:planks");
        reserved.set(List.of(keep("#minecraft:planks", 40)));
        carriedNow.put("minecraft:oak_planks", 35);
        carriedNow.put("minecraft:spruce_planks", 30);

        assertEquals(0, reserved.shortBy("minecraft:oak_planks"), "合计 65 已够 40");
        carriedNow.remove("minecraft:spruce_planks");
        assertEquals(5, reserved.shortBy("minecraft:oak_planks"), "合计 35，还差 5 件");
    }

    @Test
    void 预留差几件_标签的先扣别的几种再扣这一种_真欠时按这一种差几件答() {
        tags.put("minecraft:oak_planks", "minecraft:planks");
        tags.put("minecraft:spruce_planks", "minecraft:planks");
        reserved.set(List.of(keep("#minecraft:planks", 40)));
        carriedNow.put("minecraft:oak_planks", 30);
        carriedNow.put("minecraft:spruce_planks", 5);

        // 合计 35，还欠 5 件；按这一种问：橡木身上 30、这一种还差 5（云杉同样差 5，缺的是整份预留）。
        assertEquals(5, reserved.shortBy("minecraft:oak_planks"));
        assertTrue(reserved.shortOf("minecraft:oak_planks"), "与改前的 shortOf 同判：合计 35 < 40");
    }

    @Test
    void 预留差几件_读不到身上时按什么都没带算() {
        reserved.set(List.of(keep("minecraft:iron_ingot", 4)));
        ReservedItems blind = new ReservedItems(tags, () -> null);
        blind.set(List.of(keep("minecraft:iron_ingot", 4)));
        assertEquals(4, blind.shortBy("minecraft:iron_ingot"), "宁可多留");
    }

    @Test
    void 同一样再写一次换成新件数_撤掉的只算本来有的() {
        reserved.set(List.of(keep("minecraft:iron_ingot", 23)));
        reserved.set(List.of(keep("minecraft:iron_ingot", 9)));
        assertEquals(9, reserved.keep("minecraft:iron_ingot"));

        List<ReservedItems.Reservation> removed = reserved.cancel(List.of("minecraft:iron_ingot", "minecraft:coal"));
        assertEquals(List.of(keep("minecraft:iron_ingot", 9)), removed);
        assertTrue(reserved.list().isEmpty());
    }

    @Test
    void 和正要用的合起来_两笔加在一起留_有一笔全留就全留() {
        reserved.set(List.of(keep("minecraft:cobblestone", 64), keep("minecraft:diamond", null)));
        ItemsToKeep kept = reserved.plus(itemId -> itemId.equals("minecraft:cobblestone") ? 3 : 1);

        assertEquals(67, kept.keep("minecraft:cobblestone"));
        assertEquals(ItemsToKeep.ALL, kept.keep("minecraft:diamond"));
        assertEquals(1, kept.keep("minecraft:dirt"));
    }

    @Test
    void 下令的目标用掉的_先算多出来的_超出部分从预留里扣并记到最后几条变化上() {
        // 预留木板 40、身上 45：盖小屋放了 30 块，5 块是多出来的，25 块动了预留，预留剩 15。
        reserved.set(List.of(keep("minecraft:oak_planks", 40)));
        carriedNow.put("minecraft:oak_planks", 15);
        List<Change> changes = List.of(
                Change.of(Change.Kind.BLOCK_PLACED, "minecraft:oak_planks", 10),
                Change.of(Change.Kind.ITEM_GAINED, "minecraft:dirt", 4),
                Change.of(Change.Kind.BLOCK_PLACED, "minecraft:oak_planks", 20));

        int[] fromReserved = reserved.usedByOrder(changes);

        assertArrayEquals(new int[] {5, 0, 20}, fromReserved, "预留的排在最后用，从后往前记");
        assertEquals(List.of(keep("minecraft:oak_planks", 15)), reserved.list());
    }

    @Test
    void 扣到零就撤掉那一条_全都留着的不扣() {
        reserved.set(List.of(keep("minecraft:iron_ingot", 3), keep("minecraft:diamond", null)));
        carriedNow.put("minecraft:iron_ingot", 0);
        carriedNow.put("minecraft:diamond", 0);

        reserved.usedByOrder(List.of(Change.of(Change.Kind.ITEM_CONSUMED, "minecraft:iron_ingot", 3),
                Change.of(Change.Kind.ITEM_DROPPED, "minecraft:diamond", 2)));

        assertEquals(List.of(keep("minecraft:diamond", null)), reserved.list());
    }

    @Test
    void 没动到预留的不扣() {
        reserved.set(List.of(keep("minecraft:oak_planks", 20)));
        carriedNow.put("minecraft:oak_planks", 22);
        int[] fromReserved = reserved.usedByOrder(List.of(Change.of(Change.Kind.ITEM_CONSUMED, "minecraft:oak_planks", 2)));
        assertArrayEquals(new int[] {0}, fromReserved);
        assertEquals(20, reserved.keep("minecraft:oak_planks"));
    }

    @Test
    void 进世界读出那个世界存着的_每改一次写回_退世界清空() {
        Saved world = new Saved();
        world.stored.add(keep("minecraft:iron_ingot", 23));
        reserved.attach(world);
        assertEquals(23, reserved.keep("minecraft:iron_ingot"));

        reserved.set(List.of(keep("minecraft:coal", 16)));
        assertEquals(List.of(keep("minecraft:iron_ingot", 23), keep("minecraft:coal", 16)), world.stored);

        reserved.detach();
        assertEquals(0, reserved.keep("minecraft:iron_ingot"));
        reserved.set(List.of(keep("minecraft:coal", 1)));
        assertEquals(16, world.stored.get(1).atLeast(), "退了世界的改动不写进上一个世界");
    }

    @Test
    void 件数至少为一() {
        assertThrows(IllegalArgumentException.class, () -> keep("minecraft:coal", 0));
    }

    @Test
    void 非物品进出的坐标或说明文本不查物品标签也不炸结算() {
        // 目标带有坐标文本的 OTHER 变化（例如走到某坐标、施工/交互记录），结算时不该拿 "-344, 64, 49" 去查 tagsOf。
        ReadsItemTags strictTags = itemId -> {
            if (itemId.contains(" ") || itemId.contains(",")) {
                throw new IllegalArgumentException("非物品 ID 不该送进标签查询：" + itemId);
            }
            return tags.tagsOf(itemId);
        };
        ReservedItems guarded = new ReservedItems(strictTags, () -> Map.copyOf(carriedNow));
        guarded.set(List.of(keep("minecraft:oak_planks", 10)));
        carriedNow.put("minecraft:oak_planks", 10);

        int[] used = guarded.usedByOrder(List.of(
                Change.of(Change.Kind.OTHER, "-344, 64, 49", 1),
                Change.of(Change.Kind.OTHER, "-356, 67, 66 的 minecraft:andesite", 1)));

        assertArrayEquals(new int[] {0, 0}, used);
        assertEquals(10, guarded.keep("minecraft:oak_planks"));
    }

    @Test
    void 重载从挂接存储读回最新预留且不反向覆盖存储() {
        int[] saveCalls = {0};
        List<ReservedItems.Reservation> backing = new ArrayList<>(List.of(keep("minecraft:iron_ingot", 12)));
        ReservedItems.Storage storage = new ReservedItems.Storage() {
            @Override public List<ReservedItems.Reservation> load() { return List.copyOf(backing); }
            @Override public void save(List<ReservedItems.Reservation> reservations) {
                saveCalls[0]++;
                backing.clear();
                backing.addAll(reservations);
            }
        };
        reserved.attach(storage);
        assertEquals(12, reserved.keep("minecraft:iron_ingot"));

        // 模拟另一端更新权威库中的预留后重载，只更新内存缓存，不反向写回存储。
        backing.clear();
        backing.add(keep("minecraft:diamond", 4));
        reserved.reload();
        assertEquals(0, saveCalls[0], "reload 不应写回存储");
        assertEquals(0, reserved.keep("minecraft:iron_ingot"));
        assertEquals(4, reserved.keep("minecraft:diamond"));
    }
}
