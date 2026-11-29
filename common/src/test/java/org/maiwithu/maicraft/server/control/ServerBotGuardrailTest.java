// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.server.control.ServerBotGuardrail.DenyReason;
import org.maiwithu.maicraft.server.control.ServerBotGuardrail.SessionCheck;
import org.maiwithu.maicraft.server.control.ServerBotGuardrail.SleepTrigger;
import org.maiwithu.maicraft.server.control.ServerBotGuardrail.TimeWindow;
import org.maiwithu.maicraft.server.control.ServerBotGuardrail.WakeEvaluation;

/** 安全策略纯函数测试：时段白名单（含跨午夜）、时长上限、空闲超时、低 TPS 拒绝与禁止 Webhook 字段。 */
class ServerBotGuardrailTest {

    @Test
    void 每日与每周时段白名单及跨午夜窗口判定准确() {
        ServerBotGuardrail guardrail = new ServerBotGuardrail(
                "UTC",
                List.of(
                        TimeWindow.weekly(Set.of(DayOfWeek.MONDAY), LocalTime.of(9, 0), LocalTime.of(12, 0)),
                        TimeWindow.weekly(Set.of(DayOfWeek.FRIDAY), LocalTime.of(22, 0), LocalTime.of(2, 0))),
                3600, 1800, 15.0, true);

        // 2026-11-30 为周一
        assertTrue(guardrail.isWithinAllowedWindows(Instant.parse("2026-11-30T09:00:00Z")));
        assertTrue(guardrail.isWithinAllowedWindows(Instant.parse("2026-11-30T11:59:59Z")));
        assertFalse(guardrail.isWithinAllowedWindows(Instant.parse("2026-11-30T12:00:00Z")));
        // 2026-12-04 为周五，2026-12-05 为周六凌晨（延续周五晚间窗口）
        assertTrue(guardrail.isWithinAllowedWindows(Instant.parse("2026-12-04T23:30:00Z")));
        assertTrue(guardrail.isWithinAllowedWindows(Instant.parse("2026-12-05T01:59:00Z")));
        assertFalse(guardrail.isWithinAllowedWindows(Instant.parse("2026-12-05T02:00:00Z")));
    }

    @Test
    void 唤醒评估按时段与TPS拦截并收口请求时长() {
        ServerBotGuardrail guardrail = new ServerBotGuardrail(
                "UTC",
                List.of(TimeWindow.daily(LocalTime.of(8, 0), LocalTime.of(20, 0))),
                3600, 1200, 16.0, true);

        WakeEvaluation outside = guardrail.evaluateWake(Instant.parse("2026-11-29T21:00:00Z"), 20.0, 1800, 600);
        assertFalse(outside.allowed());
        assertEquals(DenyReason.OUTSIDE_ALLOWED_WINDOW, outside.denyReason());

        WakeEvaluation lowTps = guardrail.evaluateWake(Instant.parse("2026-11-29T10:00:00Z"), 14.5, 1800, 600);
        assertFalse(lowTps.allowed());
        assertEquals(DenyReason.LOW_TPS, lowTps.denyReason());

        WakeEvaluation clamped = guardrail.evaluateWake(Instant.parse("2026-11-29T10:00:00Z"), 19.5, 9999, 5000);
        assertTrue(clamped.allowed());
        assertEquals(3600, clamped.effectiveDurationSeconds());
        assertEquals(1200, clamped.effectiveIdleTimeoutSeconds());
    }

    @Test
    void 运行中会话巡检可准确识别最长时长空闲超时与离窗休眠() {
        ServerBotGuardrail guardrail = new ServerBotGuardrail(
                "UTC",
                List.of(TimeWindow.daily(LocalTime.of(8, 0), LocalTime.of(20, 0))),
                3600, 600, 15.0, true);
        Instant start = Instant.parse("2026-11-29T10:00:00Z");

        SessionCheck healthy = guardrail.evaluateRunningSession(
                Instant.parse("2026-11-29T10:05:00Z"), start, Instant.parse("2026-11-29T10:04:00Z"), 3600, 600);
        assertFalse(healthy.shouldSleep());
        assertEquals(3300, healthy.remainingDurationSeconds());
        assertEquals(540, healthy.remainingIdleSeconds());

        SessionCheck idle = guardrail.evaluateRunningSession(
                Instant.parse("2026-11-29T10:15:00Z"), start, Instant.parse("2026-11-29T10:04:00Z"), 3600, 600);
        assertEquals(SleepTrigger.IDLE_TIMEOUT, idle.trigger());

        SessionCheck maxDuration = guardrail.evaluateRunningSession(
                Instant.parse("2026-11-29T11:00:00Z"), start, Instant.parse("2026-11-29T10:59:00Z"), 3600, 600);
        assertEquals(SleepTrigger.MAX_DURATION_REACHED, maxDuration.trigger());

        SessionCheck leftWindow = guardrail.evaluateRunningSession(
                Instant.parse("2026-11-29T20:01:00Z"), Instant.parse("2026-11-29T19:50:00Z"),
                Instant.parse("2026-11-29T20:00:30Z"), 3600, 600);
        assertEquals(SleepTrigger.OUTSIDE_ALLOWED_WINDOW, leftWindow.trigger());
    }

    @Test
    void JSON往返保留策略并明确拒绝反向Webhook字段() {
        ServerBotGuardrail original = new ServerBotGuardrail(
                "Asia/Shanghai",
                List.of(TimeWindow.daily(LocalTime.of(9, 30), LocalTime.of(21, 30))),
                5400, 1500, 16.0, true);
        assertEquals(original, ServerBotGuardrail.fromJson(original.toJson(), ServerBotGuardrail.defaults()));

        JsonObject withWebhook = original.toJson();
        withWebhook.addProperty("webhook_url", "https://example.invalid/hook");
        assertThrows(IllegalArgumentException.class,
                () -> ServerBotGuardrail.fromJson(withWebhook, ServerBotGuardrail.defaults()));
    }
}
