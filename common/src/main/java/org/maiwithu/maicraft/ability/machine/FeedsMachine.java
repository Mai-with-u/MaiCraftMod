// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import org.maiwithu.maicraft.behavior.inventory.containers.BucketInput;
import org.maiwithu.maicraft.behavior.inventory.containers.BucketFeed;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Map;
import java.util.List;
import java.util.Optional;

import org.maiwithu.maicraft.ability.machine.spi.FeedPlan;
import org.maiwithu.maicraft.ability.machine.spi.FuelUse;
import org.maiwithu.maicraft.ability.machine.spi.MachineFeeding;
import org.maiwithu.maicraft.behavior.inventory.containers.FeedReport;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Next;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.ability.machine.MachineRunTask.Phase;

/**
 * 往机器里备料与投料的队与账：备料队按同名原料合并总量，投料队按计划逐格投放，
 * 投进去的账与过程中值得知道的事都收在这里，投料收场（燃料投完、不等出货）也从这里结算。
 */
final class FeedsMachine {

    /** 所属的任务：读它的现场与输入，记变化与进展回它身上。 */
    private final MachineRunTask task;

    FeedsMachine(MachineRunTask task) {
        this.task = task;
    }

    /** 备料队与投料队，按投料计划给的顺序从前往后走。 */
    final Deque<FeedPlan.Entry> toGather = new ArrayDeque<>();
    final Deque<FeedPlan.Entry> toFeed = new ArrayDeque<>();
    /** 选中的配方在这台机器上怎么投：每格几件、谁先投、机内冲突，一次解析成的计划值。 */
    FeedPlan plan;
    /** 投进去的账与过程中值得知道的事。 */
    final List<MachineRunDetails.Fed> fed = new ArrayList<>();
    /** 正在投的这一样料交得出实情时（扔进去这类不一定件件都进的投法）留着它，做完按实情记账。 */
    FeedReport feedReporting;
    BucketInput directInput;
    private BucketFeed directFeed;

    // 直接补水和配方备料都先扣掉身上已有的桶，只有直接补水在取回空桶后就收工。
    Next<Phase> prepareBuckets(BucketInput input) {
        directInput = input;
        FeedPlan.Entry buckets = new FeedPlan.Entry(task.input.item(), task.input.count(), false);
        toGather.add(buckets);
        toFeed.add(buckets);
        return Next.go(Phase.GATHER, "给" + task.describeMachine() + "备 " + buckets.count() + " 桶 " + buckets.item());
    }


    Next<Phase> queueIngredients() {
        task.notes.addAll(plan.notes());
        // 没有自动投料能力的机器（例如动力合成器阵列、管道等）在备料前直接明确失败，不白跑去备料。
        if (task.feeding == null && !plan.entries().isEmpty()) {
            return Next.fail(Problem.of(Problem.Kind.UNSUPPORTED,
                    task.describeMachine() + "不支持 machine_run 自动投料（没有自动投料方法）",
                    "如该机器支持配置格位请改用 machine_configure，否则改用 use 或漏斗/管道手动投料"));
        }
        // 备料队按同名原料合并总量一次拿齐，投料队保留原计划的逐格投放条目，两段职责彻底分离。
        toGather.clear();
        toFeed.clear();
        toGather.addAll(MachineIngredients.consolidateForGather(plan.entries()));
        toFeed.addAll(plan.entries());
        // 机内仍占着与这条配方不兼容的物品（腾空过但没腾干净）：备料前直接如实说明，不白跑一趟拿料。
        if (plan.conflict().isPresent()) {
            return Next.fail(cannotFeedProblem(plan.conflict().get()));
        }
        // 现场机器朝向不对、缺少配套台位这类摆法原因，备料前如实说明，不白跑一趟拿料。
        String probe = toGather.isEmpty() ? task.input.item() : toGather.peek().item();
        if (probe != null && task.feeding != null) {
            Optional<String> blocked = task.feeding.whyCannotFeed(task.cell, probe);
            if (blocked.isPresent()) {
                return Next.fail(cannotFeedProblem(blocked.get()));
            }
        }
        // 不等待出货（wait=false）时不会回头点数新产出，省去开工前打开界面看出口基线的多余动作。
        if (task.output.menuExit && task.input.waitForOutput()) {
            task.output.peeking = task.services.interactions().lookIntoMenu(task.cell, task.input.item(), false, task.input.permissions())
                    .orElse(null);
            if (task.output.peeking != null) {
                task.prepared = task.output.peeking;
                return Next.go(Phase.PEEK, "开工前点开" + task.describeMachine() + "看一眼出口");
            }
        }
        return afterPeek();
    }

