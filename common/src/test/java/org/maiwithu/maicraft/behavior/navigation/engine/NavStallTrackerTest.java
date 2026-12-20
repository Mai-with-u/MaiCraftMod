// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 停滞检测的离线测试：真前进持续刷新进展刻、原地不动到刻数即判停滞、
 * 每次位移都超过进展阈值却始终在单步小圈里来回摆的原地摆动也判停滞，合法原地作业重置摆动窗口。
 */
class NavStallTrackerTest {

    @Test
    void oscillationInPlaceCountsAsStalled() {
        NavStallTracker tracker = new NavStallTracker(240);
        // 在半格内左右来回摆：每次位移都超过 0.22 格的进展阈值，单靠位移刷新永远不算停滞。
        Vec3 left = new Vec3(0.5, 64.0, 0.5);
        Vec3 right = new Vec3(1.0, 64.0, 0.5);
        for (long tick = 0; tick < 100; tick++) {
            tracker.observePosition(tick % 2 == 0 ? left : right, tick);
        }
        assertTrue(tracker.isStepStalled(100), "原地来回摆动应被识别为停滞");
    }

    @Test
    void realForwardProgressNeverStalls() {
        NavStallTracker tracker = new NavStallTracker(240);
        // 每刻前进半格：正常赶路不触发停滞也不触发摆动判据。
        for (long tick = 0; tick < 200; tick++) {
            tracker.observePosition(new Vec3(0.5 + tick * 0.5, 64.0, 0.5), tick);
        }
        assertFalse(tracker.isStepStalled(200));
    }

    @Test
    void standingStillStallsAfterThreshold() {
        NavStallTracker tracker = new NavStallTracker(240);
        Vec3 spot = new Vec3(0.5, 64.0, 0.5);
        for (long tick = 0; tick < 100; tick++) {
            tracker.observePosition(spot, tick);
        }
        assertFalse(tracker.isStepStalled(44), "没到停滞刻数不算卡住");
        assertTrue(tracker.isStepStalled(45), "原地不动到停滞刻数应判卡住");
    }

    @Test
    void confirmProgressResetsOscillationWindow() {
        NavStallTracker tracker = new NavStallTracker(240);
        Vec3 left = new Vec3(0.5, 64.0, 0.5);
        Vec3 right = new Vec3(1.0, 64.0, 0.5);
        for (long tick = 0; tick < 50; tick++) {
            tracker.observePosition(tick % 2 == 0 ? left : right, tick);
        }
        // 挖格、开门这类合法原地作业确认进展后，摆动窗口重新起算，不把作业前的摆动记到作业后头上。
        tracker.confirmProgress(left, 50);
        for (long tick = 51; tick < 70; tick++) {
            tracker.observePosition(tick % 2 == 0 ? left : right, tick);
        }
        assertFalse(tracker.isStepStalled(70), "确认进展后窗口应重新起算");
        for (long tick = 71; tick < 105; tick++) {
            tracker.observePosition(tick % 2 == 0 ? left : right, tick);
        }
        assertTrue(tracker.isStepStalled(105), "重新起算后继续摆动满刻数仍应判停滞");
    }
}
