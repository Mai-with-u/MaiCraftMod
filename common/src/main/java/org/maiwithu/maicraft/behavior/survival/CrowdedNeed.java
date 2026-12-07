// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.survival;

import org.maiwithu.maicraft.kernel.event.TaskEvent;
import org.maiwithu.maicraft.kernel.event.TaskEventSink;
import org.maiwithu.maicraft.kernel.interrupt.SurvivalNeed;
import org.maiwithu.maicraft.kernel.progress.ProgressTracker;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.Next;
import org.maiwithu.maicraft.kernel.task.PhasedTask;
import org.maiwithu.maicraft.kernel.task.Task;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.Urgency;

import net.minecraft.core.BlockPos;

/**
 * 被挤住这项生存需求：身边贴着活体、又接连几秒挪不动窝时，把处境报出去——角色自己不会为此做动作
 * （往哪挤、挤不挤得开由现场决定），要的是让读事件流的一方知道"被其他生物挤在角落动不了"，
 * 不再把它当成主任务原地磨蹭。和太暗是同一类起居事：只找动作之间的空当插进来，不抢身体。
 *
 * <p>判据分两头读：身边有没有贴着的活体、脚所在哪一格由处境每刻取；"接连几秒没挪窝"由这里记着——
 * 挪了窝、身边不挤了、或中间隔了好几刻没看（任务被暂停）都从头再数。报过一次后十分钟内、
 * 人没挪出那一格前不再报，免得挤着的三分钟里一句处境连发几十遍。
 */
public final class CrowdedNeed implements SurvivalNeed {

    /** 身边贴着活体又这么久没挪窝才算被挤住（刻，三秒）：与换气给的三秒反应余量同档，转个身的时间都留够了。 */
    static final long JAMMED_AFTER_TICKS = 60;
    /** 相邻两刻间脚格挪动超过这个距离（格，水平）算挪了窝。 */
    static final double MOVED_SQR = 0.25;
    /** 报过一次后这么久内不再报（刻，十分钟），除非人已经挪出了报过的那一格。 */
    static final long REPORT_COOLDOWN_TICKS = 20L * 600;

    private final SurvivalSituation.SituationReader reader;
    private final TaskEventSink events;
    /** 被挤住的记账：开始时刻、上一刻的脚格；不挤了或隔了几刻没看就清。 */
    private long jammedSince = -1;
    private BlockPos lastSeen;
    private long lastSeenTick = -1;
    /** 上次上报的时刻与当时那一格：没挪出这一格、没到冷静期就不再报。 */
    private long lastReportTick = -1;
    private BlockPos reportedAt;

    public CrowdedNeed(SurvivalSituation.SituationReader reader, TaskEventSink events) {
        this.reader = reader;
        this.events = events;
    }

    @Override public String name() { return "被挤住"; }

    @Override
    public Urgency urgency(TickContext context) {
        SurvivalSituation situation = reader.read(context);
        if (situation == null) return null;
        long tick = context.gameTick();
        // 中间隔了好几刻没看（暂停、别的需求插进来）：时间线断了对不上，从头再数。
        if (lastSeenTick >= 0 && tick - lastSeenTick > 1) jammedSince = -1;
        BlockPos here = situation.feetPos();
        boolean stayed = lastSeen != null && here.distSqr(lastSeen) <= MOVED_SQR;
        if (!situation.touchingLivings()) {
            // 身边不挤了：不算被挤住，从头再数。
            jammedSince = -1;
        } else if (!stayed || jammedSince < 0) {
            // 刚贴上（不管是不是刚走到这儿）或第一刻看见：从这一刻起数。
            jammedSince = tick;
        }
        lastSeen = here;
        lastSeenTick = tick;
        if (jammedSince < 0 || tick - jammedSince < JAMMED_AFTER_TICKS) return null;
        boolean cooled = lastReportTick < 0 || tick - lastReportTick >= REPORT_COOLDOWN_TICKS
                || (reportedAt != null && here.distSqr(reportedAt) > MOVED_SQR);
        return cooled ? Urgency.SOON : null;
    }

    @Override
    public Task createTask(TickContext context) {
        lastReportTick = context.gameTick();
        reportedAt = lastSeen;
        jammedSince = -1;
        return new CrowdedReport(events);
    }

    /**
     * 被挤住的上报：不起手做任何动作，把处境说清就收场——读事件流的一方拿这句去理解主任务为什么原地没进展。
     */
    static final class CrowdedReport extends PhasedTask<CrowdedReport.Phase> {

        enum Phase { REPORT }

        private final TaskEventSink events;

        CrowdedReport(TaskEventSink events) {
            super("被挤住", Phase.REPORT, new ProgressTracker(Long.MAX_VALUE, Long.MAX_VALUE));
            this.events = events;
        }

        @Override protected Action enter(Phase phase) { return new Report(); }

        @Override
        protected Next<Phase> tick(Phase phase, TickContext context) {
            events.publish(TaskEvent.Kind.NEED_UNHANDLED,
                    "被其他生物挤在角落动不了：身边贴着活体、接连几秒挪不动窝，主任务看起来原地磨蹭多半是这个原因");
            return Next.done(TaskResult.done("被其他生物挤住动不了，处境已上报"));
        }

        @Override
        public Interruptibility interruptibility(TickContext context) {
            return Interruptibility.BETWEEN_ACTIONS;
        }

        private record Report() implements Action {
            @Override public ActionStatus tick(TickContext context) { return ActionStatus.running(); }
            @Override public String describe() { return "上报被挤住的处境"; }
        }
    }
}
