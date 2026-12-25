// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.ability;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/**
 * 一份估算：一件事此刻要花多大功夫——要不要离开这里、知不知道东西在哪、怎么弄、最远走多远、粗估几秒。
 *
 * <p>只给 LLM 看，用来自己排先后：不拦任何操作，不当期限，不当判卡依据，也不改动手时走的路。
 * 动手时以现场为准。估算不进目标结果，不存盘。
 *
 * <p>只活在估算内部的推演账（会多出用掉哪些物品、留在世界的设施、工具磨损与现做把数、终点与耗时、
 * 预测区间、还没看完与数量没把握）收在 {@link EstimateProjection} 一份载体里，这里不散装持有；
 * 几份账并成一份的并法也只在它上面定义。
 *
 * @param effort         档位
 * @param what           估的是什么：物品与件数，或这一步要做的事
 * @param how            一句话：走哪条路、缺的原料从哪来；弄不到、估不了时写为什么
 * @param farthestBlocks 最远要走到离现在多远（格）；要出去找时是最远找多远；不用离开、弄不到、估不了时为 null
 * @param roughSeconds   粗估秒数，只在不用离开、知道在哪两档给；其余为 null
 * @param items          一次要几样时每样一份；只要一样时为空
 * @param projection     只活在估算内部的推演账与内部读数，不对外写出
 */
