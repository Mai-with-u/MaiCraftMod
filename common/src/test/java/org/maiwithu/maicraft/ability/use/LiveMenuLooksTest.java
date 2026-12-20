// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.use;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.menu.MenuChannel;
import org.maiwithu.maicraft.behavior.menu.MenuContent;
import org.maiwithu.maicraft.behavior.menu.MenuSlots;
import org.maiwithu.maicraft.behavior.menu.OpenedMenu;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.game.interaction.InteractionSender;
import org.maiwithu.maicraft.game.menu.MenuActions;
import org.maiwithu.maicraft.game.picture.CameraPictures;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.game.picture.ClientCameraBooth;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 认不出布局的界面收尾的阶段机：先抓只读快照（接了画面取帧通道再抓截图），抓完照常关上。
 * 用替身摆通道与内容，验证只读纪律——一格都不点——与"先快照再关窗"的先后，以及截图抓不到时照样关上。
 */
class LiveMenuLooksTest {

    @BeforeAll
    static void 引导注册表() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** 界面通道替身：点击与关窗请求都记进共享先后表，关窗请求发出后界面就算没了。 */
    private static final class FakeChannel implements MenuChannel {
        final List<String> trace;
        int clicks;
        int quickMoves;
        boolean open = true;

        FakeChannel(List<String> trace) { this.trace = trace; }

        @Override public boolean stillOpen() { return open; }
        @Override public boolean cursorCarrying() { return false; }
        @Override public SlotSnapshot cursor() { return SlotSnapshot.empty(); }
        @Override public boolean click(int slot, int button) { clicks++; return true; }
        @Override public boolean quickMove(int slot) { quickMoves++; return true; }
        @Override public boolean selectTradeOffer(int offerIndex) { return true; }
        @Override public void requestClose() {
            trace.add("closeRequested");
            open = false;
        }
    }

    /** 界面内容替身：认不出布局；快照按给的脚本逐次给（模拟槽位同步分刻到达），null 表示这一读还没同步完。 */
    private static final class FakeContent implements MenuContent {
        private final List<MenuContent.UnrecognizedMenuSnapshot> reads;
        private final List<String> trace;

        FakeContent(List<String> trace, MenuContent.UnrecognizedMenuSnapshot... reads) {
            this.trace = trace;
            this.reads = new ArrayList<>(Arrays.asList(reads));
        }

        @Override public Optional<Reading> current() { return Optional.empty(); }

        @Override public boolean unrecognizedLayout() { return true; }

        @Override public Optional<UnrecognizedMenuSnapshot> unrecognizedSnapshot() {
            MenuContent.UnrecognizedMenuSnapshot read = reads.isEmpty() ? null : reads.remove(0);
            if (read != null) trace.add("snapshot");
            return Optional.ofNullable(read);
        }
    }

    private static final TickContext TICK = new TickContext() {
        @Override public long gameTick() { return 100; }

        @Override public PlayerContext player() {
            // 关窗走界面会话时读这一刻的刻号；替身给个定值。
            return new PlayerContext() {
                @Override public PlayerInput input() { return null; }
                @Override public InteractionSender interactionSender() { return null; }
                @Override public MenuActions menuActions() { return null; }
                @Override public boolean isCurrent() { return true; }
                @Override public boolean canInteractThisTick() { return false; }
                @Override public boolean tryClaimInteraction() { return false; }
                @Override public long gameTick() { return 100; }
            };
        }
    };

    /** 推到做完为止（最多 200 刻），返回推过的刻数。 */
    private static int runUntilDone(UseApi.MenuLook look) {
        for (int ticks = 0; ticks < 200; ticks++) {
            if (look.tick(TICK) instanceof ActionStatus.Done) return ticks;
        }
        throw new AssertionError("200 刻还没做完");
    }

    private static MenuContent.UnrecognizedMenuSnapshot merchantSnapshot() {
        Map<String, Integer> items = new LinkedHashMap<>();
        items.put("minecraft:emerald", 1);
        return new MenuContent.UnrecognizedMenuSnapshot("minecraft:merchant", items);
    }

    @Test
    void 认不出布局的界面_先抓快照再关窗_一格都不点() {
        List<String> trace = new ArrayList<>();
        FakeChannel channel = new FakeChannel(trace);
        // 第一读还没同步完（没快照），第二读同步到了：菜单类型加清单。
        FakeContent content = new FakeContent(trace, null, merchantSnapshot());
        LiveMenuLooks.Look look = new LiveMenuLooks.Look(channel, content, null, null, 0, null, null);

        runUntilDone(look);

        // 只读纪律：整趟没有点过任何一格。
        assertEquals(0, channel.clicks, "认不出的界面一格都不点");
        assertEquals(0, channel.quickMoves, "认不出的界面一格都不点");
        // 先快照再关窗：快照抓到了才发的关窗请求。
        assertEquals(List.of("snapshot", "closeRequested"), trace, trace.toString());
        assertEquals(Optional.of(merchantSnapshot()), look.unrecognizedSnapshot());
        assertEquals(Optional.empty(), look.unrecognizedSnapshotImage(), "没接取帧通道：没有截图");
    }

