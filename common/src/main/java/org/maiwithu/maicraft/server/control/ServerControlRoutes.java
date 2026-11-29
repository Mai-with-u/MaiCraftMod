// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.control;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.OnlineState;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.SessionSummary;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.SleepMode;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.SleepRequest;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.SleepResult;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.SleepStatus;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.StatusSnapshot;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.WakeRequest;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.WakeResult;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.WakeStatus;
import org.maiwithu.maicraft.server.control.ServerBotGuardrail.DenyReason;
import org.maiwithu.maicraft.server.control.ServerBotGuardrail.WakeEvaluation;

/**
 * 服务端角色管理路由：实现 {@code GET /control/status}、{@code POST /control/wake}、
 * {@code POST /control/sleep} 与 {@code GET/PUT /control/schedule} 四个受保护 REST 端点。
 *
 * <p>本类不绑定具体的 HTTP 服务器实现，只把请求方法、路径与正文映射成带状态码的 JSON 回复，
 * 由启动层挂载到内嵌 MCP 服务同端口的受保护前缀上，复用统一的停服检查、来源检查与 Bearer 鉴权。
 */
public final class ServerControlRoutes {
    /** 挂载在内嵌 HTTP 服务上的受保护路径前缀。 */
    public static final String PREFIX = "/control";

    private static final String PATH_STATUS = "/control/status";
    private static final String PATH_WAKE = "/control/wake";
    private static final String PATH_SLEEP = "/control/sleep";
    private static final String PATH_SCHEDULE = "/control/schedule";

    private final ServerBotControlHost host;
    private final Clock clock;

    /** 使用 UTC 系统时钟构造管理路由。 */
    public ServerControlRoutes(ServerBotControlHost host) {
        this(host, Clock.systemUTC());
    }

