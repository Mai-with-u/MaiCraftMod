// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.survival;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.survival.SurvivalFakes.Situation;
import org.maiwithu.maicraft.kernel.event.TaskEvent;
import org.maiwithu.maicraft.kernel.event.TaskEventSink;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.TickResult;
import org.maiwithu.maicraft.kernel.task.Task;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.Urgency;

import net.minecraft.core.BlockPos;

/** 被挤住：贴着活体又几秒没挪窝才报，正常移动与身边没活体不报，报过后不连发。 */
class CrowdedNeedTest {

    private static final class RecordingEvents implements TaskEventSink {
        final List<String> messages = new ArrayList<>();

        @Override public void publish(TaskEvent.Kind kind, String message) { messages.add(message); }
    }

    private static TickContext at(long tick) { return TickContext.of(tick, null); }

    @Test
    void reportsAfterStayingPutNextToLivings() {
        SurvivalFakes.Situation squeezed = SurvivalFakes.calm().squeezedByLivings()
                .standingAt(new BlockPos(10, 64, 10));
        List<SurvivalSituation> script = new ArrayList<>();
        for (int i = 0; i <= CrowdedNeed.JAMMED_AFTER_TICKS + 1; i++) script.add(squeezed.build());
        CrowdedNeed need = new CrowdedNeed(SurvivalFakes.scripted(script.toArray(SurvivalSituation[]::new)),
                new RecordingEvents());
        for (long t = 1; t <= CrowdedNeed.JAMMED_AFTER_TICKS; t++) assertNull(need.urgency(at(t)), "不满三秒不算");
        assertNotNull(need.urgency(at(CrowdedNeed.JAMMED_AFTER_TICKS + 1)), "贴着活体三秒没挪窝：报");
    }

    @Test
    void normalMovementOrNoLivingsNeverReports() {
        // 正常移动：脚格每一刻都在换，不报。
        List<SurvivalSituation> moving = new ArrayList<>();
        for (int i = 0; i <= CrowdedNeed.JAMMED_AFTER_TICKS + 1; i++) {
            moving.add(SurvivalFakes.calm().squeezedByLivings().standingAt(new BlockPos(i, 64, 0)).build());
        }
        CrowdedNeed need = new CrowdedNeed(SurvivalFakes.scripted(moving.toArray(SurvivalSituation[]::new)),
                new RecordingEvents());
        for (long tick = 1; tick <= CrowdedNeed.JAMMED_AFTER_TICKS + 1; tick++) {
            assertNull(need.urgency(at(tick)), "一路在挪窝就不报");
        }
        // 身边没活体地站着不动：是原地待着，不是被挤住。
        List<SurvivalSituation> alone = new ArrayList<>();
        for (int i = 0; i <= CrowdedNeed.JAMMED_AFTER_TICKS + 1; i++) alone.add(SurvivalFakes.calm().build());
        CrowdedNeed idle = new CrowdedNeed(SurvivalFakes.scripted(alone.toArray(SurvivalSituation[]::new)),
                new RecordingEvents());
        for (long tick = 1; tick <= CrowdedNeed.JAMMED_AFTER_TICKS + 1; tick++) {
            assertNull(idle.urgency(at(tick)), "身边没活体不算被挤住");
        }
    }

    @Test
    void reportedOnceStaysQuietUntilCooledOrMoved() {
        Situation squeezed = SurvivalFakes.calm().squeezedByLivings().standingAt(new BlockPos(10, 64, 10));
        List<SurvivalSituation> script = new ArrayList<>();
        for (int i = 0; i <= CrowdedNeed.JAMMED_AFTER_TICKS + 1; i++) script.add(squeezed.build());
        RecordingEvents events = new RecordingEvents();
        CrowdedNeed need = new CrowdedNeed(SurvivalFakes.scripted(script.toArray(SurvivalSituation[]::new)), events);
        for (long t = 1; t <= CrowdedNeed.JAMMED_AFTER_TICKS; t++) need.urgency(at(t));
        long reportTick = CrowdedNeed.JAMMED_AFTER_TICKS + 1;
        assertNotNull(need.urgency(at(reportTick)));
        need.createTask(at(reportTick));
        // 同一个处境接着来：冷静期内不再报（逐刻都看，冷静期没过就是没有）。
        assertNull(need.urgency(at(reportTick + 1)), "刚报过不连发");
        for (long t = reportTick + 2; t < reportTick + CrowdedNeed.REPORT_COOLDOWN_TICKS; t++) {
            assertNull(need.urgency(at(t)), "冷静期内不再报");
        }
        // 冷静期过了、人还在原地：再报一次。
        assertNotNull(need.urgency(at(reportTick + CrowdedNeed.REPORT_COOLDOWN_TICKS)));
        need.createTask(at(reportTick + CrowdedNeed.REPORT_COOLDOWN_TICKS));
        // 上报的任务把处境说出去：读事件流的一方看得到这句话。
        Task created = need.createTask(at(reportTick + CrowdedNeed.REPORT_COOLDOWN_TICKS));
        created.start(at(reportTick + CrowdedNeed.REPORT_COOLDOWN_TICKS));
        var result = created.tick(at(reportTick + CrowdedNeed.REPORT_COOLDOWN_TICKS + 1));
        assertEquals(TaskResult.Status.DONE,
                ((TickResult.Finished) result).result().status());
        assertEquals(1, events.messages.size(), "上报任务发一句处境说明");
        assertFalse(events.messages.get(0).isEmpty());
    }
}
