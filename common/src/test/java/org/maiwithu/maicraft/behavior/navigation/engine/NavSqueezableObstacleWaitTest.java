// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.List;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Sheep;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 先等后顶开等待协调件测试：动物占住路点先原地等，等满上限放行顶开，同一格不再重复等待。 */
class NavSqueezableObstacleWaitTest {

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** 停在格中心、上一刻坐标冻结的羊：满足"静止占格"判据。活体实体构造需要真实世界实例。 */
    private static Sheep parkedSheep(Level level, double x, double y, double z) {
        Sheep sheep = new Sheep(EntityType.SHEEP, level);
        sheep.setPos(x, y, z);
        sheep.xo = x;
        sheep.yo = y;
        sheep.zo = z;
        return sheep;
    }

    @Test
    void 路点被羊占住先停步等它走开等满上限放行顶开() {
        NavSqueezableObstacleWait wait = new NavSqueezableObstacleWait();
        Level level = NavOfflineLevelDouble.empty();
        BlockPos nextCell = new BlockPos(2, 1, 0);
        List<Entity> animals = List.of(parkedSheep(level, 2.5, 1.0, 0.5));

        // 等满上限之前每一刻都该原地停步：动物常自己溜达开。
        for (long tick = 1; tick <= NavSqueezableObstacleWait.MAX_WAIT_TICKS; tick++) {
            assertTrue(wait.holds(tick, nextCell, animals), "第 " + tick + " 刻仍该等动物自己走开");
            assertTrue(wait.waiting());
        }
        // 等满上限：放行继续朝路点走，靠原版碰撞把动物顶开。
        assertFalse(wait.holds(NavSqueezableObstacleWait.MAX_WAIT_TICKS + 1, nextCell, animals));
        assertFalse(wait.waiting());
        // 放行后同一格不再重复等待，避免等完又等原地打转。
        assertFalse(wait.holds(NavSqueezableObstacleWait.MAX_WAIT_TICKS + 2, nextCell, animals));
        assertFalse(wait.holds(NavSqueezableObstacleWait.MAX_WAIT_TICKS + 10, nextCell, animals));
        // 换一格被别的动物占住：重新开始等待。
        assertTrue(wait.holds(NavSqueezableObstacleWait.MAX_WAIT_TICKS + 10, new BlockPos(3, 1, 0),
                List.of(parkedSheep(level, 3.5, 1.0, 0.5))));
        // 重算或收场清掉等满记忆后，同一格恢复先等后顶开的节奏。
        wait.reset();
        assertTrue(wait.holds(NavSqueezableObstacleWait.MAX_WAIT_TICKS + 10, nextCell, animals));
    }

    @Test
    void 动物走开立即放行且下一只再占时重新等() {
        NavSqueezableObstacleWait wait = new NavSqueezableObstacleWait();
        Level level = NavOfflineLevelDouble.empty();
        BlockPos nextCell = new BlockPos(2, 1, 0);
        List<Entity> none = List.of();
        List<Entity> one = List.of(parkedSheep(level, 2.5, 1.0, 0.5));

        assertFalse(wait.holds(1, nextCell, none));
        assertFalse(wait.waiting());

        assertTrue(wait.holds(2, nextCell, one), "动物占上来时开始等");
        // 动物自己走开：立即放行并清掉等待计时。
        assertFalse(wait.holds(3, nextCell, none));
        assertFalse(wait.waiting());
        // 走开后又占回来：等待从头起算，不是接着上次的进度。
        assertTrue(wait.holds(4, nextCell, one));
        for (long tick = 5; tick < 4 + NavSqueezableObstacleWait.MAX_WAIT_TICKS; tick++) {
            assertTrue(wait.holds(tick, nextCell, one));
        }
        assertFalse(wait.holds(4 + NavSqueezableObstacleWait.MAX_WAIT_TICKS, nextCell, one));
    }
}
