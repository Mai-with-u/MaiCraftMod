// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.nio.charset.StandardCharsets;
import java.util.function.LongSupplier;
import java.util.stream.Stream;

/** 只学实际做过的尝试。原始估价保留不变，防止把自己的上一次修正当成新的测量依据。 */
public final class ActionCosts {
    private static final int LIMIT = 256;
    private static final int PRIOR = 3;
    private static final double HALF_LIFE = 24_000;
    private static final double MAX_FACTOR = 4;

    /** 分开保留各活动的读数，连续挖矿不会挤掉很少发生的做工具经历。 */
    public enum Activity { ACQUIRE, TOOL, EXPLORE, TRAVEL }

    /** 同一目标在不同维度、不同做法下，耗时不能互借。 */
    public record Situation(Activity activity, String dimension, String subject, String method) {}

    /** 完成刻只用来算年龄，实际付出的刻数另记，避免把离线、睡觉跳夜和暂停也算进来。 */
    public record Sample(Situation situation, long tick, int expected, int actual, boolean failed) {}

    /** 成功时间与失败白花的时间分开，选路比较两者之和。 */
    public record Forecast(double work, double fallback) {
        public double total() { return work + fallback; }
    }

    private static final Comparator<Sample> ORDER = Comparator.comparingLong(Sample::tick)
            .thenComparing(s -> s.situation().dimension()).thenComparing(s -> s.situation().subject())
            .thenComparing(s -> s.situation().method()).thenComparingInt(Sample::expected)
            .thenComparingInt(Sample::actual).thenComparing(Sample::failed);

    private final LongSupplier time;
    private final Runnable changed;
    private final Map<Activity, Deque<Sample>> samples = new EnumMap<>(Activity.class);
    /** 生产路径的联合经验分布：同一批已确认样本同时喂给它，预测按多项代价与尾部风险计算。 */
    private final ActionExperience joint;
    /** 运行档位：关闭档不写也不读联合窗口，观察档只写样本不改旧倍率报价，正式档才用联合预测。 */
    private final ExperienceMode mode;
    private final AttemptCollector attempts;

    /** 路段的逐刻实测交回同一角色的收集入口，与其他动作共享身体计时。 */
    public AttemptCollector attempts() {
        return attempts;
    }

    /** 没有世界时钟时只用原始估算。 */
    public ActionCosts() {
        this(() -> -1, () -> {});
    }

    public ActionCosts(LongSupplier time, Runnable changed) {
        this(time, changed, (ActionExperience) null);
    }

    /** 接上联合经验窗口的构造入口；未接时保留旧倍率模型，接上后同一批读数由新模型预测。 */
    public ActionCosts(LongSupplier time, Runnable changed, ActionExperience joint) {
        this(time, changed, joint, ExperienceMode.APPLY);
    }

    /** 指定档位的联合经验入口；关闭与观察档的报价始终走旧倍率，旧学习照常积累。 */
    public ActionCosts(LongSupplier time, Runnable changed, ActionExperience joint, ExperienceMode mode) {
        this(time, changed, joint, mode, joint == null ? AttemptCollector.disabled()
                : new AttemptCollector(joint, AttemptLog.NONE, time, mode));
    }

    private ActionCosts(LongSupplier time, Runnable changed, ActionExperience joint, ExperienceMode mode,
            AttemptCollector attempts) {
        this.time = time;
        this.changed = changed;
        this.attempts = attempts;
        this.joint = joint;
        this.mode = Objects.requireNonNull(mode, "mode");
    }

    /** 与同一份尝试收集入口共用历史与档位，保证记录、报价和领域排序的档位口径一致。 */
    public ActionCosts(LongSupplier time, Runnable changed, AttemptCollector collector) {
        this(time, changed, collector.history(), collector.mode(), collector);
    }

    public void record(Situation situation, int expected, int actual, boolean failed) {
        long now = time.getAsLong();
        if (now < 0 || expected <= 0 || actual <= 0 || situation.dimension() == null) return;
        Sample sample = new Sample(situation, now, expected, actual, failed);
        Deque<Sample> group = samples.computeIfAbsent(situation.activity(), ignored -> new ArrayDeque<>());
        // 回档后用真实的新尝试替换不属于当前进度的记录，问价不会改动它们。
        group.removeIf(previous -> previous.tick() > now);
        if (group.contains(sample)) return;
        group.addLast(sample);
        if (group.size() > LIMIT) group.removeFirst();
        // 关闭档不清除也不写入扩展窗口；观察档和正式档记录同一批读数，观察档报价仍只看旧倍率。
        if (joint != null && mode.observes()) {
            joint.dropAfter(now);
            joint.observe(attempt(sample));
        }
        changed.run();
    }

    public Forecast forecast(Situation situation, int expected) {
        // 维度缺失的旧调用方不查联合窗口，避免为一条没有维度的旧读数硬造匹配键。
        return forecast(situation, expected, null);
    }

