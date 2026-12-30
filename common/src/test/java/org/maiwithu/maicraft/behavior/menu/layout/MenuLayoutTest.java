// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.menu.layout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayout.Layout;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayout.Supported;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayout.Unsupported;
import org.maiwithu.maicraft.behavior.menu.MenuSlots;
import org.maiwithu.maicraft.behavior.menu.OpenScreen;
import org.maiwithu.maicraft.behavior.menu.spi.MenuLayoutProof;

/** 界面布局：原版箱、熔炉一族、漏斗的分侧；玩家侧不足 36 格与认不出的模组类型都证明不了。 */
class MenuLayoutTest {

    // 替身：前 playerCount 格背后是角色背包，其余是容器格。
    private static MenuSlots slots(String typeId, int total, int playerCount) {
        return new MenuSlots() {
            @Override public String menuTypeId() { return typeId; }
            @Override public int slotCount() { return total; }
            @Override public boolean playerBacked(int slot) { return slot >= total - playerCount; }
            @Override public int playerInventoryIndex(int slot) { return slot - (total - playerCount); }
        };
    }

    private static void assertPlayerSideIsLast36(Layout layout, int total) {
        Supported supported = assertInstanceOf(Supported.class, layout);
        assertEquals(36, supported.playerSlots().size());
        Set<Integer> expected = new HashSet<>();
        for (int slot = total - 36; slot < total; slot++) expected.add(slot);
        assertEquals(expected, new HashSet<>(supported.playerSlots()));
    }

    @Test
    void 原版箱两侧各就各位() {
        // 大箱子的菜单类型是 generic_9x6，共 90 格：54 容器格 + 36 角色格；菜单类型不是方块 ID，认 minecraft:chest 认不出。
        Layout layout = MenuLayout.classify(slots("minecraft:generic_9x6", 90, 36));
        assertInstanceOf(Unsupported.class, MenuLayout.classify(slots("minecraft:chest", 90, 36)));
        Supported supported = assertInstanceOf(Supported.class, layout);
        assertPlayerSideIsLast36(layout, 90);
        assertEquals(54, supported.containerSlots().size());
        assertTrue(supported.machineSlots().isEmpty(), "普通箱没有机器槽");
    }

    @Test
    void 漏斗与投掷器也是普通容器() {
        Layout hopper = MenuLayout.classify(slots("minecraft:hopper", 41, 36));
        Supported supported = assertInstanceOf(Supported.class, hopper);
        assertEquals(5, supported.containerSlots().size());
        assertTrue(supported.machineSlots().isEmpty());
    }

    @Test
    void 熔炉的燃料槽与产出格按机器槽核对() {
        // FurnaceMenu 共 39 格：投入口 0、燃料 1、产出 2，角色格在 3..38。
        Layout layout = MenuLayout.classify(slots("minecraft:furnace", 39, 36));
        Supported supported = assertInstanceOf(Supported.class, layout);
        assertEquals(List.of(0, 1, 2), supported.containerSlots());
        assertEquals(Set.of(1, 2), supported.machineSlots());
        // 高炉、烟熏炉同一族。
        assertInstanceOf(Supported.class, MenuLayout.classify(slots("minecraft:blast_furnace", 39, 36)));
        assertInstanceOf(Supported.class, MenuLayout.classify(slots("minecraft:smoker", 39, 36)));
    }

    @Test
    void 玩家侧不足36格证明不了() {
        // 模组界面的角色格被换成了别的物品格，或数量对不上：不冒充认得出。
        Layout layout = MenuLayout.classify(slots("somemod:bank", 50, 30));
        Unsupported unsupported = assertInstanceOf(Unsupported.class, layout);
        assertTrue(unsupported.reason().contains("36"), "原因里写明角色侧格数对不上");
    }

    @Test
    void 认不出的模组界面证明不了() {
        // 界面形状看着像箱子也不行：类型没证明过就不点。
        Layout layout = MenuLayout.classify(slots("somemod:chest_like", 81, 36));
        Unsupported unsupported = assertInstanceOf(Unsupported.class, layout);
        assertTrue(unsupported.reason().contains("somemod:chest_like"), "原因里写明认不出的界面类型");
    }

    @Test
    void 合成台与石切台的两格产出投入都认得出() {
        // 合成台容器侧 10 格（产出格加合成格），石切台 2 格（投入口加产出格），点击都按普通槽核对。
        Layout crafting = MenuLayout.classify(slots("minecraft:crafting", 46, 36));
        Supported supported = assertInstanceOf(Supported.class, crafting);
        assertEquals(List.of(0, 1, 2, 3, 4, 5, 6, 7, 8, 9), supported.containerSlots());
        assertTrue(supported.machineSlots().isEmpty());

        Layout stonecutter = MenuLayout.classify(slots("minecraft:stonecutter", 38, 36));
        Supported stoneSupported = assertInstanceOf(Supported.class, stonecutter);
        assertEquals(List.of(0, 1), stoneSupported.containerSlots());
        assertTrue(stoneSupported.machineSlots().isEmpty());
    }

