// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.menu.action;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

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
import org.maiwithu.maicraft.behavior.menu.PageSwaps;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.behavior.menu.spi.MenuConfigSetting;
import org.maiwithu.maicraft.behavior.menu.spi.MenuSemanticSlots;
import org.maiwithu.maicraft.behavior.menu.spi.SubMenu;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 四个通用界面动作的离线行为：配置循环切换、语义槽位放取、子界面往返、发包等确认。
 * 用替身摆界面读数与模组协议，验证公共流程的每条收场；各模组的真实读法与发包留给实机验收。
 * 骨架的节奏是：准备一刻、点开一刻、界面里每刻一步，收场喊停后还要走一刻关窗才报成或败。
 */
class MenuActionsTest {

    @BeforeAll
    static void 引导物品注册表() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static final TickContext TICK = TickContext.of(1L, null);

    /** 摆界面读数用的槽位描述：一台 45 格的模组机器，槽 0-8 是机器侧，槽 9-44 是角色背包侧。 */
    private static final MenuSlots SLOTS = new MenuSlots() {
        @Override public String menuTypeId() { return "test:machine"; }
        @Override public int slotCount() { return 45; }
        @Override public boolean playerBacked(int slot) { return slot >= 9; }
        @Override public int playerInventoryIndex(int slot) { return slot >= 9 ? slot - 9 : -1; }
    };

    /** 界面通道替身：只当 Reading 的必填字段，行为不参与断言。 */
    private static final MenuChannel CHANNEL = new MenuChannel() {
        @Override public boolean stillOpen() { return true; }
        @Override public boolean cursorCarrying() { return false; }
        @Override public SlotSnapshot cursor() { return SlotSnapshot.empty(); }
        @Override public boolean click(int slot, int button) { return true; }
        @Override public boolean quickMove(int slot) { return true; }
        @Override public boolean selectTradeOffer(int offerIndex) { return true; }
        @Override public void requestClose() { }
    };

    /** 按槽位号摆一台机器两侧内容的读数：机器侧 0-8，背包侧 9-44。 */
    private static MenuContent.Reading readingOf(SlotSnapshot[] machineSlots, SlotSnapshot[] playerSlots) {
        List<Integer> machineIds = new ArrayList<>();
        List<SlotSnapshot> machine = new ArrayList<>();
        for (int i = 0; i < machineSlots.length; i++) {
            machineIds.add(i);
            machine.add(machineSlots[i]);
        }
        List<Integer> playerIds = new ArrayList<>();
        List<Integer> playerIndices = new ArrayList<>();
        List<SlotSnapshot> player = new ArrayList<>();
        for (int i = 0; i < playerSlots.length; i++) {
            playerIds.add(machineSlots.length + i);
            playerIndices.add(i);
            player.add(playerSlots[i]);
        }
        return new MenuContent.Reading(CHANNEL, SLOTS, machineIds, playerIds, playerIndices, machine, player);
    }

    private static SlotSnapshot itemOf(String itemId) {
        ItemStack stack = new ItemStack(
                itemId.equals("minecraft:iron_ingot") ? Items.IRON_INGOT : Items.COPPER_INGOT);
        return SlotSnapshot.of(stack);
    }

    private static SlotSnapshot[] emptySlots(int count) {
        SlotSnapshot[] slots = new SlotSnapshot[count];
        Arrays.fill(slots, SlotSnapshot.empty());
        return slots;
    }

    /** 可编程的界面替身：读数随时可换，快速移动与声明跟随换页、关窗都有记录。 */
    private static final class ScriptedMenu implements OpenedMenu {
        Optional<MenuContent.Reading> current = Optional.empty();
        final List<Integer> quickMoved = new ArrayList<>();
        boolean followedPageSwaps;
        boolean closingAsked;

