// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.mekanism;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.menu.MenuChannel;
import org.maiwithu.maicraft.behavior.menu.MenuContent;
import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.menu.MenuSlots;
import org.maiwithu.maicraft.behavior.menu.OpenedMenu;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.game.interaction.FakePlayerContext;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 机器槽取物：点开界面把点名的那样东西左键拿进背包、拿够就停、关上界面；
 * 拿了几件按背包那一侧清点；界面上没有、点不中、背包放不下三种失败分开说；
 * 点击序列里绝不出现整堆快速移动（收东西的机器格上快速移动会把东西塞回机器）。
 */
class MekanismMachineTakeTest {

    @BeforeAll
    static void 引导物品注册表() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /**
     * 替身机器界面：机器那一侧两格（槽位号 0 燃料格、1 输出格），角色侧 36 格（2–37）。
     * 普通点击按原版规矩结算；jamClicks 是"点得出去但东西原地不动"的那种（服务端收下点击却不搬）；
     * 记下每一笔快速移动与普通点击，核对取法。
     */
    private static final class FakeMachineMenu implements OpenedMenu {
        static final int MACHINE_SLOTS = 2;
        static final int PLAYER_SLOTS = 36;

        final List<ItemStack> machine = new ArrayList<>();
        final List<ItemStack> player = new ArrayList<>();
        private ItemStack cursor = ItemStack.EMPTY;
        int jamClicks;
        int quickMoves;
        int clicks;
        boolean closed;

        FakeMachineMenu() {
            for (int i = 0; i < MACHINE_SLOTS; i++) machine.add(ItemStack.EMPTY);
            for (int i = 0; i < PLAYER_SLOTS; i++) player.add(ItemStack.EMPTY);
        }

        void putInMachine(int slot, ItemStack stack) {
            machine.set(slot, stack);
        }