    /** 注入时钟以便离线测试精确验证时间窗口与超时判定。 */
    public ServerControlRoutes(ServerBotControlHost host, Clock clock) {
        this.host = Objects.requireNonNull(host, "host");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * 一条管理端点的 HTTP 回复。
     *
     * @param statusCode HTTP 状态码
     * @param json       JSON 响应正文
     * @param allow      仅在 405 时给出允许的 HTTP 方法列表，其余为 null
     */
    public record Reply(int statusCode, JsonObject json, String allow) {
        static Reply ok(JsonObject payload) {
            return new Reply(200, payload, null);
        }

        static Reply error(int statusCode, String code, String message) {
            JsonObject error = new JsonObject();
            error.addProperty("code", code);
            error.addProperty("message", message);
            JsonObject json = new JsonObject();
            json.addProperty("ok", false);
            json.add("error", error);
            return new Reply(statusCode, json, null);
        }

        static Reply methodNotAllowed(String allow) {
            Reply base = error(405, "method_not_allowed", "Method not allowed");
            return new Reply(405, base.json(), allow);
        }
    }

    /** 按 HTTP 方法与路径分发到对应的管理操作。 */
    public Reply dispatch(String method, String path, String payload) {
        String verb = method == null ? "" : method.toUpperCase(Locale.ROOT);
        String normalizedPath = normalizePath(path);
        return switch (normalizedPath) {
            case PATH_STATUS -> "GET".equals(verb) ? serveStatus() : Reply.methodNotAllowed("GET");
            case PATH_WAKE -> "POST".equals(verb) ? serveWake(payload) : Reply.methodNotAllowed("POST");
            case PATH_SLEEP -> "POST".equals(verb) ? serveSleep(payload) : Reply.methodNotAllowed("POST");
            case PATH_SCHEDULE -> serveSchedule(verb, payload);
            default -> Reply.error(404, "not_found", "Unknown control endpoint: " + normalizedPath);
        };
    }

    private Reply serveStatus() {
        StatusSnapshot snapshot = host.status();
        JsonObject json = new JsonObject();
        json.addProperty("ok", true);
        json.addProperty("enabled", host.isEnabled());
        writeSnapshotFields(json, snapshot);
        return Reply.ok(json);
    }

    private Reply serveWake(String payload) {
        JsonObject requestJson;
        try {
            requestJson = parseOptionalObject(payload);
        } catch (IllegalArgumentException invalid) {
            return Reply.error(400, "invalid_request", invalid.getMessage());
        }
        String reason;
        Integer durationSeconds;
        Integer idleTimeoutSeconds;
        try {
            reason = optionalString(requestJson, "reason");
            durationSeconds = optionalPositiveInt(requestJson, "duration_seconds");
            idleTimeoutSeconds = optionalPositiveInt(requestJson, "idle_timeout_seconds");
        } catch (IllegalArgumentException invalid) {
            return Reply.error(400, "invalid_request", invalid.getMessage());
        }
        if (!host.isEnabled()) {
            return Reply.error(503, "disabled", "服务端角色未启用");
        }
        StatusSnapshot current = host.status();
        // 真人同账号在线或正在交接时直接返回 409，绝不踢掉真人也不制造双角色。
        if (current.onlineState() == OnlineState.CLIENT_ONLINE) {
            return Reply.error(409, "client_online", "真人客户端正使用该角色在线，禁止唤醒服务端角色");
        }
        if (current.onlineState() == OnlineState.HANDING_OVER) {
            return Reply.error(409, "handing_over", "角色正在交接状态，请稍后再试");
        }
        // 在调用底层唤醒前先按当前安全策略评估时段白名单与低 TPS 门槛。
        WakeEvaluation evaluation = host.guardrail().evaluateWake(
                clock.instant(), current.currentTps(), durationSeconds, idleTimeoutSeconds);
        if (!evaluation.allowed()) {
            return mapDeniedEvaluation(evaluation);
        }
        WakeResult result = host.wake(new WakeRequest(
                reason, evaluation.effectiveDurationSeconds(), evaluation.effectiveIdleTimeoutSeconds()));
        return mapWakeResult(result);
    }

    private Reply serveSleep(String payload) {
        JsonObject requestJson;
        try {
            requestJson = parseOptionalObject(payload);
        } catch (IllegalArgumentException invalid) {
            return Reply.error(400, "invalid_request", invalid.getMessage());
        }
        SleepMode mode;
        String reason;
        try {
            mode = parseSleepMode(optionalString(requestJson, "mode"));
            reason = optionalString(requestJson, "reason");
        } catch (IllegalArgumentException invalid) {
            return Reply.error(400, "invalid_request", invalid.getMessage());
        }
        if (!host.isEnabled()) {
            return Reply.error(503, "disabled", "服务端角色未启用");
        }
        SleepResult result = host.sleep(new SleepRequest(mode, reason));
        return mapSleepResult(result);
    }

    private Reply serveSchedule(String verb, String payload) {
        if ("GET".equals(verb)) {
            JsonObject json = new JsonObject();
            json.addProperty("ok", true);
            json.add("guardrail", host.guardrail().toJson());
            return Reply.ok(json);
        }
        if (!"PUT".equals(verb)) {
            return Reply.methodNotAllowed("GET, PUT");
        }
        try {
            JsonObject object = parseRequiredObject(payload);
            // 无论回调字段放在顶层还是嵌套在 guardrail 内，一律明确返回 400 拒绝，绝不静默忽略。
            ServerBotGuardrail.rejectForbiddenCallbackKeys(object);
            JsonObject target = object.has("guardrail") && object.get("guardrail").isJsonObject()
                    ? object.getAsJsonObject("guardrail")
                    : object;
            ServerBotGuardrail updated = ServerBotGuardrail.fromJson(target, host.guardrail());
            ServerBotGuardrail applied = host.updateGuardrail(updated);
            JsonObject json = new JsonObject();
            json.addProperty("ok", true);
            json.add("guardrail", applied.toJson());
            return Reply.ok(json);
        } catch (IllegalArgumentException invalid) {
            return Reply.error(400, "invalid_request", invalid.getMessage());
        }
    }

    private static Reply mapDeniedEvaluation(WakeEvaluation evaluation) {
        if (evaluation.denyReason() == DenyReason.OUTSIDE_ALLOWED_WINDOW) {
            return Reply.error(403, "outside_allowed_window", evaluation.message());
        }
        return Reply.error(503, "low_tps", evaluation.message());
    }

    private static Reply mapWakeResult(WakeResult result) {
        return switch (result.status()) {
            case WOKEN, ALREADY_ONLINE -> {
                JsonObject json = new JsonObject();
                json.addProperty("ok", true);
                json.addProperty("status", result.status().name().toLowerCase(Locale.ROOT));
                if (!result.message().isEmpty()) json.addProperty("message", result.message());
                if (result.effectiveDurationSeconds() != null) {
                    json.addProperty("effective_duration_seconds", result.effectiveDurationSeconds());
                }
                if (result.effectiveIdleTimeoutSeconds() != null) {
                    json.addProperty("effective_idle_timeout_seconds", result.effectiveIdleTimeoutSeconds());
                }
                if (result.snapshot() != null) {
                    writeSnapshotFields(json, result.snapshot());
                }
                yield Reply.ok(json);
            }
            case CLIENT_ONLINE -> Reply.error(409, "client_online", result.message());
            case HANDING_OVER -> Reply.error(409, "handing_over", result.message());
            case OUTSIDE_ALLOWED_WINDOW -> Reply.error(403, "outside_allowed_window", result.message());
            case LOW_TPS -> Reply.error(503, "low_tps", result.message());
            case DISABLED -> Reply.error(503, "disabled", result.message());
            case INVALID_REQUEST -> Reply.error(400, "invalid_request", result.message());
        };
    }

    private static Reply mapSleepResult(SleepResult result) {
        return switch (result.status()) {
            case SLEPT, ALREADY_OFFLINE -> {
                JsonObject json = new JsonObject();
                json.addProperty("ok", true);
                json.addProperty("status", result.status().name().toLowerCase(Locale.ROOT));
                if (!result.message().isEmpty()) json.addProperty("message", result.message());
                if (result.summary() != null) {
                    json.add("summary", serializeSummary(result.summary()));
                }
                yield Reply.ok(json);
            }
            case HANDING_OVER -> Reply.error(409, "handing_over", result.message());
            case DISABLED -> Reply.error(503, "disabled", result.message());
        };
    }

    private static void writeSnapshotFields(JsonObject json, StatusSnapshot snapshot) {
        // 状态字段统一使用对外接口约定的 state，并在非空时附上运行模式、角色名与玩家 UUID 归档锚点。
        json.addProperty("state", snapshot.onlineState().name());
        if (snapshot.runtimeMode() != null) json.addProperty("runtime_mode", snapshot.runtimeMode());
        if (snapshot.worldId() != null) json.addProperty("world_id", snapshot.worldId());
        if (snapshot.characterName() != null) json.addProperty("character_name", snapshot.characterName());
        if (snapshot.playerUuid() != null) json.addProperty("player_uuid", snapshot.playerUuid().toString());
        if (snapshot.dimension() != null) json.addProperty("dimension", snapshot.dimension());
        if (snapshot.position() != null) {
            JsonObject pos = new JsonObject();
            pos.addProperty("x", snapshot.position().x());
            pos.addProperty("y", snapshot.position().y());
            pos.addProperty("z", snapshot.position().z());
            json.add("position", pos);
        }
        if (snapshot.activeGoalSummary() != null) {
            json.addProperty("active_goal_summary", snapshot.activeGoalSummary());
        }
        json.addProperty("current_tps", snapshot.currentTps());
        if (snapshot.sessionStartedAt() != null) {
            json.addProperty("session_started_at", snapshot.sessionStartedAt().toString());
        }
        if (snapshot.lastActivityAt() != null) {
            json.addProperty("last_activity_at", snapshot.lastActivityAt().toString());
        }
        if (snapshot.remainingDurationSeconds() != null) {
            json.addProperty("remaining_duration_seconds", snapshot.remainingDurationSeconds());
        }
        if (snapshot.remainingIdleSeconds() != null) {
            json.addProperty("remaining_idle_seconds", snapshot.remainingIdleSeconds());
        }
        json.add("guardrail", snapshot.guardrail().toJson());
    }

    private static JsonObject serializeSummary(SessionSummary summary) {
        JsonObject json = new JsonObject();
        if (summary.startedAt() != null) json.addProperty("started_at", summary.startedAt().toString());
        if (summary.endedAt() != null) json.addProperty("ended_at", summary.endedAt().toString());
        if (!summary.endReason().isEmpty()) json.addProperty("end_reason", summary.endReason());
        json.add("completed_goals", stringArray(summary.completedGoals()));
        json.add("changed_landmarks", stringArray(summary.changedLandmarks()));
        json.add("changed_buildings", stringArray(summary.changedBuildings()));
        json.addProperty("recent_chat_count", summary.recentChatCount());
        return json;
    }

    private static JsonArray stringArray(List<String> values) {
        JsonArray array = new JsonArray();
        values.forEach(array::add);
        return array;
    }

    private static SleepMode parseSleepMode(String raw) {
        if (raw == null || raw.isBlank()) return SleepMode.GRACEFUL;
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "graceful" -> SleepMode.GRACEFUL;
            case "force" -> SleepMode.FORCE;
            default -> throw new IllegalArgumentException("mode 只能是 graceful 或 force：" + raw);
        };
    }