    @Test
    void 交易界面按三格交易格认出() {
        // 村民与流浪商人共用 minecraft:merchant，MerchantMenu 共 39 格：0/1 付款、2 结果，角色格在 3..38，都按普通槽核对。
        Layout layout = MenuLayout.classify(slots("minecraft:merchant", 39, 36));
        Supported supported = assertInstanceOf(Supported.class, layout);
        assertEquals(List.of(0, 1, 2), supported.containerSlots());
        assertTrue(supported.machineSlots().isEmpty());
        // 容器侧形状对不上（不是三格交易格）时不冒充认得出。
        Layout wrongShape = MenuLayout.classify(slots("minecraft:merchant", 40, 36));
        assertTrue(wrongShape instanceof Unsupported unsupported
                && unsupported.reason().contains("三格交易格"), "原因里写明交易界面的形状对不上");
    }

    @Test
    void 按菜单类型认得出是哪一种界面() {
        // 看界面时说的种类和分侧用同一份原版清单：箱子木桶都是储物，交易另算，清单外的原版界面与模组界面分开。
        assertEquals(OpenScreen.Kind.STORAGE, MenuLayout.kindOf("minecraft:generic_9x3"));
        assertEquals(OpenScreen.Kind.STORAGE, MenuLayout.kindOf("minecraft:shulker_box"));
        assertEquals(OpenScreen.Kind.CRAFTING_TABLE, MenuLayout.kindOf("minecraft:crafting"));
        assertEquals(OpenScreen.Kind.FURNACE, MenuLayout.kindOf("minecraft:blast_furnace"));
        assertEquals(OpenScreen.Kind.STONECUTTER, MenuLayout.kindOf("minecraft:stonecutter"));
        assertEquals(OpenScreen.Kind.ENCHANTING_TABLE, MenuLayout.kindOf("minecraft:enchantment"));
        assertEquals(OpenScreen.Kind.TRADE, MenuLayout.kindOf("minecraft:merchant"));
        // 铁砧的两个输入和结果都要有，不能把别的菜单当成它点。
        assertInstanceOf(Supported.class, MenuLayout.classify(slots("minecraft:anvil", 39, 36)));
        assertInstanceOf(Unsupported.class, MenuLayout.classify(slots("minecraft:anvil", 38, 36)));
        assertEquals(OpenScreen.Kind.OTHER_VANILLA, MenuLayout.kindOf("minecraft:grindstone"));
        assertEquals(OpenScreen.Kind.MOD, MenuLayout.kindOf("create:filter"));
    }

    @Test
    void 多出盔甲副手格的机器界面不挡认侧_附加格不进两侧() {
        // 机器界面常在主背包 36 格之外再挂 4 格盔甲加 1 格副手（背包格号 36–40）：
        // 主背包 36 格齐全即认，附加格不进角色侧也不进容器侧；登记过证明的模组界面照常给两侧。
        int machineSlots = 5;
        int total = machineSlots + 41;
        MenuSlots slots = new MenuSlots() {
            @Override public String menuTypeId() { return "mekanismgenerators:heat_generator"; }
            @Override public int slotCount() { return total; }
            @Override public boolean playerBacked(int slot) { return slot >= machineSlots; }
            @Override public int playerInventoryIndex(int slot) { return slot - machineSlots; }
        };
        // 没有证明的模组界面照样认不出（卡住它的从来不是 41 格，是没登记的界面类型）。
        Layout withoutProof = MenuLayout.classify(slots);
        assertTrue(withoutProof instanceof Unsupported unsupported
                && unsupported.reason().contains("mekanismgenerators:heat_generator"), "原因里写明认不出界面类型");
        // 登记了证明即认出：角色侧是主背包 36 格，盔甲与副手那 5 格两侧都没有。
        Layout layout = MenuLayout.classify(slots, type -> new MenuLayoutProof() {
            @Override public Set<String> menuTypes() { return Set.of(type); }
            @Override public Layout classify(MenuSlots s, List<Integer> player, List<Integer> others) {
                return new Supported(player, others, Set.of());
            }
        });
        Supported supported = assertInstanceOf(Supported.class, layout);
        assertEquals(36, supported.playerSlots().size());
        Set<Integer> expectedPlayer = new HashSet<>();
        for (int slot = machineSlots; slot < machineSlots + 36; slot++) expectedPlayer.add(slot);
        assertEquals(expectedPlayer, new HashSet<>(supported.playerSlots()));
        assertEquals(machineSlots, supported.containerSlots().size(), "容器侧只有机器格，不含盔甲副手格");
    }
}
