// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.ability;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一步估算往推演账交的东西与只在估算内部用的读数：按估算做成这一步会多出（正数）或用掉（负数）哪些物品、
 * 会留在世界的设施、身上各件工具还剩多少耐久、做完会站在哪花几刻、有没有附近还没看完或数量没把握、
 * 这条路的预测区间。只活在估算里，不对外写出；不可变。
 *
 * <p>几份这样的账并成一份（一次要几样的逐样合并、一处凑够件数的几段合并）全仓只有 {@link #merged}
 * 一个定义：各样按清单顺序接力估出（后一样从前一样估完的推演账起算），所以耐久按顺序取后一份的读数
 * （与把各份的磨损相加是同一个数）、物品净变化同写法相加、设施照单累加、终点耗时相加且落点取最后一份、
 * 预测区间下界相加且上界取各份最坏（有一份说不出上界，整份就说不准）。
 *
 * @param stillLooking      估不了是因为附近还没扫完：等一会儿再估可能就有了
 * @param uncertainQuantity 这条路的货或原料未确定够数，不得把它算作后面步骤已有的东西
 * @param ending            按估算做完以后会在哪、花多少刻；没推演出终点为 {@link GoalEstimate.Ending#NONE}
 * @param stockChanges      会多出（正数）或用掉（负数）哪些物品的净变化账
 * @param stations          会留在世界的设施（放下就不收回的熔炉等），同一类型先后交给入账时覆盖
 * @param toolUsesLeft      做完这一步后身上各件工具（按物品写法）还剩多少耐久
 * @param forecast          选中这条路的预测区间；没算过扑空恢复时为 null
 */
public record EstimateProjection(boolean stillLooking, boolean uncertainQuantity, GoalEstimate.Ending ending,
        Map<String, Long> stockChanges, List<EstimationState.Station> stations,
        Map<String, Integer> toolUsesLeft, GoalEstimate.Forecast forecast) {

    /** 什么都没推演出来的空账：弄不到、估不了与还没接估算的估算都用它。 */
    public static final EstimateProjection NONE = new EstimateProjection(false, false, GoalEstimate.Ending.NONE,
            Map.of(), List.of(), Map.of(), null);

    public EstimateProjection {
        ending = ending == null ? GoalEstimate.Ending.NONE : ending;
        stockChanges = stockChanges == null ? Map.of() : Map.copyOf(stockChanges);
        stations = stations == null ? List.of() : List.copyOf(stations);
        toolUsesLeft = toolUsesLeft == null ? Map.of() : Map.copyOf(toolUsesLeft);
    }

    /**
     * 几份账并成一份，并法全仓只此一处。各份从同一份清单的先后接力估出，不能按同一时刻的平行预算读：
     * 耐久取后一份的读数（它已按前面各份扣过，等于磨损相加）；设施逐台累加，同一类型的先后
     * 由入进推演账时的覆盖语义裁决；物品净变化同写法相加，正负自然抵消。
     */
    public static EstimateProjection merged(List<EstimateProjection> parts) {
        if (parts.isEmpty()) return NONE;
        boolean looking = false;
        boolean uncertain = false;
        long ticks = 0;
        Map<String, Long> changes = new LinkedHashMap<>();
        List<EstimationState.Station> placed = new ArrayList<>();
        Map<String, Integer> tools = new LinkedHashMap<>();
        long lowerTicks = 0;
        Long upperTicks = 0L;
        boolean forecasted = true;
        for (EstimateProjection part : parts) {
            looking |= part.stillLooking();
            uncertain |= part.uncertainQuantity();
            ticks += part.ending().ticks();
            part.stockChanges().forEach((specifier, delta) -> changes.merge(specifier, delta, Long::sum));
            placed.addAll(part.stations());
            tools.putAll(part.toolUsesLeft());
            if (part.forecast() == null) {
                // 有一份没算过预测区间：整份的命中花费凑不齐，不编，留空。
                forecasted = false;
            } else {
                lowerTicks += part.forecast().lowerTicks();
                // 上界取各份里最坏的；有一份的恢复要出门找（说不出上界），整份就说不准。
                if (upperTicks != null) {
                    upperTicks = part.forecast().upperTicks() == null
                            ? null : Math.max(upperTicks, part.forecast().upperTicks());
                }
            }
        }
        GoalEstimate.Ending last = parts.getLast().ending();
        GoalEstimate.Ending ending = last.at() != null
                ? new GoalEstimate.Ending(last.at(), last.withinBlocks(), ticks)
                : GoalEstimate.Ending.NONE;
        return new EstimateProjection(looking, uncertain, ending, changes, placed, tools,
                forecasted ? new GoalEstimate.Forecast(lowerTicks, upperTicks) : null);
    }

    /** 数量没把握不靠各份自报时（几处加起来明确不够数）就地翻开这一标记。 */
    public EstimateProjection withUncertainQuantity(boolean uncertainQuantity) {
        if (this.uncertainQuantity == uncertainQuantity) return this;
        return new EstimateProjection(stillLooking, uncertainQuantity, ending, stockChanges, stations,
                toolUsesLeft, forecast);
    }

    /** 附近还没看完的说法由便捷构造与还没看完的工厂带入。 */
    public EstimateProjection withStillLooking(boolean stillLooking) {
        if (this.stillLooking == stillLooking) return this;
        return new EstimateProjection(stillLooking, uncertainQuantity, ending, stockChanges, stations,
                toolUsesLeft, forecast);
    }

    /** 换上推演终点（耗时另算），只给多步估算往后推。 */
    public EstimateProjection withEnding(GoalEstimate.Ending ending) {
        if (this.ending.equals(ending)) return this;
        return new EstimateProjection(stillLooking, uncertainQuantity, ending, stockChanges, stations,
                toolUsesLeft, forecast);
    }

    /** 弄不到、估不了或还没看完时终点作废，不能再把预计到达当成已经发生；账目保留。 */
    public EstimateProjection withoutEnding() {
        if (ending.at() == null && ending.ticks() == 0) return this;
        return new EstimateProjection(stillLooking, uncertainQuantity, GoalEstimate.Ending.NONE, stockChanges,
                stations, toolUsesLeft, forecast);
    }

    /** 补上扑空恢复算出的预测区间。 */
    public EstimateProjection withForecast(GoalEstimate.Forecast forecast) {
        if (this.forecast != null && this.forecast.equals(forecast)) return this;
        return new EstimateProjection(stillLooking, uncertainQuantity, ending, stockChanges, stations,
                toolUsesLeft, forecast);
    }
}
