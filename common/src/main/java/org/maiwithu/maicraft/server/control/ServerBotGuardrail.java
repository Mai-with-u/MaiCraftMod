// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.control;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * 服务端角色运行安全策略：判断当前时刻是否在允许上线的时间窗口内、服务器 TPS 是否达标、单次在线时长上限，
 * 以及已上线会话是否到达自动休眠条件。
 *
 * <p>所有判断均为纯函数：只读传入的时刻、TPS 与策略字段并返回明确结论，不操作游戏对象，不做任何反向 Webhook 回调。
 * 允许时间窗口列表为空时表示不限时段；非空时按白名单生效，只有落在至少一个窗口内才放行。
 *
 * @param zoneId                    时间窗口所用的 IANA 时区标识，例如 {@code UTC} 或 {@code Asia/Shanghai}
 * @param allowedWindows            每日或每周允许上线的时间窗口白名单；空列表表示全天允许
 * @param maxSessionDurationSeconds 单次唤醒允许在线的最长秒数上限
 * @param idleTimeoutSeconds        无工具调用自动休眠的空闲秒数上限
 * @param minTps                    允许唤醒的最低服务器 TPS 门槛（0.0 到 20.0）
 * @param requireClientOffline      是否要求真人客户端离线才允许唤醒服务端角色
 */
