// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.world;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;

/** 双端实体遍历入口测试：空世界引用或空中心时返回空集合，不抛异常。 */
class WorldEntitiesTest {

    @Test
    void returnsEmptyIterableWhenLevelIsNull() {
        // 离线或尚未进入世界时，遍历入口应安全返回空集合，避免调用方判空遗漏。
        assertFalse(WorldEntities.loaded(null).iterator().hasNext());
    }

    @Test
    void rangedEntryReturnsEmptyIterableWhenLevelIsNull() {
        // 带范围的入口沿用同一条约定：尚未进入世界时按空遍历，不触发任何世界读取。
        assertFalse(WorldEntities.loaded(null, Vec3.ZERO, 8).iterator().hasNext());
    }

    @Test
    void rangedEntryReturnsEmptyIterableWhenCenterIsNull() {
        // 中心缺失同样按空遍历，与空世界引用的容错一致。
        assertFalse(WorldEntities.loaded(null, null, 8).iterator().hasNext());
    }
}
