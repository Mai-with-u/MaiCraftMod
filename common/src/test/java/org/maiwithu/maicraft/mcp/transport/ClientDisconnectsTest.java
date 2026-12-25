// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.mcp.transport;

import java.io.EOFException;
import java.io.IOException;
import java.nio.channels.ClosedChannelException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 断连识别纯函数的离线测试：异常链里的断流特征认得出来，服务器自己的错误不被误判成断连。 */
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
}
