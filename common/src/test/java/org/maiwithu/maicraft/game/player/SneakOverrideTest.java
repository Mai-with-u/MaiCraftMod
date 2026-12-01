// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.player;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.client.player.Input;
import org.junit.jupiter.api.Test;

/** 放置试算潜行状态隔离的离线单测：覆盖客户端输入缓冲同步隔离、服务端仅标志隔离与异常恢复。 */
class SneakOverrideTest {

    @Test
    void 客户端路径同步覆写并恢复输入潜行与实体潜行标志() {
        Input input = new Input();
        input.shiftKeyDown = true;
        boolean[] flag = {true};

        boolean observedInside = SneakOverride.ClientOnly.withInputAndFlag(
                input, () -> flag[0], value -> flag[0] = value, false,
                () -> input.shiftKeyDown || flag[0]);

        assertFalse(observedInside, "站立试算期间 input.shiftKeyDown 与潜行标志都必须为 false");
        assertTrue(input.shiftKeyDown, "退出试算后 input.shiftKeyDown 应恢复为原值");
        assertTrue(flag[0], "退出试算后潜行标志应恢复为原值");

        // 试算中途抛出异常也必须恢复原状，不污染后续真实操作。
        assertThrows(IllegalStateException.class, () -> SneakOverride.ClientOnly.withInputAndFlag(
                input, () -> flag[0], value -> flag[0] = value, false, () -> {
                    assertFalse(input.shiftKeyDown);
                    throw new IllegalStateException("试算异常");
                }));
        assertTrue(input.shiftKeyDown);
        assertTrue(flag[0]);

        // input 为空时安全降级仅覆写并恢复实体标志。
        flag[0] = false;
        boolean flagInside = SneakOverride.ClientOnly.withInputAndFlag(
                null, () -> flag[0], value -> flag[0] = value, true, () -> flag[0]);
        assertTrue(flagInside);
        assertFalse(flag[0]);
    }

    @Test
    void 服务端路径仅覆写并恢复实体潜行标志且支持空角色降级() {
        boolean[] flag = {false};
        int[] writeCount = {0};

        boolean inside = SneakOverride.withFlagOnly(
                () -> flag[0],
                value -> {
                    writeCount[0]++;
                    flag[0] = value;
                },
                true,
                () -> flag[0]);

        assertTrue(inside);
        assertFalse(flag[0], "退出后应恢复原实体潜行标志");
        assertEquals(2, writeCount[0], "进入与退出各写回一次");

        // 异常路径同样必须恢复实体潜行标志。
        assertThrows(IllegalArgumentException.class, () -> SneakOverride.withFlagOnly(
                () -> flag[0],
                value -> flag[0] = value,
                true,
                () -> {
                    assertTrue(flag[0]);
                    throw new IllegalArgumentException("测试异常");
                }));
        assertFalse(flag[0]);

        // 角色为空时直接执行回调，不抛空指针异常。
        assertEquals("ok", SneakOverride.run(null, true, () -> "ok"));
    }
}