    Next<Phase> afterPeek() {
        return Next.go(toGather.isEmpty() ? Phase.SWITCH : Phase.GATHER,
                toGather.isEmpty() ? "不用再往机器里补料，去开机或等产物" : "备投料要的东西");
    }

    // 备料：备料队已按同名原料合并成总量，先扣掉角色随身已有的件数，够数直接跳过，差一点一次性补齐差额。
    Next<Phase> gather(TickContext context) {
        if (task.currentAction() != null) {
            return switch (task.runActionOnce(context)) {
                case ActionStatus.Running running -> Next.stay();
                case ActionStatus.Done done -> {
                    toGather.poll();
                    yield Next.go(toGather.isEmpty() ? Phase.FEED : Phase.GATHER,
                            toGather.isEmpty() ? "料备齐了" : "拿到了一样料，接着备下一样");
                }
                case ActionStatus.Failed failed -> Next.fail(Problem.of(Problem.Kind.NEED_ITEM,
                        "备投料要的东西没拿齐：" + failed.problem().message(),
                        failed.problem().suggestion()));
            };
        }
        while (!toGather.isEmpty()) {
            FeedPlan.Entry next = toGather.peek();
            WantedItem wanted = new WantedItem(next.item());
            int available = Math.max(0, task.services.world().carriedCount(wanted));
            int missing = next.count() - available;
            if (missing <= 0) {
                toGather.poll();
                task.noteProgress("身上已有 " + next.item() + " ×" + available + "，够投 " + next.count() + " 件");
                continue;
            }
            task.prepared = task.services.needs().actionFor(new ItemRequest(wanted, missing,
                    "投进机器的料"), task.input.permissions(), task.taskRecords());
            return Next.go(Phase.GATHER, available > 0
                    ? "身上已有 " + next.item() + " ×" + available + "，再去补 " + missing + " 件"
                    : "去拿 " + next.item() + " ×" + missing);
        }
        return Next.go(Phase.FEED, "料备齐了");
    }

    // 投料：交给机器类型的投法（手持右键顶面、放进输入槽），投好一样记一样；
    // 现场朝向不对或缺配套台位导致给不出投法的，按现场摆法原因报 NOT_POSSIBLE_HERE；
    // 连摆法原因都没有的是联动认领了机器但没接投料方法，如实按 UNSUPPORTED 说，不再误报成机器不收这种物品。
    Next<Phase> feed(TickContext context) {
        if (task.currentAction() != null) {
            return switch (task.runActionOnce(context)) {
                case ActionStatus.Running running -> Next.stay();
                case ActionStatus.Done done -> {
                    if (directFeed != null) yield finishBuckets(null);
                    settleFeed(toFeed.poll());
                    yield Next.go(toFeed.isEmpty() ? Phase.SWITCH : Phase.FEED,
                            toFeed.isEmpty() ? (task.fuelRun ? "燃料投完了" : "投料完了，开机") : "投进去一样，接着投下一样");
                }
                case ActionStatus.Failed failed -> {
                    // 投到一半满了或没取回空桶时，已经收下的流体和取回的空桶仍然入账。
                    if (directFeed != null) yield finishBuckets(failed.problem());
                    if (feedReporting instanceof BucketFeed buckets && buckets.delivered() > 0) {
                        settleFeed(toFeed.poll());
                        yield task.stop(failed.problem());
                    }
                    // 取回残留物后燃料也可能放不进去，背包已增加的照样入账。
                    if (feedReporting != null) feedReporting.recovered().forEach(task::noteChange);
                    yield task.stop(failed.problem());
                }
            };
        }
        FeedPlan.Entry next = toFeed.peek();
        if (next == null) {
            return Next.go(Phase.SWITCH, "投料完了，开机");
        }
        if (directInput != null) {
            directFeed = directInput.feed(task.cell, Map.of(next.item(), next.count()), task.input.permissions());
            task.prepared = directFeed;
            feedReporting = directFeed;
            return Next.go(Phase.FEED, "逐桶补给" + task.describeMachine());
        }
        // 这种机器根本没有投料本事（管道、线缆格）：与给不出投法一样按"投不了"如实收场。
        Optional<Action> offering = task.feeding == null ? Optional.empty()
                : task.feeding.feed(task.cell, next, task.input.permissions());
        return offering
                .map(action -> {
                    task.prepared = action;
                    feedReporting = action instanceof FeedReport report ? report : null;
                    return Next.go(Phase.FEED, "把 " + next.item() + " 投进" + task.describeMachine());
                })
                .orElseGet(() -> {
                    Optional<String> blocked = task.feeding == null ? Optional.empty()
                            : task.feeding.whyCannotFeed(task.cell, next.item());
                    return task.stop(blocked
                            .map(this::cannotFeedProblem)
                            .orElseGet(() -> Problem.of(Problem.Kind.UNSUPPORTED,
                                    task.describeMachine() + "投不了 " + next.item() + "：联动认得这台机器，但还没接它的投料方法",
                                    "用 use 打开它的界面手动放料试试")));
                });
    }

