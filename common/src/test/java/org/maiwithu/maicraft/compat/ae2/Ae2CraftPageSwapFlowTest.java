// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.ae2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import net.minecraft.SharedConstants;
import net.minecraft.world.level.Level;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.menu.MenuChannel;
import org.maiwithu.maicraft.behavior.menu.MenuContent;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayout;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayouts;
import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.menu.MenuSlots;
import org.maiwithu.maicraft.behavior.menu.OpenedMenu;
import org.maiwithu.maicraft.behavior.menu.PageSwaps;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.compat.CompatModule;
import org.maiwithu.maicraft.compat.CompatRegistry;
import org.maiwithu.maicraft.game.menu.MenuConfirmation;
import org.maiwithu.maicraft.game.menu.PendingMenuAction;
import org.maiwithu.maicraft.game.menu.TestPendingMenuActions;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * AE2 自动合成全终端换窗端到端回归测试：
 * 1. 验证 Ae2TerminalLayout 识别 ae2:craftamount 与 ae2:craftconfirm 下单页；
 * 2. 完整模拟 终端 -> 放行换窗切入 ae2:craftamount（含换页同步空窗刻）-> 确认数量 -> ae2:craftconfirm -> 开工重开终端；
 * 3. 验证缺料停在确认页时正确关窗并报 NEED_ITEM，不把下单页留在屏幕上；
 * 4. 验证下单或取货中途界面意外关掉时返回 STUCK 失败，绝不静默返回 done()。
 */
class Ae2CraftPageSwapFlowTest {

    @BeforeAll
    static void 引导物品注册表() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void 终端布局证明覆盖全部终端与两页无玩家槽下单菜单_未证明界面仍被拒() {
        MenuLayouts layouts = wrappedAe2Layouts();
        // ae2wtlib 的无线合成终端是它自己注册的界面 ID，与 AE2 原生无线合成终端同布局（36 格背包、存货不在格子）。
        for (String id : List.of("ae2:item_terminal", "ae2:craftingterm", "ae2:patternterm",
                "ae2:wirelessterm", "ae2:wirelesscraftingterm", "ae2wtlib:wireless_crafting_terminal")) {
            MenuLayout.Layout classified = layouts.classify(terminalSlotsOf(id));
            MenuLayout.Supported supported = assertInstanceOf(MenuLayout.Supported.class, classified,
                    id + " 必须被布局证明识别");
            assertTrue(supported.containerSlots().isEmpty(), id + " 不应把任何非玩家槽当成可取货容器格");
            assertEquals(36, supported.playerSlots().size(), id + " 应保留全部 36 个玩家背包格");
        }
        // 真实 AE2 槽位形状：ae2:craftamount 为 1 个不可交互展示槽 + 0 玩家槽，ae2:craftconfirm 为 0 槽位 + 0 玩家槽。
        MenuLayout.Supported amountLayout = assertInstanceOf(MenuLayout.Supported.class,
                layouts.classify(slotlessSlotsOf("ae2:craftamount", 1)),
                "ae2:craftamount（1 非玩家槽/0 玩家槽）必须被布局证明识别，避免实机切页死锁");
        assertTrue(amountLayout.playerSlots().isEmpty());
        assertTrue(amountLayout.containerSlots().isEmpty());

        MenuLayout.Supported confirmLayout = assertInstanceOf(MenuLayout.Supported.class,
                layouts.classify(slotlessSlotsOf("ae2:craftconfirm", 0)),
                "ae2:craftconfirm（0 槽/0 玩家槽）必须被布局证明识别，避免确认页收场关窗死锁");
        assertTrue(confirmLayout.playerSlots().isEmpty());
        assertTrue(confirmLayout.containerSlots().isEmpty());

        // 未证明的 0 玩家槽模组界面仍必须被拒绝，绝不放宽 36 格硬约束。
        assertInstanceOf(MenuLayout.Unsupported.class,
                layouts.classify(slotlessSlotsOf("somemod:popup", 0)),
                "未证明的无玩家槽模组界面必须保持 Unsupported");
    }

