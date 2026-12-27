// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
    /** 同一身体同一推进序号的归属表：本刻所有尝试先认领，再统一按推进栈结算一次。 */
    private final WorkClock work = new WorkClock();
    private final Map<AttemptTracker, Boolean> pending = new LinkedHashMap<>();
    private long pendingSerial = Long.MIN_VALUE;
    private long settledSerial = Long.MIN_VALUE;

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

    /** 当前世界运行刻；没有时钟时为负。任务自己的调度刻不从这里读写。 */
    public long now() {
        return clock.getAsLong();
    }

    /** 开一次尚未动手的尝试；关闭或参数不全时返回不记录任何东西的占位追踪器。 */
    public AttemptTracker begin(String parentId, String chainId, AttemptKey key, double rawTicks,
                                long decisionTick) {
        // 完成时刻与年龄只认世界运行刻；调用方给的任务刻只用于本刻推进归属，不能当存档时间。
        long decided = clock.getAsLong();
        if (!enabled() || key == null || !Double.isFinite(rawTicks) || rawTicks < 0 || decided < 0) {
            return AttemptTracker.inactive();
        }
        return new AttemptTracker(this, parentId, chainId, key, rawTicks, decided);
    }

    /** 按与整段预测相同的档位、工序和世界刻估计身体占用。 */
    public double occupied(AttemptKey key, double raw, double prior) {
        long asOf = now();
        if (!mode.applies() || asOf < 0) return prior;
        return history.occupied(key, raw, prior, asOf);
    }

    /** 当前刻以前已确认样本的联合预测；时钟未接通时返回原基线。 */
    public CostView predict(AttemptKey key, double rawTicks, List<AttemptAtom> baseline, long asOf) {
        // 关闭与观察档都不让扩展预测改变输出；只有正式档消费联合读数。
        if (!mode.applies()) {
            return ActionExperience.baselineView(baseline);
        }
        // 线上询问发生在这一刻，刚在本刻确认完的尝试应能影响下一次同刻选择；离线回放仍走严格更早的入口。
        return history.predictIncludingNow(key, rawTicks, baseline, asOf);
    }

    /**
     * 一次追踪器在本刻认领推进：先不直接加刻数，等同刻所有嵌套层都交完再结算。
     * 同一追踪器同刻只算一次；序号回退或本刻已结算时不再重复归属，避免把旧时刻当成新推进。
     */
    void claim(AttemptTracker tracker, long serial, boolean exclusive) {
        if (tracker == null) return;
        if (!pending.isEmpty() && serial != pendingSerial) settle();
        if (pending.isEmpty()) {
            if (serial <= settledSerial) return;
            pendingSerial = serial;
        }
        pending.merge(tracker, exclusive, Boolean::logicalOr);
    }

    /**
     * 把本刻认领的尝试交给同一身体推进栈：包含刻每个认领者各加一次，
     * 独占刻只给最后一个明确表示本刻实际动手的尝试（最深的实际执行者）。
     */
    void settle() {
        if (pending.isEmpty()) return;
        List<AttemptTracker> claimed = new ArrayList<>(pending.keySet());
        AttemptTracker deepest = null;
        for (var entry : pending.entrySet()) {
            if (entry.getValue()) deepest = entry.getKey();
        }
        List<String> stack = new ArrayList<>();
        for (AttemptTracker tracker : claimed) {
            if (tracker != deepest) stack.add(tracker.id());
        }
        if (deepest != null) stack.add(deepest.id());
        settledSerial = pendingSerial;
        pending.clear();
        if (deepest == null) {
            work.include(pendingSerial, stack.toArray(String[]::new));
        } else {
            work.advance(pendingSerial, stack.toArray(String[]::new));
        }
    }

    long included(String attemptId) {
        return work.included(attemptId);
    }

    long exclusive(String attemptId) {
        return work.exclusive(attemptId);
    }

    long parallel(String attemptId) {
        return work.parallel(attemptId);
    }

    void recordParallel(String attemptId, long ticks) {
        work.parallel(attemptId, ticks);
    }

    void release(String id) {
        work.release(id);
    }

    void accept(ActionAttempt attempt) {
        if (!enabled()) return;
        if (history.observe(attempt)) log.write(attempt);
    }
}
