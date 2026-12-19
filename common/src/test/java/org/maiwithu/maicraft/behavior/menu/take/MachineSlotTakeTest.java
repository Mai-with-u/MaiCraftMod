// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.menu.take;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.menu.OpenedMenu;
import org.maiwithu.maicraft.game.interaction.FakePlayerContext;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 机器槽取物（MachineSlotTake）：点开界面把点名的那样东西左键拿进背包、拿够就停、关上界面；
 * 拿了几件按背包那一侧清点；界面上没有、点不中、背包放不下三种失败分开说；
 * 点击序列里绝不出现整堆快速移动（收东西的机器格上快速移动会把东西塞回机器）。
 */
class MachineSlotTakeTest {

    @BeforeAll
    static void 引导物品注册表() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /**
     * 带卡死点击的替身机器界面：jamClicks 是"点得出去但东西原地不动"的那种（服务端收下点击却不搬）。
     * 只有取物失败路径用得到，故在共享替身（MachineMenuTestDoubles.FakeMachineMenu）上套一层，不进共享件。
     */
    private static final class FakeMachineMenu extends MachineMenuTestDoubles.FakeMachineMenu {
        int jamClicks;

        FakeMachineMenu() {
            super(2, "test:machine");
        }

        @Override public boolean click(int slotId, int button) {
            if (jamClicks > 0) {
                jamClicks--;
                clicks++;
                return true;
            }
            return super.click(slotId, button);
        }
    }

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

    private static MachineSlotTake taking(FakeMachineMenu menu, String itemId, int count) {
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
        return new MachineSlotTake("热能发电机", itemId, count, opening, () -> context);
    }

    private static Problem problemOf(ActionStatus status) {
        return ((ActionStatus.Failed) status).problem();
    }

    @Test
    void 燃料格里的空桶取一轮进背包_不点快速移动_关上界面() {
        FakeMachineMenu menu = new FakeMachineMenu();
        menu.putInMachine(0, new ItemStack(Items.BUCKET));
        MachineSlotTake take = taking(menu, "minecraft:bucket", 1);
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
        MachineSlotTake take = taking(menu, "minecraft:iron_ingot", 10);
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
        MachineSlotTake take = taking(menu, "minecraft:iron_ingot", 64);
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
        MachineSlotTake take = taking(menu, "minecraft:bucket", 1);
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
        MachineSlotTake take = taking(menu, "minecraft:bucket", 1);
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
        MachineSlotTake take = taking(menu, "minecraft:bucket", 1);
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