    private Next<Phase> finishBuckets(Problem problem) {
        if (directFeed.delivered() > 0) settleFeed(toFeed.poll());
        String summary = task.withNameGlossary(
                task.describeMachine() + "补给 " + task.input.item() + "，" + directFeed.summary(),
                task.input.item() == null ? List.of() : List.of(task.input.item()));
        if (problem == null) return Next.done(TaskResult.done(summary));
        if (directFeed.delivered() == 0) return Next.fail(problem);
        return Next.done(TaskResult.builder(TaskResult.Status.PARTIAL, summary).problem(problem).build());
    }

    Problem cannotFeedProblem(String why) {
        return Problem.of(Problem.Kind.NOT_POSSIBLE_HERE, task.describeMachine() + "现在没法投料：" + why);
    }

    // 一样料投完记账：投法交得出实情（扔进去的）按进去的件数记，没进去的在哪写进说明；
    // 一下就整份放好的（手持右键放上置物台）按要投的件数记。没进去的不重投，交给 LLM 看说明再定。
    MachineRunDetails.Fed settleFeed(FeedPlan.Entry asked) {
        int count = feedReporting == null ? asked.count() : feedReporting.delivered();
        if (feedReporting != null) {
            feedReporting.recovered().forEach(task::noteChange);
            // 直接补给的结果已在摘要中列出，按配方加工才需要在说明里保留这笔投料。
            if (directFeed == null) task.notes.addAll(feedReporting.notes());
            feedReporting = null;
        }
        MachineRunDetails.Fed settled = new MachineRunDetails.Fed(asked.item(), count);
        fed.add(settled);
        if (count > 0) {
            task.noteChange(new Change(Change.Kind.ITEM_CONSUMED, asked.item(), count, "投进了" + task.describeMachine()));
        }
        task.noteProgress(count == asked.count() ? "投进了 " + asked.item() + " ×" + count
                : "要投 " + asked.item() + " ×" + asked.count() + "，进去了 " + count + " 件");
        return settled;
    }

    String describeFed() {
        List<String> parts = new ArrayList<>();
        for (MachineRunDetails.Fed item : fed) {
            parts.add(item.item() + " ×" + item.count());
        }
        return String.join("、", parts);
    }

    /** 投进去的各料注册 ID，按投放先后：投料收场摘要的物品名对照行按它出。 */
    List<String> fedItemIds() {
        return fed.stream().map(MachineRunDetails.Fed::item).toList();
    }

    int deliveredCount() {
        return fed.stream().mapToInt(MachineRunDetails.Fed::count).sum();
    }

    // 燃料投完：要的都进去了算完成；燃料格放不下的按部分完成，读数照给，发电没发电由读数与 LLM 再看。
    Next<Phase> finishFuel() {
        int delivered = deliveredCount();
        String line = task.withNameGlossary("往" + task.describeMachine() + "里投了 " + delivered + " 件 "
                        + task.input.item() + " 当燃料；机器读数："
                        + task.describeState(task.type.state(task.cell)) + task.describeNetworks(),
                task.input.item() == null ? List.of() : List.of(task.input.item()));
        if (delivered >= task.input.count()) {
            return Next.done(TaskResult.done(line));
        }
        return Next.done(TaskResult.builder(TaskResult.Status.PARTIAL, line)
                .problem(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE,
                        "要投 " + task.input.count() + " 件，燃料格只放进去 " + delivered + " 件",
                        "燃料格满了就等它烧掉一些再投，或少投几件"))
                .build());
    }

    // 投料开机即走（wait=false）：不进入轮询或回头看等待，跳过本次收货，附上预估加工周期与机器读数方便调用方配 timer 回头来取。
    Next<Phase> finishWithoutWaiting() {
        String cycleHint = MachineRunSummaries.describeCycleHint(task.recipe, task.batches);
        task.notes.add(task.input.collect()
                ? "wait=false 不等待出货，已跳过本次收货，可配 timer 稍后自行来取"
                : "wait=false 不等待出货，不收产物，可配 timer 稍后查看");
        task.notes.add(cycleHint + "（按配方或常规周期估，实际受加速升级与转速影响）");
        String machine = task.describeState(task.type.state(task.cell)) + task.describeNetworks();
        boolean fedAny = fed.stream().anyMatch(entry -> entry.count() > 0);
        String summary = MachineRunSummaries.noWaitSummary(task.describeMachine(), fedAny, task.input.collect(), cycleHint, machine);
        return Next.done(TaskResult.done(summary));
    }
}