    @Test
    void 接了取帧通道但帧等不到_跳过截图照常关窗() {
        List<String> trace = new ArrayList<>();
        FakeChannel channel = new FakeChannel(trace);
        FakeContent content = new FakeContent(trace, merchantSnapshot());
        // 接上了真实的取帧通道，但离线测试里渲染线程不会出帧：等过一个耐心期限后跳过截图，不挡关窗。
        LiveMenuLooks.Look look = new LiveMenuLooks.Look(channel, content, null, null, 0,
                new ClientCameraBooth(new CameraPictures()), null);

        int ticks = runUntilDone(look);

        assertEquals(0, channel.clicks);
        assertEquals(List.of("snapshot", "closeRequested"), trace, trace.toString());
        assertEquals(Optional.of(merchantSnapshot()), look.unrecognizedSnapshot(), "清单先抓到了");
        assertEquals(Optional.empty(), look.unrecognizedSnapshotImage(), "帧等不到就不冒充拍到了");
        // 快照 + 等帧超时：比只抓清单的趟多等了一阵，但仍是有限耐心。
        assertTrue(ticks <= LiveMenuLooks.SYNC_WAIT_TICKS
                        + LiveMenuLooks.Look.SNAPSHOT_FRAME_MAX_TICKS + 5,
                "截图抓不到不挡关窗，整趟仍是有限刻数");
    }

    @Test
    void 取帧通道没接通时抓完清单直接关窗() {
        List<String> trace = new ArrayList<>();
        FakeChannel channel = new FakeChannel(trace);
        FakeContent content = new FakeContent(trace, merchantSnapshot());
        // 机位在但没有取帧口（纯服务端、离线清单）：available 为假，跳过截图。
        LiveMenuLooks.Look look = new LiveMenuLooks.Look(channel, content, null, null, 0,
                new ClientCameraBooth(null), null);

        runUntilDone(look);

        assertEquals(0, channel.clicks);
        assertEquals(List.of("snapshot", "closeRequested"), trace, trace.toString());
        assertEquals(Optional.empty(), look.unrecognizedSnapshotImage());
    }

    @Test
    void 同步一直没到_不把没同步的槽位当成清单_照常关窗() {
        List<String> trace = new ArrayList<>();
        FakeChannel channel = new FakeChannel(trace);
        // 每一读都没同步完：等过一个期限就收，不冒充清单。
        FakeContent content = new FakeContent(trace, (MenuContent.UnrecognizedMenuSnapshot) null);
        LiveMenuLooks.Look look = new LiveMenuLooks.Look(channel, content, null, null, 0, null, null);

        int ticks = runUntilDone(look);

        assertEquals(Optional.empty(), look.unrecognizedSnapshot(), "没同步完就没有清单");
        assertEquals(List.of("closeRequested"), trace, "没抓到过快照，照样关上");
        assertTrue(ticks > LiveMenuLooks.SYNC_WAIT_TICKS, "等过同步期限才收");
    }

    /** 布局判断输入替身：菜单类型与槽位总数按测试给，playerBacked 那一侧只有一个格。 */
    private static final class FakeMenuSlots implements MenuSlots {
        private final String menuTypeId;
        private final int slotCount;
        private final int playerSlot;

        FakeMenuSlots(String menuTypeId, int slotCount, int playerSlot) {
            this.menuTypeId = menuTypeId;
            this.slotCount = slotCount;
            this.playerSlot = playerSlot;
        }

        @Override public String menuTypeId() { return menuTypeId; }
        @Override public int slotCount() { return slotCount; }
        @Override public boolean playerBacked(int slot) { return slot == playerSlot; }
        @Override public int playerInventoryIndex(int slot) { return 0; }
    }

    /** 已打开界面的操作替身：快速移动请求记数并翻动共享标记，内容替身据此切到搬完之后的读数。 */
    private static final class FakeOpenedMenu implements OpenedMenu {
        final boolean[] moved;
        int quickMoves;

        FakeOpenedMenu(boolean[] moved) { this.moved = moved; }

