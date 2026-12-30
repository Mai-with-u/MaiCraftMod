// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.inventory.containers;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntSupplier;

import org.maiwithu.maicraft.behavior.menu.MenuClicks;
import org.maiwithu.maicraft.behavior.menu.MenuContent;
import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.menu.OpenedMenu;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.behavior.menu.action.MenuWork;
import org.maiwithu.maicraft.behavior.menu.take.MachineTakePlan;
import org.maiwithu.maicraft.behavior.menu.take.TransferRun;
import org.maiwithu.maicraft.game.world.FluidBuckets;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;

/** 经机器流体输入格逐桶投料。满桶离手、机器倒空、空桶回包是三件分别核实的事。 */
public final class BucketFeed extends MenuWork implements FeedReport {
    private static final String EMPTY = "minecraft:bucket";

    /** 每次只放一个满桶，机器交回空桶后才拿回来。 */
    private enum Step { PUT, WAIT, TAKE }

    private final String menuType;
    private final IntSupplier inputSlot;
    private final IntSupplier returnSlot;
    private int slot;
    private int output;
    private int previousEmpty;
    private final Map<String, Integer> wanted;
    private final Map<String, Integer> accepted = new LinkedHashMap<>();
    private TransferRun run;
    private Step step = Step.PUT;
    private String bucket;
    private int returned;
    private int before;

    BucketFeed(MenuOpening opening, String menuType, IntSupplier inputSlot, IntSupplier returnSlot,
            Map<String, Integer> wanted) {
        super(opening, "没有打开机器的投料界面");
        this.menuType = menuType;
        this.inputSlot = inputSlot;
        this.returnSlot = returnSlot;
        this.wanted = new LinkedHashMap<>(wanted);
    }

    @Override protected void menuOpened(OpenedMenu opened) {
        // 升级格可能排在输入格之前，点开后从这份界面认流体输入格的实际编号。
        slot = inputSlot.getAsInt();
        output = returnSlot.getAsInt();
        run = new TransferRun(opened);
    }

    @Override protected ActionStatus work(TickContext tick) {
        MenuContent.Reading reading = menu().reading().orElse(null);
        if (reading == null) return closeWith(Problem.of(Problem.Kind.TARGET_GONE, "投料界面已关闭，未确认的桶不再重投"));
        if (!menuType.equals(reading.slots().menuTypeId()) || !reading.containerSlotIds().contains(slot)
                || !reading.containerSlotIds().contains(output)) {
            return closeWith(Problem.of(Problem.Kind.UNSUPPORTED, "当前界面里认不出这台机器的流体输入格"));
        }
        if (menu().busy()) return waiting("没有等到机器界面的点击确认");
        if (!run.idle()) return advance();
        if (!menu().cursorEmpty()) return closeWith(Problem.of(Problem.Kind.STUCK, "光标上还有物品，停止投桶"));
        return step == Step.WAIT ? checkBucket(reading) : put(reading);
    }

