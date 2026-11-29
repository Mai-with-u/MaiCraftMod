// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.world;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;

/** 双端实体遍历入口测试：空世界引用时返回空集合，不抛异常。 */
class WorldEntitiesTest {

    @Test
    void returnsEmptyIterableWhenLevelIsNull() {
        // 离线或尚未进入世界时，遍历入口应安全返回空集合，避免调用方判空遗漏。
        assertFalse(WorldEntities.loaded(null).iterator().hasNext());
    }
}
