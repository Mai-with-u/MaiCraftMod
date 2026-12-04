// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.sources;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import net.minecraft.world.item.ItemStack;

import org.maiwithu.maicraft.behavior.inventory.containers.KnownContainer;
import org.maiwithu.maicraft.behavior.menu.MenuChannel;
import org.maiwithu.maicraft.behavior.menu.MenuContent;
import org.maiwithu.maicraft.behavior.menu.MenuSlots;
import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.menu.OpenedMenu;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.StarvingFoodReport;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/** 开箱取货测试（MenuContainerTakesTest）的替身箱子、打开动作与推刻工具都从这里拿。 */
final class MenuContainerTakesTestDoubles {

    /** 替身箱子：容器侧 27 格（槽位号 0–26），角色侧 36 格（27–62）；可以让前几下快速移动"本刻发不出去"。 */
    static final class FakeBox implements OpenedMenu {
        final List<ItemStack> box = new ArrayList<>();
        final List<ItemStack> player = new ArrayList<>();
        /** 光标上拿着的东西；普通点击拿起、放下的都在这里周转。 */
        private ItemStack cursor = ItemStack.EMPTY;
        int notReadyMoves;
        /** 点得出去但东西原地不动的那种：真实游戏里背包塞满、服务端收下点击却搬不动就是这样。 */
        int jamMoves;
        int sentMoves;
        boolean closed;

        FakeBox() {
            for (int i = 0; i < 27; i++) box.add(ItemStack.EMPTY);
            for (int i = 0; i < 36; i++) player.add(ItemStack.EMPTY);
        }

        @Override public Optional<MenuContent.Reading> reading() {
            if (closed) return Optional.empty();
            List<Integer> boxIds = new ArrayList<>();
            List<SlotSnapshot> boxSnapshots = new ArrayList<>();
            for (int i = 0; i < box.size(); i++) {
                boxIds.add(i);
                boxSnapshots.add(snapshot(box.get(i)));
            }
            List<Integer> playerIds = new ArrayList<>();
            List<Integer> playerIndices = new ArrayList<>();
            List<SlotSnapshot> playerSnapshots = new ArrayList<>();
            for (int i = 0; i < player.size(); i++) {
                // 背包格号按原版顺序：主背包 9-35 在前、快捷栏 0-8 在后，与槽位号一一对应。
                playerIds.add(27 + i);
                playerIndices.add(i < 27 ? 9 + i : i - 27);
                playerSnapshots.add(snapshot(player.get(i)));
            }
            return Optional.of(new MenuContent.Reading(CHANNEL, SLOTS, boxIds, playerIds, playerIndices,
                    boxSnapshots, playerSnapshots));
        }

        private static SlotSnapshot snapshot(ItemStack item) {
            return item.isEmpty() ? SlotSnapshot.empty() : SlotSnapshot.of(item);
        }

        @Override public boolean busy() { return false; }
        @Override public boolean cursorEmpty() { return cursor.isEmpty(); }
        @Override public SlotSnapshot cursor() { return cursor.isEmpty() ? SlotSnapshot.empty() : SlotSnapshot.of(cursor); }

        // 快速移动：本刻发不出去就什么都不做；点得出去但塞不下时收下点击、东西不动；
        // 发得出去才把箱子里这一格整堆挪进角色背包的第一个空格。
        @Override public boolean quickMove(int slotId) {
            if (notReadyMoves > 0) {
                notReadyMoves--;
                return false;
            }
            if (jamMoves > 0) {
                jamMoves--;
                return true;
            }
            sentMoves++;
            ItemStack moving = box.get(slotId);
            for (int i = 0; i < player.size(); i++) {
                if (player.get(i).isEmpty()) {
                    player.set(i, moving.copy());
                    box.set(slotId, ItemStack.EMPTY);
                    break;
                }
            }
            return true;
        }

        // 普通点击按原版规矩结算：空光标左键整份拿起、右键拿半堆；拿着东西左键整份放进（同种并堆，
        // 别的交换）、右键放一个，放不进就不动。
        @Override public boolean click(int slotId, int button) {
            List<ItemStack> side = slotId < 27 ? box : player;
            int index = slotId < 27 ? slotId : slotId - 27;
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

        @Override public void noteCursorTakenFrom(int slotId) {}

        @Override public Action closing() {
            return new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    closed = true;
                    return ActionStatus.done();
                }

                @Override public String describe() { return "关上替身箱子"; }
            };
        }

