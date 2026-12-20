// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;

/**
 * 挑垫料的判断：背包里明明有泥土、圆石这类合格废料时，判断不得说"身上没有"——
 * 实机：刚从网络取来 16 块圆石，四秒后填坑报"身上没有多余的回填方块"；下矿垫脚也一样卡在台阶上。
 * 根因是"上一个目标刚拿到的"整批留成要留，顺路垫脚那一档过它，填坑与挖楼梯垫脚那一档只过预留。
 */
class FillerPlacementTest {

    @BeforeAll
    static void bootstrapRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void 背包里的圆石只过预留一档时判断为可垫() {
        // 复现场景：上一个目标刚拿到 16 块圆石整批要留；填坑与挖楼梯垫脚只过预留（预留为空即什么都不留），圆石必须可用。
        Map<String, Integer> carried = Map.of("minecraft:cobblestone", 16);
        ItemsToKeep reserveOnly = ItemsToKeep.NOTHING;

        assertFalse(FillerPlacement.fillable(carried, reserveOnly).isEmpty());
        assertEquals(List.of("minecraft:cobblestone"), FillerPlacement.fillable(carried, reserveOnly));
    }

    @Test
    void 顺路垫脚那一档整批要留时照样判不出垫料() {
        // 挖了三块圆石要做石镐，爬上来时不把这三块垫下去：这一档留够数就不垫，多出来的才垫。
        ItemsToKeep keepAllSixteen = itemId -> 16;

        assertEquals(List.of(), FillerPlacement.fillable(Map.of("minecraft:cobblestone", 16), keepAllSixteen));
        assertEquals(List.of("minecraft:cobblestone"),
                FillerPlacement.fillable(Map.of("minecraft:cobblestone", 20), keepAllSixteen));
    }

    @Test
    void 会往下掉的方块不拿去垫() {
        assertTrue(FillerPlacement.fillable(Map.of("minecraft:sand", 10), ItemsToKeep.NOTHING).isEmpty());
    }
}
