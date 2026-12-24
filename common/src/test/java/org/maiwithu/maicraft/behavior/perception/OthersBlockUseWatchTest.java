// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.perception;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 合并与发送的口径：2 秒内的再次使用算连着点、2 秒没新动作就发；一句话怎么说。 */
class OthersBlockUseWatchTest {

    @Test
    void repeatUseWithinTwoSecondsCountsAsTheSameTap() {
        assertTrue(OthersBlockUseWatch.merges(100, 140), "2 秒整以内的再次使用并进这一条");
        assertTrue(OthersBlockUseWatch.merges(100, 105), "紧跟着的再次使用并进这一条");
        assertFalse(OthersBlockUseWatch.merges(100, 141), "隔超过 2 秒的另起一条");
    }

    @Test
    void pendingUseIsDueAfterTwoQuietSeconds() {
        assertFalse(OthersBlockUseWatch.due(100, 139), "还有 1 刻不到 2 秒，再等等");
        assertTrue(OthersBlockUseWatch.due(100, 140), "2 秒没有新的就发");
        assertTrue(OthersBlockUseWatch.due(100, 300), "拖久了照样发，不压着");
    }

    @Test
    void sentenceSaysWhoWithWhatWhichBlockWhereAndHowManyTaps() {
        assertEquals("玩家 Alex（e4）使用了箱子（你右侧 3 格）",
                OthersBlockUseWatch.sentence("玩家 Alex（e4）", "", "箱子", "你右侧 3 格", 1));
        assertEquals("玩家 Alex（e4）拿着铁剑，使用了拉杆（你前方 2 格），连着 4 下",
                OthersBlockUseWatch.sentence("玩家 Alex（e4）", "铁剑", "拉杆", "你前方 2 格", 4));
    }

    @Test
    void overflowLineCountsTapsWithoutNamingOneBlock() {
        // 溢出的合并条混着好几台机器：只有次数，不带方块与坐标，消息不点名哪台。
        PlayerBlockUse facts = new PlayerBlockUse("Alex", "069a79f4-44e9-4726-a5be-fca90e38aaf5",
                null, null, null, 20, null);
        assertEquals(20, facts.count());
        assertEquals("player_block_use", facts.field());
    }
}
