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
 * 各样按清单顺序接力估出，耐久取后一份的读数（等于磨损相加）、预测区间下界相加上界取各份最坏。
 */
class EstimateProjectionTest {

    private static final String PICK = "minecraft:iron_pickaxe";

    /** 一份带账的推演：终点、物品净变化、设施、耐久、预测区间各自可给。 */
    private static EstimateProjection projection(GoalEstimate.Ending ending, Map<String, Long> changes,
            Map<String, Integer> tools, GoalEstimate.Forecast forecast) {
        return new EstimateProjection(false, false, ending, changes, List.of(), tools, forecast);
    }

    @Test
    void 耐久按清单顺序取后一份的读数_接力等于磨损相加() {
        // 两样都要用同一把镐挖，样一样二接力估：起点 100，样一挖完剩 60，样二从 60 接着挖完剩 30。
        // 合并后整单「拿完两样剩 30」＝起点减去两份磨损之和（40＋30），不是两份里较松的那个读数。
        EstimateProjection merged = EstimateProjection.merged(List.of(
                projection(GoalEstimate.Ending.NONE, Map.of(), Map.of(PICK, 60), null),
                projection(GoalEstimate.Ending.NONE, Map.of(), Map.of(PICK, 30), null)));
        assertEquals(30, merged.toolUsesLeft().get(PICK));
    }

    @Test
    void 物品净变化同写法相加_设施照单累加_挡账标记任一份成立就成立() {
        EstimateProjection first = new EstimateProjection(false, false, GoalEstimate.Ending.NONE,
                Map.of("minecraft:oak_log", 2L), List.of(
                        new EstimationState.Station("minecraft:furnace", WorldPosition.here(1, 64, 1))),
                Map.of(), null);
        EstimateProjection second = new EstimateProjection(true, true, GoalEstimate.Ending.NONE,
                Map.of("minecraft:oak_log", -3L), List.of(
                        new EstimationState.Station("minecraft:brewing_stand", WorldPosition.here(2, 64, 2))),
                Map.of(), null);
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
    void 终点耗时相加且落点取最后一份_最后一份没落点时整份没有终点() {
        WorldPosition midway = WorldPosition.here(10, 64, 0);
        WorldPosition last = WorldPosition.here(30, 64, 0);
        EstimateProjection merged = EstimateProjection.merged(List.of(
                projection(GoalEstimate.Ending.at(midway, 60), Map.of(), Map.of(), null),
                projection(GoalEstimate.Ending.within(last, 4, 40), Map.of(), Map.of(), null)));
        assertEquals(last, merged.ending().at());
        assertEquals(4, merged.ending().withinBlocks());
        assertEquals(100, merged.ending().ticks(), "耗时是各份相加");

        EstimateProjection cutShort = EstimateProjection.merged(List.of(
                projection(GoalEstimate.Ending.at(midway, 60), Map.of(), Map.of(), null),
                projection(GoalEstimate.Ending.NONE, Map.of(), Map.of(), null)));
        assertEquals(GoalEstimate.Ending.NONE, cutShort.ending(), "最后一份没推演出终点，整份不给终点");
    }

    @Test
    void 预测区间下界相加上界取各份最坏_有一份说不准整份就说不准() {
        EstimateProjection merged = EstimateProjection.merged(List.of(
                projection(GoalEstimate.Ending.NONE, Map.of(), Map.of(), new GoalEstimate.Forecast(200, 800L)),
                projection(GoalEstimate.Ending.NONE, Map.of(), Map.of(), new GoalEstimate.Forecast(100, 500L))));
        assertEquals(300, merged.forecast().lowerTicks(), "下界是各份先试命中的花费相加");
        assertEquals(800L, merged.forecast().upperTicks(), "上界取各份里最坏的恢复花费");

        // 一份的恢复要出门找（上界说不出）：整份的下界仍相加，上界说不准。
        GoalEstimate.Forecast openEnded = EstimateProjection.merged(List.of(
                projection(GoalEstimate.Ending.NONE, Map.of(), Map.of(), new GoalEstimate.Forecast(200, 800L)),
                projection(GoalEstimate.Ending.NONE, Map.of(), Map.of(), new GoalEstimate.Forecast(100, null)))
                ).forecast();
        assertEquals(300, openEnded.lowerTicks());
        assertNull(openEnded.upperTicks());
        // 一份没算过预测区间：整份不编，留空。
        assertNull(EstimateProjection.merged(List.of(
                projection(GoalEstimate.Ending.NONE, Map.of(), Map.of(), new GoalEstimate.Forecast(200, 800L)),
                projection(GoalEstimate.Ending.NONE, Map.of(), Map.of(), null))).forecast());
    }

    @Test
    void 几样合估带上各样的耐久与预测区间_不再丢账() {
        // 此前几样合并时把耐久与预测区间丢掉（写死空账），这里钉住这两个维度都并进整单估算。
        GoalEstimate first = new GoalEstimate(GoalEstimate.Effort.NEARBY, "矿石 ×10", "走去采掘", 12.0, 20,
                List.of(),
                new EstimateProjection(false, false, GoalEstimate.Ending.at(WorldPosition.here(10, 64, 0), 400),
                        Map.of("maicraft_test:ore", 10L), List.of(), Map.of(PICK, 60),
                        new GoalEstimate.Forecast(400, 800L)));
        GoalEstimate second = new GoalEstimate(GoalEstimate.Effort.NEARBY, "木头 ×5", "走去砍树", 20.0, 30,
                List.of(),
                new EstimateProjection(false, false, GoalEstimate.Ending.at(WorldPosition.here(30, 64, 0), 600),
                        Map.of("minecraft:oak_log", 5L), List.of(), Map.of("minecraft:iron_axe", 90), null));

        GoalEstimate all = GoalEstimate.several("一次要两样", List.of(first, second));

        assertEquals(60, all.toolUsesLeft().get(PICK), "整单带上各样接力后的耐久账");
        assertEquals(90, all.toolUsesLeft().get("minecraft:iron_axe"));
        // 第二份没算过预测区间，整份不编，留空；换成两份都算过时下界相加、上界取最坏。
        assertNull(all.forecast());
        GoalEstimate bothForecasted = GoalEstimate.several("一次要两样", List.of(first,
                new GoalEstimate(second.effort(), second.what(), second.how(), second.farthestBlocks(),
                        second.roughSeconds(), second.items(),
                        second.projection().withForecast(new GoalEstimate.Forecast(300, 500L)))));
        assertEquals(700, bothForecasted.forecast().lowerTicks());
        assertEquals(800L, bothForecasted.forecast().upperTicks(), "上界取各份最坏");
        assertEquals(50, all.roughSeconds(), "对外读数照旧：秒数相加");
        assertEquals(10L, all.stockChanges().get("maicraft_test:ore"));
        assertEquals(5L, all.stockChanges().get("minecraft:oak_log"));
    }
}
