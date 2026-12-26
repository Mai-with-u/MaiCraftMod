// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.serverlink;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * 握手确认超时处置判断的离线场景：名单拒绝留在服务器提示等准入，其余断开并让服主安装 MaiCraft。
 * 断线与提示的动手方按结论执行，这里只核判断本身给的建议与文案。
 */
class ConfirmationTimeoutDecisionTest {

    @Test
    void 服务器没装MaiCraft的超时判为断线并保留安装提示原文案() {
        var decision = ConfirmationTimeoutDecision.of(false);
        assertEquals(ConfirmationTimeoutDecision.DISCONNECT_TO_ASK_INSTALL, decision);
        assertTrue(decision.message().contains("未能确认服务器的 MaiCraft 支持，已断开连接"), decision.message());
        assertTrue(decision.message().contains("请让服主安装兼容的 MaiCraft"), decision.message());
    }

    @Test
    void 名单拒绝的超时判为留下等准入并给出加名单提示() {
        var decision = ConfirmationTimeoutDecision.of(true);
        assertEquals(ConfirmationTimeoutDecision.STAY_TO_WAIT_ADMISSION, decision);
        assertTrue(decision.message().contains("服务器没有将该账号加入 MaiCraft 白名单"), decision.message());
        assertTrue(decision.message().contains("/mai <玩家名>"), decision.message());
        assertTrue(decision.message().contains("加入后会自动接入，不用重进服务器"), decision.message());
    }
}
