// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.server.control.ListeningSocketSwitchResult;

/** /maicraft 端口命令的结论文案：把搬到了哪、为什么失败、写回结果一次说清，宿主照着它改连接。 */
class MaiCraftClientCommandsTest {

    @Test
    void movedSwitchSaysNewAddressAndThatOldConnectionsDropped() {
        String text = MaiCraftClientCommands.describe(ListeningSocketSwitchResult.moved(8790, 8766, 8790));
        assertTrue(text.contains("127.0.0.1:8790/mcp"), text);
        assertTrue(text.contains("旧连接已断开"), text);
        // 请求端口与实际端口一致时不提让行，免得读起来像出过事。
        assertTrue(!text.contains("让行"), text);
    }

    @Test
    void occupiedPortFallsBackAndSaysSo() {
        String text = MaiCraftClientCommands.describe(ListeningSocketSwitchResult.moved(8790, 8766, 8791));
        assertTrue(text.contains("127.0.0.1:8791/mcp"), text);
        assertTrue(text.contains("8790 被占，已让行"), text);
    }

    @Test
    void failedSwitchSaysReasonAndRestoredSocket() {
        String text = MaiCraftClientCommands.describe(
                ListeningSocketSwitchResult.failed(8790, 8766, 8766, "端口被占"));
        assertTrue(text.contains("8790 失败（端口被占）"), text);
        assertTrue(text.contains("已恢复监听原端口 8766"), text);
    }

    @Test
    void failedWithoutPreviousSaysNothingIsListening() {
        String text = MaiCraftClientCommands.describe(ListeningSocketSwitchResult.failed(8790, -1, -1, "端口被占"));
        assertTrue(text.contains("当前无监听"), text);
        assertTrue(text.contains("重试 /maicraft port"), text);
    }

    @Test
    void unchangedSwitchSaysNothingMoved() {
        String text = MaiCraftClientCommands.describe(ListeningSocketSwitchResult.unchanged(8766, 8766));
        assertTrue(text.contains("未搬移"), text);
    }

    @Test
    void persistOutcomeFollowsTheSentence() {
        String saved = MaiCraftClientCommands.describe(
                ListeningSocketSwitchResult.moved(8790, 8766, 8790).withPersisted());
        assertTrue(saved.contains("已写回 config/maicraft.json"), saved);
        String lost = MaiCraftClientCommands.describe(
                ListeningSocketSwitchResult.moved(8790, 8766, 8790).withPersistFailure("写不回，重启游戏后会丢"));
        assertTrue(lost.contains("写不回，重启游戏后会丢"), lost);
    }
}
