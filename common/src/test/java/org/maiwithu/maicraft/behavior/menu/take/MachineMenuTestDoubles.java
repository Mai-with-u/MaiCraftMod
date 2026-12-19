// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.menu.take;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import net.minecraft.world.item.ItemStack;

import org.maiwithu.maicraft.behavior.menu.MenuChannel;
import org.maiwithu.maicraft.behavior.menu.MenuContent;
import org.maiwithu.maicraft.behavior.menu.MenuSlots;
import org.maiwithu.maicraft.behavior.menu.OpenedMenu;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 机器槽取物测试共享的替身机器界面：机器那一侧的格数与界面类型可配，
 * MachineSlotTakeTest 与 AlloySmelterMachineTakeTest 都从这里拿替身。
 */
public final class MachineMenuTestDoubles {

    private MachineMenuTestDoubles() {
    }

    /**
     * 替身机器界面：机器那一侧由构造给出格数（槽位号 0 起），角色侧 36 格紧随其后。
     * 普通点击按原版规矩结算；记下每一笔快速移动与普通点击，核对取法。
     */
    public static class FakeMachineMenu implements OpenedMenu {
        public final int machineSlots;
        public static final int PLAYER_SLOTS = 36;

        public final List<ItemStack> machine = new ArrayList<>();
        public final List<ItemStack> player = new ArrayList<>();
        private ItemStack cursor = ItemStack.EMPTY;
        public int quickMoves;
        public int clicks;
        public boolean closed;

        private final MenuSlots slots;

        public FakeMachineMenu(int machineSlots, String menuTypeId) {
            this.machineSlots = machineSlots;
            for (int i = 0; i < machineSlots; i++) machine.add(ItemStack.EMPTY);
            for (int i = 0; i < PLAYER_SLOTS; i++) player.add(ItemStack.EMPTY);
            this.slots = new MenuSlots() {
                @Override public String menuTypeId() {
                    return menuTypeId;
                }

                @Override public int slotCount() {
                    return machineSlots + PLAYER_SLOTS;
                }

                @Override public boolean playerBacked(int slot) {
                    return slot >= machineSlots;
                }

                @Override public int playerInventoryIndex(int slot) {
                    return slot - machineSlots;
                }
            };
        }

        public void putInMachine(int slot, ItemStack stack) {
            machine.set(slot, stack);
        }

        public void fillBackpackWith(ItemStack stack) {
            for (int i = 0; i < player.size(); i++) player.set(i, stack.copy());
        }

        @Override public boolean pageOpen() {
            return !closed;
        }

        @Override public boolean unrecognizedLayout() {
            return false;
        }

        @Override public Optional<MenuContent.Reading> reading() {
            if (closed) return Optional.empty();
            List<Integer> machineIds = new ArrayList<>();
            List<SlotSnapshot> machineSnapshots = new ArrayList<>();
            for (int i = 0; i < machine.size(); i++) {
                machineIds.add(i);
                machineSnapshots.add(snapshot(machine.get(i)));
            }
            List<Integer> playerIds = new ArrayList<>();
            List<Integer> playerIndices = new ArrayList<>();
            List<SlotSnapshot> playerSnapshots = new ArrayList<>();
            for (int i = 0; i < player.size(); i++) {
                playerIds.add(machineSlots + i);
                playerIndices.add(i);
                playerSnapshots.add(snapshot(player.get(i)));
            }
            return Optional.of(new MenuContent.Reading(CHANNEL, slots, machineIds, playerIds, playerIndices,
                    machineSnapshots, playerSnapshots));
        }

        private static SlotSnapshot snapshot(ItemStack item) {
            return item.isEmpty() ? SlotSnapshot.empty() : SlotSnapshot.of(item);
        }

        @Override public boolean busy() {
            return false;
        }

        @Override public boolean cursorEmpty() {
            return cursor.isEmpty();
        }

        @Override public SlotSnapshot cursor() {
            return cursor.isEmpty() ? SlotSnapshot.empty() : SlotSnapshot.of(cursor);
        }

        @Override public boolean quickMove(int slotId) {
            quickMoves++;
            // 快速移动在替身里不该被点到：记下次数，测试断言它是 0。
            return true;
        }

        // 普通点击按原版规矩结算：空光标左键整份拿起、右键拿半堆；拿着东西左键整份放进（同种并堆）、右键放一个。
        @Override public boolean click(int slotId, int button) {
            clicks++;
            List<ItemStack> side = slotId < machineSlots ? machine : player;
            int index = slotId < machineSlots ? slotId : slotId - machineSlots;
            ItemStack slot = side.get(index);
            if (cursor.isEmpty()) {
                if (slot.isEmpty()) return true;
                if (button == 0) {
                    cursor = slot;
                    side.set(index, ItemStack.EMPTY);
                } else {
                    int taken = (slot.getCount() + 1) / 2;
                    cursor = slot.copyWithCount(taken);
                    side.set(index, slot.copyWithCount(slot.getCount() - taken));
                }
            } else if (button == 0) {
                if (slot.isEmpty()) {
                    side.set(index, cursor);
                    cursor = ItemStack.EMPTY;
                } else if (ItemStack.isSameItemSameComponents(slot, cursor)) {
                    int fitting = Math.min(cursor.getCount(), slot.getMaxStackSize() - slot.getCount());
                    slot.grow(fitting);
                    cursor.shrink(fitting);
                } else {
                    side.set(index, cursor);
                    cursor = slot;
                }
            } else if (slot.isEmpty() || ItemStack.isSameItemSameComponents(slot, cursor)
                    && slot.getCount() < slot.getMaxStackSize()) {
                if (slot.isEmpty()) {
                    side.set(index, cursor.copyWithCount(1));
                } else {
                    slot.grow(1);
                }
                cursor.shrink(1);
            }
            if (cursor.isEmpty()) cursor = ItemStack.EMPTY;
            return true;
        }

        @Override public void noteCursorTakenFrom(int slotId) {
        }

        @Override public Action closing() {
            return new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    closed = true;
                    return ActionStatus.done();
                }

                @Override public String describe() {
                    return "关上替身机器界面";
                }
            };
        }

        @Override public void abandon() {
            closed = true;
        }

        public int carriedByPlayer(ItemStack kind) {
            return player.stream().filter(item -> ItemStack.isSameItem(item, kind))
                    .mapToInt(ItemStack::getCount).sum();
        }
    }

    private static final MenuChannel CHANNEL = new MenuChannel() {
        @Override public boolean stillOpen() {
            return true;
        }

        @Override public boolean cursorCarrying() {
            return false;
        }

        @Override public SlotSnapshot cursor() {
            return SlotSnapshot.empty();
        }

        @Override public boolean click(int slot, int button) {
            return true;
        }

        @Override public boolean quickMove(int slot) {
            return true;
        }

        @Override public boolean selectTradeOffer(int offerIndex) {
            return true;
        }

        @Override public void requestClose() {
        }
    };
}
