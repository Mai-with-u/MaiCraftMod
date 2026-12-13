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

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.menu.MenuChannel;
import org.maiwithu.maicraft.behavior.menu.MenuContent;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.game.interaction.InteractionSender;
import org.maiwithu.maicraft.game.menu.MenuActions;
import org.maiwithu.maicraft.game.picture.CameraPictures;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.game.picture.ClientCameraBooth;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 认不出布局的界面收尾的阶段机：先抓只读快照（接了画面取帧通道再抓截图），抓完照常关上。
 * 用替身摆通道与内容，验证只读纪律——一格都不点——与"先快照再关窗"的先后，以及截图抓不到时照样关上。
 */
class LiveMenuLooksTest {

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
}
