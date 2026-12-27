// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * 角色已确认动作尝试的有界窗口：按不可变尝试编号幂等写入，按完成刻与编号保持确定顺序，
 * 读快照做条件联合预测。这里只做内存中的纯判断数据，不读写文件、不访问游戏世界。
 */
public final class ActionExperience {
    public static final int MAX_PER_KEY = 128;
    public static final int MAX_TOTAL = 256;

    private static final Comparator<ActionAttempt> ORDER = Comparator.comparingLong(ActionAttempt::completedTick)
            .thenComparing(ActionAttempt::id);

    private final LongSupplier time;
    private final Runnable changed;
    private final ExperienceModel model;
    private final Map<String, ActionAttempt> rows = new LinkedHashMap<>();

    public ActionExperience() {
        this(() -> -1, () -> {}, new ExperienceModel());
    }

    public ActionExperience(LongSupplier time, Runnable changed, ExperienceModel model) {
        this.time = Objects.requireNonNull(time);
        this.changed = Objects.requireNonNull(changed);
        this.model = Objects.requireNonNull(model);
    }

    /** 当前世界运行刻；没有时钟时为负。 */
    public long now() {
        return time.getAsLong();
    }

    /**
     * 记一笔已经确认的尝试。同一编号同样内容重传只留一笔且不通知改动；
     * 同一编号不同内容直接拒绝，不能悄悄覆盖已有经历。
     */
    public boolean observe(ActionAttempt attempt) {
        if (attempt == null) throw new IllegalArgumentException("尝试不能为空");
        ActionAttempt old = rows.get(attempt.id());
        if (old != null) {
            // 守卫只拦同编号不同内容；走到返回说明是同内容重传，不重复记也不通知改动。
            rejectConflictingId(old, attempt);
            return false;
        }
        rows.put(attempt.id(), attempt);
        trim();
        changed.run();
        return true;
    }

    /** 回档后丢掉完成刻晚于当前刻的读数，防止上一次进度的经历继续影响新的决策。 */
    public void dropAfter(long tick) {
        if (tick < 0) return;
        rows.values().removeIf(attempt -> attempt.completedTick() > tick);
    }

    /** 只在有对应的独立等待记录时，才把角色的实际操作时间用于排程。 */
    double occupied(AttemptKey key, double raw, double prior, long asOf) {
        return model.occupied(key, asOf, raw, prior, snapshot());
    }

    /** 已确认尝试的不可变快照，按完成刻与编号排序，可供离线回放与预测复用。 */
    public List<ActionAttempt> snapshot() {
        return rows.values().stream().sorted(ORDER).toList();
    }

    public int size() {
        return rows.size();
    }

    /** 用当前快照预测本次尝试；完成刻不早于 asOf 的记录不参与。 */
    public CostView predict(AttemptKey key, double rawTicks, List<AttemptAtom> baseline, long asOf) {
        return model.predict(key, asOf, rawTicks, baseline, snapshot());
    }

    /** 线上询问可使用完成刻恰在当前刻的确认尝试；离线回放仍走严格更早的 {@link #predict}。 */
    public CostView predictIncludingNow(AttemptKey key, double rawTicks, List<AttemptAtom> baseline, long asOf) {
        return model.predictIncludingNow(key, asOf, rawTicks, baseline, snapshot());
    }

    /**
     * 用外部时间读取当前刻做预测；时钟未接通时返回原基线，不把未知年龄的样本当成新鲜经验。
     */
    public CostView predictNow(AttemptKey key, double rawTicks, List<AttemptAtom> baseline) {
        long asOf = now();
        if (asOf < 0) {
            return baselineView(baseline);
        }
        // 线上询问发生在这一刻，刚在本刻确认完的尝试可以参与下一次预测；离线回放另走严格更早的入口。
        return predictIncludingNow(key, rawTicks, baseline, asOf);
    }

    /** 冷启动或关闭学习时原样返回基线分布，权重与匹配数为零。 */
    public static CostView baselineView(List<AttemptAtom> baseline) {
        if (baseline == null || baseline.isEmpty()) throw new IllegalArgumentException("缺少基线分布");
        double mass = 0;
        for (AttemptAtom atom : baseline) mass += atom.probability();
        if (Math.abs(mass - 1) > 1e-9) throw new IllegalArgumentException("基线概率和应为一");
        return new CostView(baseline, 0, 0, 0, 0);
    }

    /** 用合并后的读数覆盖当前窗口；空读数或同编号不同内容直接拒绝。 */
    public void restore(List<ActionAttempt> saved) {
        rows.clear();
        Map<String, ActionAttempt> restored = new LinkedHashMap<>();
        for (ActionAttempt attempt : saved) {
            if (attempt == null) throw new IllegalArgumentException("尝试不能为空");
            ActionAttempt old = restored.putIfAbsent(attempt.id(), attempt);
            rejectConflictingId(old, attempt);
        }
        rows.putAll(restored);
        trim();
    }

    /**
     * 两端或两批读数合并：先按编号去重并拒绝冲突，再按完成刻与编号保留最近窗口。
     * 合并结果与参数顺序无关，同一编号完全相同只算一笔。
     */
    public static List<ActionAttempt> merge(List<ActionAttempt> left, List<ActionAttempt> right) {
        Map<String, ActionAttempt> all = new LinkedHashMap<>();
        for (List<ActionAttempt> side : List.of(left == null ? List.<ActionAttempt>of() : left,
                right == null ? List.<ActionAttempt>of() : right)) {
            for (ActionAttempt attempt : side) {
                if (attempt == null) throw new IllegalArgumentException("尝试不能为空");
                ActionAttempt old = all.putIfAbsent(attempt.id(), attempt);
                rejectConflictingId(old, attempt);
            }
        }
        List<ActionAttempt> merged = new ArrayList<>(all.values());
        merged.sort(ORDER);
        trimToLimits(merged);
        return List.copyOf(merged);
    }

    /** 已有同编号读数且内容不同时拒绝：经历按编号幂等，悄悄覆盖会丢掉已确认的事实；内容一致或没有旧读数则放行。 */
    private static void rejectConflictingId(ActionAttempt existing, ActionAttempt attempt) {
        if (existing != null && !existing.equals(attempt)) {
            throw new IllegalArgumentException("同一尝试编号出现不同内容：" + attempt.id());
        }
    }

    private boolean trim() {
        List<ActionAttempt> sorted = new ArrayList<>(rows.values());
        sorted.sort(ORDER);
        if (!trimToLimits(sorted)) return false;
        rows.clear();
        for (ActionAttempt attempt : sorted) rows.put(attempt.id(), attempt);
        return true;
    }

    private static boolean trimToLimits(List<ActionAttempt> sorted) {
        boolean changed = false;
        Map<AttemptKey, Integer> perKey = new LinkedHashMap<>();
        List<ActionAttempt> kept = new ArrayList<>();
        for (int i = sorted.size() - 1; i >= 0; i--) {
            ActionAttempt attempt = sorted.get(i);
            int count = perKey.getOrDefault(attempt.key(), 0);
            if (count >= MAX_PER_KEY || kept.size() >= MAX_TOTAL) {
                changed = true;
                continue;
            }
            perKey.put(attempt.key(), count + 1);
            kept.add(attempt);
        }
        if (changed) {
            sorted.clear();
            for (int i = kept.size() - 1; i >= 0; i--) sorted.add(kept.get(i));
        }
        return changed;
    }
}
