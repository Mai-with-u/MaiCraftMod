// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.ability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/**
 * 几份估算的内部推演账并成一份的并法（全仓只有 EstimateProjection.merged 一处）：
 * 磨损与现做把数相加（接力链下等于取后一份的剩余读数，凑件数链下相加才不漏前几段）、
 * 预测区间下界与上界都相加、终点耗时相加且落点取最后一份。
 */
class EstimateProjectionTest {

    private static final String PICK = "minecraft:iron_pickaxe";

    /** 一份带账的推演：终点、物品净变化、设施、磨损与现做把数、预测区间各自可给。 */
    private static EstimateProjection projection(GoalEstimate.Ending ending, Map<String, Long> changes,
            Map<String, Integer> wear, Map<String, Integer> made, GoalEstimate.Forecast forecast) {
        return new EstimateProjection(false, false, ending, changes, List.of(), wear, made, forecast);
    }

    /** 不带磨损与现做账的一份推演。 */
    private static EstimateProjection projection(GoalEstimate.Ending ending, Map<String, Long> changes,
            GoalEstimate.Forecast forecast) {
        return projection(ending, changes, Map.of(), Map.of(), forecast);
    }

    @Test
    void 磨损相加_凑件数几段各自从现实估的磨损不漏前面几段() {
        // 两处各自从当前现实估（段间不接力），各磨 40、30：合并后磨损 70。
        // 取后一份只算出 30，会漏掉前面几段磨掉的，凑件数的乐观误估就此消除。
        EstimateProjection merged = EstimateProjection.merged(List.of(
                projection(GoalEstimate.Ending.NONE, Map.of(), Map.of(PICK, 40), Map.of(), null),
                projection(GoalEstimate.Ending.NONE, Map.of(), Map.of(PICK, 30), Map.of(), null)));
        assertEquals(70, merged.toolWear().get(PICK), "磨损是各段相加");
    }

    @Test
    void 现做把数相加_接力等于磨损相加与取后一份的剩余是同一个数() {
        // 整单逐样接力：起点剩 20 点（满耐久 45），样一挖 40 要现做 1 把、磨 40；
        // 样二从换算出的剩余 25 接着挖 30 又现做 1 把、磨 30。合并后磨损 70、现做 2 把——
        // 拿真身 20 换算剩余：20 − 70 + 2×45 = 40，与「最后一样做完剩余 40」逐段递推是同一个数。
        EstimateProjection merged = EstimateProjection.merged(List.of(
                projection(GoalEstimate.Ending.NONE, Map.of(), Map.of(PICK, 40), Map.of(PICK, 1), null),
                projection(GoalEstimate.Ending.NONE, Map.of(), Map.of(PICK, 30), Map.of(PICK, 1), null)));
        assertEquals(70, merged.toolWear().get(PICK));
        assertEquals(2, merged.toolsMade().get(PICK));
    }

    @Test
    void 物品净变化同写法相加_设施照单累加_挡账标记任一份成立就成立() {
        EstimateProjection first = new EstimateProjection(false, false, GoalEstimate.Ending.NONE,
                Map.of("minecraft:oak_log", 2L), List.of(
                        new EstimationState.Station("minecraft:furnace", WorldPosition.here(1, 64, 1))),
                Map.of(), Map.of(), null);
        EstimateProjection second = new EstimateProjection(true, true, GoalEstimate.Ending.NONE,
                Map.of("minecraft:oak_log", -3L), List.of(
                        new EstimationState.Station("minecraft:brewing_stand", WorldPosition.here(2, 64, 2))),
                Map.of(), Map.of(), null);
        EstimateProjection merged = EstimateProjection.merged(List.of(first, second));
        assertEquals(-1L, merged.stockChanges().get("minecraft:oak_log"), "多出两件再用掉三件，还缺一件");
        assertEquals(2, merged.stations().size());
        assertTrue(merged.stillLooking());
        assertTrue(merged.uncertainQuantity());
        // 挡账标记任一份没翻开时保持没翻开。
        assertFalse(EstimateProjection.merged(List.of(EstimateProjection.NONE, EstimateProjection.NONE))
                .uncertainQuantity());
    }

