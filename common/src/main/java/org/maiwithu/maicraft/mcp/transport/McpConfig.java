// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.mcp.transport;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Objects;

/** 内嵌 MCP 服务的监听地址、端口、可选口令、请求大小上限、等待回复时限与握手自报的构建版本标识。 */
public record McpConfig(
        String host,
        int port,
        String bearerToken,
        int maxRequestBytes,
        Duration requestTimeout,
        String versionIdentifier
) {
    /** 一次请求能送进来的最大字节数；长观察与蓝图都应完整送达，不暗中截断。 */
    public static final int DEFAULT_MAX_REQUEST_BYTES = 64 * 1024 * 1024;

    /** 默认等待回复时限；工具的真实行为接入后，长等待的调用在此基础上追加等待时长。 */
    private static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(15);

    public McpConfig {
        // 配置不合法就在启动前拒绝；非本机回环地址必须配有非空口令，避免把未鉴权服务暴露到局域网或公网。
        Objects.requireNonNull(host, "host");
        if (host.isBlank()) {
            throw new IllegalArgumentException("MCP bind host must not be blank");
        }
        Objects.requireNonNull(bearerToken, "bearerToken");
        Objects.requireNonNull(requestTimeout, "requestTimeout");
        if (port < 0 || port > 65_535) {
            throw new IllegalArgumentException("port must be between 0 and 65535");
        }
        // 请求体读取按真实收到的字节数累计，这里保留 int 可表达的边界。
        if (maxRequestBytes < 1_024 || maxRequestBytes > Integer.MAX_VALUE - 1) {
            throw new IllegalArgumentException("maxRequestBytes is outside the safe range");
        }
        if (requestTimeout.isNegative() || requestTimeout.isZero()) {
            throw new IllegalArgumentException("requestTimeout must be positive");
        }
        // 握手里 serverInfo.version 必报：标识为空会让宿主的问题反馈记录缺失版本定位信息。
        Objects.requireNonNull(versionIdentifier, "versionIdentifier");
        if (versionIdentifier.isBlank()) {
            throw new IllegalArgumentException("versionIdentifier must not be blank");
        }
        try {
            if (!InetAddress.getByName(host).isLoopbackAddress() && bearerToken.isBlank()) {
                throw new IllegalArgumentException(
                        "non-loopback MCP bind host requires a non-blank bearerToken");
            }
        } catch (UnknownHostException exception) {
            throw new IllegalArgumentException("invalid MCP bind host", exception);
        }
    }

    /** 不带构建版本标识的构造器：标识从随包资源读，让与标识无关的调用方和测试不必自己取。 */
    public McpConfig(String host, int port, String bearerToken, int maxRequestBytes, Duration requestTimeout) {
        this(host, port, bearerToken, maxRequestBytes, requestTimeout, BuildVersionIdentifier.fromClasspath().identifier());
    }

    /**
     * 读取系统属性里配置的本进程 MCP 端口：未设置时用默认值；端口被占的自动让行由启动处处理，
     * 这里只负责非法配置在启动前失败。
     */
    public static McpConfig localForProcess(int defaultPort) {
        String configured = System.getProperty("maicraft.mcp.port");
        int port = defaultPort;
        if (configured != null) {
            try {
                port = Integer.parseInt(configured.strip());
            } catch (NumberFormatException invalid) {
                throw new IllegalArgumentException("maicraft.mcp.port must be an integer between 0 and 65535", invalid);
            }
        }
        return local(port);
    }

    /** 本机回环地址上的默认配置；口令留空表示不启用鉴权检查。 */
    public static McpConfig local(int port) {
        return new McpConfig("127.0.0.1", port, "", DEFAULT_MAX_REQUEST_BYTES, DEFAULT_REQUEST_TIMEOUT);
    }
}