        void fillBackpackWith(ItemStack stack) {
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
                playerIds.add(MACHINE_SLOTS + i);
                playerIndices.add(i);
                playerSnapshots.add(snapshot(player.get(i)));
            }
            return Optional.of(new MenuContent.Reading(CHANNEL, SLOTS, machineIds, playerIds, playerIndices,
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
            if (jamClicks > 0) {
                jamClicks--;
                return true;
            }
            List<ItemStack> side = slotId < MACHINE_SLOTS ? machine : player;
            int index = slotId < MACHINE_SLOTS ? slotId : slotId - MACHINE_SLOTS;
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

        int carriedByPlayer(ItemStack kind) {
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

    private static final MenuSlots SLOTS = new MenuSlots() {
        @Override public String menuTypeId() {
            return "mekanismgenerators:heat_generator";
        }

        @Override public int slotCount() {
            return FakeMachineMenu.MACHINE_SLOTS + FakeMachineMenu.PLAYER_SLOTS;
        }

        @Override public boolean playerBacked(int slot) {
            return slot >= FakeMachineMenu.MACHINE_SLOTS;
        }

        @Override public int playerInventoryIndex(int slot) {
            return slot - FakeMachineMenu.MACHINE_SLOTS;
        }
    };

    /** 只有刻号的推进现场；一刻推一下，点完一笔等结算。 */
    private static ActionStatus drive(Action action, FakeMachineMenu menu, int maxTicks) {
        Ticks ticks = new Ticks();
        ActionStatus status = ActionStatus.running();
        for (int t = 0; t < maxTicks && status instanceof ActionStatus.Running; t++) {
            ticks.advance();
            status = action.tick(ticks);
        }
        assertTrue(status instanceof ActionStatus.Done || status instanceof ActionStatus.Failed,
                "替身界面里取物该在期限内收场，别挂死");
        assertTrue(menu.closed, "取物收场后关上机器界面");
        return status;
    }

    private static MekanismMachineTake taking(FakeMachineMenu menu, String itemId, int count) {
        FakePlayerContext context = new FakePlayerContext(null);
        MenuOpening opening = new MenuOpening() {
            @Override public Optional<OpenedMenu> opened() {
                return Optional.of(menu);
            }

            @Override public ActionStatus tick(TickContext tick) {
                return ActionStatus.done();
            }

            @Override public String describe() {
                return "假开窗";
            }
        };
        return new MekanismMachineTake("热能发电机", itemId, count, opening, () -> context);
    }

    private static Problem problemOf(ActionStatus status) {
        return ((ActionStatus.Failed) status).problem();
    }

    @Test
    void 燃料格里的空桶取一轮进背包_不点快速移动_关上界面() {
        FakeMachineMenu menu = new FakeMachineMenu();
        menu.putInMachine(0, new ItemStack(Items.BUCKET));
        MekanismMachineTake take = taking(menu, "minecraft:bucket", 1);
        ActionStatus status = drive(take, menu, 60);
        assertEquals(ActionStatus.done(), status);
        assertEquals(1, take.taken());
        assertEquals(1, take.seen());
        assertTrue(menu.machine.get(0).isEmpty(), "燃料格里的空桶取走了");
        assertEquals(1, menu.carriedByPlayer(new ItemStack(Items.BUCKET)));
        assertEquals(0, menu.quickMoves, "机器槽上绝不整堆快速移动：快速移动的去向是机器内部，会把东西塞回去");
        assertTrue(menu.clicks >= 2, "左键拿起加放进背包，至少两下");
    }

    @Test
    void 要十件只拿十件_够数就停_余下的留在机器里() {
        FakeMachineMenu menu = new FakeMachineMenu();
        menu.putInMachine(1, new ItemStack(Items.IRON_INGOT, 64));
        MekanismMachineTake take = taking(menu, "minecraft:iron_ingot", 10);
        ActionStatus status = drive(take, menu, 120);
        assertEquals(ActionStatus.done(), status);
        assertEquals(10, take.taken());
        assertEquals(54, menu.machine.get(1).getCount(), "只要 10 件，余下的留在输出格");
        assertEquals(10, menu.carriedByPlayer(new ItemStack(Items.IRON_INGOT)));
        assertEquals(0, menu.quickMoves);
    }

    @Test
    void 机器里现成的不够时拿光现有的_写明差几件() {
        FakeMachineMenu menu = new FakeMachineMenu();
        menu.putInMachine(1, new ItemStack(Items.IRON_INGOT, 3));
        MekanismMachineTake take = taking(menu, "minecraft:iron_ingot", 64);
        ActionStatus status = drive(take, menu, 120);
        assertEquals(ActionStatus.done(), status);
        assertEquals(3, take.taken());
        assertTrue(take.notes().stream().anyMatch(note -> note.contains("只有 3 件")),
                "没拿够要写明：" + take.notes());
        assertEquals(0, menu.quickMoves);
    }

    @Test
    void 界面里没有要取的东西_按没有收场_不硬点别的() {
        FakeMachineMenu menu = new FakeMachineMenu();
        menu.putInMachine(0, new ItemStack(Items.LAVA_BUCKET));
        MekanismMachineTake take = taking(menu, "minecraft:bucket", 1);
        ActionStatus status = drive(take, menu, 60);
        assertEquals(Problem.Kind.NOT_FOUND, problemOf(status).kind());
        assertEquals(0, take.taken());
        assertEquals(0, menu.clicks, "没有要的东西就一笔都不点");
        assertEquals(1, menu.machine.get(0).getCount(), "岩浆桶留在燃料格里不动");
    }

    @Test
    void 格子摆着但点出去纹丝不动_与没有分开说() {
        FakeMachineMenu menu = new FakeMachineMenu();
        menu.putInMachine(0, new ItemStack(Items.BUCKET));
        menu.jamClicks = 20;
        MekanismMachineTake take = taking(menu, "minecraft:bucket", 1);
        ActionStatus status = drive(take, menu, 120);
        assertEquals(Problem.Kind.NOT_POSSIBLE_HERE, problemOf(status).kind());
        assertEquals(0, take.taken());
        assertTrue(take.notes().stream().anyMatch(note -> note.contains("没能确认")),
                "点不中的交代在 notes 里：" + take.notes());
        assertTrue(menu.clicks > 0, "点出去了，只是没能搬动");
        assertEquals(1, menu.machine.get(0).getCount(), "空桶还在燃料格里");
    }

    @Test
    void 背包一格都放不下时宁可不拿_按背包满收场() {
        FakeMachineMenu menu = new FakeMachineMenu();
        menu.putInMachine(0, new ItemStack(Items.BUCKET));
        menu.fillBackpackWith(new ItemStack(Items.COBBLESTONE));
        MekanismMachineTake take = taking(menu, "minecraft:bucket", 1);
        ActionStatus status = drive(take, menu, 60);
        assertEquals(Problem.Kind.INVENTORY_FULL, problemOf(status).kind());
        assertEquals(0, take.taken());
        assertEquals(0, menu.clicks, "放不下就不硬点");
        assertEquals(1, menu.machine.get(0).getCount(), "空桶留在燃料格里");
    }

    private static final class Ticks implements TickContext {
        private long tick = 1000;

        @Override public long gameTick() {
            return tick;
        }

        @Override public PlayerContext player() {
            throw new IllegalStateException("替身取物不应碰到角色对象");
        }

        void advance() {
            tick++;
        }
    }
}
