// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import java.util.ArrayList;
import java.util.List;

import org.maiwithu.maicraft.kernel.progress.ProgressTracker;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.ResultDetails;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Next;
import org.maiwithu.maicraft.kernel.task.PhasedTask;
import org.maiwithu.maicraft.kernel.task.TickContext;

/** 一张生产单只占用一个角色，空手等机器时才让下一件事接手。 */
final class ProductionTask extends PhasedTask<ProductionTask.Phase> {
    /** 逐项推进到每台机器都交回结果。 */
    enum Phase { RUN }

    private final ProductionInput input;
    private final ProductionWork work;

    ProductionTask(ProductionInput input, MachineServices services) {
        // 每项自带动作卡住和等货上限，整单不能拿第一台的时限截掉后续正常运行的机器。
        super("多机生产", Phase.RUN, new ProgressTracker(Long.MAX_VALUE, Long.MAX_VALUE));
        this.input = input;
        this.work = new ProductionWork(input, services, records());
    }

    @Override protected Action enter(Phase phase) {
        return work;
    }

    @Override protected Next<Phase> tick(Phase phase, TickContext context) {
        return switch (runAction(context)) {
            case ActionStatus.Running running -> Next.stay();
            case ActionStatus.Failed failed -> Next.fail(failed.problem());
            case ActionStatus.Done done -> finishOrder();
        };
    }

    private Next<Phase> finishOrder() {
        int finished = 0;
        boolean partial = false;
        Problem cause = null;
        for (TaskResult result : work.results) {
            if (result.status() == TaskResult.Status.DONE) finished++;
            if (result.status() == TaskResult.Status.PARTIAL || !result.changes().isEmpty()) partial = true;
            if (cause == null) cause = result.problem();
        }
        String summary = "生产单完成 " + finished + " 项，共 " + work.results.length + " 项";
        if (finished == work.results.length) return Next.done(TaskResult.done(summary));
        if (cause == null) cause = Problem.of(Problem.Kind.STUCK, "生产单未全部完成");
        TaskResult.Status status = partial || finished > 0 ? TaskResult.Status.PARTIAL : TaskResult.Status.FAILED;
        return Next.done(TaskResult.builder(status, summary).problem(cause).build());
    }

    @Override protected List<String> remaining() {
        List<String> missing = new ArrayList<>();
        for (int i = 0; i < work.results.length; i++) {
            TaskResult result = work.results[i];
            if (result == null || result.status() != TaskResult.Status.DONE) {
                missing.add("第 " + (i + 1) + " 项 " + input.jobs().get(i).item());
            }
        }
        return missing;
    }

    @Override protected ResultDetails details() {
        List<ProductionDetails.Job> rows = new ArrayList<>();
        for (int i = 0; i < work.results.length; i++) {
            var job = input.jobs().get(i);
            var cell = job.cell();
            TaskResult result = work.results[i];
            if (result == null) result = TaskResult.cancelled("还未开工");
            String reason = result.problem() == null
                    ? (result.status() == TaskResult.Status.CANCELLED ? result.summary() : "")
                    : result.problem().message();
            rows.add(new ProductionDetails.Job(i + 1, cell.getX(), cell.getY(), cell.getZ(), job.item(), job.count(),
                    result.status(), reason, result.details() == ResultDetails.NONE ? null : result.details()));
        }
        return new ProductionDetails(List.copyOf(rows));
    }

    @Override protected String describePhase(Phase phase) {
        return "按生产单投料、回看与收货";
    }
}
