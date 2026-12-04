// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** 直线行走登高起跳判断测试：覆盖斜停或宽边载具距目标 1.8 格处被边缘挡住时的起跳时机。 */
class StraightWalkTest {

    @Test
    void 距一格高甲板边不足二点二格时正常起跳() {
        assertTrue(StraightWalk.shouldJump(true, 65.0, 64.0, 1.8, true, 0),
                "距一格高甲板 1.8 格处应起跳迈上边缘，不再因原 1.6 格阈值死顶卡住");
        assertTrue(StraightWalk.shouldJump(true, 65.0, 64.0, 2.5, true, 2),
                "更远处若已顶住边缘 2 刻，也应尝试起跳越过");
    }

    @Test
    void 未开启登高或高度差不足或未落地时不乱跳() {
        assertFalse(StraightWalk.shouldJump(false, 65.0, 64.0, 1.2, true, 5), "未开启登高时不跳");
        assertFalse(StraightWalk.shouldJump(true, 64.4, 64.0, 1.2, true, 5), "高度差不足半格可直接迈上不跳");
        assertFalse(StraightWalk.shouldJump(true, 65.0, 64.0, 1.2, false, 5), "已在空中时不重复起跳");
        assertFalse(StraightWalk.shouldJump(true, 65.0, 64.0, 3.0, true, 0), "离目标尚远且未受阻时先平走不提前跳");
    }
}