        @Override public void abandon() {
            closed = true;
        }

        int carried(ItemStack kind) {
            return player.stream().filter(item -> ItemStack.isSameItem(item, kind)).mapToInt(ItemStack::getCount).sum();
        }
    }

    /** 一直开不上界面的打开动作：走近箱子的路上或点开还没应答，控制循环每刻都会来问这个动作停不停。 */
    record NeverOpens() implements MenuOpening {
        @Override public Optional<OpenedMenu> opened() { return Optional.empty(); }
        @Override public ActionStatus tick(TickContext context) { return ActionStatus.running(); }
        @Override public String describe() { return "走近箱子"; }
    }

    static final MenuChannel CHANNEL = new MenuChannel() {
        @Override public boolean stillOpen() { return true; }
        @Override public boolean cursorCarrying() { return false; }
        @Override public SlotSnapshot cursor() { return SlotSnapshot.empty(); }
        @Override public boolean click(int slot, int button) { return true; }
        @Override public boolean quickMove(int slot) { return true; }
        @Override public boolean selectTradeOffer(int offerIndex) { return true; }
        @Override public void requestClose() {}
    };

    static final MenuSlots SLOTS = new MenuSlots() {
        @Override public String menuTypeId() { return "minecraft:generic_9x3"; }
        @Override public int slotCount() { return 63; }
        @Override public boolean playerBacked(int slot) { return slot >= 27; }
        // 角色侧 27..62 对应背包格号 9..35（主背包在前、快捷栏在后的原版菜单顺序）。
        @Override public int playerInventoryIndex(int slot) { return slot - 27 + 9; }
    };

    /** 打开替身箱子：一推进就开好。 */
    record OpenAtOnce(FakeBox box) implements MenuOpening {
        @Override public Optional<OpenedMenu> opened() { return Optional.of(box); }
        @Override public ActionStatus tick(TickContext context) { return ActionStatus.done(); }
        @Override public String describe() { return "打开替身箱子"; }
    }

    /** 只有刻号的推进现场：开箱取货在替身里碰不到角色对象。 */
    static final class Ticks implements TickContext {
        private long tick = 1000;

        @Override public long gameTick() { return tick; }

        @Override public PlayerContext player() {
            throw new IllegalStateException("替身开箱不应碰到角色对象");
        }

        void advance() {
            tick++;
        }
    }

    /** 替身通报：已经绑到这只箱子上，面包最多拿 2 个，别的不认；拿到了记下来。 */
    static final class BoundReport implements StarvingFoodReport {
        final List<Taken> taken = new ArrayList<>();

        @Override public boolean open() { return taken.isEmpty(); }
        @Override public int atMost(String itemId) { return "minecraft:bread".equals(itemId) ? 2 : 0; }
        @Override public StarvingFoodReport at(WorldPosition position, String ownerName) { return this; }
        @Override public boolean bound() { return true; }
        @Override public void taken(List<Taken> items) { taken.addAll(items); }
    }

    static ItemRequest request(String itemId, int count) {
        return new ItemRequest(WantedItem.ofItem(itemId), count, "工具准备");
    }

    static KnownContainer boxAt() {
        return new KnownContainer("家门口的箱子", WorldPosition.here(10, 64, 5), "minecraft:chest");
    }

    static Action take(MenuContainerTakes takes, int count) {
        return takes.take(new KnownContainer("补料箱", WorldPosition.here(10, 64, 5), "minecraft:chest"),
                new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), count, "工具准备"),
                Permissions.DEFAULT).orElseThrow();
    }

    /** 推进到动作结束为止：给足刻数，开箱取货几十刻内该收场。 */
    static ActionStatus runToFinish(Action take) {
        return runToFinish(take, new Ticks());
    }

    /** 从给了一半的刻度接着推进到动作结束。 */
    static ActionStatus runToFinish(Action take, Ticks ticks) {
        ActionStatus status = ActionStatus.running();
        for (int i = 0; i < 400 && status instanceof ActionStatus.Running; i++) {
            status = take.tick(ticks);
            ticks.advance();
        }
        return status;
    }
}
