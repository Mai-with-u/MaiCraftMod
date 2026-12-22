// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.explore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.worldmemory.MemoryOrigin;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/** 途中发现账：重复看见合并成一条，远望到了升级成到访、不降级、不重写。 */
class ExploreFindingsTest {

    private static final WorldPosition SPOT = new WorldPosition(10, 64, -5, "minecraft:overworld");

    @Test
    void 同一个群系重复望见只留一条() {
        ExploreFindings findings = new ExploreFindings();
        assertEquals(ExploreFindings.Entry.NEW, findings.record(new ExploreFinding(
                ExploreFinding.Kind.BIOME, "minecraft:plains", SPOT, MemoryOrigin.SEEN)).entry());
        WorldPosition elsewhere = new WorldPosition(200, 64, -300, "minecraft:overworld");
        assertEquals(ExploreFindings.Entry.KNOWN, findings.record(new ExploreFinding(
                ExploreFinding.Kind.BIOME, "minecraft:plains", elsewhere, MemoryOrigin.SEEN)).entry());
        assertEquals(1, findings.all().size());
        // 位置不重写：留第一次看见的地方。
        assertEquals(SPOT, findings.all().get(0).position());
    }

    @Test
    void 远望到了升级成到访_不降级也不重写位置() {
        ExploreFindings findings = new ExploreFindings();
        findings.record(new ExploreFinding(ExploreFinding.Kind.BIOME, "minecraft:jungle",
                SPOT, MemoryOrigin.SEEN));
        WorldPosition visitedAt = new WorldPosition(40, 70, -40, "minecraft:overworld");
        ExploreFindings.Result upgraded = findings.record(new ExploreFinding(
                ExploreFinding.Kind.BIOME, "minecraft:jungle", visitedAt, MemoryOrigin.VISITED));
        assertEquals(ExploreFindings.Entry.UPGRADED, upgraded.entry());
        assertEquals(MemoryOrigin.VISITED, upgraded.effective().origin());
        assertEquals(SPOT, upgraded.effective().position(), "位置留第一次记下的");
        // 再望一眼不退回去。
        assertEquals(ExploreFindings.Entry.KNOWN, findings.record(new ExploreFinding(
                ExploreFinding.Kind.BIOME, "minecraft:jungle", SPOT, MemoryOrigin.SEEN)).entry());
        assertEquals(MemoryOrigin.VISITED, findings.all().get(0).origin());
    }

    @Test
    void 两处岩浆湖是两条发现() {
        ExploreFindings findings = new ExploreFindings();
        findings.record(new ExploreFinding(ExploreFinding.Kind.TERRAIN, "lava_pool", SPOT, MemoryOrigin.SEEN));
        WorldPosition another = new WorldPosition(30, 32, 20, "minecraft:overworld");
        findings.record(new ExploreFinding(ExploreFinding.Kind.TERRAIN, "lava_pool", another, MemoryOrigin.SEEN));
        assertEquals(2, findings.all().size());
    }

    @Test
    void 一片岩浆湖抽样命中好几列只算一条() {
        ExploreFindings findings = new ExploreFindings();
        // 抽样网格每 8 格一列：同一片岩浆湖命中三列，都在 24 格以内，只算一处、只发一条事件。
        for (int x = 10; x <= 26; x += 8) {
            ExploreFindings.Entry entry = findings.record(new ExploreFinding(ExploreFinding.Kind.TERRAIN,
                    "lava_pool", new WorldPosition(x, 30, -5, "minecraft:overworld"), MemoryOrigin.SEEN)).entry();
            assertEquals(x == 10 ? ExploreFindings.Entry.NEW : ExploreFindings.Entry.KNOWN, entry);
        }
        assertEquals(1, findings.all().size());
    }

    @Test
    void 有没有见过某一种发现() {
        ExploreFindings findings = new ExploreFindings();
        findings.record(new ExploreFinding(ExploreFinding.Kind.TERRAIN, "lava_pool", SPOT, MemoryOrigin.SEEN));
        assertTrue(findings.hasAny(ExploreFinding.Kind.TERRAIN));
        assertFalse(findings.hasAny(ExploreFinding.Kind.BIOME));
    }

    @Test
    void 路过清单按种类分组每条带坐标() {
        ExploreFindings findings = new ExploreFindings();
        findings.record(new ExploreFinding(ExploreFinding.Kind.TERRAIN, "lava_pool", SPOT, MemoryOrigin.SEEN));
        findings.record(new ExploreFinding(ExploreFinding.Kind.BIOME, "minecraft:plains", SPOT, MemoryOrigin.VISITED));
        findings.record(new ExploreFinding(ExploreFinding.Kind.BLOCK, "minecraft:chest",
                new WorldPosition(24, 63, 0, "minecraft:overworld"), MemoryOrigin.SEEN));
        assertEquals("；途中路过：群系 minecraft:plains（10, 64, -5）；地形要素 lava_pool（10, 64, -5）；"
                + "留意方块 minecraft:chest（24, 63, 0）", findings.passedBySection());
    }

    @Test
    void 一条发现都没有时清单给空串结果不加空段() {
        assertEquals("", new ExploreFindings().passedBySection());
    }
}
