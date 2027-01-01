// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.settle;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** 按格记进展的离线测试：实数距离真近一格以上才算，整数级数近满一级就算；不足不算、不重置卡住计时。 */
class RemainingDistanceTest {

    @Test
    void realDistanceProgressesOnlyPastAFullBlock() {
        // 走路与坐车的一段用实数版：真近了一格以上才算进展，来回横跳、原地蹭动攒不出来。
        assertTrue(RemainingDistance.closerByMoreThanABlock(Double.MAX_VALUE, 50.0), "第一次记：从没记过时算进展");
        assertTrue(RemainingDistance.closerByMoreThanABlock(50.0, 48.9), "近了 1.1 格：算进展");
        assertFalse(RemainingDistance.closerByMoreThanABlock(50.0, 49.2), "近了不到一格：不算，卡住计时不重置");
        assertFalse(RemainingDistance.closerByMoreThanABlock(50.0, 49.0), "恰好一格：不算");
        assertFalse(RemainingDistance.closerByMoreThanABlock(50.0, 50.6), "往回漂了：不算");
    }

    @Test
    void wholeBlockProgressCountsTheFirstBlock() {
        // 拆段的爬升下掘用整数版：一级一级走，每近一级都算进展，不然整段楼梯攒不出一次进展会被误判卡住。
        assertTrue(RemainingDistance.closerByABlockOrMore(Integer.MAX_VALUE, 9), "第一次记：从没记过时算进展");
        assertTrue(RemainingDistance.closerByABlockOrMore(10, 9), "恰好近一级：算进展");
        assertFalse(RemainingDistance.closerByABlockOrMore(10, 10), "没近：不算，卡住计时不重置");
        assertFalse(RemainingDistance.closerByABlockOrMore(10, 11), "更远了：不算");
    }
}