    private static String normalizePath(String path) {
        if (path == null || path.isBlank()) return "";
        String trimmed = path.trim();
        while (trimmed.length() > 1 && trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static JsonObject parseOptionalObject(String payload) {
        if (payload == null || payload.isBlank()) return new JsonObject();
        return parseRequiredObject(payload);
    }

    private static JsonObject parseRequiredObject(String payload) {
        if (payload == null || payload.isBlank()) {
            throw new IllegalArgumentException("请求正文不能为空");
        }
        try {
            JsonElement parsed = JsonParser.parseString(payload);
            if (!parsed.isJsonObject()) throw new IllegalArgumentException("请求正文必须是 JSON 对象");
            return parsed.getAsJsonObject();
        } catch (JsonParseException invalid) {
            throw new IllegalArgumentException("请求正文不是合法 JSON：" + invalid.getMessage(), invalid);
        }
    }

    private static String optionalString(JsonObject json, String key) {
        if (!json.has(key) || json.get(key).isJsonNull()) return "";
        JsonElement element = json.get(key);
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException(key + " 必须是字符串");
        }
        return element.getAsString().trim();
    }

    private static Integer optionalPositiveInt(JsonObject json, String key) {
        if (!json.has(key) || json.get(key).isJsonNull()) return null;
        JsonElement element = json.get(key);
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException(key + " 必须是正整数");
        }
        double value = element.getAsDouble();
        if (value != Math.floor(value) || value < 1 || value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(key + " 必须是正整数");
        }
        return (int) value;
    }
}
