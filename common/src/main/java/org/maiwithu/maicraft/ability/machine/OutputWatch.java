// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import java.util.Optional;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;

import org.maiwithu.maicraft.ability.machine.MachineRunFacts.Watch;
import org.maiwithu.maicraft.ability.machine.MachineRunTask.Phase;
import org.maiwithu.maicraft.behavior.menu.take.OutputLook;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Next;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 产物出口的观察与收取：出口只有三种看法（画出来、同步过来的、弹到地上的），投料前记下出口基线，
 * 等产物盯出口的增长，到点把出好的收进背包，等的账与收的账都记在这里。
 */
final class OutputWatch {

    /** 所属的任务：读它的现场与输入，记变化与进展回它身上。 */
    private final MachineRunTask task;

    OutputWatch(MachineRunTask task) {
        this.task = task;
    }

    /** 等产物时多久看一眼出口。 */
    private static final int POLL_INTERVAL_TICKS = 20;

    /** 这么久没有新东西出炉，就当作不再出，如实结算；加工总有一个周期，长过它就该看读数了。 */
    static final int NO_GROWTH_LIMIT_TICKS = 20 * 60;

    /** 等产物的账：出口基线、新增、拿回数与时间点，都收在这里。 */
    final Watch watch = new Watch();
    /** 产物掉在地上的机器，产物落在哪一块；不掉地上的为 null。 */
    AABB dropArea;
    /** 出口在界面里、站在外面看不见：投料前先点开看一眼，投完料隔一个周期回去点开看。 */
    boolean menuExit;
    /** 开工前点开界面看出口的那一眼；接不上界面时为 null，等产物时就照读不到收手。 */
    private OutputLook peeking;
    /** 出口在界面里的回头看产物；别的出口为 null。 */
    private MenuOutputLookBack lookBack;
    /** 收产物的那一下：捡地上的交得出收了几件，别的按出口里出的件数算。 */
    Action collecting;

    /** 出口里目标物品现在有几件（掉地上的数那一块地）；没给目标物品或读不到按 0 算：等的是增长，基线之下不会误报。 */
    int outputCount(String itemId) {
        if (itemId == null) {
            return 0;
        }
        if (dropArea != null) {
            return task.services.world().itemsOnGround(dropArea, itemId);
        }
        return task.type.output(task.cell).stream()
                .filter(shown -> shown.itemId().equals(itemId))
                .mapToInt(shown -> shown.count())
                .sum();
    }

    // 出口在界面里、又要等出货时，投料线先经这里备好开工前看出口的那一眼：备好就转入看出口的阶段；
    // 不等出货就不花这一眼（wait=false 不会回头点数新产出），接不上界面就备不出，两种情况都让投料线照常往下走。
    Optional<Next<Phase>> preparePeek() {
        if (!menuExit || !task.input.waitForOutput()) {
            return Optional.empty();
        }
        peeking = task.services.interactions().lookIntoMenu(task.cell, task.input.item(), false, task.input.permissions())
                .orElse(null);
        if (peeking == null) {
            return Optional.empty();
        }
        task.prepareNextAction(peeking);
        return Optional.of(Next.go(Phase.PEEK, "开工前点开" + task.describeMachine() + "看一眼出口"));
    }

    // 开工前看一眼界面里的出口：原有几件记成起点，回头看时只算新出的；看不成就说不清原有几件，照常开工。
    Next<Phase> peek(TickContext context) {
        return switch (task.runActionOnce(context)) {
            case ActionStatus.Running running -> Next.stay();
            case ActionStatus.Done done -> {
                watch.baseline = peeking.seen();
                task.notes.addAll(peeking.notes());
                task.noteProgress("开工前出口里有 " + watch.baseline + " 件 " + task.input.item());
                yield task.feeds.afterPeek();
            }
            case ActionStatus.Failed failed -> {
                task.notes.add("开工前没看成出口（" + failed.problem().message() + "），出口里原有几件说不清，回头看到的都算这次的");
                yield task.feeds.afterPeek();
            }
        };
    }