    @Test
    void 终点耗时相加且落点取最后一份_最后一份没落点时落点作废耗时保留() {
        WorldPosition midway = WorldPosition.here(10, 64, 0);
        WorldPosition last = WorldPosition.here(30, 64, 0);
        EstimateProjection merged = EstimateProjection.merged(List.of(
                projection(GoalEstimate.Ending.at(midway, 60), Map.of(), null),
                projection(GoalEstimate.Ending.within(last, 4, 40), Map.of(), null)));
        assertEquals(last, merged.ending().at());
        assertEquals(4, merged.ending().withinBlocks());
        assertEquals(100, merged.ending().ticks(), "耗时是各份相加");

        // 最后一份没推演出落点：落点作废，但已经算出的各份耗时保留（与 withoutEnding 的语义一致），
        // 不再把可用耗时整份丢掉。
        EstimateProjection cutShort = EstimateProjection.merged(List.of(
                projection(GoalEstimate.Ending.at(midway, 60), Map.of(), null),
                projection(GoalEstimate.Ending.NONE, Map.of(), null)));
        assertNull(cutShort.ending().at(), "最后一份没推演出落点，整份不给落点");
        assertEquals(60, cutShort.ending().ticks(), "耗时保留");
    }

    @Test
    void 预测区间下界与上界都相加_有一份说不准整份就说不准() {
        // 几样逐样都要做，总最坏是各份最坏恢复花费之和，取最大会低估。
        EstimateProjection merged = EstimateProjection.merged(List.of(
                projection(GoalEstimate.Ending.NONE, Map.of(), new GoalEstimate.Forecast(200, 800L)),
                projection(GoalEstimate.Ending.NONE, Map.of(), new GoalEstimate.Forecast(100, 500L))));
        assertEquals(300, merged.forecast().lowerTicks(), "下界是各份先试命中的花费相加");
        assertEquals(1300L, merged.forecast().upperTicks(), "上界是各份最坏恢复花费相加");

        // 一份的恢复要出门找（上界说不出）：整份的下界仍相加，上界说不准。
        GoalEstimate.Forecast openEnded = EstimateProjection.merged(List.of(
                projection(GoalEstimate.Ending.NONE, Map.of(), new GoalEstimate.Forecast(200, 800L)),
                projection(GoalEstimate.Ending.NONE, Map.of(), new GoalEstimate.Forecast(100, null)))
                ).forecast();
        assertEquals(300, openEnded.lowerTicks());
        assertNull(openEnded.upperTicks());
        // 一份没算过预测区间：整份不编，留空。
        assertNull(EstimateProjection.merged(List.of(
                projection(GoalEstimate.Ending.NONE, Map.of(), new GoalEstimate.Forecast(200, 800L)),
                projection(GoalEstimate.Ending.NONE, Map.of(), null))).forecast());
    }

    @Test
    void 几样合估带上各样的磨损与预测区间_不再丢账() {
        // 此前几样合并时把耐久与预测区间丢掉（写死空账），这里钉住这两个维度都并进整单估算。
        GoalEstimate first = new GoalEstimate(GoalEstimate.Effort.NEARBY, "矿石 ×10", "走去采掘", 12.0, 20,
                List.of(),
                new EstimateProjection(false, false, GoalEstimate.Ending.at(WorldPosition.here(10, 64, 0), 400),
                        Map.of("maicraft_test:ore", 10L), List.of(), Map.of(PICK, 40), Map.of(PICK, 1),
                        new GoalEstimate.Forecast(400, 800L)));
        GoalEstimate second = new GoalEstimate(GoalEstimate.Effort.NEARBY, "木头 ×5", "走去砍树", 20.0, 30,
                List.of(),
                new EstimateProjection(false, false, GoalEstimate.Ending.at(WorldPosition.here(30, 64, 0), 600),
                        Map.of("minecraft:oak_log", 5L), List.of(), Map.of("minecraft:iron_axe", 25), Map.of(),
                        null));

        GoalEstimate all = GoalEstimate.several("一次要两样", List.of(first, second));

        assertEquals(40, all.toolWear().get(PICK), "整单带上各样接力后的磨损账");
        assertEquals(1, all.toolsMade().get(PICK));
        assertEquals(25, all.toolWear().get("minecraft:iron_axe"));
        // 第二份没算过预测区间，整份不编，留空；换成两份都算过时下界与上界都相加。
        assertNull(all.forecast());
        GoalEstimate bothForecasted = GoalEstimate.several("一次要两样", List.of(first,
                new GoalEstimate(second.effort(), second.what(), second.how(), second.farthestBlocks(),
                        second.roughSeconds(), second.items(),
                        second.projection().withForecast(new GoalEstimate.Forecast(300, 500L)))));
        assertEquals(700, bothForecasted.forecast().lowerTicks());
        assertEquals(1300L, bothForecasted.forecast().upperTicks(), "上界是各份最坏相加");
        assertEquals(50, all.roughSeconds(), "对外读数照旧：秒数相加");
        assertEquals(10L, all.stockChanges().get("maicraft_test:ore"));
        assertEquals(5L, all.stockChanges().get("minecraft:oak_log"));
    }
}
