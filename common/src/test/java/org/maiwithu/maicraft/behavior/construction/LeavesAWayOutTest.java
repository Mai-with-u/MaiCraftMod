// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.construction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.navigation.SealedPocket;

/**
 * 出口格判断：四面墙的蓝图放最后一块会围死，那块是出口格；三面墙、带门洞的蓝图没有出口格；
 * 还没砌的蓝图格也算障碍；人不知道站在哪时不算；人站得比蓝图最低层高时不问（人在往上盖，不是被困）。
 */
class LeavesAWayOutTest {

    private static final BlockPos CENTER = new BlockPos(0, 64, 0);
    private static final int MAX_DROP = LeavesAWayOut.MAX_DROP;

    /** 简化的封死替身：从脚下水平四连通铺开，墙（外加 extra 里的格）走不过，铺出四格以外就是出得去。 */
    private static SealedPocket floodPocket(Set<BlockPos> walls) {
        return (feet, extra, maxDrop) -> {
            Set<BlockPos> blocked = new HashSet<>(walls);
            blocked.addAll(extra);
            Deque<BlockPos> queue = new ArrayDeque<>();
            Set<BlockPos> seen = new HashSet<>();
            seen.add(feet);
            queue.add(feet);
            while (!queue.isEmpty()) {
                BlockPos at = queue.removeFirst();
                if (Math.abs(at.getX() - feet.getX()) > 4 || Math.abs(at.getZ() - feet.getZ()) > 4) return false;
                for (Direction side : Direction.Plane.HORIZONTAL) {
                    BlockPos next = at.relative(side);
                    if (!blocked.contains(next) && seen.add(next)) queue.add(next);
                }
            }
            return true;
        };
    }

    /** 一圈墙（四面，或去掉一格留门洞），都在 y=64。 */
    private static Set<BlockPos> wall(Set<BlockPos> out, BlockPos... missing) {
        for (int i = -1; i <= 1; i++) {
            out.add(new BlockPos(i, 64, -1));
            out.add(new BlockPos(i, 64, 1));
            out.add(new BlockPos(-1, 64, i));
            out.add(new BlockPos(1, 64, i));
        }
        for (BlockPos hole : missing) out.remove(hole);
        return out;
    }

    @Test
    void 四面墙放最后一块会围死_那块是出口格() {
        // 墙已砌了七块，手里这块是最后一块：放完八块齐了，人站屋中间出不去——它是出口格。
        Set<BlockPos> built = wall(new HashSet<>(), new BlockPos(0, 64, 1));
        assertTrue(LeavesAWayOut.sealedAfterPlacing(floodPocket(built), new BlockPos(0, 64, 1), Set.of(), 64, CENTER, MAX_DROP),
                "放完最后一块，四面齐了，人被围死");
    }

    @Test
    void 三面墙的蓝图没有出口格() {
        // 北面一整面不砌：九块砌了八块，放手里最后一块，人还是能从空着的北面走出去。
        Set<BlockPos> built = new HashSet<>();
        for (int i = -1; i <= 1; i++) {
            built.add(new BlockPos(i, 64, 1));
            built.add(new BlockPos(-1, 64, i));
            built.add(new BlockPos(1, 64, i));
        }
        built.remove(new BlockPos(-1, 64, -1));
        assertFalse(LeavesAWayOut.sealedAfterPlacing(floodPocket(built), new BlockPos(-1, 64, -1), Set.of(), 64, CENTER, MAX_DROP),
                "北面开着，放哪块都围不死人");
    }

    @Test
    void 蓝图带门洞时没有出口格() {
        // 门洞是蓝图声明要空着的格（不在还没砌的格里）：放最后一块墙，人照样从门洞出去。
        Set<BlockPos> built = wall(new HashSet<>(), new BlockPos(0, 64, -1));
        assertFalse(LeavesAWayOut.sealedAfterPlacing(floodPocket(built), new BlockPos(0, 64, 1), Set.of(), 64, CENTER, MAX_DROP),
                "门洞空着，放哪块都围不死人");
    }

