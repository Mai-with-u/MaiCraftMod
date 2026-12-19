// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.menu.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import org.maiwithu.maicraft.behavior.menu.MenuChannel;
import org.maiwithu.maicraft.behavior.menu.MenuContent;
import org.maiwithu.maicraft.behavior.menu.MenuSlots;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;

/**
 * 界面内容读取接口的分侧与证明不了给空的判断：用替身摆布局与逐槽内容，离线验证读数的形状。
 * 真实客户端的逐刻同步判断留给实机验收。
 */
class ClientMenuContentTest {

    @BeforeAll
    static void 引导物品注册表() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }




    /** 替身布局：按给定清单回答菜单类型与分侧；背包格号按槽位号减去角色侧起点，分侧判断按它认主背包 36 格。 */
    private static final class FakeSlots implements MenuSlots {
        private final String typeId;
        private final int slotCount;
        private final Set<Integer> playerSide;
        private final int playerSideStart;

        FakeSlots(String typeId, int slotCount, Set<Integer> playerSide) {
            this(typeId, slotCount, playerSide, 0);
        }

        FakeSlots(String typeId, int slotCount, Set<Integer> playerSide, int playerSideStart) {
            this.typeId = typeId;
            this.slotCount = slotCount;
            this.playerSide = playerSide;
            this.playerSideStart = playerSideStart;
        }

        @Override public String menuTypeId() { return typeId; }
        @Override public int slotCount() { return slotCount; }
        @Override public boolean playerBacked(int slot) { return playerSide.contains(slot); }
        @Override public int playerInventoryIndex(int slot) { return playerSide.contains(slot) ? slot - playerSideStart : -1; }
    }

    private static MenuChannel emptyChannel() {
        return new MenuChannel() {
            @Override public boolean stillOpen() { return true; }
            @Override public boolean cursorCarrying() { return false; }
            @Override public SlotSnapshot cursor() { return SlotSnapshot.empty(); }
            @Override public boolean click(int slot, int button) { return true; }
        @Override public boolean quickMove(int slot) { return true; }
        @Override public boolean selectTradeOffer(int offerIndex) { return true; }
            @Override public void requestClose() {}
        };
    }

    @Test
    void 普通容器界面给出分侧读数() {
        // 27 格箱子（菜单类型 generic_9x3）+ 36 格角色侧：容器侧 0..26，角色侧 27..62。
        Map<Integer, SlotSnapshot> contents = new HashMap<>();
        contents.put(0, SlotSnapshot.of(new ItemStack(Items.OAK_LOG, 8)));
        MenuSlots slots = new FakeSlots("minecraft:generic_9x3", 63,
                IntStream.rangeClosed(27, 62).boxed().collect(Collectors.toSet()), 27);
        Optional<MenuContent.Reading> reading = ClientMenuContent.reading(
                slots, emptyChannel(), slot -> contents.getOrDefault(slot, SlotSnapshot.empty()));
        assertTrue(reading.isPresent());
        MenuContent.Reading value = reading.get();
        assertEquals(27, value.containerSlotIds().size());
        assertEquals(36, value.playerSlotIds().size());
        // 槽位号与快照一一对应：容器侧第 0 格读到的就是摆进去的那叠木头。
        assertEquals(0, value.containerSlotIds().get(0));
        assertEquals(8, value.containerSnapshots().get(0).count());
        assertTrue(value.containerSnapshots().get(0).sameIdentity(
                SlotSnapshot.of(new ItemStack(Items.OAK_LOG, 8))));
        // 玩家侧读数带着每格的权威背包格号：槽位 27..62 的背包格号是 0..35。
        assertEquals(IntStream.range(0, 36).boxed().toList(), value.playerInventoryIndices());
    }

    @Test
    void 交易界面的分侧读数给出三格交易格() {
        // 村民与流浪商人的交易界面（minecraft:merchant，共 39 格）：容器侧 0/1 是付款格、2 是结果格，
        // 角色侧 3..38；分侧读数照三格交易格回显，报价列表本身另经交易的读取接口读。
        MenuSlots slots = new FakeSlots("minecraft:merchant", 39,
                IntStream.rangeClosed(3, 38).boxed().collect(Collectors.toSet()), 3);
        Optional<MenuContent.Reading> reading = ClientMenuContent.reading(
                slots, emptyChannel(), slot -> SlotSnapshot.empty());
        assertTrue(reading.isPresent(), "交易界面认得出两侧，读数不为空");
        assertEquals(List.of(0, 1, 2), reading.get().containerSlotIds());
        assertEquals(36, reading.get().playerSlotIds().size());
    }

    /** 模组菜单把快捷栏镜像排在前：读数里的背包格号跟权威格号走，不跟列表位置走。 */
    @Test
    void 快捷栏排在前时读数里的背包格号按权威格号() {
        // 槽位 0..35 是快捷栏（格号 0-8）加主背包（格号 9-35）的镜像，容器侧排在其后；替身只管报格号，类型用认得出的。
        MenuSlots slots = new FakeSlots("minecraft:generic_9x3", 63,
                IntStream.range(0, 36).boxed().collect(Collectors.toSet()), 0);
        Optional<MenuContent.Reading> reading = ClientMenuContent.reading(
                slots, emptyChannel(), slot -> SlotSnapshot.empty());
        assertTrue(reading.isPresent());
        assertEquals(IntStream.range(0, 36).boxed().toList(), reading.get().playerInventoryIndices());
    }

    @Test
    void 认不出的模组界面不给读数() {
        MenuSlots slots = new FakeSlots("somemod:weird_screen", 10,
                Set.of(0, 1, 2, 3, 4, 5, 6, 7, 8, 9));
        assertTrue(ClientMenuContent.reading(slots, emptyChannel(), slot -> SlotSnapshot.empty()).isEmpty());
    }

    @Test
    void 角色侧格数对不上不给读数() {
        // 容器侧界面上角色侧只有 9 格：证明不了两侧怎么分，不报读数。
        MenuSlots slots = new FakeSlots("minecraft:generic_9x3", 18,
                IntStream.range(9, 18).boxed().collect(Collectors.toSet()));
        assertTrue(ClientMenuContent.reading(slots, emptyChannel(), slot -> SlotSnapshot.empty()).isEmpty());
    }

    @Test
    void 认不出的模组界面抓下菜单类型与背包外的槽里的近似清单() {
        // 槽位 0..3 背后不是角色背包（近似当容器侧），4..9 是角色背包（抄清单时排除）；
        // 0、1 各摆几叠泥土合并成一条，2 空着不出现，角色侧那叠木头绝不混进清单。
        Map<Integer, SlotSnapshot> contents = new HashMap<>();
        contents.put(0, SlotSnapshot.of(new ItemStack(Items.DIRT, 1)));
        contents.put(1, SlotSnapshot.of(new ItemStack(Items.DIRT, 2)));
        contents.put(4, SlotSnapshot.of(new ItemStack(Items.OAK_LOG, 8)));
        MenuSlots slots = new FakeSlots("somemod:weird_screen", 10,
                Set.of(4, 5, 6, 7, 8, 9));
        Optional<MenuContent.UnrecognizedMenuSnapshot> snapshot =
                ClientMenuContent.unrecognizedSnapshot(slots, slot -> contents.getOrDefault(slot, SlotSnapshot.empty()));
        assertTrue(snapshot.isPresent());
        assertEquals("somemod:weird_screen", snapshot.get().menuTypeId());
        Map<String, Integer> items = snapshot.get().possibleContainerItems();
        assertEquals(Map.of("minecraft:dirt", 3), items);
        assertFalse(items.containsKey("minecraft:oak_log"), "角色背包那一侧的格子不进近似清单");
    }

    @Test
    void 认得出布局的界面不给近似清单() {
        // 布局证明得了两侧就走正式的分侧读数，近似清单只服务认不出的界面。
        Map<Integer, SlotSnapshot> contents = new HashMap<>();
        contents.put(0, SlotSnapshot.of(new ItemStack(Items.OAK_LOG, 8)));
        MenuSlots slots = new FakeSlots("minecraft:generic_9x3", 63,
                IntStream.rangeClosed(27, 62).boxed().collect(Collectors.toSet()), 27);
        assertTrue(ClientMenuContent.unrecognizedSnapshot(slots,
                slot -> contents.getOrDefault(slot, SlotSnapshot.empty())).isEmpty());
    }

    @Test
    void 认不出的模组界面近似清单为空时快照本身在() {
        // 界面认不出、槽也全是空的：快照本身在（菜单类型在），清单是空的，结果里说"没看到东西"而不是"没抓到"。
        MenuSlots slots = new FakeSlots("somemod:weird_screen", 10,
                Set.of(0, 1, 2, 3, 4, 5, 6, 7, 8, 9));
        Optional<MenuContent.UnrecognizedMenuSnapshot> snapshot =
                ClientMenuContent.unrecognizedSnapshot(slots, slot -> SlotSnapshot.empty());
        assertTrue(snapshot.isPresent());
        assertTrue(snapshot.get().possibleContainerItems().isEmpty());
    }

    @Test
    void 服务端权威端打开当刻立即视为已同步而客户端按版本或窗口等待() {
        // 纯服务端权威端：即使在同一刻且菜单版本号尚未变化，也立即视为已同步，不空等同步窗口。
        assertTrue(ClientMenuContent.isSynced(true, 1, 1, 100L, 100L, 0));

        // 客户端路径：版本号没变且未超过往返等待窗口时保持未同步；版本号变化或超窗后立即视为已同步。
        assertFalse(ClientMenuContent.isSynced(false, 1, 1, 100L, 102L, 3));
        assertFalse(ClientMenuContent.isSynced(false, 1, 1, 100L, 103L, 3));
        assertTrue(ClientMenuContent.isSynced(false, 1, 2, 100L, 100L, 3));
        assertTrue(ClientMenuContent.isSynced(false, 1, 1, 100L, 104L, 3));
    }
}