public record GoalEstimate(Effort effort, String what, String how, Double farthestBlocks, Integer roughSeconds,
        List<GoalEstimate> items, EstimateProjection projection) {

    /**
     * 选中这条路的花费区间：下界是先试命中那条路要多少刻，上界是加上扑空后最坏的已知恢复花费要多少刻。
     * 上界为空表示扑空后的恢复要出门找（耗时会走到哪说不准）。只给多步估算内部比方案用，不对外写出。
     */
    public record Forecast(long lowerTicks, Long upperTicks) {}

    /**
     * 这一步估算的终点：做完以后站在哪、这个位置有多大范围、这一趟估几刻。
     *
     * <p>{@code at} 为空表示这一步没推演出终点（弄不到、没估完或原地不动）；有终点时
     * {@code withinBlocks} 为 0 是确切位置，大于 0 表示实际终点可能落在以它为中心这么大半径里。
     * 只活在估算推演里，不写进真实世界记忆或背包。
     *
     * @param at           推演出的终点中心；null 表示没有终点
     * @param withinBlocks 终点可能偏离中心的半径（格）；确切位置为 0
     * @param ticks        这一步估算要花的游戏刻；不知道为 0
     */
    public record Ending(WorldPosition at, double withinBlocks, long ticks) {

        /** 没有推演出终点，也没有可累计的耗时。 */
        public static final Ending NONE = new Ending(null, 0, 0);

        public Ending {
            if (at == null && withinBlocks != 0) {
                throw new IllegalArgumentException("没有终点时不能给位置范围");
            }
            if (!(withinBlocks >= 0) || Double.isInfinite(withinBlocks)) {
                throw new IllegalArgumentException("位置范围必须有限且不能为负：" + withinBlocks);
            }
            if (ticks < 0) throw new IllegalArgumentException("耗时不能为负：" + ticks);
        }

        /** 从上一处估到的位置去下一处要走的直线距离上界，跨维度时不能把两边的坐标直接相减。 */
        public double distanceTo(WorldPosition destination) {
            if (at == null || (at.dimension() != null && destination.dimension() != null
                    && !at.dimension().equals(destination.dimension()))) {
                throw new IllegalArgumentException("无法直接比较两个位置");
            }
            double dx = (double) destination.x() - at.x();
            double dy = (double) destination.y() - at.y();
            double dz = (double) destination.z() - at.z();
            return Math.sqrt(dx * dx + dy * dy + dz * dz) + withinBlocks;
        }

        /** 确切到达某处，花了这么多刻。 */
        public static Ending at(WorldPosition at, long ticks) {
            return new Ending(Objects.requireNonNull(at, "at"), 0, ticks);
        }

        /** 只知道终点在以某处为中心、这么多格以内，花了这么多刻。 */
        public static Ending within(WorldPosition center, double radiusBlocks, long ticks) {
            return new Ending(Objects.requireNonNull(center, "center"), radiusBlocks, ticks);
        }
    }

    /** 只带对外说法、不带内部账的估算：多样合起来有一步数量没把握时，不能按全部到手推演。 */
    public GoalEstimate(Effort effort, String what, String how, Double farthestBlocks, Integer roughSeconds,
            List<GoalEstimate> items, boolean stillLooking) {
        this(effort, what, how, farthestBlocks, roughSeconds, items,
                EstimateProjection.NONE.withStillLooking(stillLooking)
                        // 只要一样数量没把握就不能按全部到手推演。
                        .withUncertainQuantity(items != null && items.stream().anyMatch(GoalEstimate::uncertainQuantity)));
    }

    /** 明确了数量没把握的估算：内容与上面一致，不确定的标记自己给。 */
    public GoalEstimate(Effort effort, String what, String how, Double farthestBlocks, Integer roughSeconds,
            List<GoalEstimate> items, boolean stillLooking, boolean uncertainQuantity) {
        this(effort, what, how, farthestBlocks, roughSeconds, items,
                EstimateProjection.NONE.withStillLooking(stillLooking).withUncertainQuantity(uncertainQuantity));
    }

    /** 带终点推演、但没写物品净变化的估算。 */
    public GoalEstimate(Effort effort, String what, String how, Double farthestBlocks, Integer roughSeconds,
            List<GoalEstimate> items, boolean stillLooking, boolean uncertainQuantity, Ending ending) {
        this(effort, what, how, farthestBlocks, roughSeconds, items,
                EstimateProjection.NONE.withStillLooking(stillLooking).withUncertainQuantity(uncertainQuantity)
                        .withEnding(ending));
    }

    /** 带终点与物品净变化、但没写留在世界设施的估算。 */
    public GoalEstimate(Effort effort, String what, String how, Double farthestBlocks, Integer roughSeconds,
            List<GoalEstimate> items, boolean stillLooking, boolean uncertainQuantity, Ending ending,
            Map<String, Long> stockChanges) {
        this(effort, what, how, farthestBlocks, roughSeconds, items,
                new EstimateProjection(stillLooking, uncertainQuantity, ending, stockChanges, List.of(), Map.of(),
                        Map.of(), null));
    }

    /**
     * 档位，从轻到重排：合起来时取最重的。估不了排在要出去找前面——已经知道有一处要出门找，
     * 就照实说要出去找，不因为另一处还没看完改说估不了。
     */
    public enum Effort {
        /** 不用离开：要的东西、缺的原料都在身上，或在身边几格以内。 */
        READY,
        /** 知道在哪，走过去拿：看得见的、记得的、网络里查得到的。 */
        NEARBY,
        /** 估不了：这项能力还不估，或附近还没看完。 */
        UNKNOWN,
        /** 附近没见到，要走着找、碰上才有。 */
        SEARCH,
        /** 按这次的写法弄不到。 */
        BLOCKED;

        /** 两档里重的那一档。 */
        public Effort heavier(Effort other) {
            return compareTo(other) >= 0 ? this : other;
        }

        /** 对外的写法：ready / nearby / unknown / search / blocked。 */
        public String wireName() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** 给得出秒数的两档：不用离开、知道在哪。 */
        public boolean timed() {
            return this == READY || this == NEARBY;
        }
    }

    /** 身边几格以内算"不用离开"：伸手、走两步就够得着，和用身边的工作台一个感觉。C 玩家常识。 */
    public static final double READY_WITHIN_BLOCKS = 8;
    /** 走路每秒约几格：把代价里的格数折成秒。F 游戏事实（原版步行速度）。 */
    public static final double BLOCKS_PER_SECOND = 4.3;
    /** 粗估秒数取整到几秒：粗估只说个大概，不装精确。 */
    public static final int SECONDS_STEP = 5;

    /** 知道东西在哪时按距离分档：身边几格以内不用离开，再远要走过去。 */
    public static Effort byDistance(double blocks) {
        return blocks <= READY_WITHIN_BLOCKS ? Effort.READY : Effort.NEARBY;
    }

    /** 粗估秒数：取整到 5 秒，最少 5 秒。 */
    public static int roughSeconds(double seconds) {
        long steps = Math.round(seconds / SECONDS_STEP);
        return (int) Math.max(1, steps) * SECONDS_STEP;
    }

    public GoalEstimate {
        Objects.requireNonNull(effort, "effort");
        Objects.requireNonNull(what, "what");
        how = how == null ? "" : how;
        items = items == null ? List.of() : List.copyOf(items);
        projection = projection == null ? EstimateProjection.NONE : projection;
        // 备料失败、扫描未完或几样合起来有一步做不了，不能再把后面某处的预计到达当成已经发生。
        if (effort == Effort.BLOCKED || effort == Effort.UNKNOWN || projection.stillLooking()) {
            projection = projection.withoutEnding();
        }
        // 秒数只在算得出来的两档给；不用离开时不说走多远。要出门找、弄不到、估不了不编数字。
        if (!effort.timed()) roughSeconds = null;
        if (effort == Effort.READY || effort == Effort.BLOCKED || effort == Effort.UNKNOWN) farthestBlocks = null;
    }

    /** 附近还没看完：等一会儿再估可能就有了。 */
    public boolean stillLooking() {
        return projection.stillLooking();
    }

    /** 这条路的货或原料未确定够数，不得把它算作后面步骤已有的东西。 */
    public boolean uncertainQuantity() {
        return projection.uncertainQuantity();
    }

    /** 按估算做完以后会在哪、花多少刻；只给多步估算往后推用，不对外写出。 */
    public Ending ending() {
        return projection.ending();
    }

    /** 按估算做成这一步会多出（正数）或用掉（负数）哪些物品；只给后面步骤推演用，不对外写出。 */
    public Map<String, Long> stockChanges() {
        return projection.stockChanges();
    }

    /** 按估算做成这一步会留在世界的设施（放下就不收回的熔炉等）；只给后面步骤推演用。 */
    public List<EstimationState.Station> stations() {
        return projection.stations();
    }

    /** 做成这一步把身上各件工具（按物品写法）磨掉多少耐久；只给推演账往下记账用，不对外写出。 */
    public Map<String, Integer> toolWear() {
        return projection.toolWear();
    }

    /** 做成这一步耐久不够时各件工具现做了几把（按物品写法）；不对外写出。 */
    public Map<String, Integer> toolsMade() {
        return projection.toolsMade();
    }

    /** 选中这条路的预测区间；没算过扑空恢复时为 null。只活在估算内部，不对外写出。 */
    public Forecast forecast() {
        return projection.forecast();
    }

    /** 同一份估算，补上推演终点和耗时，只给多步估算往后推。 */
    public GoalEstimate withEnding(Ending ending) {
        return new GoalEstimate(effort, what, how, farthestBlocks, roughSeconds, items, projection.withEnding(ending));
    }

    /** 估不了：说清为什么（这项能力还不估、原料链转回了自己）。 */
    public static GoalEstimate unknown(String what, String why) {
        return new GoalEstimate(Effort.UNKNOWN, what, why, null, null, List.of(), false);
    }

    /** 附近还没看完：等一会儿再估可能就有了。 */
    public static GoalEstimate stillLooking(String what, String why) {
        return new GoalEstimate(Effort.UNKNOWN, what, why, null, null, List.of(), true);
    }

    /** 这项能力还没接估算。 */
    public static GoalEstimate notEstimated(String what) {
        return unknown(what, "这项能力还不估");
    }

    /**
     * 一次要几样：每样各估一份，合起来取最重的档位、秒数相加、最远取最大；
     * 只要一样时直接就是那一样。内部推演账（物品净变化、设施、工具磨损、终点、预测区间）
     * 的并法走 {@link EstimateProjection#merged} 一处：各样按清单顺序接力估出，
     * 磨损与现做把数相加（接力链下等于最后一样做完后的剩余读数），预测区间下界相加、上界取各份最坏。
     */
    public static GoalEstimate several(String what, List<GoalEstimate> parts) {
        if (parts.size() == 1) return parts.getFirst();
        Effort effort = Effort.READY;
        double farthest = 0;
        int seconds = 0;
        for (GoalEstimate part : parts) {
            effort = effort.heavier(part.effort());
            if (part.farthestBlocks() != null) farthest = Math.max(farthest, part.farthestBlocks());
            if (part.roughSeconds() != null) seconds += part.roughSeconds();
        }
        EstimateProjection projection = EstimateProjection.merged(parts.stream().map(GoalEstimate::projection).toList());
        return new GoalEstimate(effort, what, "一次要 " + parts.size() + " 样，逐样看 items",
                farthest > 0 ? farthest : null, seconds, parts, projection);
    }
}