        @Override public Optional<MenuContent.Reading> reading() { return current; }
        @Override public boolean busy() { return false; }
        @Override public boolean cursorEmpty() { return true; }
        @Override public SlotSnapshot cursor() { return SlotSnapshot.empty(); }
        @Override public boolean quickMove(int slotId) { quickMoved.add(slotId); return true; }
        @Override public boolean click(int slotId, int button) { return true; }
        @Override public void noteCursorTakenFrom(int slotId) { }
        @Override public void followPageSwaps(PageSwaps swaps) { followedPageSwaps = true; }
        @Override public Action closing() {
            return new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    closingAsked = true;
                    return ActionStatus.done();
                }
                @Override public String describe() { return "关测试界面"; }
            };
        }
        @Override public void abandon() { closingAsked = true; }
    }

    /** 一点就开好的打开替身。 */
    private static MenuOpening openingOf(ScriptedMenu menu) {
        return new MenuOpening() {
            @Override public Optional<OpenedMenu> opened() { return Optional.of(menu); }
            @Override public ActionStatus tick(TickContext tick) { return ActionStatus.done(); }
            @Override public void pause() { }
            @Override public void close() { }
            @Override public String describe() { return "打开测试机器"; }
        };
    }

    /** 把动作推进到界面里的工作阶段：准备档放行一刻、点开界面一刻，之后的 tick 都落在 work 上。 */
    private static void openToWork(MenuWork work) {
        assertTrue(work.tick(TICK) instanceof ActionStatus.Running);
        work.tick(TICK);
    }

    /** 在界面里推进直到动作收场（收场要再走一刻关窗），返回收场状态。 */
    private static ActionStatus driveToFinish(MenuWork work) {
        ActionStatus status = work.tick(TICK);
        int guard = 0;
        while (status instanceof ActionStatus.Running && guard++ < 2000) status = work.tick(TICK);
        return status;
    }

    private static Problem failureOf(ActionStatus status) {
        if (status instanceof ActionStatus.Failed failed) return failed.problem();
        throw new AssertionError("动作没有失败：" + status);
    }

    // ---- 配置循环切换 ----

    /** 可编程的配置项替身：当前值按脚本走，发包有记录。 */
    private static final class ScriptedSetting implements MenuConfigSetting {
        final Supplier<Optional<String>> reader;
        final List<String> cyclesSent = new ArrayList<>();

        ScriptedSetting(Supplier<Optional<String>> reader) { this.reader = reader; }

        @Override public Optional<String> currentValue() { return reader.get(); }
        @Override public boolean sendCycleButton() { cyclesSent.add("cycle"); return true; }
    }

    @Test
    void 配置已是目标值就不发包直接完成() {
        ScriptedMenu menu = new ScriptedMenu();
        ScriptedSetting setting = new ScriptedSetting(() -> Optional.of("yes"));
        List<String> cached = new ArrayList<>();
        ConfigCycleAction work = new ConfigCycleAction(openingOf(menu), setting, "yes", 3,
                () -> cached.add("recorded"), "测试机器阻挡模式");
        openToWork(work);
        assertTrue(work.tick(TICK) instanceof ActionStatus.Running);
        assertTrue(work.tick(TICK) instanceof ActionStatus.Done);
        assertTrue(setting.cyclesSent.isEmpty());
        assertEquals(List.of("recorded"), cached);
    }

    @Test
    void 配置切一次等读数变成目标值后完成() {
        ScriptedMenu menu = new ScriptedMenu();
        var value = new Object() { String current = "no"; };
        ScriptedSetting setting = new ScriptedSetting(() -> Optional.of(value.current));
        ConfigCycleAction work = new ConfigCycleAction(openingOf(menu), setting, "yes", 3,
                () -> { }, "测试机器阻挡模式");
        openToWork(work);
        // 发一次包，下一刻读数还没变就继续等；读数变成 yes 后核对收场，再走一刻关窗报完成。
        assertTrue(work.tick(TICK) instanceof ActionStatus.Running);
        assertTrue(work.tick(TICK) instanceof ActionStatus.Running);
        value.current = "yes";
        assertTrue(work.tick(TICK) instanceof ActionStatus.Running);
        assertTrue(work.tick(TICK) instanceof ActionStatus.Done);
        assertEquals(List.of("cycle"), setting.cyclesSent);
    }

    @Test
    void 配置转满圈数仍不达标就如实失败() {
        ScriptedMenu menu = new ScriptedMenu();
        // 读数按脚本轮转：目标值之外换着变（no → a → b），切了但一直切不到目标值。
        Iterator<String> values = List.of("no", "a", "a", "b", "b").iterator();
        ScriptedSetting setting = new ScriptedSetting(() -> Optional.of(values.hasNext() ? values.next() : "b"));
        ConfigCycleAction work = new ConfigCycleAction(openingOf(menu), setting, "yes", 2,
                () -> { }, "测试机器阻挡模式");
        openToWork(work);
        // 每圈：发一次包 → 等读数不变超时 → 回到核对再发；两圈发完后第三次核对报转满圈数并关窗收场。
        Problem problem = failureOf(driveToFinish(work));
        assertTrue(problem.kind() == Problem.Kind.REFUSED_BY_GAME);
        assertTrue(problem.message().contains("循环切换 2 次仍未切到 yes"));
        assertEquals(2, setting.cyclesSent.size());
    }

    @Test
    void 配置字段一直读不到就报卡住() {
        ScriptedMenu menu = new ScriptedMenu();
        ScriptedSetting setting = new ScriptedSetting(Optional::empty);
        ConfigCycleAction work = new ConfigCycleAction(openingOf(menu), setting, "yes", 3,
                () -> { }, "测试机器阻挡模式");
        openToWork(work);
        Problem problem = failureOf(driveToFinish(work));
        assertTrue(problem.kind() == Problem.Kind.STUCK);
        assertTrue(problem.message().contains("读不到配置项"));
    }

    // ---- 语义槽位放取 ----

    /** 语义槽位表替身：UPGRADE 槽就是机器侧的 0、1 两格。 */
    private static final MenuSemanticSlots SLOTS_OF = semanticId -> List.of(0, 1);

    @Test
    void 目标槽已经是想放的东西就不动直接完成() {
        ScriptedMenu menu = new ScriptedMenu();
        menu.current = Optional.of(readingOf(
                new SlotSnapshot[]{ itemOf("minecraft:iron_ingot"), SlotSnapshot.empty() }, emptySlots(36)));
        SemanticSlotSwapAction work = new SemanticSlotSwapAction(openingOf(menu), SLOTS_OF, "UPGRADE", 0,
                (snap, ctx) -> "minecraft:iron_ingot".equals(snap.key()), "铁锭",
                () -> { }, "测试机器升级槽");
        openToWork(work);
        assertTrue(work.tick(TICK) instanceof ActionStatus.Running);
        assertTrue(work.tick(TICK) instanceof ActionStatus.Done);
        assertTrue(menu.quickMoved.isEmpty());
    }

    @Test
    void 槽里有别的东西先移出再从背包移入匹配物() {
        ScriptedMenu menu = new ScriptedMenu();
        SlotSnapshot[] player = emptySlots(36);
        player[5] = itemOf("minecraft:iron_ingot");
        menu.current = Optional.of(readingOf(
                new SlotSnapshot[]{ itemOf("minecraft:copper_ingot"), SlotSnapshot.empty() }, player));
        SemanticSlotSwapAction work = new SemanticSlotSwapAction(openingOf(menu), SLOTS_OF, "UPGRADE", 0,
                (snap, ctx) -> "minecraft:iron_ingot".equals(snap.key()), "铁锭",
                () -> { }, "测试机器升级槽");
        openToWork(work);
        // 第一步移出原占位物（机器槽 0）；槽变空后回到放入步骤，从背包移入铁锭（背包第 5 格，槽位号 7）。
        assertTrue(work.tick(TICK) instanceof ActionStatus.Running);
        assertEquals(List.of(0), menu.quickMoved);
        menu.current = Optional.of(readingOf(emptySlots(2), player));
        assertTrue(work.tick(TICK) instanceof ActionStatus.Running);
        assertTrue(work.tick(TICK) instanceof ActionStatus.Running);
        assertEquals(List.of(0, 7), menu.quickMoved);
        menu.current = Optional.of(readingOf(
                new SlotSnapshot[]{ itemOf("minecraft:iron_ingot"), SlotSnapshot.empty() }, player));
        assertTrue(work.tick(TICK) instanceof ActionStatus.Running);
        assertTrue(work.tick(TICK) instanceof ActionStatus.Done);
    }

    @Test
    void 背包里没有匹配物就报缺物品() {
        ScriptedMenu menu = new ScriptedMenu();
        menu.current = Optional.of(readingOf(emptySlots(2), emptySlots(36)));
        SemanticSlotSwapAction work = new SemanticSlotSwapAction(openingOf(menu), SLOTS_OF, "UPGRADE", 0,
                (snap, ctx) -> "minecraft:iron_ingot".equals(snap.key()), "铁锭",
                () -> { }, "测试机器升级槽");
        openToWork(work);
        Problem problem = failureOf(driveToFinish(work));
        assertTrue(problem.kind() == Problem.Kind.NEED_ITEM);
        assertTrue(problem.message().contains("背包里没有 铁锭"));
    }

    @Test
    void 语义槽序号越界就报做不了() {
        ScriptedMenu menu = new ScriptedMenu();
        menu.current = Optional.of(readingOf(emptySlots(9), emptySlots(36)));
        SemanticSlotSwapAction work = new SemanticSlotSwapAction(openingOf(menu), SLOTS_OF, "UPGRADE", 2,
                null, "空位", () -> { }, "测试机器升级槽");
        openToWork(work);
        Problem problem = failureOf(driveToFinish(work));
        assertTrue(problem.kind() == Problem.Kind.NOT_POSSIBLE_HERE);
    }

    // ---- 子界面往返 ----

    /** 可编程的子界面替身：读数按脚本走，返回主界面后读数消失；打开、修改、返回都有记录。 */
    private static final class ScriptedSubMenu implements SubMenu<Integer> {
        Supplier<Optional<Integer>> showing;
        final List<String> events = new ArrayList<>();
        boolean openWorks = true;
        boolean sendWorks = true;
        boolean returnedToParent;

        @Override public boolean open() {
            if (!openWorks) return false;
            events.add("open");
            return true;
        }

        @Override public Optional<Integer> showing() {
            return returnedToParent ? Optional.empty() : showing.get();
        }

        @Override public boolean reached(Integer current, Integer wanted) { return current == wanted; }

        @Override public boolean sendChange(Integer wanted) {
            if (!sendWorks) return false;
            events.add("send");
            return true;
        }

        @Override public void returnToParent() {
            events.add("return");
            returnedToParent = true;
        }
    }

    @Test
    void 子界面已是目标值就不再修改直接返回完成() {
        ScriptedMenu menu = new ScriptedMenu();
        ScriptedSubMenu sub = new ScriptedSubMenu();
        sub.showing = () -> Optional.of(12);
        List<Integer> recorded = new ArrayList<>();
        SubMenuRoundTripAction<Integer> work = new SubMenuRoundTripAction<>(openingOf(menu), sub, 12,
                recorded::add, "设置测试机器优先级为 12");
        openToWork(work);
        // 开子界面 → 等到读数 → 已是 12 就直接返回 → 子界面读数消失后收场关窗报完成。
        assertTrue(work.tick(TICK) instanceof ActionStatus.Running);
        assertTrue(work.tick(TICK) instanceof ActionStatus.Running);
        assertTrue(work.tick(TICK) instanceof ActionStatus.Running);
        assertTrue(work.tick(TICK) instanceof ActionStatus.Running);
        assertTrue(work.tick(TICK) instanceof ActionStatus.Done);
        assertTrue(menu.followedPageSwaps);
        assertEquals(List.of("open", "return"), sub.events);
        // 等到读数与核对各记一次当前值。
        assertEquals(List.of(12, 12), recorded);
    }

    @Test
    void 子界面发一次修改等读数到目标值后返回完成() {
        ScriptedMenu menu = new ScriptedMenu();
        ScriptedSubMenu sub = new ScriptedSubMenu();
        var state = new Object() { Integer current = 0; };
        sub.showing = () -> Optional.ofNullable(state.current);
        SubMenuRoundTripAction<Integer> work = new SubMenuRoundTripAction<>(openingOf(menu), sub, 12,
                value -> { }, "设置测试机器优先级为 12");
        openToWork(work);
        assertTrue(work.tick(TICK) instanceof ActionStatus.Running);
        assertTrue(work.tick(TICK) instanceof ActionStatus.Running);
        assertTrue(work.tick(TICK) instanceof ActionStatus.Running);
        assertEquals(List.of("open", "send"), sub.events);
        state.current = 12;
        assertTrue(work.tick(TICK) instanceof ActionStatus.Running);
        assertEquals(List.of("open", "send", "return"), sub.events);
        assertTrue(work.tick(TICK) instanceof ActionStatus.Running);
        assertTrue(work.tick(TICK) instanceof ActionStatus.Done);
    }

    @Test
    void 子界面发不出去修改就如实失败() {
        ScriptedMenu menu = new ScriptedMenu();
        ScriptedSubMenu sub = new ScriptedSubMenu();
        sub.showing = () -> Optional.of(0);
        sub.sendWorks = false;
        SubMenuRoundTripAction<Integer> work = new SubMenuRoundTripAction<>(openingOf(menu), sub, 12,
                value -> { }, "设置测试机器优先级为 12");
        openToWork(work);
        Problem problem = failureOf(driveToFinish(work));
        assertTrue(problem.kind() == Problem.Kind.REFUSED_BY_GAME);
        assertTrue(problem.message().contains("发送修改失败"));
    }

    // ---- 发一次模组操作包等确认 ----

    @Test
    void 模组操作已达成就不发包直接完成() {
        ScriptedMenu menu = new ScriptedMenu();
        MenuModAction work = new MenuModAction(openingOf(menu),
                () -> true, () -> true, () -> { throw new AssertionError("不该发包"); },
                () -> true, () -> { }, "设置测试机器输入上限");
        openToWork(work);
        assertTrue(work.tick(TICK) instanceof ActionStatus.Running);
        assertTrue(work.tick(TICK) instanceof ActionStatus.Done);
    }

    @Test
    void 模组操作发一次包等确认回真后完成() {
        ScriptedMenu menu = new ScriptedMenu();
        var confirmed = new Object() { boolean done = false; };
        List<String> recorded = new ArrayList<>();
        MenuModAction work = new MenuModAction(openingOf(menu),
                () -> true, () -> false, () -> true, () -> confirmed.done, () -> recorded.add("recorded"),
                "设置测试机器输入上限");
        openToWork(work);
        assertTrue(work.tick(TICK) instanceof ActionStatus.Running);
        confirmed.done = true;
        assertTrue(work.tick(TICK) instanceof ActionStatus.Running);
        assertTrue(work.tick(TICK) instanceof ActionStatus.Done);
        assertEquals(2, recorded.size());
    }

    @Test
    void 模组操作等满同步上限还没确认就报卡住() {
        ScriptedMenu menu = new ScriptedMenu();
        MenuModAction work = new MenuModAction(openingOf(menu),
                () -> true, () -> false, () -> true, () -> false, () -> { }, "设置测试机器输入上限");
        openToWork(work);
        assertTrue(work.tick(TICK) instanceof ActionStatus.Running);
        Problem problem = failureOf(driveToFinish(work));
        assertTrue(problem.kind() == Problem.Kind.STUCK);
        assertTrue(problem.message().contains("发包后未等到界面状态更新"));
    }

    @Test
    void 模组操作同步一直没就绪就报卡住且不发包() {
        ScriptedMenu menu = new ScriptedMenu();
        MenuModAction work = new MenuModAction(openingOf(menu),
                () -> false, () -> false, () -> { throw new AssertionError("不该发包"); },
                () -> true, () -> { }, "设置测试机器输入上限");
        openToWork(work);
        Problem problem = failureOf(driveToFinish(work));
        assertTrue(problem.kind() == Problem.Kind.STUCK);
        assertTrue(problem.message().contains("同步状态未就绪"));
    }

    // ---- 读数上的两处小查询 ----

    @Test
    void 读数查询按槽位号找背包匹配物与容器侧快照() {
        SlotSnapshot[] machine = { SlotSnapshot.empty(), itemOf("minecraft:iron_ingot") };
        SlotSnapshot[] player = emptySlots(36);
        player[2] = itemOf("minecraft:copper_ingot");
        player[7] = itemOf("minecraft:iron_ingot");
        MenuContent.Reading reading = readingOf(machine, player);

        assertEquals(machine.length + 7,
                reading.matchingPlayerSlotId(snap -> "minecraft:iron_ingot".equals(snap.key())));
        assertEquals(-1, reading.matchingPlayerSlotId(snap -> "minecraft:diamond".equals(snap.key())));
        assertEquals(SlotSnapshot.empty(), reading.containerSnapshot(0));
        assertEquals("minecraft:iron_ingot", reading.containerSnapshot(1).key());
        assertEquals(SlotSnapshot.empty(), reading.containerSnapshot(99));
    }
}
