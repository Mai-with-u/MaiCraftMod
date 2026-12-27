// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.ability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/** 多步估算推演的物品账、位置范围与耗时：只活在估算里，账上同类先正负抵消。 */
class EstimationStateTest {

    @Test
    void 用掉原料先抵消前面步骤多出来的同类物品_抵不完才记负数() {
        EstimationState state = EstimationState.empty().plus("minecraft:oak_log", 2);

        state = state.change("minecraft:oak_log", -1, String::equals);
        assertEquals(1, state.extra("minecraft:oak_log"));

        state = state.change("minecraft:oak_log", -3, String::equals);
        assertEquals(-2, state.extra("minecraft:oak_log"), "不够的才记成还缺两件");
    }

    @Test
    void 终点给范围时保留中心与半径_没终点时保留原来的位置和范围() {
        WorldPosition here = WorldPosition.here(0, 64, 0);
        EstimationState state = EstimationState.empty()
                .advance(GoalEstimate.Ending.within(here, 12, 60));
        assertEquals(12, state.positionSpreadBlocks());
        assertEquals(60, state.elapsedTicks());

        state = state.advance(GoalEstimate.Ending.NONE);
        assertEquals(here, state.position().orElseThrow());
        assertEquals(12, state.positionSpreadBlocks());
        assertEquals(60, state.elapsedTicks());
    }

    @Test
    void 留在世界的同种设施只记最新一台_位置跟着换() {
        EstimationState state = EstimationState.empty()
                .withStation(new EstimationState.Station("minecraft:furnace", WorldPosition.here(1, 64, 1)))
                .withStation(new EstimationState.Station("minecraft:furnace", WorldPosition.here(5, 64, 5)));

        assertEquals(1, state.stations().size());
        assertEquals(WorldPosition.here(5, 64, 5), state.station("minecraft:furnace").orElseThrow().at());
    }

    @Test
    void 在做的一批要有标识_成品写法_正件数与非负完成时刻() {
        WorldPosition at = WorldPosition.here(1, 64, 1);
        assertNull(new EstimationState.Station("minecraft:furnace", at).batch(), "没记批次就是没有");
        assertTrue(new EstimationState.Station("minecraft:furnace", at,
                new EstimationState.Station.Batch("r1", "minecraft:iron_ingot", 8, 0)).making(), "完成时刻可以是当下");
        assertThrows(IllegalArgumentException.class,
                () -> new EstimationState.Station.Batch("r1", "minecraft:iron_ingot", 0, 10));
        assertThrows(IllegalArgumentException.class,
                () -> new EstimationState.Station.Batch("r1", "minecraft:iron_ingot", 8, -1));
        assertThrows(NullPointerException.class,
                () -> new EstimationState.Station.Batch("r1", null, 8, 10));
        assertThrows(NullPointerException.class,
                () -> new EstimationState.Station(null, at));
    }

    @Test
    void 工具磨损账接着累加_现做把数一起记_没记过的工具按零读() {
        EstimationState state = EstimationState.empty()
                .addToolWear("minecraft:iron_pickaxe", 40, 1)
                .addToolWear("minecraft:iron_pickaxe", 30, 1);

        assertEquals(70, state.toolWear("minecraft:iron_pickaxe"), "同一件工具的磨损接着累加");
        assertEquals(2, state.toolsMade("minecraft:iron_pickaxe"), "现做把数也接着累加");
        assertEquals(0, state.toolWear("minecraft:iron_axe"), "没记过的工具按零读，不当成已经磨光");
    }
}
