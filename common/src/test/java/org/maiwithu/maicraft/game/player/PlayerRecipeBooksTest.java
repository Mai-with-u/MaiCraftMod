// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.player;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;

/** 双端配方簿解锁查询测试：空角色或空配方时安全按未解锁处理。 */
class PlayerRecipeBooksTest {

    @Test
    void returnsFalseWhenPlayerOrHolderIsNull() {
        // 离线或尚未就绪时返回 false，避免合成流程误判为可直接走配方簿点击。
        assertFalse(PlayerRecipeBooks.contains(null, null));
    }
}