    @Test
    void 还没砌的蓝图格也算障碍() {
        // 门洞那格也是蓝图要砌的格、还没轮到：等它砌上人就出不去了，手里这块也算出口格。
        Set<BlockPos> built = wall(new HashSet<>(), new BlockPos(0, 64, -1));
        assertTrue(LeavesAWayOut.sealedAfterPlacing(floodPocket(built), new BlockPos(0, 64, 1),
                        Set.of(new BlockPos(0, 64, -1)), 64, CENTER, MAX_DROP),
                "门洞那格按顺序马上也会砌上，不能指望它一直开着");
    }

    /** 记下每次被问的参数的替身：核实判断把要放的格与还没砌的格并进障碍、把脚下格剔出去。 */
    private static final class Asked implements SealedPocket {
        BlockPos feet;
        Set<BlockPos> extra;
        int maxDrop;
        boolean answer;

        @Override public boolean sealed(BlockPos feet, Set<BlockPos> extra, int maxDrop) {
            this.feet = feet;
            this.extra = extra;
            this.maxDrop = maxDrop;
            return answer;
        }
    }

    @Test
    void 判断把要放的格与还没砌的格并进障碍并剔除脚下格() {
        Asked asked = new Asked();
        BlockPos toPlace = new BlockPos(5, 64, 5);
        BlockPos pending = new BlockPos(8, 64, 8);
        Set<BlockPos> pendingCells = Set.of(pending, CENTER);
        asked.answer = true;
        assertTrue(LeavesAWayOut.sealedAfterPlacing(asked, toPlace, pendingCells, 64, CENTER, 7), "替身的回答原样透传");
        assertEquals(CENTER, asked.feet);
        assertEquals(Set.of(toPlace, pending), asked.extra, "要放的格与还没砌的蓝图格一起当障碍，人脚下的格剔出去");
        assertEquals(7, asked.maxDrop);
        // 人正站在要放的格上：那格放不下来（被身体占着），不当障碍。
        asked.answer = false;
        assertFalse(LeavesAWayOut.sealedAfterPlacing(asked, toPlace, Set.of(), 64, toPlace, 3), "替身这次答不会");
        assertEquals(Set.of(), asked.extra, "脚下那格被剔出去");
    }

    @Test
    void 人不知道站在哪时不算出口格() {
        Asked asked = new Asked();
        assertFalse(LeavesAWayOut.sealedAfterPlacing(asked, new BlockPos(5, 64, 5), Set.of(), 64, null, MAX_DROP),
                "不猜，不为说不清的情况拦砌筑");
        assertEquals(null, asked.feet, "替身根本没被问到");
    }
    @Test
    void 人站得比蓝图最低层高时不问出口() {
        // 盖塔时人站在半截柱子顶上，或者踩着垫起来的台阶（那块可能是施工垫的，也可能是走路带他上高处时垫的）：
        // 往下跳三格够不到地面，按走路规矩"出不去"，但他本来就在往上盖，不是被困——不问，替身根本不被调到。
        Asked asked = new Asked();
        asked.answer = true;
        BlockPos feet = new BlockPos(0, 70, 0);
        assertFalse(LeavesAWayOut.sealedAfterPlacing(asked, new BlockPos(1, 70, 0), Set.of(), 67, feet, MAX_DROP),
                "人比蓝图最低层高三格，正在往上盖");
        assertEquals(null, asked.feet, "替身根本没被问到，也不看脚下踩的是什么");
        // 人和蓝图最低层同高才问：站在屋里砌墙有被围死这回事。
        assertTrue(LeavesAWayOut.sealedAfterPlacing(asked, new BlockPos(1, 70, 0), Set.of(), 70, feet, MAX_DROP),
                "人和最低层同高，照常问");
        assertEquals(feet, asked.feet);
        // 人比最低层低（站在坑里砌头顶的格）也问。
        asked.feet = null;
        assertTrue(LeavesAWayOut.sealedAfterPlacing(asked, new BlockPos(1, 70, 0), Set.of(), 72, feet, MAX_DROP),
                "人比最低层低，照常问");
        assertEquals(feet, asked.feet);
    }
}