    // 等产物：出口里目标物品的增长是进展；到量、到时限或久无新货就收，不等死。wait=false 时投料开机即直接收场。
    Next<Phase> waitForOutput(TickContext context) {
        if (task.input.item() == null) {
            return task.finishRun(true);
        }
        if (!task.input.waitForOutput()) {
            return task.feeds.finishWithoutWaiting();
        }
        if (menuExit) {
            return peeking == null ? unseenOutput() : lookBack(context);
        }
        long tick = context.gameTick();
        watch.lastTick = tick;
        if (watch.startTick < 0) {
            watch.startTick = tick;
            watch.lastGrowthTick = tick;
            watch.nextPollTick = tick;
        }
        if (tick >= watch.nextPollTick) {
            watch.nextPollTick = tick + POLL_INTERVAL_TICKS;
            int made = outputCount(task.input.item()) - watch.baseline;
            if (made > watch.produced) {
                watch.produced = made;
                watch.lastGrowthTick = tick;
                task.noteProgress("出口新增 " + made + " 件 " + task.input.item());
            }
        }
        if (watch.produced >= task.input.count()) {
            return Next.go(Phase.COLLECT, "出够了 " + watch.produced + " 件");
        }
        if (tick - watch.lastGrowthTick >= NO_GROWTH_LIMIT_TICKS) {
            task.notes.add("等了 " + NO_GROWTH_LIMIT_TICKS / 20 + " 秒没看到出口新增，机器读数："
                    + task.describeState(task.type.state(task.cell)));
            return Next.go(Phase.COLLECT, "久无新货，收手");
        }
        if (tick - watch.startTick >= (long) task.input.maxSeconds() * 20) {
            task.notes.add("等到 " + task.input.maxSeconds() + " 秒上限，出口观察到新增 " + watch.produced + " 件，机器读数："
                    + task.describeState(task.type.state(task.cell)));
            return Next.go(Phase.COLLECT, "到了等待上限，收手");
        }
        return Next.stay();
    }

    // 出口在界面里：交给回头看产物——等一个周期、点开看、出了就收；收手后按它交回的账结算。
    private Next<Phase> lookBack(TickContext context) {
        if (lookBack == null) {
            LookBackSchedule schedule = new LookBackSchedule(
                    LookBackSchedule.cycleTicks(task.recipe == null ? null : task.recipe.definition()), watch.baseline);
            lookBack = new MenuOutputLookBack(task.services.interactions(), task.cell, task.input.item(), task.input.count(),
                    task.input.collect(), task.input.permissions(), (long) task.input.maxSeconds() * 20, schedule);
            task.prepareNextAction(lookBack);
            return Next.go(Phase.WAIT, "隔一个加工周期回去点开" + task.describeMachine() + "看产物");
        }
        return switch (task.runActionOnce(context)) {
            case ActionStatus.Running running -> Next.stay();
            case ActionStatus.Done done -> settleLookBack(null);
            case ActionStatus.Failed failed -> settleLookBack(failed.problem());
        };
    }

    // 回头看收手：出了几件、收进背包几件、等了多久看了几回照它的账写；够数算完成，
    // 几回都没出、到了上限、看不成都按部分完成，附机器读数，交给 LLM 看是没电、没转还是配方不对。
    private Next<Phase> settleLookBack(Problem problem) {
        watch.produced = lookBack.produced();
        watch.collected = lookBack.collected();
        task.notes.addAll(lookBack.notes());
        if (watch.collected > 0) {
            task.noteChange(Change.of(Change.Kind.ITEM_GAINED, task.input.item(), watch.collected));
        }
        int preExistingCollected = Math.min(watch.baseline, Math.max(0, watch.collected - watch.produced));
        if (preExistingCollected > 0) {
            task.notes.add("收进背包的 " + watch.collected + " 件里有 " + preExistingCollected + " 件是开工前就在出口里的");
        }
        if (lookBack.leftInExit() > 0) {
            task.notes.add(lookBack.leftInExit() + " 件 " + task.input.item() + " 未收进背包"
                    + (task.input.collect() ? "（去向未确认）" : "（按要求不收）"));
        }
        String summary = MachineRunSummaries.outputSummary(task.describeMachine(), task.input, watch.produced, watch.collected,
                preExistingCollected)
                + "，投完料等了 " + lookBack.waitedTicks() / 20 + " 秒、回去点开看了 " + lookBack.looks() + " 回" + MachineRunSummaries.stockNote(task.services.world(), task.input, watch.produced);
        if (problem == null && lookBack.ending() == MenuOutputLookBack.Ending.ENOUGH) {
            return Next.done(TaskResult.done(summary));
        }
        String machine = task.describeState(task.type.state(task.cell)) + task.describeNetworks();
        Problem why = problem != null ? problem
                : lookBack.ending() == MenuOutputLookBack.Ending.NOTHING_NEW
                ? Problem.of(Problem.Kind.STUCK, "连着 " + LookBackSchedule.EMPTY_LOOKS_LIMIT
                        + " 回点开看都没看到出口新增 " + task.input.item() + "；机器读数：" + machine)
                : Problem.of(Problem.Kind.STUCK, "到了等待上限 " + task.input.maxSeconds() + " 秒，出口未见足量产物；机器读数：" + machine);
        return Next.done(TaskResult.builder(TaskResult.Status.PARTIAL, summary).problem(why).build());
    }

