// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.ae2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.game.interaction.InteractionSender;
import org.maiwithu.maicraft.game.menu.MenuActions;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 取货动作的期限分层与走路段停滞：界面还没开成、脚下格子连着 30 秒没挪，提前按「到不了」收场，不等总期限；
 * 脚在挪就不判停滞，总期限（800 刻）到点按「取货超时」如实收场并把原因带给引擎，不再静默按白跑算——
 * 800 刻比拿东西任务层的判卡闸（1200 刻）短，内层的结论先冒出来，任务层只管真兜底；
 * 界面开进取货一轮后站在终端前干活的静止不算停滞，绝不把干活误判成走不到。
 */
class MenuTerminalTakesTimeoutTest {

    @BeforeAll
    static void 引导物品注册表() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** 可摆脚下格子的角色替身：停滞判断读的就是这个格子。 */
    private static final class ScriptedPlayer implements PlayerContext {
        long tick = 1000;
        BlockPos feet = new BlockPos(100, 64, 200);

        void advance() {
            tick++;
        }

        void walkOneCell() {
            feet = feet.offset(1, 0, 0);
        }

        @Override public BlockPos feetCell() {
            return feet;
        }

        @Override public long clientTick() {
            return tick;
        }

        @Override public boolean isCurrent() {
            return true;
        }

        @Override public boolean canInteractThisTick() {
            return true;
        }

        @Override public boolean tryClaimInteraction() {
            return true;
        }

        @Override public PlayerInput input() {
            return null;
        }

        @Override public InteractionSender interactionSender() {
            return null;
        }

        @Override public MenuActions menuActions() {
            return null;
        }
    }

    /** 只有刻号与角色替身的推进现场。 */
    private static final class StallTicks implements TickContext {
        private final ScriptedPlayer player;

        StallTicks(ScriptedPlayer player) {
            this.player = player;
        }

        @Override public long gameTick() {
            return player.tick;
        }

        @Override public PlayerContext player() {
            return player;
        }
    }

    /** 走去终端的路永远没走完的取货动作：界面一直开不成，打开动作每刻只报「还在走」。 */
    private record Rig(Action take, ScriptedPlayer player, StallTicks ticks) {

        static Rig neverOpens() {
            ScriptedPlayer player = new ScriptedPlayer();
            TerminalFlowFakes.Reads reads = new TerminalFlowFakes.Reads();
            Ae2Compat compat = new Ae2Compat(CraftOrderingTest.NO_TERMINALS, reads, new NoGrid());
            TerminalFlowFakes.Access access = new TerminalFlowFakes.Access();
            access.openingStatus = ActionStatus.running();
            MenuTerminalTakes takes = new MenuTerminalTakes(compat, TerminalFlowFakes.services(() -> player),
                    new SeenNetworkStock(), Instant::now);
            TakeSession session = new TakeSession(access, compat, TerminalFlowFakes.services(() -> player),
                    new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 8, "期限验证"));
            Action take = takes.takeForSession(session, false, null, false);
            return new Rig(take, player, new StallTicks(player));
        }

