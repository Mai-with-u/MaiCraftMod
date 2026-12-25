// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.cook;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;

/** 界面里几格放着的东西算不算这次自己放的：空格不算有别人的东西；认得出的、认不出的分开说。 */
class OthersThingsTest {

    @BeforeAll
    static void 引导物品注册表() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static SlotSnapshot snap(int count) {
        return SlotSnapshot.of(new ItemStack(Items.BEEF, count));
    }

    @Test
    void emptySlotHasNothingOfOthers() {
        // 空格不问判据：没有别人的东西。
        assertEquals(OthersThings.Whose.OURS, OthersThings.judge(SlotSnapshot.empty(), s -> false));
        assertEquals(OthersThings.Whose.OURS,
                OthersThings.judgeGroup(List.of(SlotSnapshot.empty(), SlotSnapshot.empty()), s -> false));
        assertEquals(OthersThings.Whose.OURS,
                OthersThings.judgeUnsure(List.of(SlotSnapshot.empty()), s -> false));
    }

    @Test
    void recognizedThingsAreOurs() {
        // 判据认得出是这次自己放的：单格、整组都算自己的，件数按格里的算。
        assertEquals(OthersThings.Whose.OURS, OthersThings.judge(snap(3), s -> true));
        assertEquals(OthersThings.Whose.OURS,
                OthersThings.judgeGroup(List.of(SlotSnapshot.empty(), snap(2)), s -> true));
        assertEquals(OthersThings.Whose.OURS,
                OthersThings.judgeUnsure(List.of(snap(2), snap(1)), s -> true));
        assertEquals(3, OthersThings.oursCount(snap(3), s -> true));
    }

    @Test
    void unrecognizedThingsAreOthersAndBusy() {
        // 判据认得出不是这次放的（头一回点开还没放过任何东西）：单格、整组都是别人的东西，正忙不动它。
        assertEquals(OthersThings.Whose.OTHERS, OthersThings.judge(snap(3), s -> false));
        assertEquals(OthersThings.Whose.OTHERS,
                OthersThings.judgeGroup(List.of(snap(1), snap(2)), s -> false));
        assertEquals(0, OthersThings.oursCount(snap(3), s -> false));
    }

    @Test
    void unrecognizableThingsStayUnsureAndUntouched() {
        // 判据说不出是不是这次放的（瓶位里的药水对不上这一整条）：算拿不准，先别动。
        assertEquals(OthersThings.Whose.UNSURE,
                OthersThings.judgeUnsure(List.of(snap(1), snap(2)), s -> false));
    }

    @Test
    void emptySlotsInsideAGroupDoNotHideOthersThings() {
        // 整组里只要有一格放着东西就问判据：空格不替放着东西的格打掩护。
        assertEquals(OthersThings.Whose.OTHERS,
                OthersThings.judgeGroup(List.of(SlotSnapshot.empty(), snap(1), SlotSnapshot.empty()), s -> false));
        assertEquals(OthersThings.Whose.UNSURE,
                OthersThings.judgeUnsure(List.of(SlotSnapshot.empty(), snap(1)), s -> false));
    }
}