public record ServerBotGuardrail(
        String zoneId,
        List<TimeWindow> allowedWindows,
        int maxSessionDurationSeconds,
        int idleTimeoutSeconds,
        double minTps,
        boolean requireClientOffline
) {
    /** 默认时区：统一使用 UTC，避免不同宿主机默认时区漂移导致时段判断不一致。 */
    public static final String DEFAULT_ZONE_ID = "UTC";
    /** 默认单次最长在线时长（2 小时）。 */
    public static final int DEFAULT_MAX_SESSION_DURATION_SECONDS = 7_200;
    /** 默认空闲自动休眠时长（30 分钟）。 */
    public static final int DEFAULT_IDLE_TIMEOUT_SECONDS = 1_800;
    /** 默认低 TPS 拒绝唤醒门槛。 */
    public static final double DEFAULT_MIN_TPS = 15.0;

    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm");
    private static final Set<String> FORBIDDEN_CALLBACK_KEYS = Set.of(
            "webhook", "webhooks", "webhook_url", "webhookUrl", "callback", "callback_url", "callbackUrl");

    public ServerBotGuardrail {
        Objects.requireNonNull(zoneId, "zoneId");
        if (zoneId.isBlank()) throw new IllegalArgumentException("zoneId 不能为空");
        ZoneId.of(zoneId);
        allowedWindows = allowedWindows == null ? List.of() : List.copyOf(allowedWindows);
        if (maxSessionDurationSeconds < 1) {
            throw new IllegalArgumentException("maxSessionDurationSeconds 必须为正整数：" + maxSessionDurationSeconds);
        }
        if (idleTimeoutSeconds < 1) {
            throw new IllegalArgumentException("idleTimeoutSeconds 必须为正整数：" + idleTimeoutSeconds);
        }
        if (Double.isNaN(minTps) || Double.isInfinite(minTps) || minTps < 0.0 || minTps > 20.0) {
            throw new IllegalArgumentException("minTps 必须在 0.0 到 20.0 之间：" + minTps);
        }
    }

    /** 返回默认安全策略：全天允许、最长在线 2 小时、空闲 30 分钟休眠、TPS 低于 15 拒绝唤醒。 */
    public static ServerBotGuardrail defaults() {
        return new ServerBotGuardrail(
                DEFAULT_ZONE_ID,
                List.of(),
                DEFAULT_MAX_SESSION_DURATION_SECONDS,
                DEFAULT_IDLE_TIMEOUT_SECONDS,
                DEFAULT_MIN_TPS,
                true);
    }

    /** 返回使用指定默认空闲超时秒数的默认安全策略。 */
    public static ServerBotGuardrail defaultsWithIdleTimeout(int idleTimeoutSeconds) {
        return new ServerBotGuardrail(
                DEFAULT_ZONE_ID,
                List.of(),
                DEFAULT_MAX_SESSION_DURATION_SECONDS,
                idleTimeoutSeconds,
                DEFAULT_MIN_TPS,
                true);
    }

    /** 解析后的时区对象。 */
    public ZoneId zone() {
        return ZoneId.of(zoneId);
    }

    /** 判断给定时点是否落在允许时段白名单内；白名单为空表示不限制时段。 */
    public boolean isWithinAllowedWindows(Instant now) {
        Objects.requireNonNull(now, "now");
        if (allowedWindows.isEmpty()) return true;
        ZonedDateTime zoned = now.atZone(zone());
        for (TimeWindow window : allowedWindows) {
            if (window.contains(zoned)) return true;
        }
        return false;
    }

    /**
     * 评估一次唤醒请求：先核对允许时段白名单，再核对服务器 TPS，最后把请求时长与空闲超时收口到策略上限内。
     */
    public WakeEvaluation evaluateWake(Instant now, double currentTps, Integer requestedDurationSeconds,
                                       Integer requestedIdleTimeoutSeconds) {
        Objects.requireNonNull(now, "now");
        if (requestedDurationSeconds != null && requestedDurationSeconds < 1) {
            throw new IllegalArgumentException("duration_seconds 必须为正整数：" + requestedDurationSeconds);
        }
        if (requestedIdleTimeoutSeconds != null && requestedIdleTimeoutSeconds < 1) {
            throw new IllegalArgumentException("idle_timeout_seconds 必须为正整数：" + requestedIdleTimeoutSeconds);
        }
        // 时段白名单拦截优先于 TPS 检查：不在服主允许的自玩时段内时直接拒绝唤醒。
        if (!isWithinAllowedWindows(now)) {
            return WakeEvaluation.denied(DenyReason.OUTSIDE_ALLOWED_WINDOW,
                    "当前时间不在服务端允许上线的时间窗口内（时区 " + zoneId + "）");
        }
        // 服务器负载过低时禁止拉起服务端角色，避免雪上加霜拖垮 TPS。
        if (currentTps < minTps) {
            return WakeEvaluation.denied(DenyReason.LOW_TPS,
                    String.format(Locale.ROOT, "当前服务器 TPS %.2f 低于允许唤醒门槛 %.2f", currentTps, minTps));
        }
        int effectiveDuration = requestedDurationSeconds == null
                ? maxSessionDurationSeconds
                : Math.min(requestedDurationSeconds, maxSessionDurationSeconds);
        int effectiveIdle = requestedIdleTimeoutSeconds == null
                ? idleTimeoutSeconds
                : Math.min(requestedIdleTimeoutSeconds, idleTimeoutSeconds);
        return WakeEvaluation.allowed(effectiveDuration, effectiveIdle);
    }

    /**
     * 评估运行中的服务端角色是否到达自动休眠条件，并计算剩余在线与空闲秒数。
     * 按时段外 -> 最长在线时长 -> 空闲超时顺序检查，先命中的原因先触发休眠。
     */
    public SessionCheck evaluateRunningSession(Instant now, Instant sessionStartedAt, Instant lastActivityAt,
                                               int effectiveDurationSeconds, int effectiveIdleTimeoutSeconds) {
        Objects.requireNonNull(now, "now");
        Objects.requireNonNull(sessionStartedAt, "sessionStartedAt");
        Objects.requireNonNull(lastActivityAt, "lastActivityAt");
        long elapsedSeconds = Math.max(0L, Duration.between(sessionStartedAt, now).getSeconds());
        long idleSeconds = Math.max(0L, Duration.between(lastActivityAt, now).getSeconds());
        long remainingDuration = Math.max(0L, effectiveDurationSeconds - elapsedSeconds);
        long remainingIdle = Math.max(0L, effectiveIdleTimeoutSeconds - idleSeconds);
        if (!isWithinAllowedWindows(now)) {
            return new SessionCheck(SleepTrigger.OUTSIDE_ALLOWED_WINDOW, remainingDuration, remainingIdle,
                    "已超出允许上线时段，应自动休眠");
        }
        if (elapsedSeconds >= effectiveDurationSeconds) {
            return new SessionCheck(SleepTrigger.MAX_DURATION_REACHED, 0L, remainingIdle,
                    "已达到本次最长在线时长上限（" + effectiveDurationSeconds + " 秒），应自动休眠");
        }
        if (idleSeconds >= effectiveIdleTimeoutSeconds) {
            return new SessionCheck(SleepTrigger.IDLE_TIMEOUT, remainingDuration, 0L,
                    "连续空闲达到 " + effectiveIdleTimeoutSeconds + " 秒，应自动休眠");
        }
        return new SessionCheck(SleepTrigger.NONE, remainingDuration, remainingIdle, null);
    }

    /** 序列化为 JSON 对象（供配置文件写入与 /control/schedule 接口返回）。 */
    public JsonObject toJson() {
        JsonObject json = new JsonObject();
        json.addProperty("zone_id", zoneId);
        JsonArray windows = new JsonArray();
        for (TimeWindow window : allowedWindows) {
            windows.add(window.toJson());
        }
        json.add("allowed_windows", windows);
        json.addProperty("max_session_duration_seconds", maxSessionDurationSeconds);
        json.addProperty("idle_timeout_seconds", idleTimeoutSeconds);
        json.addProperty("min_tps", minTps);
        json.addProperty("require_client_offline", requireClientOffline);
        return json;
    }

    /**
     * 校验 JSON 对象中不得夹带反向 Webhook 或回调字段：排程主控权归独立 Agent，MC 服务端不接受回调配置。
     */
    public static void rejectForbiddenCallbackKeys(JsonObject json) {
        Objects.requireNonNull(json, "json");
        for (String key : json.keySet()) {
            if (FORBIDDEN_CALLBACK_KEYS.contains(key)) {
                throw new IllegalArgumentException("MC 服务端不支持反向 Webhook 回调字段：" + key);
            }
        }
    }

    /**
     * 从 JSON 解析安全策略；兼容下划线与驼峰键名，明确拒绝任何 Webhook/回调字段。
     */
    public static ServerBotGuardrail fromJson(JsonObject json, ServerBotGuardrail fallback) {
        Objects.requireNonNull(json, "json");
        ServerBotGuardrail base = fallback == null ? defaults() : fallback;
        // 明确拒绝反向回调配置：排程主控权归独立 Agent，MC 服务端不做反向 Webhook。
        rejectForbiddenCallbackKeys(json);
        String zone = readString(json, "zone_id", "zoneId", base.zoneId());
        List<TimeWindow> windows = readWindows(json, base.allowedWindows());
        int maxDuration = readInt(json, "max_session_duration_seconds", "maxSessionDurationSeconds",
                base.maxSessionDurationSeconds());
        int idleTimeout = readInt(json, "idle_timeout_seconds", "idleTimeoutSeconds",
                base.idleTimeoutSeconds());
        double tps = readDouble(json, "min_tps", "minTps", base.minTps());
        boolean requireOffline = readBoolean(json, "require_client_offline", "requireClientOffline",
                base.requireClientOffline());
        return new ServerBotGuardrail(zone, windows, maxDuration, idleTimeout, tps, requireOffline);
    }

    private static List<TimeWindow> readWindows(JsonObject json, List<TimeWindow> fallback) {
        JsonElement raw = firstPresent(json, "allowed_windows", "allowedWindows");
        if (raw == null || raw.isJsonNull()) return fallback;
        if (!raw.isJsonArray()) throw new IllegalArgumentException("allowed_windows 必须是数组");
        List<TimeWindow> windows = new ArrayList<>();
        for (JsonElement element : raw.getAsJsonArray()) {
            if (!element.isJsonObject()) throw new IllegalArgumentException("时间窗口项必须是 JSON 对象");
            windows.add(TimeWindow.fromJson(element.getAsJsonObject()));
        }
        return windows;
    }

    private static JsonElement firstPresent(JsonObject json, String snake, String camel) {
        if (json.has(snake)) return json.get(snake);
        if (json.has(camel)) return json.get(camel);
        return null;
    }

    private static String readString(JsonObject json, String snake, String camel, String fallback) {
        JsonElement element = firstPresent(json, snake, camel);
        if (element == null || element.isJsonNull()) return fallback;
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException(snake + " 必须是字符串");
        }
        return element.getAsString().trim();
    }

    private static int readInt(JsonObject json, String snake, String camel, int fallback) {
        JsonElement element = firstPresent(json, snake, camel);
        if (element == null || element.isJsonNull()) return fallback;
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException(snake + " 必须是整数");
        }
        double value = element.getAsDouble();
        if (value != Math.floor(value) || value > Integer.MAX_VALUE || value < Integer.MIN_VALUE) {
            throw new IllegalArgumentException(snake + " 必须是有效整数");
        }
        return (int) value;
    }

    private static double readDouble(JsonObject json, String snake, String camel, double fallback) {
        JsonElement element = firstPresent(json, snake, camel);
        if (element == null || element.isJsonNull()) return fallback;
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException(snake + " 必须是数值");
        }
        return element.getAsDouble();
    }

    private static boolean readBoolean(JsonObject json, String snake, String camel, boolean fallback) {
        JsonElement element = firstPresent(json, snake, camel);
        if (element == null || element.isJsonNull()) return fallback;
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException(snake + " 必须是布尔值");
        }
        return element.getAsBoolean();
    }

    /**
     * 一段允许上线的时间窗口：按星期集合与本地起止时刻（左闭右开 {@code [start, end)}）判断。
     * 支持跨午夜窗口（例如 22:00 到 06:00）：次日凌晨延续前一日的星期判断。
     *
     * @param days  生效的星期集合；为空表示每天生效
     * @param start 窗口开始时刻（含）
     * @param end   窗口结束时刻（不含）
     */
    public record TimeWindow(Set<DayOfWeek> days, LocalTime start, LocalTime end) {
        public TimeWindow {
            days = days == null || days.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(days));
            Objects.requireNonNull(start, "start");
            Objects.requireNonNull(end, "end");
            if (start.equals(end)) {
                throw new IllegalArgumentException("时间窗口开始与结束时刻不能相同：" + start);
            }
        }

        /** 每天生效的时间窗口。 */
        public static TimeWindow daily(LocalTime start, LocalTime end) {
            return new TimeWindow(Set.of(), start, end);
        }

        /** 指定星期几生效的时间窗口。 */
        public static TimeWindow weekly(Set<DayOfWeek> days, LocalTime start, LocalTime end) {
            return new TimeWindow(days, start, end);
        }

        /** 判断指定带时区时刻是否落在本窗口内。 */
        public boolean contains(ZonedDateTime zoned) {
            LocalTime time = zoned.toLocalTime();
            DayOfWeek today = zoned.getDayOfWeek();
            if (start.isBefore(end)) {
                return matchesDay(today) && !time.isBefore(start) && time.isBefore(end);
            }
            // 跨午夜窗口（例如 22:00 - 06:00）：当天 start 之后算当天触发，次日 end 之前算前一天窗口的延续。
            DayOfWeek yesterday = today.minus(1);
            return (matchesDay(today) && !time.isBefore(start))
                    || (matchesDay(yesterday) && time.isBefore(end));
        }

        private boolean matchesDay(DayOfWeek day) {
            return days.isEmpty() || days.contains(day);
        }

        /** 序列化为 JSON 对象。 */
        public JsonObject toJson() {
            JsonObject json = new JsonObject();
            JsonArray dayArray = new JsonArray();
            days.stream().sorted().forEach(day -> dayArray.add(day.name()));
            json.add("days", dayArray);
            json.addProperty("start", TIME_FORMAT.format(start));
            json.addProperty("end", TIME_FORMAT.format(end));
            return json;
        }

        /** 从 JSON 对象解析时间窗口。 */
        public static TimeWindow fromJson(JsonObject json) {
            Set<DayOfWeek> parsedDays = EnumSet.noneOf(DayOfWeek.class);
            if (json.has("days") && !json.get("days").isJsonNull()) {
                if (!json.get("days").isJsonArray()) throw new IllegalArgumentException("days 必须是数组");
                for (JsonElement element : json.getAsJsonArray("days")) {
                    if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
                        throw new IllegalArgumentException("days 元素必须是星期字符串");
                    }
                    String raw = element.getAsString().trim().toUpperCase(Locale.ROOT);
                    try {
                        parsedDays.add(DayOfWeek.valueOf(raw));
                    } catch (IllegalArgumentException invalid) {
                        throw new IllegalArgumentException("无法识别的星期名：" + raw, invalid);
                    }
                }
            }
            LocalTime start = parseTime(json, "start");
            LocalTime end = parseTime(json, "end");
            return new TimeWindow(parsedDays, start, end);
        }

        private static LocalTime parseTime(JsonObject json, String key) {
            if (!json.has(key) || !json.get(key).isJsonPrimitive() || !json.get(key).getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException("时间窗口缺少合法字符串字段：" + key);
            }
            String text = json.get(key).getAsString().trim();
            try {
                return LocalTime.parse(text, TIME_FORMAT);
            } catch (DateTimeParseException invalid) {
                throw new IllegalArgumentException(key + " 必须使用 HH:mm 格式：" + text, invalid);
            }
        }
    }

    /** 唤醒被安全策略拒绝的原因。 */
    public enum DenyReason {
        /** 不在允许时段白名单内。 */
        OUTSIDE_ALLOWED_WINDOW,
        /** 服务器 TPS 低于允许唤醒门槛。 */
        LOW_TPS
    }

    /** 一次唤醒请求经过安全策略评估后的结论。 */
    public record WakeEvaluation(
            boolean allowed,
            DenyReason denyReason,
            String message,
            int effectiveDurationSeconds,
            int effectiveIdleTimeoutSeconds
    ) {
        static WakeEvaluation allowed(int durationSeconds, int idleTimeoutSeconds) {
            return new WakeEvaluation(true, null, null, durationSeconds, idleTimeoutSeconds);
        }

        static WakeEvaluation denied(DenyReason reason, String message) {
            return new WakeEvaluation(false, Objects.requireNonNull(reason, "reason"), message, 0, 0);
        }
    }

    /** 运行中会话的自动休眠触发原因。 */
    public enum SleepTrigger {
        /** 无需自动休眠。 */
        NONE,
        /** 离开允许上线的时间窗口。 */
        OUTSIDE_ALLOWED_WINDOW,
        /** 达到单次最长在线时长上限。 */
        MAX_DURATION_REACHED,
        /** 超过空闲超时阈值。 */
        IDLE_TIMEOUT
    }

    /** 运行中会话的巡检结论。 */
    public record SessionCheck(
            SleepTrigger trigger,
            long remainingDurationSeconds,
            long remainingIdleSeconds,
            String reason
    ) {
        /** 是否应当立即触发自动休眠。 */
        public boolean shouldSleep() {
            return trigger != SleepTrigger.NONE;
        }
    }
}
