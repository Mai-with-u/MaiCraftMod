// SPDX-License-Identifier: GPL-3.0-only
package baritone.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.Test;

/** 模组把区块存进自己的表时，寻路也要看见玩家脚下和隔壁区块的地面。 */
class LoadedChunksTest {
    @Test
    void readsBothSidesOfChunkBoundaryFromActualSource() {
        // 玩家站在负坐标区块边沿，前方一步跨进零号区块，旁边还没有加载。
        LoadedChunks<String> live = (x, z) -> z != -2 ? null : switch (x) {
            case -1 -> "脚下";
            case 0 -> "前方";
            default -> null;
        };
        var search = live.snapshot(-1, -2, 8);
        assertEquals("脚下", search.get(-1, -2));
        assertEquals("前方", search.get(0, -2));
        assertNull(search.get(-1, -1));
        assertNull(search.get(-2, -2));
    }

    @Test
    void unloadingAndReplacingChunksOnlyAffectsNextSearch() {
        // 角色在移动，后台算路时不再回客户端取区块。再算路时才用新收到的地面。
        Map<Long, String> loaded = new HashMap<>();
        loaded.put(ChunkPos.asLong(10, -7), "原地");
        loaded.put(ChunkPos.asLong(11, -7), "旧地面");
        AtomicInteger reads = new AtomicInteger();
        LoadedChunks<String> live = (x, z) -> {
            reads.incrementAndGet();
            return loaded.get(ChunkPos.asLong(x, z));
        };
        var first = live.snapshot(10, -7, 4);
        int afterCapture = reads.get();
        loaded.clear();
        loaded.put(ChunkPos.asLong(11, -7), "新地面");
        assertEquals("原地", first.get(10, -7));
        assertEquals("旧地面", first.get(11, -7));
        assertNull(first.get(12, -7));
        assertEquals(afterCapture, reads.get());
        var next = live.snapshot(11, -7, 4);
        assertNull(next.get(10, -7));
        assertEquals("新地面", next.get(11, -7));
    }

    @Test
    void includesViewMarginWithoutWrappingDistantCoordinates() {
        // 保留视距边上的缓冲区，范围外的同列区块不能误认成脚下那块。
        LoadedChunks<String> live = (x, z) -> "地面";
        var search = live.snapshot(-34, 0, 8);
        assertEquals("地面", search.get(-45, -11));
        assertEquals("地面", search.get(-23, 11));
        assertNull(search.get(-46, 0));
        assertNull(search.get(-34, 23));
    }
}