    /**
     * 报价方持有比情境更具体的匹配键（工具、地点等）时，用它查联合窗口；
     * 旧倍率仍按情境查，这样两套学习各自只匹配自己的读数。
     */
    public Forecast forecast(Situation situation, int expected, AttemptKey jointKey) {
        long now = time.getAsLong();
        if (expected <= 0 || now < 0) return new Forecast(expected, 0);
        if (joint != null && mode.applies() && joint.size() > 0) {
            AttemptKey lookup = jointKey != null ? jointKey
                    : situation.dimension() == null ? null : key(situation);
            Forecast learned = lookup == null ? null : jointForecast(lookup, expected, now);
            // 联合窗口没有这一类动作的匹配读数时保留旧倍率已有学习，不让一条无关新样本把旧预测冲回原价。
            if (learned != null) return learned;
        }
        var group = samples.get(situation.activity());
        if (group == null) return new Forecast(expected, 0);
        double success = PRIOR;
        double attempts = PRIOR;
        double logRatio = 0;
        double lost = 0;
        for (Sample sample : group) {
            if (!sample.situation().equals(situation) || sample.tick() > now) continue;
            // 十格的活比千格的活更能说明二十格要多久。两边相差一倍，参考分量就减半。
            double size = (double) sample.expected() / expected;
            double weight = Math.pow(.5, (now - sample.tick()) / HALF_LIFE) * Math.min(size, 1 / size);
            attempts += weight;
            if (sample.failed()) {
                lost += weight * Math.min(sample.actual(), MAX_FACTOR * sample.expected());
            } else {
                double ratio = (double) sample.actual() / sample.expected();
                logRatio += weight * Math.log(Math.clamp(ratio, 1 / MAX_FACTOR, MAX_FACTOR));
                success += weight;
            }
        }
        return new Forecast(expected * Math.exp(logRatio / success), lost / attempts);
    }

    // 联合模型把成功耗时和失败已付放在同一组原子里：成功取条件均值，失败除已付外还要再付一次成功耗时。
    private Forecast jointForecast(AttemptKey key, int expected, long now) {
        var prior = List.of(new AttemptAtom(1, CostAmount.time(expected), AttemptEnd.DONE));
        CostView view = joint.predictIncludingNow(key, expected, prior, now);
        if (view.matched() == 0) return null;
        double successMass = 0;
        double successTicks = 0;
        double failedPaid = 0;
        for (AttemptAtom atom : view.atoms()) {
            if (atom.end() == AttemptEnd.DONE) {
                successMass += atom.probability();
                successTicks += atom.probability() * atom.cost().ticks();
            } else {
                failedPaid += atom.probability() * atom.cost().ticks();
            }
        }
        double work = successMass > 0 ? successTicks / successMass : expected;
        // 成功分支付一次 work，失败后补做也付一次 work。两个分支互斥，合起来只付一次，另加失败白花的时间。
        return new Forecast(work, failedPaid);
    }

    private static AttemptKey key(Situation situation) {
        return new AttemptKey(situation.dimension(), situation.activity().name() + "/" + situation.subject(),
                situation.method(), "legacy", "");
    }

    private static ActionAttempt attempt(Sample sample) {
        String raw = String.join("|", sample.situation().activity().name(), sample.situation().dimension(),
                sample.situation().subject(), sample.situation().method(), String.valueOf(sample.tick()),
                String.valueOf(sample.expected()), String.valueOf(sample.actual()),
                String.valueOf(sample.failed()));
        String id = UUID.nameUUIDFromBytes(raw.getBytes(StandardCharsets.UTF_8)).toString();
        return new ActionAttempt(id, "", "", key(sample.situation()), sample.expected(), sample.tick(),
                sample.tick(), sample.tick(), sample.actual(), sample.actual(), sample.actual(), 0,
                CostAmount.time(sample.actual()), sample.failed() ? AttemptEnd.BLOCKED : AttemptEnd.DONE,
                sample.failed() ? "legacy_failed" : "", true, sample.tick(), Map.of(), null, "", -1, "",
                Set.of(CostPart.HP, CostPart.HUNGER, CostPart.WEAR, CostPart.ITEMS));
    }

    public List<Sample> snapshot() {
        return samples.values().stream().flatMap(Deque::stream).toList();
    }

    public void restore(List<Sample> saved) {
        samples.clear();
        for (Sample sample : merge(saved, List.of())) {
            samples.computeIfAbsent(sample.situation().activity(), ignored -> new ArrayDeque<>()).addLast(sample);
        }
    }

    /** 先去掉同一次尝试的副本，再按活动分别取最近的读数；平刻时两端依同一顺序淘汰。 */
    public static List<Sample> merge(List<Sample> left, List<Sample> right) {
        var all = Stream.concat(left.stream(), right.stream()).distinct().toList();
        return Stream.of(Activity.values()).flatMap(activity -> all.stream()
                .filter(s -> s.situation().activity() == activity)
                .sorted(ORDER.reversed()).limit(LIMIT).sorted(ORDER)).toList();
    }
}
