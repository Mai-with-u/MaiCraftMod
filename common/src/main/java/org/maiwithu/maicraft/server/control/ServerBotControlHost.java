// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.control;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * 服务端角色控制宿主的最小接口：供 {@code /control/*} 管理端点与 {@code /mai bot} 服主命令调用，
 * 查询权威在线态、唤醒或休眠服务端角色，以及读取与更新安全运行策略。
 *
 * <p>底层服务端角色实现与在线态互斥逻辑在接入层实现本接口，本包内不直接绑定具体的玩家实体或加载器细节。
 */
public interface ServerBotControlHost {

    /** 服务端角色是否已在配置中启用。 */
    boolean isEnabled();

    /** 读取服务端角色当前的权威在线态、位置、活跃目标与安全策略快照。 */
    StatusSnapshot status();

    /** 请求唤醒服务端角色上线。 */
    WakeResult wake(WakeRequest request);

    /** 请求服务端角色下线休眠。 */
    SleepResult sleep(SleepRequest request);

    /** 读取当前生效的安全运行策略。 */
    ServerBotGuardrail guardrail();

    /** 更新并持久化安全运行策略，返回生效后的策略。 */
    ServerBotGuardrail updateGuardrail(ServerBotGuardrail guardrail);

    /** 服务端全局唯一的角色在线态。 */
    enum OnlineState {
        /** 真人客户端与服务端角色均未在线。 */
        OFFLINE,
        /** 真人客户端正使用该角色账号在线，服务端角色禁止抢占上线。 */
        CLIENT_ONLINE,
        /** 服务端角色当前在线运行。 */
        SERVER_BOT_ONLINE,
        /** 正在保存存档并交接给真人客户端或正在收尾下线。 */
        HANDING_OVER
    }

    /** 休眠方式。 */
    enum SleepMode {
        /** 温和休眠：先暂停目标、冲刷记忆与事件并保存存档后下线。 */
        GRACEFUL,
        /** 强制休眠：立刻停止当前活动并保存下线。 */
        FORCE
    }

    /** 唤醒请求的结果分类。 */
    enum WakeStatus {
        /** 已成功唤醒服务端角色上线。 */
        WOKEN,
        /** 服务端角色本就在线，沿用当前会话。 */
        ALREADY_ONLINE,
        /** 真人客户端正用同账号在线，拒绝唤醒。 */
        CLIENT_ONLINE,
        /** 当前时刻不在允许时段白名单内。 */
        OUTSIDE_ALLOWED_WINDOW,
        /** 当前服务器 TPS 低于允许唤醒门槛。 */
        LOW_TPS,
        /** 服务端角色未启用。 */
        DISABLED,
        /** 角色正在交接中，暂不可唤醒。 */
        HANDING_OVER,
        /** 请求参数不合法。 */
        INVALID_REQUEST
    }

    /** 休眠请求的结果分类。 */
    enum SleepStatus {
        /** 已完成休眠下线。 */
        SLEPT,
        /** 服务端角色本就未在线。 */
        ALREADY_OFFLINE,
        /** 角色正在交接中，请稍候。 */
        HANDING_OVER,
        /** 服务端角色未启用。 */
        DISABLED
    }

    /** 角色当前坐标快照。 */
    record Coordinates(double x, double y, double z) {}

    /** 服务端角色当前状态快照。 */
    record StatusSnapshot(
            OnlineState onlineState,
            String worldId,
            String dimension,
            Coordinates position,
            String activeGoalSummary,
            double currentTps,
            Instant sessionStartedAt,
            Instant lastActivityAt,
            Long remainingDurationSeconds,
            Long remainingIdleSeconds,
            ServerBotGuardrail guardrail
    ) {
        public StatusSnapshot {
            Objects.requireNonNull(onlineState, "onlineState");
            Objects.requireNonNull(guardrail, "guardrail");
        }
    }

    /** 唤醒请求参数。 */
    record WakeRequest(String reason, Integer durationSeconds, Integer idleTimeoutSeconds) {
        public WakeRequest {
            reason = reason == null ? "" : reason.trim();
        }
    }

    /** 唤醒请求的执行结果。 */
    record WakeResult(
            WakeStatus status,
            String message,
            StatusSnapshot snapshot,
            Integer effectiveDurationSeconds,
            Integer effectiveIdleTimeoutSeconds
    ) {
        public WakeResult {
            Objects.requireNonNull(status, "status");
            message = message == null ? "" : message;
        }
    }

    /** 休眠请求参数。 */
    record SleepRequest(SleepMode mode, String reason) {
        public SleepRequest {
            mode = mode == null ? SleepMode.GRACEFUL : mode;
            reason = reason == null ? "" : reason.trim();
        }
    }

    /** 本趟服务端角色会话的收尾摘要，供休眠接口返回与外部归档使用。 */
    record SessionSummary(
            Instant startedAt,
            Instant endedAt,
            String endReason,
            List<String> completedGoals,
            List<String> changedLandmarks,
            List<String> changedBuildings,
            int recentChatCount
    ) {
        public SessionSummary {
            endReason = endReason == null ? "" : endReason;
            completedGoals = completedGoals == null ? List.of() : List.copyOf(completedGoals);
            changedLandmarks = changedLandmarks == null ? List.of() : List.copyOf(changedLandmarks);
            changedBuildings = changedBuildings == null ? List.of() : List.copyOf(changedBuildings);
            if (recentChatCount < 0) {
                throw new IllegalArgumentException("recentChatCount 不能为负数：" + recentChatCount);
            }
        }
    }

    /** 休眠请求的执行结果。 */
    record SleepResult(SleepStatus status, String message, SessionSummary summary) {
        public SleepResult {
            Objects.requireNonNull(status, "status");
            message = message == null ? "" : message;
        }
    }
}
