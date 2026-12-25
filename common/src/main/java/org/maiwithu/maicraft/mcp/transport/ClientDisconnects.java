// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.mcp.transport;

import java.io.EOFException;
import java.io.IOException;
import java.nio.channels.ClosedChannelException;
import java.util.Locale;

/**
 * 识别客户端断开连接的传输异常：断流是传输常态，按调试日志交代，不当服务端错误上报。
 *
 * <p>认异常类型（通道关闭、流提前结束）与异常消息里的断流特征；请求体超限是服务器自己的
 * 拒绝，出现在异常链里时不算断连。
 */
final class ClientDisconnects {

    private ClientDisconnects() {}

    /** 识别由对端断开 HTTP 或流式连接触发的传输异常（含嵌套异常链）。 */
    static boolean isClientDisconnect(Throwable throwable) {
        for (Throwable current = throwable; current != null; current = current.getCause()) {
            if (current instanceof EmbeddedMcpService.PayloadTooLargeException) {
                return false;
            }
            if (current instanceof ClosedChannelException || current instanceof EOFException) {
                return true;
            }
            if (current instanceof IOException && matchesDisconnectMessage(current.getMessage())) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesDisconnectMessage(String raw) {
        if (raw == null || raw.isBlank()) {
            return false;
        }
        String text = raw.toLowerCase(Locale.ROOT);
        return text.contains("connection reset")
                || text.contains("broken pipe")
                || text.contains("stream is closed")
                || text.contains("socket closed")
                || text.contains("channel is closed")
                || text.contains("closed channel")
                || text.contains("connection was aborted")
                || text.contains("forcibly closed")
                || text.contains("insufficient bytes written")
                || text.contains("premature eof")
                || raw.contains("主机中的软件中止")
                || raw.contains("远程主机强迫关闭");
    }

    /** 断连异常在日志里的一句话：异常没有消息时报类名。 */
    static String describeDisconnect(Throwable throwable) {
        String message = throwable.getMessage();
        return message == null || message.isBlank() ? throwable.getClass().getSimpleName() : message;
    }
}
