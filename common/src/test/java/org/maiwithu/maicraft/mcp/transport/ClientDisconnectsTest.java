// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.mcp.transport;

import java.io.EOFException;
import java.io.IOException;
import java.nio.channels.ClosedChannelException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 断连识别纯函数的离线测试：各类断流消息与异常链认得出来，服务器自己的错误不被误判成断连。 */
class ClientDisconnectsTest {

    @Test
    void classifiesClientDisconnectChainsWithoutSwallowingServerBugs() {
        // 常见套接字重置、断管、流已关、提前结束及嵌套包装都归为客户端断流；权限与业务异常保持原级别报错。
        assertTrue(ClientDisconnects.isClientDisconnect(new ClosedChannelException()));
        assertTrue(ClientDisconnects.isClientDisconnect(new EOFException("premature EOF")));
        assertTrue(ClientDisconnects.isClientDisconnect(new IOException("Connection reset by peer")));
        assertTrue(ClientDisconnects.isClientDisconnect(new IOException("Broken pipe")));
        assertTrue(ClientDisconnects.isClientDisconnect(new IOException("stream is closed")));
        assertTrue(ClientDisconnects.isClientDisconnect(
                new RuntimeException(new IOException("An established connection was aborted by the software in your host machine"))));

        assertFalse(ClientDisconnects.isClientDisconnect(new IOException("Permission denied")));
        assertFalse(ClientDisconnects.isClientDisconnect(new IllegalStateException("unexpected state")));
    }

    @Test
    void recognizesEveryDisconnectMessagePatternRegardlessOfCase() {
        // 消息特征按小写比对：逐个真实样本核对，中英文断流提示都认得出。
        String[] disconnectMessages = {
                "Connection reset by peer",
                "Broken pipe",
                "stream is closed",
                "Socket closed",
                "channel is closed",
                "Closed channel",
                "An established connection was aborted by the software in your host machine",
                "An existing connection was forcibly closed by the remote host",
                "Insufficient bytes written to the stream",
                "Premature EOF",
                "您的主机中的软件中止了一个已建立的连接。",
                "远程主机强迫关闭了一个现有的连接。",
        };
        for (String message : disconnectMessages) {
            assertTrue(ClientDisconnects.isClientDisconnect(new IOException(message)), message);
        }
    }

    @Test
    void walksTheWholeCauseChainLookingForDisconnectEvidence() {
        // 断流特征常被包在运行时异常里：顺着异常链逐层找，两层嵌套也认得出。
        assertTrue(ClientDisconnects.isClientDisconnect(
                new RuntimeException(new IOException("Connection reset by peer"))));
        assertTrue(ClientDisconnects.isClientDisconnect(
                new RuntimeException(new RuntimeException(new ClosedChannelException()))));
        // 整条链上没有断流特征就不是断连：读超时、权限拒绝保持原有错误级别上报。
        assertFalse(ClientDisconnects.isClientDisconnect(
                new RuntimeException(new IOException("Read timed out"))));
        assertFalse(ClientDisconnects.isClientDisconnect(
                new RuntimeException(new IOException("Permission denied"))));
    }

    @Test
    void payloadTooLargeAnywhereInChainIsNotAClientDisconnect() {
        // 请求过大是服务器自己的拒绝：链上出现它就按非断连处理，哪怕更深处还带着断流特征。
        EmbeddedMcpService.PayloadTooLargeException tooLarge =
                new EmbeddedMcpService.PayloadTooLargeException("MCP request body is too large");
        assertFalse(ClientDisconnects.isClientDisconnect(tooLarge));
        tooLarge.initCause(new EOFException());
        assertFalse(ClientDisconnects.isClientDisconnect(new RuntimeException(tooLarge)));
    }

    @Test
    void describesDisconnectWithMessageOrFallsBackToClassName() {
        // 日志描述取异常消息；没有消息或消息空白时报类名，日志里总有东西可认。
        assertEquals("Broken pipe", ClientDisconnects.describeDisconnect(new IOException("Broken pipe")));
        assertEquals("IOException", ClientDisconnects.describeDisconnect(new IOException()));
        assertEquals("IllegalStateException", ClientDisconnects.describeDisconnect(new IllegalStateException("  ")));
    }
}