    // 收产物：拿得进背包就拿回，拿不进或不要了就留在出口，都如实写。
    Next<Phase> collect(TickContext context) {
        if (!task.input.collect() || watch.produced == 0) {
            if (!task.input.collect()) {
                task.notes.add("按要求未收取出口观察到的 " + watch.produced + " 件");
            }
            return task.finishRun(false);
        }
        if (task.currentAction() != null) {
            return switch (task.runActionOnce(context)) {
                case ActionStatus.Running running -> Next.stay();
                case ActionStatus.Done done -> {
                    settleCollected();
                    yield task.finishRun(false);
                }
                case ActionStatus.Failed failed -> {
                    task.notes.add("从出口拿东西没成：" + failed.problem().message());
                    yield task.finishRun(false);
                }
            };
        }
        // 掉在地上的走过去一件件捡，别的照机器类型的拿法（置物台空手右键、石磨空手右键收产物格）。
        Optional<Action> taking = dropArea != null
                ? task.services.interactions().pickUpFrom(dropArea, task.input.item()).map(look -> (Action) look)
                : task.feeding == null ? Optional.empty()
                : task.feeding.take(task.cell, task.input.item(), watch.produced, task.input.permissions());
        return taking
                .map(action -> {
                    task.prepareNextAction(action);
                    collecting = action;
                    return Next.go(Phase.COLLECT, dropArea != null ? "去捡机器旁边地上的 " + task.input.item()
                            : "从出口拿回 " + watch.produced + " 件");
                })
                .orElseGet(() -> {
                    task.notes.add("这台机器的出口拿不进背包");
                    return task.finishRun(false);
                });
    }

    // 收到了几件：捡地上的按背包清点交回的件数算（地上原有的同种东西也会一起捡起来），别的按出口里出的件数算。
    private void settleCollected() {
        int got = watch.produced;
        if (collecting instanceof OutputLook look) {
            got = look.taken();
            task.notes.addAll(look.notes());
            if (got < watch.produced) {
                task.notes.add("出了 " + watch.produced + " 件，捡进背包 " + got + " 件，其余去向未确认");
            }
        }
        watch.collected = got;
        if (got > 0) {
            task.noteChange(Change.of(Change.Kind.ITEM_GAINED, task.input.item(), got));
        }
    }

    // 出口在界面里、这一处却点不开界面看（没接上界面）：投料开机到此为止，不对着读不到的出口干等，也不说做好了；
    // 做没做好交给 LLM 之后打开界面看。
    private Next<Phase> unseenOutput() {
        task.notes.add(task.describeMachine() + "的出口在界面里，这里点不开界面看：料投进去了，做没做好之后用 use 打开它看");
        if (task.input.collect()) task.notes.add("出口读不到，这次没收产物");
        return Next.done(TaskResult.builder(TaskResult.Status.PARTIAL,
                        "料投进了" + task.describeMachine() + "，出口读不到，没等产物")
                .problem(Problem.of(Problem.Kind.UNSUPPORTED, task.describeMachine() + "的出口这里读不到，等不了产物；"
                        + "机器读数：" + task.describeState(task.type.state(task.cell)) + task.describeNetworks()))
                .build());
    }

    // 界面里的出口下一次回去点开看产物的时刻；没安排回看（出口看得见，或还没投完料）交不出时刻，按 -1 说。
    long nextLook() {
        return lookBack != null ? lookBack.nextLook() : -1;
    }

    // 回去点开看了几回：出口在界面里的机器投完料隔周期回去点开，站在旁边盯着的出口没有"回"，为 0。
    int looks() {
        return lookBack == null ? 0 : lookBack.looks();
    }

    // 等产物这一段已经开始：界面里的出口安排了回看，或站在旁边盯出口已记下开始时刻；
    // 投完料不等出货、出口读不到这类没真正等的收场不算。
    boolean startedWaiting() {
        return lookBack != null || watch.startTick >= 0;
    }

    // 等产物等了多久：回头看的按它的账，站在旁边盯着的按开始等到最后一次看出口。
    int waitedSeconds() {
        if (lookBack != null) {
            return (int) (lookBack.waitedTicks() / 20);
        }
        return watch.startTick < 0 ? 0 : (int) ((watch.lastTick - watch.startTick) / 20);
    }
}
