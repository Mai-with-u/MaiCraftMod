// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

import java.util.Map;
import java.util.Optional;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/**
 * 一次动作尝试的现场记账：第一次真实推进才开始计时，暂停不累计，独占与包含分开，
 * 终态只结算一次；没有动手、被取消或关闭学习时不会把记录交给经验存档。
 */
public final class AttemptTracker {
    private final AttemptCollector collector;
    private final String id;
    private final String parentId;
    private final String chainId;
    private final AttemptKey key;
    private final double rawTicks;
    private final long decisionTick;
    private long startedTick = -1;
    private long completedTick = -1;
    private long elapsedTicks = -1;
    private long observedUntil = -1;
    private long resumedAt = -1;
    private CostAmount cost = CostAmount.zero();
    private AttemptEnd end = AttemptEnd.UNKNOWN;
    private String failure = "";
    private String resumeBand = "";
    private String successor = "";
    private boolean attributable = true;
    private boolean paused;
    private boolean settled;
    private Map<String, Double> remaining = Map.of();
    private WorldPosition anchor;
    private final EnumSet<CostPart> unobserved = EnumSet.noneOf(CostPart.class);

    AttemptTracker(AttemptCollector collector, String parentId, String chainId, AttemptKey key,
                   double rawTicks, long decisionTick) {
        this.collector = collector;
        this.id = UUID.randomUUID().toString();
        this.parentId = parentId == null ? "" : parentId;
        this.chainId = chainId == null || chainId.isBlank() ? this.id : chainId;
        this.key = key;
        this.rawTicks = rawTicks;
        this.decisionTick = decisionTick;
    }

    /** 不给关闭档或参数不全时使用的占位追踪器，所有动作都无副作用。 */
    static AttemptTracker inactive() {
        return new AttemptTracker(null, "", "", null, 1, 0);
    }

    public String id() {
        return id;
    }

    public String parentId() {
        return parentId;
    }

    public String chainId() {
        return chainId;
    }

    public boolean active() {
        return collector != null;
    }

    /** 第一次真实推进时开表；重复调用只保留第一次的时刻。 */
    public void start(long worldTick) {
        if (collector == null || startedTick >= 0) return;
        // 开表时刻用世界运行刻，调用方给的任务刻不写进存档时间。
        startedTick = Math.max(decisionTick, Math.max(0, collector.now()));
        observedUntil = Math.max(observedUntil, startedTick);
    }

    /**
     * 认领一刻真实推进：同一推进序号的包含与独占由收集入口统一结算，同刻嵌套不各加一次；
     * 暂停期间角色在做别的事，不认领。
     */
    public void advance(long worldTick, boolean exclusive) {
        if (collector == null || settled || paused) return;
        if (startedTick < 0) start(worldTick);
        observedUntil = Math.max(observedUntil, Math.max(0, collector.now()));
        collector.claim(this, worldTick, exclusive);
    }

    /** 暂停期间角色去做别的事，这一段不能算到正在进行的尝试上。 */
    public void pause() {
        if (collector == null || settled) return;
        paused = true;
    }

    /** 恢复后重新按当前刻继续计时，前后仍属于同一尝试。 */
    public void resume(long worldTick) {
        if (collector == null || settled) return;
        paused = false;
        observedUntil = Math.max(observedUntil, Math.max(0, collector.now()));
    }

    /** 并行的无人值守加工窗口，单列而不混入角色独占刻。 */
    public void parallel(long ticks) {
        if (collector == null || settled || startedTick < 0 || ticks < 0) return;
        collector.recordParallel(id, ticks);
    }

    /** 打断后实际重新接回原任务的时刻与位置档。 */
    public void resumed(long worldTick, String band) {
        if (collector == null || settled) return;
        resumedAt = Math.max(0, collector.now());
        resumeBand = band == null ? "" : band;
    }

    public void anchor(WorldPosition position) {
        if (collector == null || settled) return;
        anchor = position;
    }

    public void observedUntil(long worldTick) {
        if (collector == null || settled) return;
        observedUntil = Math.max(observedUntil, Math.max(0, collector.now()));
    }

    public void remaining(Map<String, Double> shortage) {
        if (collector == null || settled) return;
        remaining = shortage == null ? Map.of() : Map.copyOf(shortage);
    }

    public void successor(String type) {
        if (collector == null || settled) return;
        successor = type == null ? "" : type;
    }

    public void attributable(boolean value) {
        if (collector == null || settled) return;
        attributable = value;
    }

    /** 标出这次尝试没有观察到的代价项，缺测保留未知，不按零损耗训练。 */
    public void unknown(CostPart... parts) {
        if (collector == null || settled || parts == null) return;
        for (CostPart part : parts) {
            if (part != null) unobserved.add(part);
        }
    }

    /** 以默认实际耗时结算；世界刻回退时钳到已开始的时刻，保证记录时间顺序合法。 */
    public Optional<ActionAttempt> finish(long worldTick, CostAmount paid, AttemptEnd outcome, String why) {
        return finish(worldTick, paid, outcome, why, -1);
    }

    /**
     * 结算一次尝试；重复 close 或 weak call 只交出第一份记录，没有动手则一条也不记。
     * 已付损失必须来自确认过的变化，未知保留未知，不能把没收到的收益填成成功。
     */
    public Optional<ActionAttempt> finish(long worldTick, CostAmount paid, AttemptEnd outcome,
                                          String why, long explicitElapsed) {
        if (collector == null || settled || startedTick < 0) {
            settled = true;
            return Optional.empty();
        }
        settled = true;
        paused = true;
        collector.settle();
        completedTick = Math.max(startedTick, Math.max(0, collector.now()));
        observedUntil = Math.max(observedUntil, completedTick);
        elapsedTicks = explicitElapsed >= 0 ? explicitElapsed : completedTick - startedTick;
        cost = paid == null ? CostAmount.zero() : paid;
        end = outcome == null ? AttemptEnd.UNKNOWN : outcome;
        failure = why == null ? "" : why;
        ActionAttempt attempt = new ActionAttempt(id, parentId, chainId, key, rawTicks, decisionTick,
                startedTick, completedTick, collector.exclusive(id), collector.included(id), elapsedTicks,
                collector.parallel(id),
                cost, end, failure, attributable, observedUntil, remaining, anchor, resumeBand,
                resumedAt, successor, Set.copyOf(unobserved));
        collector.release(id);
        collector.accept(attempt);
        return Optional.of(attempt);
    }
}
