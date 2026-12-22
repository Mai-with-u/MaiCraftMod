// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

import java.util.List;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * 角色现场构造尝试记录的入口：根据运行档位决定是否采集、是否允许用预测改排序。
 * 任务和动作只拿它开一次尝试，不直接读写经验存档；关闭时开出的尝试记录也不会进历史或刷盘。
 */
public final class AttemptCollector {
    private final ActionExperience history;
    private final AttemptLog log;
    private final LongSupplier clock;
    private final ExperienceMode mode;

    public AttemptCollector(ActionExperience history, AttemptLog log, LongSupplier clock, ExperienceMode mode) {
        this.history = Objects.requireNonNull(history);
        this.log = Objects.requireNonNull(log);
        this.clock = Objects.requireNonNull(clock);
        this.mode = Objects.requireNonNull(mode);
    }

    /** 关闭扩展学习的替身：不记录新尝试，预测只返回基线。 */
    public static AttemptCollector disabled() {
        return new AttemptCollector(new ActionExperience(), AttemptLog.NONE, () -> -1, ExperienceMode.OFF);
    }

    public ExperienceMode mode() {
        return mode;
    }

    public boolean enabled() {
        return mode.observes();
    }

    public ActionExperience history() {
        return history;
    }

    /** 开一次尚未动手的尝试；关闭或参数不全时返回不记录任何东西的占位追踪器。 */
    public AttemptTracker begin(String parentId, String chainId, AttemptKey key, double rawTicks,
                                long decisionTick) {
        long decided = decisionTick >= 0 ? decisionTick : clock.getAsLong();
        if (!enabled() || key == null || !Double.isFinite(rawTicks) || rawTicks <= 0 || decided < 0) {
            return AttemptTracker.inactive();
        }
        return new AttemptTracker(this, parentId, chainId, key, rawTicks, decided);
    }

    /** 当前刻以前已确认样本的联合预测；时钟未接通时返回原基线。 */
    public CostView predict(AttemptKey key, double rawTicks, List<AttemptAtom> baseline, long asOf) {
        return history.predict(key, rawTicks, baseline, asOf);
    }

    void accept(ActionAttempt attempt) {
        if (!enabled()) return;
        if (history.observe(attempt)) log.write(attempt);
    }
}
