// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.baritone;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.EnumSet;

import baritone.api.utils.IInputOverrideHandler;
import baritone.api.utils.input.Input;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.game.player.PlayerInput;

/**
 * 寻路按键合成测试：验证步行阶段保留寻路潜行键，骑乘或就座载具期间屏蔽寻路潜行键以免误下车。
 */
class EngineKeysTest {

    @Test
    void 骑乘或就座时屏蔽寻路潜行键_步行时正常转发() {
        EnumSet<Input> pressed = EnumSet.of(Input.MOVE_FORWARD, Input.SNEAK);
        IInputOverrideHandler handler = stubHandler(pressed);

        PlayerInput.Movement walking = EngineKeys.movement(handler, null, false, true, false, false);
        assertEquals(1F, walking.forward());
        assertTrue(walking.sneaking(), "不在载具上时应当保留寻路层按下的潜行键");

        PlayerInput.Movement riding = EngineKeys.movement(handler, null, false, true, false, true);
        assertEquals(1F, riding.forward());
        assertFalse(riding.sneaking(), "坐在载具座位上时不得转发寻路层的 SNEAK 键");

        // 只按 SNEAK 且处于骑乘态、有路线在手时应转为站定（STOPPED），无路线也不给按键。
        pressed.clear();
        pressed.add(Input.SNEAK);
        assertEquals(PlayerInput.Movement.STOPPED,
                EngineKeys.movement(handler, null, false, true, false, true));
        assertNull(EngineKeys.movement(handler, null, false, false, false, true));
    }

    private static IInputOverrideHandler stubHandler(EnumSet<Input> pressed) {
        return (IInputOverrideHandler) Proxy.newProxyInstance(
                IInputOverrideHandler.class.getClassLoader(),
                new Class<?>[]{IInputOverrideHandler.class},
                (proxy, method, args) -> "isInputForcedDown".equals(method.getName()) && pressed.contains(args[0]));
    }
}