    // 对照原格的内容，不挪走原先留在机器里的东西，也不用快速移动让机器另选目标。
    private ActionStatus put(MenuContent.Reading reading) {
        bucket = wanted.entrySet().stream().filter(e -> e.getValue() > accepted.getOrDefault(e.getKey(), 0))
                .map(Map.Entry::getKey).findFirst().orElse(null);
        if (bucket == null) return closeWith(null);
        if (FluidBuckets.fluidIn(bucket).isEmpty()) {
            return closeWith(Problem.of(Problem.Kind.UNSUPPORTED, bucket + " 不是标准流体桶"));
        }
        SlotSnapshot old = reading.containerSnapshot(slot);
        if (!old.isEmpty()) {
            return closeWith(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE, "流体输入格里已有 " + old.key(),
                    "可用 machine_take 取出占位物品"));
        }
        int source = reading.matchingPlayerSlotId(item -> bucket.equals(item.key()));
        if (source < 0) return closeWith(Problem.of(Problem.Kind.NEED_ITEM, "背包里没有 " + bucket));
        SlotSnapshot held = reading.playerSnapshots().get(reading.playerSlotIds().indexOf(source));
        // 储罐把空桶堆到另一格。原有空桶仍归机器，取回时只拿本次新增的一只。
        SlotSnapshot returnedStack = reading.containerSnapshot(output);
        previousEmpty = EMPTY.equals(returnedStack.key()) ? returnedStack.count() : 0;
        before = carried(reading);
        run.begin(new TransferRun.Move(MenuClicks.exact(source, slot, held, 1),
                new TransferRun.Check.Machine(source, 1), "放入 " + bucket));
        return advance();
    }

    // 服务端可能同刻倒空，也可能稍后才处理。满桶仍在格里时不能据背包减少就报收水。
    private ActionStatus checkBucket(MenuContent.Reading reading) {
        SlotSnapshot input = reading.containerSnapshot(slot);
        SlotSnapshot now = reading.containerSnapshot(output);
        // 分格时还要看到满桶已离开输入格，防止把旁人放的空桶误当成收水。
        if ((output != slot && !input.isEmpty()) || now.isEmpty() || !EMPTY.equals(now.key())
                || now.count() != previousEmpty + 1 || carried(reading) != before - 1) {
            String seen = input.isEmpty() ? "输入格为空" : "输入格里是 " + input.key();
            return waiting(seen + "，未确认机器收下 " + bucket + " 里的流体");
        }
        accepted.merge(bucket, 1, Integer::sum);
        // 输出格不收回多拿的桶。三只起，右键取半也会带走机器原有的桶，留在原处交代。
        if (output != slot && now.count() > 2) {
            return closeWith(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE,
                    "流体已收下，输出格有 " + now.count() + " 只空桶，不能单取一只，留在原处"));
        }
        var take = MachineTakePlan.fromSlot(reading, output, now::sameIdentity, 1, "取回本次投料的空桶");
        if (take.isEmpty()) return closeWith(Problem.of(Problem.Kind.INVENTORY_FULL, "流体已收下，空桶留在机器里，背包装不下"));
        run.begin(take.get().move());
        step = Step.TAKE;
        resetWait();
        return advance();
    }

    private int carried(MenuContent.Reading reading) {
        return reading.playerSnapshots().stream().filter(s -> !s.isEmpty() && bucket.equals(s.key()))
                .mapToInt(SlotSnapshot::count).sum();
    }

    // 一笔点击没有结清只等回显，绝不重发。回收按背包侧实际增加的件数确认。
    private ActionStatus advance() {
        ActionStatus status = run.tickAction(result -> {
            // 满桶放下后原背包格可能立刻被捡到的东西占用。只在光标已空时继续核对
            // 所有满桶的总数和回收格的新空桶，绝不凭一次不一致就认定投料成功。
            if (step == Step.PUT && result instanceof TransferRun.MoveResult.Diverged && menu().cursorEmpty()) {
                step = Step.WAIT;
                return ActionStatus.progressed();
            }
            if (!(result instanceof TransferRun.MoveResult.Confirmed)) {
                return closeWith(Problem.of(Problem.Kind.STUCK, step == Step.TAKE
                        ? "机器已收下流体，未确认取回空桶" : "未确认满桶放进流体输入格"));
            }
            if (step == Step.TAKE) {
                returned++;
                step = Step.PUT;
            } else {
                step = Step.WAIT;
            }
            return ActionStatus.progressed();
        });
        if (status instanceof ActionStatus.Running running && !running.progressed()) return waiting("投桶时界面没有响应");
        resetWait();
        return status;
    }

    private ActionStatus waiting(String reason) {
        return syncWaitElapsed() ? closeWith(Problem.of(Problem.Kind.STUCK, reason)) : ActionStatus.running();
    }

    @Override public Interruptibility interruptibility() {
        return run != null && (!run.idle() || step != Step.PUT) ? Interruptibility.UNSAFE_TO_STOP : super.interruptibility();
    }

    @Override protected String doing() { return "向流体输入格投料并取回空桶"; }

    /** 按满桶种类记已经被机器倒空的数量，供存东西逐样结算。 */
    public Map<String, Integer> accepted() { return Map.copyOf(accepted); }

    @Override public int delivered() { return accepted.values().stream().mapToInt(Integer::intValue).sum(); }

    @Override public List<Change> recovered() {
        return returned == 0 ? List.of() : List.of(new Change(Change.Kind.ITEM_GAINED, EMPTY, returned, "投料后取回空桶"));
    }

    /** 已倒空的桶和回到背包的桶分别报，不把投料当产物。 */
    public String summary() {
        return summary(delivered(), returned);
    }

    /** 一趟补给或多趟搬运汇总都分别清点流体和空桶。 */
    public static String summary(long delivered, int returned) {
        return "机器已接收 " + delivered + " 桶流体，已取回 " + returned + " 个空桶";
    }

    @Override public List<String> notes() { return List.of(summary()); }
}