        ActionStatus tick() {
            ActionStatus status = take.tick(ticks);
            player.advance();
            return status;
        }
    }

    @Test
    void 界面没开成而脚下连着三十秒没挪_按到不了提前收场不等总期限() {
        Rig rig = Rig.neverOpens();

        // 前 600 刻还在走（开了、没开成）；满 30 秒停滞的那一刻提前收场，远早于 800 刻的总期限。
        for (int i = 1; i <= 600; i++) {
            ActionStatus status = rig.tick();
            assertInstanceOf(ActionStatus.Running.class, status, "第 " + i + " 刻不该提前收场：" + status);
        }
        ActionStatus.Failed stalled = assertInstanceOf(ActionStatus.Failed.class, rig.tick(),
                "脚下 600 刻没挪就该按到不了收场");
        assertEquals(Problem.Kind.UNREACHABLE, stalled.problem().kind());
        assertTrue(stalled.problem().message().contains("位置停滞"), stalled.problem().message());
        assertTrue(stalled.problem().message().contains("没挪步"), stalled.problem().message());
        assertTrue(stalled.problem().message().contains("100"),
                "收场说明要带着停在哪一格：" + stalled.problem().message());
    }

    @Test
    void 走去终端的路上脚在挪_不判停滞_总期限到点按取货超时收场() {
        Rig rig = Rig.neverOpens();

        // 每刻挪一格：走得再慢也一直在动，停滞判断不熔断；到 800 刻总期限，交回取货自己的超时结论。
        for (int i = 1; i <= 800; i++) {
            rig.player().walkOneCell();
            ActionStatus status = rig.tick();
            assertInstanceOf(ActionStatus.Running.class, status, "脚在挪时第 " + i + " 刻不该收场：" + status);
        }
        ActionStatus.Failed timedOut = assertInstanceOf(ActionStatus.Failed.class, rig.tick(),
                "总期限到了要如实收场，不能静默当白跑");
        assertEquals(Problem.Kind.STUCK, timedOut.problem().kind());
        assertTrue(timedOut.problem().message().contains("取货超时"), timedOut.problem().message());
        assertFalse(timedOut.problem().message().contains("位置停滞"), timedOut.problem().message());
        assertFalse(timedOut.problem().message().contains("没有新进展"),
                "内层结论不该是任务层判卡的笼统话：" + timedOut.problem().message());
    }

    @Test
    void 脚挪过一格就重数停滞刻_没满线不熔断() {
        Rig rig = Rig.neverOpens();

        // 前 600 刻没挪只差一刻满线（满线的时刻在 601），脚挪一格就从头数：601 刻不收场。
        for (int i = 1; i <= 600; i++) {
            assertInstanceOf(ActionStatus.Running.class, rig.tick(), "第 " + i + " 刻不该收场");
        }
        rig.player().walkOneCell();
        assertInstanceOf(ActionStatus.Running.class, rig.tick(),
                "挪过一格后停滞从头数，不该接着上一次的刻数收场");
        // 重新数的这段没满 600 刻就先撞上总期限：收场按取货超时，不是按停滞。
        ActionStatus status = ActionStatus.running();
        for (int i = 602; i <= 850 && status instanceof ActionStatus.Running; i++) {
            status = rig.tick();
        }
        ActionStatus.Failed timedOut = assertInstanceOf(ActionStatus.Failed.class, status);
        assertTrue(timedOut.problem().message().contains("取货超时"), timedOut.problem().message());
        assertFalse(timedOut.problem().message().contains("位置停滞"), timedOut.problem().message());
    }

    @Test
    void 界面开着站在终端前逐笔取_多刻静止不误判成走不到() {
        TerminalFlowFakes.Menu menu = new TerminalFlowFakes.Menu();
        for (int i = 0; i < 16; i++) {
            menu.network.set(i, new ItemStack(Items.IRON_INGOT));
        }
        TerminalFlowFakes.Reads reads = new TerminalFlowFakes.Reads();
        reads.sharePage(menu.raw);
        reads.linked = Optional.of(true);
        reads.stock = List.of(new Ae2TerminalMenu.StockEntry(42, new ItemStack(Items.IRON_INGOT), 16, false));
        TerminalFlowFakes.Access access = new TerminalFlowFakes.Access();
        access.openingStatus = ActionStatus.done();
        access.opened = menu;

        ScriptedPlayer player = new ScriptedPlayer();
        Ae2Compat compat = new Ae2Compat(CraftOrderingTest.NO_TERMINALS, reads, new NoGrid());
        MenuTerminalTakes takes = new MenuTerminalTakes(compat, TerminalFlowFakes.services(() -> player),
                new SeenNetworkStock(), Instant::now);
        // 替身界面发不出模组协议的整组取：一轮一直盘着同一笔，角色站在终端前静止——这是正常干活，不算停滞。
        TakeSession session = new TakeSession(access, compat, TerminalFlowFakes.services(() -> player),
                new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 8, "静止干活验证")) {
            @Override AbstractContainerMenu rawPage(PlayerContext playerContext) {
                return menu.raw;
            }
        };
        Action take = takes.takeForSession(session, false, null, false);
        StallTicks ticks = new StallTicks(player);

        for (int i = 1; i <= 800; i++) {
            ActionStatus status = take.tick(ticks);
            assertInstanceOf(ActionStatus.Running.class, status,
                    "界面开着站在终端前干活的静止不是停滞，第 " + i + " 刻不该按走不到收场：" + status);
            player.advance();
        }
        // 总期限到了照常收场：超时结论里没有「走不到」的话。
        ActionStatus status = ActionStatus.running();
        for (int i = 801; i <= 850 && status instanceof ActionStatus.Running; i++) {
            status = take.tick(ticks);
            player.advance();
        }
        ActionStatus.Failed timedOut = assertInstanceOf(ActionStatus.Failed.class, status);
        assertTrue(timedOut.problem().message().contains("取货超时"), timedOut.problem().message());
        assertFalse(timedOut.problem().message().contains("位置停滞"), timedOut.problem().message());
    }
}
