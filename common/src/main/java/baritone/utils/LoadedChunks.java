// SPDX-License-Identifier: GPL-3.0-only
package baritone.utils;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.world.level.ChunkPos;

/** 按区块坐标读取玩家身边已加载的区块，缺块时返回空。 */
@FunctionalInterface
interface LoadedChunks<T> {
    T get(int chunkX, int chunkZ);

    /** 主线程在派发寻路时留一份区块引用，后台只查这份表，区块中的方块仍由游戏维护。 */
    default LoadedChunks<T> snapshot(int centerX, int centerZ, int viewDistance) {
        // 和客户端区块缓存一样给视距留三块余量。模组可以另存区块，只通过实际的查询入口取地形。
        int radius = Math.max(2, viewDistance) + 3;
        int width = radius * 2 + 1;
        var chunks = new Long2ObjectOpenHashMap<T>(width * width);
        for (int z = centerZ - radius; z <= centerZ + radius; z++) {
            for (int x = centerX - radius; x <= centerX + radius; x++) {
                T chunk = get(x, z);
                if (chunk != null) chunks.put(ChunkPos.asLong(x, z), chunk);
            }
        }
        return (x, z) -> chunks.get(ChunkPos.asLong(x, z));
    }
}