    @Test
    void 终端下单切数量页再切确认页再开工重开_换页同步空窗不被截断() {
        ScriptedPages pages = new ScriptedPages();
        pages.autoStartAfterConfirmTicks = 2;
        SwappingMenu menu = new SwappingMenu(pages);
        TerminalFlowFakes.Access access = new TerminalFlowFakes.Access();
        access.openingStatus = ActionStatus.done();
        access.opened = menu;

        TerminalFlowFakes.StubPlayer player = new TerminalFlowFakes.StubPlayer();
        TerminalFlowFakes.Ticks ticks = new TerminalFlowFakes.Ticks(player);
        Ae2Compat compat = new Ae2Compat(CraftOrderingTest.NO_TERMINALS, pages, new NoGrid());
        var services = TerminalFlowFakes.services(() -> player);
        MenuTerminalTakes takes = new MenuTerminalTakes(compat, services, new SeenNetworkStock(), Instant::now);

        TakeSession session = new TakeSession(access, compat, services,
                new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 4, "自动合成验证")) {
            @Override AbstractContainerMenu rawPage(PlayerContext ignored) {
                return pages.current;
            }
        };
        Action action = takes.takeForSession(session, false, null, true);

        // 驱动整条链路：开终端 -> 等存货稳 -> 点下单（允许换窗）-> 切 craftamount（含 2 刻同步空窗）
        // -> 填数量确认（允许换窗）-> 切 craftconfirm（含 2 刻同步空窗）-> 开工退回终端 -> 触发重开等待成品。
        boolean reopenedOnce = false;
        for (int i = 0; i < 80; i++) {
            ActionStatus status = action.tick(ticks);
            ticks.advance();
            if (pages.reopenObserved && !reopenedOnce) {
                reopenedOnce = true;
                // 开工重开后，准备新菜单并让后续模拟停止在等待阶段以验证确实进入重开与等成品。
                break;
            }
            assertInstanceOf(ActionStatus.Running.class, status, "下单换窗途中绝不应提前返回完成或失败：" + status);
        }

