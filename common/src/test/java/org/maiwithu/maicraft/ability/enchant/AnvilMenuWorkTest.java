// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.enchant;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.menu.MenuChannel;
import org.maiwithu.maicraft.behavior.menu.MenuContent;
import org.maiwithu.maicraft.behavior.menu.MenuSlots;
import org.maiwithu.maicraft.behavior.menu.OpenedMenu;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.game.interaction.FakePlayerContext;
import org.maiwithu.maicraft.game.menu.MenuConfirmation;
import org.maiwithu.maicraft.game.menu.PendingMenuAction;
import org.maiwithu.maicraft.game.menu.TestPendingMenuActions;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TaskRecords;
import org.maiwithu.maicraft.kernel.task.TickContext;

import static org.junit.jupiter.api.Assertions.*;

/** 用实际搬运与报价判断走完一次开窗后的操作，菜单槽号故意与背包格号不同。 */
class AnvilMenuWorkTest {
    private static HolderLookup.Provider lookup;

    @BeforeAll static void boot() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        lookup = VanillaRegistries.createLookup();
    }

    private static ItemStack sharp(ItemStack item, int level) {
        var enchantments = new ItemEnchantments.Mutable(ItemEnchantments.EMPTY);
        enchantments.set(lookup.lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.SHARPNESS), level);
        item.set(item.is(Items.ENCHANTED_BOOK) ? DataComponents.STORED_ENCHANTMENTS : DataComponents.ENCHANTMENTS,
                enchantments.toImmutable());
        return item;
    }

    @Test void previewAndRefusalGiveBackTheOriginal() {
        for (Integer cap : Arrays.asList(null, 1)) {
            Bench bench = new Bench();
            ActionStatus end = bench.run(cap);
            assertEquals(cap == null, end instanceof ActionStatus.Done);
            assertEquals(0, bench.taken);
            assertTrue(bench.slots[3].is(Items.DIAMOND_SWORD));
            assertFalse(bench.slots[3].has(DataComponents.CUSTOM_NAME));
            assertFalse(bench.open);
        }
    }

    @Test void chargeAfterNameAndWaitForExperience() {
        Bench bench = new Bench();
        assertInstanceOf(ActionStatus.Done.class, bench.run(2));
        assertEquals(1, bench.taken);
        assertEquals("星光", bench.slots[3].getHoverName().getString());
        assertEquals(8, bench.levels);
        assertEquals(0, bench.uncertain);
    }

    @Test void applyBookAndCombineBooks() {
        for (boolean books : List.of(true, false)) {
            Bench bench = new Bench();
            if (books) bench.slots[3] = sharp(new ItemStack(Items.ENCHANTED_BOOK), 1);
            bench.slots[4] = sharp(new ItemStack(Items.ENCHANTED_BOOK), 1);
            assertInstanceOf(ActionStatus.Done.class, bench.run(2));
            assertTrue(bench.slots[4].isEmpty());
            assertEquals(List.of("minecraft:sharpness " + (books ? 2 : 1)),
                    ItemFacts.of(bench.slots[3]).enchantmentLines());
        }
    }

    @Test void previewAndLowLevelsReturnBothBooksToTheSameSlots() {
        // 同一种书的附魔等级不同，预览和等级不足都按原格还回，不扣经验。
        for (Integer cap : Arrays.asList(null, 2)) {
            Bench bench = new Bench();
            bench.levels = 1;
            bench.slots[3] = sharp(new ItemStack(Items.ENCHANTED_BOOK), 1);
            bench.slots[4] = sharp(new ItemStack(Items.ENCHANTED_BOOK), 2);
            var left = bench.slots[3].copy();
            var right = bench.slots[4].copy();
            ActionStatus end = bench.run(cap);
            assertEquals(cap == null, end instanceof ActionStatus.Done);
            assertTrue(ItemStack.matches(left, bench.slots[3]));
            assertTrue(ItemStack.matches(right, bench.slots[4]));
            assertEquals(1, bench.levels);
            assertEquals(0, bench.taken);
        }
    }

    @Test void rejectDifferentBookEvenWhenTheItemIdMatches() {
        Bench bench = new Bench();
        bench.slots[4] = sharp(new ItemStack(Items.ENCHANTED_BOOK), 1);
        bench.swapBook = true;
        assertInstanceOf(ActionStatus.Failed.class, bench.run(2));
        assertEquals(0, bench.taken);
    }

    @Test void anotherSwordInTheBagDoesNotConfirmDelivery() {
        Bench bench = new Bench();
        bench.wrongProduct = true;
        assertInstanceOf(ActionStatus.Failed.class, bench.run(2));
        assertEquals(1, bench.taken);
        assertEquals(1, bench.uncertain);
    }

    @Test void combineAndRenameAreSettledTogether() {
        // 同一笔加工只取一次，同时核对名字和合上的附魔。
        Bench bench = new Bench();
        bench.slots[4] = sharp(new ItemStack(Items.ENCHANTED_BOOK), 1);
        bench.alsoRename = true;
        assertInstanceOf(ActionStatus.Done.class, bench.run(2));
        assertEquals(1, bench.taken);
        assertEquals("星光", bench.slots[3].getHoverName().getString());
        assertEquals(List.of("minecraft:sharpness 1"), ItemFacts.of(bench.slots[3]).enchantmentLines());
    }

    @Test void noRepeatAfterLossOrClose() {
        for (boolean close : List.of(true, false)) {
            Bench bench = new Bench();
            bench.lose = true;
            bench.closeEarly = close;
            assertInstanceOf(ActionStatus.Failed.class, bench.run(2));
            assertEquals(1, bench.taken);
            assertEquals(1, bench.uncertain);
        }
    }

    @Test void recheckPriceAndComponents() {
        for (boolean swap : List.of(true, false)) {
            Bench bench = new Bench();
            bench.swap = swap;
            bench.raisePrice = !swap;
            assertInstanceOf(ActionStatus.Failed.class, bench.run(2));
            assertEquals(0, bench.taken);
        }
    }

    /** 费用和升级后附魔由替身界面提供，模拟背包先同步、经验稍后才扣。 */
    private static final class Bench implements OpenedMenu, MenuChannel, MenuSlots, TaskRecords {
        private final ItemStack[] slots = {ItemStack.EMPTY, ItemStack.EMPTY, ItemStack.EMPTY,
                new ItemStack(Items.DIAMOND_SWORD), ItemStack.EMPTY};
        private ItemStack cursor = ItemStack.EMPTY;
        private int taken, uncertain, cost = 2, levels = 10, delay;
        private boolean open = true, lose, closeEarly, swap, raisePrice, swapBook, wrongProduct, alsoRename;

        ActionStatus run(Integer cap) {
            boolean book = !slots[4].isEmpty();
            var input = new AnvilInput(BlockPos.ZERO, Permissions.DEFAULT, 8, SlotSnapshot.of(slots[3]),
                    book ? 9 : -1, SlotSnapshot.of(slots[4]), book && !alsoRename ? null : "星光", cap);
            if (swapBook) sharp(slots[4], 2);
            if (swap) slots[3].set(DataComponents.CUSTOM_NAME, Component.literal("别的剑"));
            var work = new AnvilMenuWork(input, this,
                    () -> new AnvilQuote(SlotSnapshot.of(slots[2]), cost, levels, false), name -> {
                if (slots[2].isEmpty()) slots[2] = slots[0].copy();
                slots[2].set(DataComponents.CUSTOM_NAME, Component.literal(name));
            }, this);
            for (int i = 0; i < 100; i++) {
                if (taken > 0 && ++delay == 4) levels -= cost;
                ActionStatus status = work.tick(null);
                if (!(status instanceof ActionStatus.Running)) {
                    work.close();
                    return status;
                }
            }
            throw new AssertionError("铁砧一直未收场");
        }

        @Override public Optional<MenuContent.Reading> reading() {
            if (!open) return Optional.empty();
            var snapshots = Arrays.stream(slots).map(SlotSnapshot::of).toList();
            return Optional.of(new MenuContent.Reading(this, this, List.of(0, 1, 2), List.of(3, 4), List.of(8, 9),
                    snapshots.subList(0, 3), snapshots.subList(3, 5)));
        }
        @Override public boolean click(int slot, int button) {
            ItemStack prior = slots[slot];
            slots[slot] = cursor;
            cursor = prior;
            if (slot < 2) slots[2] = slots[0].isEmpty() || slots[1].isEmpty() ? ItemStack.EMPTY
                    : sharp(slots[0].copy(), slots[0].is(Items.ENCHANTED_BOOK) ? 2 : 1);
            return true;
        }
        @Override public Optional<PendingMenuAction> submitModAction(String what, Runnable send,
                MenuConfirmation confirmation, int timeout) {
            send.run();
            return Optional.of(TestPendingMenuActions.pendingClick(new FakePlayerContext(null), 0, timeout));
        }
        @Override public boolean quickMove(int slot) {
            assertEquals(2, slot);
            if (raisePrice) {
                cost = 5;
                return false;
            }
            taken++;
            if (!lose) slots[3] = wrongProduct ? new ItemStack(Items.DIAMOND_SWORD) : slots[2];
            slots[0] = slots[1] = slots[2] = ItemStack.EMPTY;
            if (closeEarly) open = false;
            return true;
        }
        @Override public Action closing() {
            return new Action() {
                @Override public ActionStatus tick(TickContext tick) { open = false; return ActionStatus.done(); }
                @Override public String describe() { return "关铁砧"; }
            };
        }
        @Override public String menuTypeId() { return "minecraft:anvil"; }
        @Override public int slotCount() { return 5; }
        @Override public boolean playerBacked(int slot) { return slot >= 3; }
        @Override public int playerInventoryIndex(int slot) { return slot + 5; }
        @Override public boolean busy() { return false; }
        @Override public boolean cursorEmpty() { return cursor.isEmpty(); }
        @Override public SlotSnapshot cursor() { return SlotSnapshot.of(cursor); }
        @Override public boolean stillOpen() { return open; }
        @Override public boolean cursorCarrying() { return !cursorEmpty(); }
        @Override public void noteCursorTakenFrom(int slot) {}
        @Override public void abandon() { open = false; }
        @Override public void requestClose() { open = false; }
        @Override public boolean selectTradeOffer(int index) { return false; }
        @Override public void change(Change change) {}
        @Override public void unconfirmed(Change change) { uncertain++; }
        @Override public void attempt(String tried, String whatHappened) {}
    }
}
