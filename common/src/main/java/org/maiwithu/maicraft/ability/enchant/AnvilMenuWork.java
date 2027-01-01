// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.enchant;

import java.util.function.Consumer;
import java.util.function.Supplier;

import net.minecraft.core.component.DataComponents;

import org.maiwithu.maicraft.behavior.menu.MenuClicks;
import org.maiwithu.maicraft.behavior.menu.MenuContent;
import org.maiwithu.maicraft.behavior.menu.OpenedMenu;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.behavior.menu.action.MenuWork;
import org.maiwithu.maicraft.behavior.menu.take.TransferRun;
import org.maiwithu.maicraft.game.menu.MenuConfirmation;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TaskRecords;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 界面已打开的铁砧会话：左右各搬一件到铁砧，等成品与报价稳定；明确给出等级上限后才取成品，
 * 取出会花经验、可能磨损铁砧。关窗收场、同步等待与中途撒手走 {@link MenuWork} 的公共骨架，
 * 这里只写铁砧自己的步骤：费用与等级不在槽位里，报价仍直读铁砧界面本身，不走界面布局。
 * 两类收场不同：报价出不来、超上限这类先退回材料、等界面关上再按原因收场；
 * 已点取成品却没核实到入包的（界面变化、等不齐），界面不再动，直接交失败让人查背包。
 */
final class AnvilMenuWork extends MenuWork {
    private enum Step { LEFT, BOOK, NAME, QUOTE, CHECK, RETURN_BOOK, RETURN_LEFT }

    private final AnvilInput input;
    private final Supplier<AnvilQuote> read;
    private final Consumer<String> rename;
    private final TaskRecords records;
    private final TransferRun transfer;
    private Step step = Step.LEFT;
    private AnvilQuote quote;
    private int quiet;
    private int before;
    private Problem refusal;
    private String summary;
    /** 已点快速移动取成品、还没核对结清：此刻停不得，撒手前要把没确认的成品记下来，且只记一次。 */
    private boolean checking;

    AnvilMenuWork(AnvilInput input, OpenedMenu menu, Supplier<AnvilQuote> read, Consumer<String> rename,
                  TaskRecords records) {
        super(menu);
        this.input = input;
        this.read = read;
        this.rename = rename;
        this.records = records;
        transfer = new TransferRun(menu);
    }

    String summary() { return summary; }

    @Override protected ActionStatus work(TickContext tick) {
        if (!transfer.idle()) return move();
        if (menu().busy()) return ActionStatus.running();
        MenuContent.Reading open = menu().reading().orElse(null);
        AnvilQuote now = read.get();
        if (open == null || now == null || !menu().cursorEmpty()) {
            if (checking) unconfirmed();
            return ActionStatus.failed(Problem.of(Problem.Kind.TARGET_GONE, checking
                    ? "已点过铁砧成品，界面变化，未确认入包与经验，请先查看背包" : "铁砧界面已变化或光标上有物品"));
        }
        return switch (step) {
            case LEFT, BOOK -> load(open, step == Step.BOOK);
            case NAME, QUOTE -> inspect(open, now);
            case CHECK -> check(open, now);
            case RETURN_BOOK, RETURN_LEFT -> restore(open, step == Step.RETURN_BOOK);
        };
    }

    private ActionStatus load(MenuContent.Reading open, boolean book) {
        int slot = open.playerInventoryIndices().indexOf(book ? input.bookSlot() : input.slot());
        SlotSnapshot expected = book ? input.book() : input.left();
        int target = book ? 1 : 0;
        if (slot < 0 || !expected.sameIdentity(open.playerSnapshots().get(slot))
                || !open.containerSnapshots().get(target).isEmpty()
                || (!book && !open.containerSnapshots().get(1).isEmpty())) return changed();
        // 格号和菜单槽号按这次开窗的映射换算。整组原物也只搬一件。
        return begin(open.playerSlotIds().get(slot), open.containerSlotIds().get(target), open.playerSnapshots().get(slot));
    }

    private ActionStatus begin(int from, int to, SlotSnapshot stack) {
        transfer.begin(new TransferRun.Move(MenuClicks.exact(from, to, stack, 1),
                new TransferRun.Check.Normal(from, to, 1), "搬一件铁砧材料"));
        return move();
    }

    private ActionStatus move() {
        return transfer.tickAction(result -> {
            if (!(result instanceof TransferRun.MoveResult.Confirmed)) return changed();
            // 材料退回原格是收场前的最后一步，还完就关窗，按先记下的原因收场（预览模式没有原因，做成收场）。
            if (step == Step.RETURN_LEFT) return closeWith(refusal);
            return advance(switch (step) {
                case LEFT -> input.book().isEmpty() ? Step.NAME : Step.BOOK;
                case BOOK -> Step.NAME;
                case RETURN_BOOK -> Step.RETURN_LEFT;
                default -> throw new IllegalStateException("搬料阶段已结束");
            });
        });
    }