        assertEquals(List.of(42L), pages.craftRequests, "在终端里只点一次合成");
        assertEquals(List.of(4), pages.confirmedAmounts, "在填数量页确认下单 4 件");
        assertEquals(List.of(true, true), menu.allowContainerChangeFlags,
                "点合成与确认数量两次模组协议操作都必须显式放行预期换窗");
        assertTrue(reopenedOnce, "开工退回终端后应触发重开终端等成品，而非被 menuGone 截断");
    }

    @Test
    void 确认页报缺料时关闭确认页并返回NEED_ITEM_绝不留窗() {
        ScriptedPages pages = new ScriptedPages();
        pages.autoStartAfterConfirmTicks = -1;
        pages.confirmPlan = new Ae2TerminalMenu.CraftPlanPage(true, List.of("minecraft:iron_ore ×4"), Optional.empty());
        SwappingMenu menu = new SwappingMenu(pages);
        TerminalFlowFakes.Access access = new TerminalFlowFakes.Access();
        access.openingStatus = ActionStatus.done();
        access.opened = menu;

        TerminalFlowFakes.StubPlayer player = new TerminalFlowFakes.StubPlayer();
        TerminalFlowFakes.Ticks ticks = new TerminalFlowFakes.Ticks(player);
        Ae2Compat compat = new Ae2Compat(CraftOrderingTest.NO_TERMINALS, pages, new NoGrid());
        var services = TerminalFlowFakes.services(() -> player);
        MenuTerminalTakes takes = new MenuTerminalTakes(compat, services, new SeenNetworkStock(), Instant::now);

        TakeSession session = new TakeSession(access, compat, services,
                new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 4, "缺料验证")) {
            @Override AbstractContainerMenu rawPage(PlayerContext ignored) {
                return pages.current;
            }
        };
        Action action = takes.takeForSession(session, false, null, true);

        ActionStatus finalStatus = ActionStatus.running();
        for (int i = 0; i < 80 && finalStatus instanceof ActionStatus.Running; i++) {
            finalStatus = action.tick(ticks);
            ticks.advance();
        }
        ActionStatus.Failed failed = assertInstanceOf(ActionStatus.Failed.class, finalStatus);
        assertEquals(Problem.Kind.NEED_ITEM, failed.problem().kind());
        assertTrue(failed.problem().message().contains("minecraft:iron_ore"), failed.problem().message());
        assertTrue(menu.closed, "缺料收场时必须把确认页关掉，不能留在屏幕上");
    }

    @Test
    void 下单途中界面意外关闭_返回STUCK失败绝不静默返回done() {
        ScriptedPages pages = new ScriptedPages();
        pages.autoStartAfterConfirmTicks = -1;
        SwappingMenu menu = new SwappingMenu(pages);
        TerminalFlowFakes.Access access = new TerminalFlowFakes.Access();
        access.openingStatus = ActionStatus.done();
        access.opened = menu;

        TerminalFlowFakes.StubPlayer player = new TerminalFlowFakes.StubPlayer();
        TerminalFlowFakes.Ticks ticks = new TerminalFlowFakes.Ticks(player);
        Ae2Compat compat = new Ae2Compat(CraftOrderingTest.NO_TERMINALS, pages, new NoGrid());
        var services = TerminalFlowFakes.services(() -> player);
        MenuTerminalTakes takes = new MenuTerminalTakes(compat, services, new SeenNetworkStock(), Instant::now);

        TakeSession session = new TakeSession(access, compat, services,
                new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 4, "意外关窗验证")) {
            @Override AbstractContainerMenu rawPage(PlayerContext ignored) {
                return pages.current;
            }
        };
        Action action = takes.takeForSession(session, false, null, true);

        // 先推进到切入 ae2:craftamount 填数量页，再模拟界面被意外关闭（neither open nor reading）。
        ActionStatus status = ActionStatus.running();
        for (int i = 0; i < 40 && status instanceof ActionStatus.Running; i++) {
            status = action.tick(ticks);
            ticks.advance();
            if (pages.current == pages.amount) {
                pages.current = pages.unrelated;
                menu.unexpectedlyGone = true;
            }
        }
        ActionStatus.Failed failed = assertInstanceOf(ActionStatus.Failed.class, status,
                "下单途中界面意外消失绝不能静默返回 done()");
        assertEquals(Problem.Kind.STUCK, failed.problem().kind());
        assertTrue(menu.closed, "意外消失收场时应兜底调用 abandon 避免留窗");
        assertFalse(failed.problem().message().isBlank());
    }

    @Test
    void 取货尚未拿到任何物品时界面意外关闭_返回STUCK失败绝不静默返回done() {
        ScriptedPages pages = new ScriptedPages();
        pages.stock = List.of(new Ae2TerminalMenu.StockEntry(7, new ItemStack(Items.IRON_INGOT), 16, false, false));
        SwappingMenu menu = new SwappingMenu(pages);
        TerminalFlowFakes.Access access = new TerminalFlowFakes.Access();
        access.openingStatus = ActionStatus.done();
        access.opened = menu;

        TerminalFlowFakes.StubPlayer player = new TerminalFlowFakes.StubPlayer();
        TerminalFlowFakes.Ticks ticks = new TerminalFlowFakes.Ticks(player);
        Ae2Compat compat = new Ae2Compat(CraftOrderingTest.NO_TERMINALS, pages, new NoGrid());
        var services = TerminalFlowFakes.services(() -> player);
        MenuTerminalTakes takes = new MenuTerminalTakes(compat, services, new SeenNetworkStock(), Instant::now);

        TakeSession session = new TakeSession(access, compat, services,
                new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 4, "取货意外关窗")) {
            @Override AbstractContainerMenu rawPage(PlayerContext ignored) {
                return pages.current;
            }
        };
        Action action = takes.takeForSession(session, false, null, true);

        // 第 1-2 刻打开同步完成进入取货一轮，随后界面被意外关掉。
        assertInstanceOf(ActionStatus.Running.class, action.tick(ticks));
        ticks.advance();
        assertInstanceOf(ActionStatus.Running.class, action.tick(ticks));
        ticks.advance();
        menu.unexpectedlyGone = true;
        pages.current = pages.unrelated;

        ActionStatus status = ActionStatus.running();
        for (int i = 0; i < 10 && status instanceof ActionStatus.Running; i++) {
            status = action.tick(ticks);
            ticks.advance();
        }
        ActionStatus.Failed failed = assertInstanceOf(ActionStatus.Failed.class, status,
                "未取到东西时界面意外关闭绝不能静默返回 done()");
        assertEquals(Problem.Kind.STUCK, failed.problem().kind());
    }

    @Test
    void 下单开工触发重开时_必须等旧终端关窗彻底完成才会推进新一轮打开() {
        ScriptedPages pages = new ScriptedPages();
        pages.autoStartAfterConfirmTicks = 2;
        SwappingMenu firstMenu = new SwappingMenu(pages);
        firstMenu.closeDelayTicks = 3;
        SwappingMenu secondMenu = new SwappingMenu(pages);
        int[] openingsCreated = {0};
        int[] secondOpeningTicksWhileFirstOpen = {0};
        int[] secondOpeningTicksAfterClose = {0};
        TerminalAccess access = new TerminalAccess() {
            @Override public MenuOpening opening() {
                int generation = ++openingsCreated[0];
                OpenedMenu yielded = generation == 1 ? firstMenu : secondMenu;
                return new MenuOpening() {
                    @Override public Optional<OpenedMenu> opened() { return Optional.of(yielded); }
                    @Override public ActionStatus tick(TickContext context) {
                        if (generation >= 2) {
                            if (!firstMenu.closed) {
                                secondOpeningTicksWhileFirstOpen[0]++;
                            } else {
                                secondOpeningTicksAfterClose[0]++;
                            }
                        }
                        return ActionStatus.done();
                    }
                    @Override public String describe() { return "第" + generation + "轮终端打开"; }
                };
            }
            @Override public boolean belongs(AbstractContainerMenu raw, Level level) { return true; }
            @Override public String describe() { return "ae2:terminal（延迟关窗测试台）"; }
            @Override public void remember(boolean linked, List<Ae2TerminalMenu.StockEntry> stock, boolean complete) {}
        };

        TerminalFlowFakes.StubPlayer player = new TerminalFlowFakes.StubPlayer();
        TerminalFlowFakes.Ticks ticks = new TerminalFlowFakes.Ticks(player);
        Ae2Compat compat = new Ae2Compat(CraftOrderingTest.NO_TERMINALS, pages, new NoGrid());
        var services = TerminalFlowFakes.services(() -> player);
        MenuTerminalTakes takes = new MenuTerminalTakes(compat, services, new SeenNetworkStock(), Instant::now);

        TakeSession session = new TakeSession(access, compat, services,
                new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 4, "重开竞态验证")) {
            @Override AbstractContainerMenu rawPage(PlayerContext ignored) {
                return pages.current;
            }
        };
        Action action = takes.takeForSession(session, false, null, true);

        // 先推进到下单开工触发重开、旧窗耗时 3 刻彻底关完并进入第二轮打开。
        for (int i = 0; i < 80; i++) {
            ActionStatus status = action.tick(ticks);
            ticks.advance();
            assertInstanceOf(ActionStatus.Running.class, status, "关窗重开及等成品途中不得意外结束：" + status);
            if (secondOpeningTicksAfterClose[0] > 0 && session.menu() == secondMenu) {
                break;
            }
        }
        assertEquals(0, secondOpeningTicksWhileFirstOpen[0],
                "旧终端关窗动作未彻底完成前，绝不能推进新一轮 MenuOpening");
        assertTrue(firstMenu.closed, "重开前必须先走完旧终端的关窗动作");
        assertTrue(pages.reopenObserved, "旧终端关窗完成后应完成重开交接");
        assertTrue(secondOpeningTicksAfterClose[0] > 0, "旧窗关完后应立即推进新一轮打开并绑定新菜单");
    }

    @Test
    void 下单开工重开时若旧终端关窗失败_直接按失败收场绝不盲目启动新打开() {
        ScriptedPages pages = new ScriptedPages();
        pages.autoStartAfterConfirmTicks = 2;
        SwappingMenu firstMenu = new SwappingMenu(pages);
        firstMenu.closeShouldFail = true;
        int[] openingsCreated = {0};
        int[] secondOpeningTicks = {0};
        TerminalAccess access = new TerminalAccess() {
            @Override public MenuOpening opening() {
                int generation = ++openingsCreated[0];
                return new MenuOpening() {
                    @Override public Optional<OpenedMenu> opened() { return Optional.of(firstMenu); }
                    @Override public ActionStatus tick(TickContext context) {
                        if (generation >= 2) {
                            secondOpeningTicks[0]++;
                        }
                        return ActionStatus.done();
                    }
                    @Override public String describe() { return "第" + generation + "轮终端打开"; }
                };
            }
            @Override public boolean belongs(AbstractContainerMenu raw, Level level) { return true; }
            @Override public String describe() { return "ae2:terminal（关窗失败测试台）"; }
            @Override public void remember(boolean linked, List<Ae2TerminalMenu.StockEntry> stock, boolean complete) {}
        };

        TerminalFlowFakes.StubPlayer player = new TerminalFlowFakes.StubPlayer();
        TerminalFlowFakes.Ticks ticks = new TerminalFlowFakes.Ticks(player);
        Ae2Compat compat = new Ae2Compat(CraftOrderingTest.NO_TERMINALS, pages, new NoGrid());
        var services = TerminalFlowFakes.services(() -> player);
        MenuTerminalTakes takes = new MenuTerminalTakes(compat, services, new SeenNetworkStock(), Instant::now);

        TakeSession session = new TakeSession(access, compat, services,
                new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 4, "关窗失败验证")) {
            @Override AbstractContainerMenu rawPage(PlayerContext ignored) {
                return pages.current;
            }
        };
        Action action = takes.takeForSession(session, false, null, true);

        ActionStatus finalStatus = ActionStatus.running();
        for (int i = 0; i < 80 && finalStatus instanceof ActionStatus.Running; i++) {
            finalStatus = action.tick(ticks);
            ticks.advance();
        }
        ActionStatus.Failed failed = assertInstanceOf(ActionStatus.Failed.class, finalStatus,
                "重开阶段旧终端关窗失败时必须如实失败收场");
        assertEquals(Problem.Kind.STUCK, failed.problem().kind());
        assertTrue(failed.problem().message().contains("模拟关窗超时失败"), failed.problem().message());
        assertEquals(0, secondOpeningTicks[0], "旧终端关窗失败时绝不能再推进新一轮打开");
    }

    private static MenuSlots terminalSlotsOf(String menuTypeId) {
        return new MenuSlots() {
            @Override public String menuTypeId() { return menuTypeId; }
            @Override public int slotCount() { return 37; }
            @Override public boolean playerBacked(int slot) { return slot >= 1; }
            @Override public int playerInventoryIndex(int slot) { return slot - 1; }
        };
    }

    /** 真实无玩家槽子页的槽位形状（如 ae2:craftamount 1 非玩家槽、ae2:craftconfirm 0 槽位）。 */
    private static MenuSlots slotlessSlotsOf(String menuTypeId, int totalSlots) {
        return new MenuSlots() {
            @Override public String menuTypeId() { return menuTypeId; }
            @Override public int slotCount() { return totalSlots; }
            @Override public boolean playerBacked(int slot) { return false; }
            @Override public int playerInventoryIndex(int slot) { return -1; }
        };
    }

    /** 模拟真实 AE2 换页的终端读写实现：支持从终端 -> craftamount -> craftconfirm -> 退回终端，以及缺料/意外关窗。 */
    private static final class ScriptedPages implements Ae2TerminalMenu {
        final AbstractContainerMenu terminal = dummyMenu(1);
        final AbstractContainerMenu amount = dummyMenu(2);
        final AbstractContainerMenu confirm = dummyMenu(3);
        final AbstractContainerMenu unrelated = dummyMenu(4);

        AbstractContainerMenu current = terminal;
        List<StockEntry> stock = List.of(new StockEntry(42, new ItemStack(Items.IRON_INGOT), 0, true, false));
        final List<Long> craftRequests = new ArrayList<>();
        final List<Integer> confirmedAmounts = new ArrayList<>();
        /** 切到确认页后几刻自动开工退回终端；负数表示停在确认页不自动开工。 */
        int autoStartAfterConfirmTicks = 2;
        int confirmTicks;
        CraftPlanPage confirmPlan = new CraftPlanPage(false, List.of(), Optional.empty());
        boolean pending;
        boolean reopenObserved;

        private static AbstractContainerMenu dummyMenu(int id) {
            return new AbstractContainerMenu(null, id) {
                @Override public ItemStack quickMoveStack(Player player, int index) { return ItemStack.EMPTY; }
                @Override public boolean stillValid(Player player) { return true; }
            };
        }

        @Override public boolean belongsTo(AbstractContainerMenu menu, Level level, BlockPos block, Direction side) {
            return menu == terminal;
        }

        @Override public Optional<Boolean> linked(AbstractContainerMenu menu) {
            return menu == terminal ? Optional.of(true) : Optional.empty();
        }

        @Override public Optional<List<StockEntry>> stock(AbstractContainerMenu menu) {
            return menu == terminal ? Optional.of(stock) : Optional.empty();
        }

        @Override public void takeStack(AbstractContainerMenu menu, long serial) {}
        @Override public void takeOne(AbstractContainerMenu menu, long serial) {}
        @Override public void putBack(AbstractContainerMenu menu) {}

        @Override public void requestCraft(AbstractContainerMenu menu, long serial) {
            craftRequests.add(serial);
            current = amount;
        }

        @Override public void confirmCraft(AbstractContainerMenu menu, int amountValue) {
            confirmedAmounts.add(amountValue);
            current = confirm;
            confirmTicks = 0;
        }

        @Override public boolean craftAmountMenu(AbstractContainerMenu menu) {
            return menu == amount;
        }

        @Override public Optional<CraftPlanPage> craftPlanPage(AbstractContainerMenu menu) {
            if (menu != confirm) return Optional.empty();
            if (autoStartAfterConfirmTicks >= 0 && ++confirmTicks >= autoStartAfterConfirmTicks) {
                pending = true;
                current = terminal;
                return Optional.empty();
            }
            return Optional.of(confirmPlan);
        }

        @Override public boolean craftPending(ItemStack sample) {
            return pending;
        }
    }

    private static MenuLayouts wrappedAe2Layouts() {
        CompatModule module = new CompatModule("ae2", "应用能源2") {
            @Override public void contribute(CompatRegistry registry) {}
        };
        // 布局证明走真实的登记路径：经登记表包装后取回，与启动时组装出的形态一致。
        CompatRegistry registry = CompatRegistry.empty();
        registry.menuLayout(module, new Ae2TerminalLayout());
        return registry.menuLayouts();
    }

    /**
     * 模拟真实 ClientOpenedMenu 换页同步空窗与真实 MenuLayouts（经 CompatMenuLayoutProof 包装）布局分类的界面替身：
     * 换页后前 2 刻 reading() 为空但 pageOpen() 为真；同步完成后严格经 CompatMenuLayoutProof -> Ae2TerminalLayout 分类
     * 真实槽位形状（craftamount 1 非玩家槽/0 玩家槽，craftconfirm 0 槽/0 玩家槽）。
     */
    private static final class SwappingMenu implements OpenedMenu {
        private static final MenuLayouts LAYOUTS = wrappedAe2Layouts();
        private final ScriptedPages pages;
        private AbstractContainerMenu bound;
        private PageSwaps swaps = PageSwaps.NONE;
        private int syncDelayTicks;
        int closeDelayTicks;
        boolean closeShouldFail;
        boolean unexpectedlyGone;
        boolean closed;
        final List<Boolean> allowContainerChangeFlags = new ArrayList<>();

        SwappingMenu(ScriptedPages pages) {
            this.pages = pages;
            this.bound = pages.current;
        }

        private MenuSlots currentSlots() {
            if (bound == pages.amount) return slotlessSlotsOf("ae2:craftamount", 1);
            if (bound == pages.confirm) return slotlessSlotsOf("ae2:craftconfirm", 0);
            return terminalSlotsOf("ae2:item_terminal");
        }

        @Override public void followPageSwaps(PageSwaps swaps) {
            this.swaps = swaps;
        }

        private void followIfSwapped() {
            if (unexpectedlyGone || closed || bound == pages.current) return;
            if (swaps.follows(bound, pages.current)) {
                bound = pages.current;
                // 模拟新页刚换上来有 2 刻同步空窗（reading 为空但 pageOpen 为真）。
                syncDelayTicks = 2;
            }
        }

        @Override public boolean pageOpen() {
            followIfSwapped();
            return !closed && !unexpectedlyGone && bound == pages.current;
        }

        @Override public Optional<MenuContent.Reading> reading() {
            followIfSwapped();
            if (!pageOpen()) return Optional.empty();
            if (syncDelayTicks > 0) {
                syncDelayTicks--;
                return Optional.empty();
            }
            MenuSlots slots = currentSlots();
            MenuLayout.Layout classified = LAYOUTS.classify(slots);
            if (!(classified instanceof MenuLayout.Supported supported)) {
                return Optional.empty();
            }
            List<Integer> playerIds = new ArrayList<>(supported.playerSlots());
            List<Integer> playerIndices = new ArrayList<>(playerIds.size());
            List<SlotSnapshot> playerSnapshots = new ArrayList<>(playerIds.size());
            for (int slotId : playerIds) {
                playerIndices.add(slots.playerInventoryIndex(slotId));
                playerSnapshots.add(SlotSnapshot.empty());
            }
            MenuChannel channel = new MenuChannel() {
                @Override public boolean stillOpen() { return SwappingMenu.this.pageOpen(); }
                @Override public boolean cursorCarrying() { return false; }
                @Override public SlotSnapshot cursor() { return SlotSnapshot.empty(); }
                @Override public boolean click(int slot, int button) { return true; }
                @Override public boolean quickMove(int slot) { return true; }
                @Override public boolean selectTradeOffer(int offerIndex) { return true; }
                @Override public void requestClose() { closed = true; }
            };
            return Optional.of(new MenuContent.Reading(channel, slots,
                    List.of(), playerIds, playerIndices, List.of(), playerSnapshots));
        }

        @Override public boolean busy() { return false; }
        @Override public boolean cursorEmpty() { return true; }
        @Override public SlotSnapshot cursor() { return SlotSnapshot.empty(); }
        @Override public boolean quickMove(int slotId) { return true; }
        @Override public boolean click(int slotId, int button) { return true; }
        @Override public void noteCursorTakenFrom(int slotId) {}

        @Override public Optional<PendingMenuAction> submitModAction(String what, Runnable send,
                MenuConfirmation confirmation, int timeoutTicks) {
            return submitModAction(what, send, confirmation, timeoutTicks, false);
        }

        @Override public Optional<PendingMenuAction> submitModAction(String what, Runnable send,
                MenuConfirmation confirmation, int timeoutTicks, boolean allowContainerChange) {
            followIfSwapped();
            if (!pageOpen()) return Optional.empty();
            allowContainerChangeFlags.add(allowContainerChange);
            send.run();
            PendingMenuAction pending = TestPendingMenuActions.pendingClick(new TerminalFlowFakes.StubPlayer(), -1,
                    timeoutTicks);
            TestPendingMenuActions.finish(pending, PendingMenuAction.Status.CONFIRMED_APPLIED, "脚本确认换页");
            return Optional.of(pending);
        }

        @Override public Action closing() {
            return new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    if (closeShouldFail) {
                        return ActionStatus.failed(Problem.of(Problem.Kind.STUCK, "模拟关窗超时失败", null));
                    }
                    if (closeDelayTicks > 0) {
                        closeDelayTicks--;
                        return ActionStatus.running();
                    }
                    closed = true;
                    if (pages.pending) {
                        pages.reopenObserved = true;
                    }
                    return ActionStatus.done();
                }
                @Override public String describe() { return "关上替身下单页"; }
            };
        }

        @Override public void abandon() {
            closed = true;
            if (pages.pending) {
                pages.reopenObserved = true;
            }
        }
    }
}
