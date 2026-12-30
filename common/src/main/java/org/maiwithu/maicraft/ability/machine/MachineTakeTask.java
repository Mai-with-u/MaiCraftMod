// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

import org.maiwithu.maicraft.ability.machine.spi.MachineFeeding;
import org.maiwithu.maicraft.ability.machine.spi.MachineType;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.menu.take.OutputLook;
import org.maiwithu.maicraft.game.world.ItemNameGlossary;
import org.maiwithu.maicraft.kernel.progress.ProgressTracker;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.ResultDetails;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Next;
import org.maiwithu.maicraft.kernel.task.PhasedTask;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 从机器里取东西的任务：认机器、交给机器类型的取法（点开界面把点名的那样东西拿进背包），按背包前后清点结算。
 * 拿几件记几件：机器里现成的不够时拿光现有的，按部分完成收场；一件没拿成时把失败的原因原样交回。
 */
final class MachineTakeTask extends PhasedTask<MachineTakeTask.Phase> {

    /** 认机器 → 点开界面取东西。 */
    enum Phase { RESOLVE, TAKE }

    private final MachineTakeInput input;
    private final MachineServices services;
    private final MachineTargets targets;
    /** 认出的机器。 */
    private MachineType type;
    private BlockPos cell;
    /** 取物的那一下：结算时读它交回的说明。 */
    private Action taking;
    /** 认机器那一刻背包里这样东西有几件：拿了几件按它与收场时的差算。 */
    private int carriedBefore;
    /** 收场时算出的账：拿进背包几件、过程中值得知道的事，进结果细节。 */
    private int settledTaken;
    private final List<String> settledNotes = new ArrayList<>();
    /** 下一刻要推进的动作：上一刻按现场备好，进入阶段时交给基类。 */
    private Action prepared;

    MachineTakeTask(MachineTakeInput input, MachineServices services) {
        super("从机器里取东西", Phase.RESOLVE, new ProgressTracker(1200, 3600));
        this.input = input;
        this.services = services;
        this.targets = new MachineTargets(services);
    }

    @Override protected Action enter(Phase phase) {
        Action next = prepared;
        prepared = null;
        return next;
    }

    @Override protected Next<Phase> tick(Phase phase, TickContext context) {
        return switch (phase) {
            case RESOLVE -> resolve();
            case TAKE -> take(context);
        };
    }

    // 认机器：目标那一格要有机器类型认领，且它的收料出货本事里答得上来取法；管道、分拣器这类给不出以不支持结束。
    private Next<Phase> resolve() {
        MachineTargets.Resolution resolved = targets.resolve(input.target());
        if (resolved instanceof MachineTargets.Resolution.DeadEnd dead) {
            return Next.fail(dead.problem());
        }
        MachineTargets.Resolution.Found found = (MachineTargets.Resolution.Found) resolved;
        BlockState state = found.state();
        if (state == null) {
            return Next.fail(Problem.of(Problem.Kind.UNREACHABLE,
                    "目标那一格还没加载，动不了机器", "先走近一点再试"));
        }
        type = services.claiming(state);
        cell = found.cell();
        if (type == null) {
            return Next.fail(services.unclaimedHere(state, "从机器里取东西"));
        }
        MachineFeeding feeding = type.feeding().orElse(null);
        Optional<Action> taking = feeding == null ? Optional.empty()
                : feeding.take(cell, input.item(), input.count(), input.permissions());
        return taking
                .map(action -> {
                    this.taking = action;
                    carriedBefore = services.world().carriedCount(new WantedItem(input.item()));
                    prepared = action;
                    return Next.go(Phase.TAKE, "点开" + type.name() + "的界面拿 " + input.item());
                })
                .orElseGet(() -> Next.fail(Problem.of(Problem.Kind.UNSUPPORTED,
                        type.name() + "的格子取不了东西：管道、分拣器这类没有能存取的格子，或这种机器没接取物方法")));
    }

    // 取物动作跑完按背包前后清点结算：机器类型自己的说明（点不中的、没能确认的）并进 notes。
    private Next<Phase> take(TickContext context) {
        return switch (runAction(context)) {
            case ActionStatus.Running running -> Next.stay();
            case ActionStatus.Done done -> settle(null);
            case ActionStatus.Failed failed -> settle(failed.problem());
        };
    }

    private Next<Phase> settle(Problem problem) {
        int got = Math.max(0, services.world().carriedCount(new WantedItem(input.item())) - carriedBefore);
        settledNotes.clear();
        int seen = 0;
        if (taking instanceof OutputLook look) {
            settledNotes.addAll(look.notes());
            seen = look.seen();
            // 背包增量包含走近途中捡到的同类物品，只认机器动作也确认的那部分。
            got = Math.min(got, look.taken());
        }
        settledTaken = got;
        if (got < input.count()) {
            settledNotes.add("要拿 " + input.count() + " 件，背包里多了 " + got + " 件"
                    + (seen > 0 && got < seen ? "（界面上看着有 " + seen + " 件）" : ""));
        }
        if (got > 0) {
            recordChange(Change.of(Change.Kind.ITEM_GAINED, input.item(), got));
        }
        if (got <= 0) {
            return problem == null
                    ? Next.fail(Problem.of(Problem.Kind.NOT_FOUND,
                    type.name() + "里一件 " + input.item() + " 都没拿出来"))
                    : Next.fail(problem);
        }
        String summary = ItemNameGlossary.append("从" + type.name() + "里拿出了 " + got + " 件 " + input.item()
                        + (got < input.count() ? "，机器里现成的只有这些" : ""),
                List.of(input.item()), services.localizedNames());
        if (problem != null) {
            return Next.done(TaskResult.builder(TaskResult.Status.PARTIAL, summary).problem(problem).build());
        }
        if (got < input.count()) {
            return Next.done(TaskResult.builder(TaskResult.Status.PARTIAL, summary)
                    .problem(Problem.of(Problem.Kind.STUCK,
                            "机器里现成的 " + input.item() + " 不够 " + input.count() + " 件"))
                    .build());
        }
        return Next.done(TaskResult.done(summary));
    }

    @Override protected ResultDetails details() {
        return new MachineTakeDetails(settledTaken, settledNotes);
    }

    @Override protected String describePhase(Phase value) {
        return switch (value) {
            case RESOLVE -> "认机器、备好取法";
            case TAKE -> "点开界面取东西";
        };
    }
}