        @Override public Optional<MenuContent.Reading> reading() { return Optional.empty(); }
        @Override public boolean busy() { return false; }
        @Override public boolean cursorEmpty() { return true; }
        @Override public SlotSnapshot cursor() { return SlotSnapshot.empty(); }
        @Override public boolean quickMove(int slotId) {
            quickMoves++;
            moved[0] = true;
            return true;
        }
        @Override public boolean click(int slotId, int button) { return true; }
        @Override public void noteCursorTakenFrom(int slotId) { }
        @Override public Action closing() { return new Action() {
            @Override public ActionStatus tick(TickContext context) { return ActionStatus.done(); }
            @Override public String describe() { return "关界面替身"; }
        }; }
        @Override public void abandon() { }
    }

    /** 已支持布局的内容替身：固定菜单类型与容器侧空槽，动手前后各给一份读数（搬完之后角色侧换成搬后件数）。 */
    private static final class FakeSupportedContent implements MenuContent {
        private final String menuTypeId;
        private final int containerSlotCount;
        private final SlotSnapshot playerStack;
        private final SlotSnapshot playerStackAfter;
        private final boolean[] moved;

        FakeSupportedContent(String menuTypeId, int containerSlotCount, SlotSnapshot playerStack,
                SlotSnapshot playerStackAfter, boolean[] moved) {
            this.menuTypeId = menuTypeId;
            this.containerSlotCount = containerSlotCount;
            this.playerStack = playerStack;
            this.playerStackAfter = playerStackAfter;
            this.moved = moved;
        }

        private MenuContent.Reading reading(SlotSnapshot playerSnapshot) {
            List<Integer> containerSlots = new ArrayList<>();
            List<SlotSnapshot> containerSnapshots = new ArrayList<>();
            for (int slot = 0; slot < containerSlotCount; slot++) {
                containerSlots.add(slot);
                containerSnapshots.add(SlotSnapshot.empty());
            }
            List<Integer> playerSlots = List.of(containerSlotCount);
            return new MenuContent.Reading(new FakeChannel(new ArrayList<>()),
                    new FakeMenuSlots(menuTypeId, containerSlotCount + 1, containerSlotCount),
                    containerSlots, playerSlots, List.of(0),
                    containerSnapshots, List.of(playerSnapshot));
        }

        @Override public Optional<Reading> current() {
            return Optional.of(reading(moved[0] ? playerStackAfter : playerStack));
        }
    }

    @Test
    void 原版漏斗界面_不把手上物品快速移动进漏斗() {
        // 点开的界面是原版漏斗（普通储物族）时，就算传了要放入的物品也一格不动：
        // 顺手放入只给已支持模组界面，绝不把整份物品塞进漏斗这类普通容器。
        List<String> trace = new ArrayList<>();
        FakeChannel channel = new FakeChannel(trace);
        boolean[] moved = {false};
        FakeOpenedMenu openedMenu = new FakeOpenedMenu(moved);
        FakeSupportedContent content = new FakeSupportedContent("minecraft:hopper", 5,
                SlotSnapshot.of(new ItemStack(Items.COAL, 20)), SlotSnapshot.empty(), moved);
        LiveMenuLooks.Look look = new LiveMenuLooks.Look(channel, content, openedMenu,
                "minecraft:coal", 0, null, null);

        runUntilDone(look);

        assertEquals(0, openedMenu.quickMoves, "漏斗界面不触发任何快速移动");
        assertEquals(UseApi.MenuLook.Insertion.NONE, look.insertion(), "没有尝试放入");
        assertEquals(List.of("closeRequested"), trace, "列完内容照常关窗");
    }

    @Test
    void 模组界面整叠快速移动_记账按实际搬过去的件数() {
        // 手上整叠 20 块煤对机器界面的空燃料格快速移动，整份都过去了：交给任务的件数是 20，不是把一次移动记成一件。
        List<String> trace = new ArrayList<>();
        FakeChannel channel = new FakeChannel(trace);
        boolean[] moved = {false};
        FakeOpenedMenu openedMenu = new FakeOpenedMenu(moved);
        FakeSupportedContent content = new FakeSupportedContent("mekanismgenerators:heat_generator", 2,
                SlotSnapshot.of(new ItemStack(Items.COAL, 20)), SlotSnapshot.empty(), moved);
        LiveMenuLooks.Look look = new LiveMenuLooks.Look(channel, content, openedMenu,
                "minecraft:coal", 0, null, null);

        runUntilDone(look);

        assertEquals(1, openedMenu.quickMoves, "发出了一次快速移动");
        assertEquals(UseApi.MenuLook.Insertion.INSERTED, look.insertion());
        assertEquals(20, look.insertedCount(), "件数按背包减少量记：整叠 20 块都搬过去了");
        assertEquals(List.of("closeRequested"), trace, "放完照常关窗");
    }
}
