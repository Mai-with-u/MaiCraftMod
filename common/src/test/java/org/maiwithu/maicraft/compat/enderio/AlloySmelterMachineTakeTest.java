// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.enderio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.menu.take.MachineMenuTestDoubles;
import org.maiwithu.maicraft.behavior.menu.take.MachineSlotTake;
import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.menu.OpenedMenu;
import org.maiwithu.maicraft.game.interaction.FakePlayerContext;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 合金炉的按格点名取物：从输入格卡着的料、电容格里的电容、输出格压着的产物左键拿回背包，
 * 拿够就停；界面上没有按 NOT_FOUND 收场、背包放不下不硬点；机器侧绝不整堆快速移动。
 */
class AlloySmelterMachineTakeTest {

    @BeforeAll
    static void 引导物品注册表() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** 替身合金炉界面：机器那一侧五格（0 电容、1～3 输入、4 输出），用共享替身按格子数配出来。 */
    private static final class FakeAlloyMenu extends MachineMenuTestDoubles.FakeMachineMenu {
        FakeAlloyMenu() {
            super(5, AlloySmelterLayout.ALLOY_SMELTER_MENU);
        }
    }

    /** 只有刻号的推进现场；一刻推一下，点完一笔等结算。 */
    private static ActionStatus drive(Action action, FakeAlloyMenu menu, int maxTicks) {
        Ticks ticks = new Ticks();
        ActionStatus status = ActionStatus.running();
        for (int t = 0; t < maxTicks && status instanceof ActionStatus.Running; t++) {
            ticks.advance();
            status = action.tick(ticks);
        }
        assertTrue(status instanceof ActionStatus.Done || status instanceof ActionStatus.Failed,
                "替身界面里取物该在期限内收场，别挂死");
        assertTrue(menu.closed, "取物收场后关上合金炉界面");
        return status;
    }

    private static MachineSlotTake taking(FakeAlloyMenu menu, String itemId, int count) {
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
        return new MachineSlotTake("EnderIO 合金炉", itemId, count, opening, () -> context);
    }

    private static Problem problemOf(ActionStatus status) {
        return ((ActionStatus.Failed) status).problem();
    }

    @Test
    void 输入格卡着的料取一轮进背包_不点快速移动_关上界面() {
        FakeAlloyMenu menu = new FakeAlloyMenu();
        menu.putInMachine(1, new ItemStack(Items.IRON_INGOT, 5));
        MachineSlotTake take = taking(menu, "minecraft:iron_ingot", 5);
        ActionStatus status = drive(take, menu, 120);
        assertEquals(ActionStatus.done(), status);
        assertEquals(5, take.taken());
        assertTrue(menu.machine.get(1).isEmpty(), "输入格里的料取走了");
        assertEquals(5, menu.carriedByPlayer(new ItemStack(Items.IRON_INGOT)));
        assertEquals(0, menu.quickMoves, "机器槽上绝不整堆快速移动");
        assertTrue(menu.clicks >= 2, "左键拿起加放进背包，至少两下");
    }

    @Test
    void 电容格里的电容也取得出来() {
        FakeAlloyMenu menu = new FakeAlloyMenu();
        menu.putInMachine(0, new ItemStack(Items.REDSTONE));
        MachineSlotTake take = taking(menu, "minecraft:redstone", 1);
        ActionStatus status = drive(take, menu, 60);
        assertEquals(ActionStatus.done(), status);
        assertEquals(1, take.taken());
        assertTrue(menu.machine.get(0).isEmpty(), "电容格里的东西取走了");
        assertEquals(0, menu.quickMoves);
    }

    @Test
    void 要十件只拿十件_够数就停_余下的留在输出格() {
        FakeAlloyMenu menu = new FakeAlloyMenu();
        menu.putInMachine(4, new ItemStack(Items.IRON_INGOT, 64));
        MachineSlotTake take = taking(menu, "minecraft:iron_ingot", 10);
        ActionStatus status = drive(take, menu, 120);
        assertEquals(ActionStatus.done(), status);
        assertEquals(10, take.taken());
        assertEquals(54, menu.machine.get(4).getCount(), "只要 10 件，余下的留在输出格");
        assertEquals(10, menu.carriedByPlayer(new ItemStack(Items.IRON_INGOT)));
        assertEquals(0, menu.quickMoves);
    }

    @Test
    void 界面里没有要取的东西_按没有收场_不硬点别的() {
        FakeAlloyMenu menu = new FakeAlloyMenu();
        menu.putInMachine(4, new ItemStack(Items.GOLD_INGOT));
        MachineSlotTake take = taking(menu, "minecraft:iron_ingot", 1);
        ActionStatus status = drive(take, menu, 60);
        assertEquals(Problem.Kind.NOT_FOUND, problemOf(status).kind());
        assertEquals(0, take.taken());
        assertEquals(0, menu.clicks, "没有要的东西就一笔都不点");
        assertEquals(1, menu.machine.get(4).getCount(), "金锭留在输出格里不动");
    }

    @Test
    void 背包一格都放不下时宁可不拿_按背包满收场() {
        FakeAlloyMenu menu = new FakeAlloyMenu();
        menu.putInMachine(2, new ItemStack(Items.IRON_INGOT));
        menu.fillBackpackWith(new ItemStack(Items.COBBLESTONE));
        MachineSlotTake take = taking(menu, "minecraft:iron_ingot", 1);
        ActionStatus status = drive(take, menu, 60);
        assertEquals(Problem.Kind.INVENTORY_FULL, problemOf(status).kind());
        assertEquals(0, take.taken());
        assertEquals(0, menu.clicks, "放不下就不硬点");
        assertEquals(1, menu.machine.get(2).getCount(), "料留在输入格里");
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
