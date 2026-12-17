// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.farmersdelight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.ability.machine.spi.MachineState;

import com.google.gson.JsonObject;

/**
 * 农夫乐事方块在观察里的字段：灶台给点没点着与顶面的食物，煎锅给热源、锅里的料与火焰附加，
 * 切割板给食材或雕刻的工具，篮子不给字段；空着的字段省略，不冒充有东西。
 */
class FarmersDelightSightTest {

    private static final BlockPos AT = new BlockPos(2, 64, 2);

    /** 各读数的替身：只有 AT 这一格有内容，其余格读不到。 */
    private static final Map<String, Object> READINGS = new HashMap<>();

    private static final FarmersDelightReads STUB_READS = new FarmersDelightReads() {
        @Override public Optional<List<MachineState.Shown>> meal(Level level, BlockPos at) {
            return Optional.empty();
        }

        @Override public Optional<Boolean> heated(Level level, BlockPos at) {
            return Optional.ofNullable((Boolean) READINGS.get("heated"));
        }

        @Override public Optional<List<MachineState.Shown>> stoveTop(Level level, BlockPos at) {
            return Optional.ofNullable((List<MachineState.Shown>) READINGS.get("stoveTop"));
        }

        @Override public Optional<List<MachineState.Shown>> skilletContents(Level level, BlockPos at) {
            return Optional.ofNullable((List<MachineState.Shown>) READINGS.get("skillet"));
        }

        @Override public Optional<Integer> skilletFireAspect(Level level, BlockPos at) {
            return Optional.ofNullable((Integer) READINGS.get("fireAspect"));
        }

        @Override public Optional<List<MachineState.Shown>> cuttingBoardContents(Level level, BlockPos at) {
            return Optional.ofNullable((List<MachineState.Shown>) READINGS.get("board"));
        }

        @Override public Optional<Boolean> cuttingBoardCarved(Level level, BlockPos at) {
            return Optional.ofNullable((Boolean) READINGS.get("carved"));
        }
    };

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static FarmersDelightCompat compat() {
        return new FarmersDelightCompat(STUB_READS);
    }

    private static List<MachineState.Shown> one(String itemId) {
        return List.of(new MachineState.Shown(itemId, 1));
    }

    @Test
    void 灶台给点没点着与顶面的食物_空着省略() {
        BlockState lit = Blocks.FURNACE.defaultBlockState().setValue(BlockStateProperties.LIT, true);
        JsonObject summary = FarmersDelightSight.stove(compat(), null, AT, lit);
        assertEquals(true, summary.get("lit").getAsBoolean());
        assertFalse(summary.has("food"), "顶面空着不给 food");
        READINGS.put("stoveTop", one("farmersdelight:pasta"));
        try {
            summary = FarmersDelightSight.stove(compat(), null, AT, lit);
            assertTrue(summary.get("food").toString().contains("farmersdelight:pasta"));
        } finally {
            READINGS.clear();
        }
    }

    @Test
    void 煎锅给热源与锅里的料_火焰附加没带不给() {
        READINGS.put("heated", Boolean.TRUE);
        JsonObject summary = FarmersDelightSight.skillet(compat(), null, AT);
        assertEquals(true, summary.get("heated").getAsBoolean());
        assertFalse(summary.has("food"), "空锅不给 food");
        assertFalse(summary.has("fire_aspect"), "没附魔不给 fire_aspect");
        READINGS.put("skillet", one("farmersdelight:raw_pasta"));
        READINGS.put("fireAspect", 2);
        try {
            summary = FarmersDelightSight.skillet(compat(), null, AT);
            assertTrue(summary.get("food").toString().contains("farmersdelight:raw_pasta"));
            assertEquals(2, summary.get("fire_aspect").getAsInt());
        } finally {
            READINGS.clear();
        }
    }

    @Test
    void 切割板放食材给food_雕了工具给carved_空板不给字段() {
        assertTrue(FarmersDelightSight.cuttingBoard(compat(), null, AT).keySet().isEmpty(), "空板什么都不给");
        READINGS.put("board", one("farmersdelight:pasta"));
        try {
            JsonObject summary = FarmersDelightSight.cuttingBoard(compat(), null, AT);
            assertTrue(summary.get("food").toString().contains("farmersdelight:pasta"));
            assertFalse(summary.has("carved"));
            READINGS.put("carved", Boolean.TRUE);
            summary = FarmersDelightSight.cuttingBoard(compat(), null, AT);
            assertTrue(summary.has("carved"), "雕了工具给工具 ID");
            assertFalse(summary.has("food"), "雕了工具就不算食材");
        } finally {
            READINGS.clear();
        }
    }

    @Test
    void 联动入口的读法都经停用包装转发() {
        FarmersDelightCompat compat = compat();
        assertEquals(Optional.empty(), compat.cuttingBoardContents(null, AT));
        assertEquals(Optional.empty(), compat.cuttingBoardCarved(null, AT));
        assertEquals(Optional.empty(), compat.skilletFireAspect(null, AT));
        assertEquals(Optional.empty(), compat.stoveTop(null, AT));
    }
}
