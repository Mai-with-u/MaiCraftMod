// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.maiwithu.maicraft.kernel.child.ChildTaskAction;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.CloseReason;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TaskRecords;
import org.maiwithu.maicraft.kernel.task.TickContext;

/** 只有手上那件事推进动作，关着界面的其他机器只记回看时刻和实际重叠的等待。 */
final class ProductionWork implements Action {
    private final ProductionInput input;
    private final MachineServices services;
    private final TaskRecords records;
    private final MachineRunTask[] tasks;
    private final ChildTaskAction[] children;
    final TaskResult[] results;
    private int current = -1;
    private int settled;
    private int failed;
    private String dimension;
    private boolean stopping;
    private long wake = -1;

    ProductionWork(ProductionInput input, MachineServices services, TaskRecords records) {
        this.input = input;
        this.services = services;
        this.records = records;
        int n = input.jobs().size();
        tasks = new MachineRunTask[n];
        children = new ChildTaskAction[n];
        results = new TaskResult[n];
    }

    @Override public ActionStatus tick(TickContext context) {
        long now = context.gameTick();
        if (current < 0 && !stopping && now >= wake) {
            var spot = services.world().playerSpot().orElse(null);
            if (spot == null || dimension != null && !dimension.equals(spot.dimension())) {
                // 同坐标在另一个维度不是刚投过料的机器，结清所有尚未收手的任务。
                close();
                return ActionStatus.failed(Problem.of(Problem.Kind.UNREACHABLE, "角色已不在生产单所在的维度"));
            }
            dimension = spot.dimension();
            current = pick(now, spot);
            if (current >= 0 && tasks[current] == null) {
                var job = input.jobs().get(current);
                tasks[current] = new MachineRunTask(job.run(dimension, input.maxSeconds(), input.permissions()), services);
                children[current] = new ChildTaskAction(tasks[current], records);
            }
        }
        for (int i = 0; i < tasks.length; i++) {
            if (i != current && tasks[i] != null && results[i] == null) {
                // 到点没能立刻回看只算实际延误，不再把它当作预计加工窗口。
                tasks[i].waiting(now, current >= 0 && now < tasks[i].nextLook());
            }
        }
        if (current < 0) return ActionStatus.running();
        ChildTaskAction child = children[current];
        ActionStatus status = child.tick(context);
        if (status instanceof ActionStatus.Done) {
            TaskResult result = child.settle();
            settle(current, result);
            current = -1;
            skipDependants();
            return settled == (1 << tasks.length) - 1 ? ActionStatus.done() : ActionStatus.progressed();
        }
        // 刚设好下一次回看的时刻，留下原任务。到点续同一眼，不重新开始投料。
        if (!stopping && tasks[current].nextLook() > now) current = -1;
        return status;
    }

    private int pick(long now, MachineWorldView.Spot spot) {
        wake = -1;
        int due = -1;
        long earliest = Long.MAX_VALUE;
        long[] waiting = new long[tasks.length];
        Arrays.fill(waiting, -1);
        for (int i = 0; i < tasks.length; i++) {
            if (tasks[i] == null || results[i] != null) continue;
            long look = tasks[i].nextLook();
            waiting[i] = Math.max(0, look - now);
            if (look < earliest) {
                earliest = look;
                due = i;
            }
        }
        if (earliest <= now) return due;
        var estimate = new MachineRunExperience(services);
        List<ProductionSchedule.Work> jobs = new ArrayList<>();
        for (int i = 0; i < tasks.length; i++) {
            var job = input.jobs().get(i);
            jobs.add(tasks[i] == null && results[i] == null ? estimate.estimate(job)
                    : new ProductionSchedule.Work(job.cell(), job.after(), 0, 0, 1));
        }
        int next = ProductionSchedule.choose(jobs, settled, waiting, spot.pos()).first();
        if (next >= 0 && tasks[next] == null) return next;
        // 全在等，不每刻重查一遍配方。醒来只去复查，时间到了并不表示出了货。
        wake = earliest;
        return -1;
    }

    private void settle(int index, TaskResult result) {
        results[index] = result;
        settled |= 1 << index;
        if (result.status() != TaskResult.Status.DONE) failed |= 1 << index;
    }

    private void skipDependants() {
        int previous;
        do {
            previous = failed;
            for (int i = 0; i < tasks.length; i++) {
                int missing = input.jobs().get(i).after() & failed;
                if (results[i] != null || missing == 0) continue;
                int number = Integer.numberOfTrailingZeros(missing) + 1;
                settle(i, TaskResult.cancelled("前置任务第 " + number + " 项未完成，没有开工"));
            }
        } while (previous != failed);
    }

    @Override public Interruptibility interruptibility(TickContext context) {
        return current < 0 ? Interruptibility.BETWEEN_ACTIONS : children[current].interruptibility(context);
    }

    @Override public void pause() {
        stopping = false;
        wake = -1;
        if (current >= 0) children[current].pause();
    }

    @Override public boolean stopSafely() {
        stopping = current >= 0 && children[current].stopSafely();
        return stopping;
    }

    @Override public boolean stoppedSafely() {
        return current < 0 || children[current].stoppedSafely();
    }

    @Override public void close() {
        for (int i = 0; i < children.length; i++) {
            if (children[i] == null || results[i] != null) continue;
            // 子任务先将变化并到生产单，再取它已经结算的读数。背包里没有的货不报已收到。
            children[i].close();
            settle(i, tasks[i].close(CloseReason.CANCELLED));
        }
    }

    @Override public String describe() {
        return current < 0 ? "等机器到点回看" : "第 " + (current + 1) + " 项，" + children[current].describe();
    }
}