    private static boolean loaded(MenuContent.Reading open, int side, SlotSnapshot expected) {
        SlotSnapshot actual = open.containerSnapshots().get(side);
        return expected.isEmpty() ? actual.isEmpty() : actual.count() == 1 && expected.sameIdentity(actual);
    }

    private ActionStatus inspect(MenuContent.Reading open, AnvilQuote now) {
        if (!loaded(open, 0, input.left()) || !loaded(open, 1, input.book())) return changed();
        if (step == Step.NAME) {
            // 只合书时保留左侧原名。纯服务端角色没有界面文本框替它预填。
            var original = input.left().stack().get(DataComponents.CUSTOM_NAME);
            String name = input.name() != null ? input.name() : original == null ? null : original.getString();
            if (name != null && !now.named(name) && menu().submitModAction("填写铁砧名称", () -> rename.accept(name),
                    (context, pending) -> {
                        AnvilQuote live = read.get();
                        if (live == null) return MenuConfirmation.Outcome.DIVERGED;
                        return live.named(name) ? MenuConfirmation.Outcome.APPLIED : MenuConfirmation.Outcome.PENDING;
                    }, SYNC_WAIT_TICKS).isEmpty()) return ActionStatus.running();
            return advance(Step.QUOTE);
        }
        // 名字、成品、成本可能分包到达。每刻重新看报价，直到点击真正发出，任何变化都重新计数。
        quiet = now.matches(quote) ? quiet + 1 : 0;
        quote = now;
        if (!now.ready(input) || quiet < 3) {
            if (syncWaitElapsed()) {
                refusal = Problem.of(Problem.Kind.REFUSED_BY_GAME,
                        "铁砧未给出符合要求的稳定成品，末次显示 " + now.cost() + " 级，未取出");
                return returnMaterials();
            }
            return ActionStatus.running();
        }
        summary = "铁砧预览，" + AnvilQuote.describe(now.product().stack()) + "，需要 " + now.cost() + " 级";
        refusal = now.refusal(input.maxLevels());
        if (input.maxLevels() == null || refusal != null) return returnMaterials();
        before = quote.carried(open.playerSnapshots());
        if (!menu().quickMove(open.containerSlotIds().get(2))) return ActionStatus.running();
        checking = true;
        resetWait();
        return advance(Step.CHECK);
    }

    private ActionStatus returnMaterials() {
        return advance(input.book().isEmpty() ? Step.RETURN_LEFT : Step.RETURN_BOOK);
    }

    private ActionStatus restore(MenuContent.Reading open, boolean book) {
        // 预览或报价超限，把材料退回原格，保留下次指令所用的背包格号。
        int slot = open.playerInventoryIndices().indexOf(book ? input.bookSlot() : input.slot());
        int side = book ? 1 : 0;
        SlotSnapshot expected = book ? input.book() : input.left();
        if (slot < 0 || !loaded(open, side, expected)) return changed();
        SlotSnapshot to = open.playerSnapshots().get(slot);
        if (!to.isEmpty() && !expected.sameIdentity(to)) return changed();
        return begin(open.containerSlotIds().get(side), open.playerSlotIds().get(slot), open.containerSnapshots().get(side));
    }

    private ActionStatus check(MenuContent.Reading open, AnvilQuote now) {
        if (open.containerSnapshots().stream().anyMatch(s -> !s.isEmpty())
                || !quote.settled(now, before, open.playerSnapshots())) {
            if (syncWaitElapsed()) {
                unconfirmed();
                return ActionStatus.failed(Problem.of(Problem.Kind.STUCK, "已点过铁砧成品，材料、成品入包和经验未全部核实，请先查背包"));
            }
            return ActionStatus.running();
        }
        records.change(Change.of(Change.Kind.ITEM_CONSUMED, input.left().key(), 1));
        if (!input.book().isEmpty()) records.change(Change.of(Change.Kind.ITEM_CONSUMED, input.book().key(), 1));
        summary = "已取回 " + AnvilQuote.describe(quote.product().stack()) + "，花费 " + quote.spent() + " 级";
        records.change(new Change(Change.Kind.ITEM_GAINED, quote.product().key(), 1, summary));
        checking = false;
        return closeWith(null);
    }

    private ActionStatus changed() {
        return ActionStatus.failed(Problem.of(Problem.Kind.TARGET_GONE, "铁砧或背包里的材料与选定时不符，已停手"));
    }

    private ActionStatus advance(Step next) {
        step = next;
        return ActionStatus.progressed();
    }

    @Override public Interruptibility interruptibility() {
        return transfer.unsafeToStop() || !menu().cursorEmpty() || menu().busy() || checking
                ? Interruptibility.UNSAFE_TO_STOP : Interruptibility.WORKING;
    }

    private void unconfirmed() {
        // 失败结果先于关闭动作冻结，必须在交回失败前把已点取但未确认的成品记下来。
        records.unconfirmed(Change.of(Change.Kind.ITEM_GAINED, quote.product().key(), 1));
        checking = false;
    }

    @Override public void close() {
        if (checking) unconfirmed();
        transfer.abandon();
        super.close();
    }

    @Override protected String doing() {
        return "核对铁砧材料、名字与报价";
    }
}
