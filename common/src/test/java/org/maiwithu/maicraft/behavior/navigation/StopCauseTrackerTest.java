// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

/**
 * 停下原因记账的离线测试：请求停、被暂停、被让路三种来路各报各的，
 * 停稳后又被叫停或被暂停时归属跟着后来的来路改，续走时收回请求、回到默认。
 */
class StopCauseTrackerTest {

    private static final BlockPos FEET = new BlockPos(5, 64, 9);

    @Test
    void aFreshTrackerHasNoStopRequestAndSettlesAsRequested() {
        // 没人请求过停就直接收场的（排班把运行原地结算），按默认的自己叫的停报。
        var stops = new StopCauseTracker();
        assertFalse(stops.requested());
        assertEquals(WalkReport.StopCause.REQUESTED, stops.stoppedReport(FEET, false).stopCause());
    }

    @Test
    void aRequestedStopSettlesAsRequested() {
        var stops = new StopCauseTracker();
        stops.request(WalkReport.StopCause.REQUESTED);
        assertTrue(stops.requested());
        var settled = stops.stoppedReport(FEET, true);
        assertEquals(WalkReport.State.STOPPED, settled.state());
        assertEquals(WalkReport.StopCause.REQUESTED, settled.stopCause());
    }

    @Test
    void aPausedStopSettlesAsPaused() {
        // 目标被暂停（GoalRunner 暂停、生存需求插进来）的停报被暂停的停，恢复后调用方从原地接着走。
        var stops = new StopCauseTracker();
        stops.request(WalkReport.StopCause.PAUSED);
        assertTrue(stops.requested());
        assertEquals(WalkReport.StopCause.PAUSED, stops.stoppedReport(FEET, false).stopCause());
    }

    @Test
    void aYieldedStopSettlesAsYielded() {
        // 排班让路不是谁对这一趟叫的停：报被让路的停，调用方不把让路当取消结算。
        var stops = new StopCauseTracker();
        stops.request(WalkReport.StopCause.YIELDED);
        assertEquals(WalkReport.StopCause.YIELDED, stops.stoppedReport(FEET, false).stopCause());
    }

    @Test
    void stoppingAStoppedRunAgainRewritesTheCauseToRequested() {
        var stops = new StopCauseTracker();
        stops.request(WalkReport.StopCause.PAUSED);
        var stopped = stops.stoppedReport(FEET, false);
        var rewritten = stops.reassign(stopped, WalkReport.StopCause.REQUESTED);
        assertEquals(WalkReport.StopCause.REQUESTED, rewritten.stopCause());
        assertEquals(WalkReport.StopCause.REQUESTED, stops.stoppedReport(FEET, false).stopCause());
    }

    @Test
    void pausingAStoppedRunAgainRewritesTheCauseToPaused() {
        // 已停稳的运行又被暂停（收尾途中目标让位）：改记被暂停的停，恢复后从原地接着走。
        var stops = new StopCauseTracker();
        stops.request(WalkReport.StopCause.REQUESTED);
        var stopped = stops.stoppedReport(FEET, false);
        var rewritten = stops.reassign(stopped, WalkReport.StopCause.PAUSED);
        assertEquals(WalkReport.StopCause.PAUSED, rewritten.stopCause());
        // 改记归属不动请求标记：请求过停就还记着，没请求过也不冒充有。
        assertTrue(stops.requested());

        var withoutRequest = new StopCauseTracker();
        withoutRequest.reassign(withoutRequest.stoppedReport(FEET, false), WalkReport.StopCause.PAUSED);
        assertFalse(withoutRequest.requested());
    }

    @Test
    void resumingTakesBackTheRequestAndResetsTheCause() {
        var stops = new StopCauseTracker();
        stops.request(WalkReport.StopCause.PAUSED);
        stops.resume();
        assertFalse(stops.requested(), "续走收回停下请求");
        assertEquals(WalkReport.StopCause.REQUESTED, stops.stoppedReport(FEET, false).stopCause(),
                "下一趟的停重新记账，默认是自己叫的停");
    }
}
