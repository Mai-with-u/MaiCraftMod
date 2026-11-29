// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import org.jetbrains.annotations.Nullable;
import org.maiwithu.maicraft.kernel.event.StoredEventJournal;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.mcp.tool.ToolDispatcher;
import org.maiwithu.maicraft.mcp.transport.EmbeddedMcpService;
import org.maiwithu.maicraft.mcp.transport.McpConfig;
import org.maiwithu.maicraft.mcp.transport.ProtectedRoute;
import org.maiwithu.maicraft.server.bot.ServerBotRoster;
import org.maiwithu.maicraft.server.bot.ServerBotServices;
import org.maiwithu.maicraft.server.control.ServerBotConfig;
import org.maiwithu.maicraft.server.control.ServerControlRoutes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 单个 {@link MinecraftServer} 实例的服务端角色运行现场：
 * 负责容错读取配置、登记在线态名册、打开存档持久化事件日志、启动同端口 {@code /mcp} 与 {@code /control/*} HTTP 服务、
 * 每刻推进角色物理步与每 20 刻巡检自动休眠，以及停服时的彻底收尾释放。
 */
public final class ServerBotRuntime implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(ServerBotRuntime.class);

    /** 安全策略巡检周期：每 20 刻（约 1 秒）评估一次运行中会话是否应自动休眠。 */
    static final int SESSION_CHECK_INTERVAL_TICKS = 20;
    private static final String SELF_EVENT_TOPIC = "self";
    private static final Duration DEFAULT_HTTP_TIMEOUT = Duration.ofSeconds(15);

    private final MinecraftServer server;
    private final ServerBotRoster roster;
    private final ServerBotHost host;
    private final @Nullable EmbeddedMcpService httpService;
    private final AtomicBoolean closed = new AtomicBoolean();

    private ServerBotRuntime(MinecraftServer server, ServerBotRoster roster,
                             ServerBotHost host, @Nullable EmbeddedMcpService httpService) {
        this.server = server;
        this.roster = roster;
        this.host = host;
        this.httpService = httpService;
    }

    /** 为指定服务端创建完整运行现场；本阶段默认使用空占位工具分发器挂载 {@code /mcp}。 */
    public static ServerBotRuntime create(MinecraftServer server, Path configDirectory, @Nullable String worldId) {
        return create(server, configDirectory, worldId, Clock.systemUTC(), ignored -> new ToolDispatcher(List.of()));
    }

    /** 允许注入时钟与工具分发器工厂的重载，供测试与后续服务端 MCP 工具接入使用。 */
    public static ServerBotRuntime create(MinecraftServer server, Path configDirectory, @Nullable String worldId,
                                          Clock clock, Function<ServerBotHost, ToolDispatcher> toolFactory) {
        Objects.requireNonNull(server, "server");
        Objects.requireNonNull(configDirectory, "configDirectory");
        Objects.requireNonNull(clock, "clock");
        Objects.requireNonNull(toolFactory, "toolFactory");

        ServerBotRoster roster = ServerBotServices.attachIfAbsent(server, () -> new ServerBotRoster(server));
        ServerBotConfig config = readConfigSafely(configDirectory);
        Path worldRoot = server.getWorldPath(LevelResource.ROOT);
        String worldKey = worldId != null && !worldId.isBlank()
                ? worldId
                : ServerBotHost.fallbackWorldKey(worldRoot);
        StoredEventJournal journal = openJournalSafely(worldRoot, worldKey, clock);
        ServerBotHost host = ServerBotHost.forServer(server, roster, config, configDirectory, worldKey, journal, clock);
        EmbeddedMcpService httpService = config.enabled()
                ? startHttpServiceSafely(config, host, clock, toolFactory)
                : null;
        return new ServerBotRuntime(server, roster, host, httpService);
    }

    /** 每服务端刻结束调用：推进角色物理步，并每 20 刻在服务端角色在线时巡检安全策略自动休眠。 */
    public void tickEnd(MinecraftServer currentServer) {
        if (closed.get() || currentServer != server) return;
        roster.tick();
        if (currentServer.getTickCount() % SESSION_CHECK_INTERVAL_TICKS == 0) {
            host.checkRunningSession();
        }
    }

    /** 玩家断连时同步通知名册更新在线态。 */
    public void onPlayerDisconnected(ServerPlayer player) {
        if (closed.get() || player == null) return;
        roster.onPlayerRemoved(player);
    }

    /** 返回本服的服务端角色控制宿主。 */
    public ServerBotHost host() {
        return host;
    }

    /** 返回本服登记的在线态名册。 */
    public ServerBotRoster roster() {
        return roster;
    }

    /** 内嵌 HTTP 服务当前是否处于运行状态。 */
    public boolean httpRunning() {
        return httpService != null && httpService.isRunning();
    }

    /** 内嵌 HTTP 服务实际监听的端口号（未启动时返回 -1）。 */
    public int listeningSocketNumber() {
        return httpService == null ? -1 : httpService.port();
    }

    /**
     * 关闭运行现场：先记录停服交接事件，再下线角色、卸载钩子并关闭内嵌 HTTP 服务。
     *
     * @param detachSharedRoster true 表示停服全量清理（下线全服角色并从全局登记表注销该服）；
     *                           false 表示局部释放（仅下线本现场配置的角色，不拆同服共享登记项）
     */
    public void shutdown(boolean detachSharedRoster) {
        if (!closed.compareAndSet(false, true)) return;
        try {
            host.onServerStopping();
        } catch (RuntimeException failure) {
            LOG.warn("停服收尾服务端角色会话时出错", failure);
        }
        try {
            if (detachSharedRoster) {
                roster.shutdownAll();
                ServerBotServices.detach(server);
            } else {
                host.sleepConfiguredBotIfOnline("运行现场关闭");
            }
        } catch (RuntimeException failure) {
            LOG.warn("停服下线服务端角色时出错", failure);
        } finally {
            host.detachHooks();
            closeHttpSafely();
        }
    }

    @Override
    public void close() {
        shutdown(false);
    }

    private void closeHttpSafely() {
        if (httpService == null) return;
        try {
            httpService.close();
        } catch (RuntimeException failure) {
            LOG.warn("关闭服务端角色内嵌 HTTP 服务时出错", failure);
        }
    }

    // 配置文件格式坏掉或非本机绑定缺口令时只记录错误并降级为未启用，绝不拖崩正常开服。
    static ServerBotConfig readConfigSafely(Path configDirectory) {
        try {
            return ServerBotConfig.read(configDirectory);
        } catch (IOException | RuntimeException failure) {
            LOG.error("读取服务端角色配置失败，跳过启动服务端角色 HTTP 服务（目录：{}）", configDirectory, failure);
            return ServerBotConfig.defaults();
        }
    }

    private static @Nullable StoredEventJournal openJournalSafely(Path worldRoot, String worldKey, Clock clock) {
        Path storePath = worldRoot.resolve("data").resolve("maicraft").resolve(DocumentStore.FILE_NAME);
        try {
            DocumentStore documents = new DocumentStore(storePath);
            return new StoredEventJournal(documents, worldKey, SELF_EVENT_TOPIC,
                    StoredEventJournal.DEFAULT_CAPACITY, clock);
        } catch (RuntimeException failure) {
            LOG.error("打开服务端角色持久化事件日志失败（{}），本次将跳过事件落盘", storePath, failure);
            return null;
        }
    }

    private static @Nullable EmbeddedMcpService startHttpServiceSafely(
            ServerBotConfig config, ServerBotHost host, Clock clock,
            Function<ServerBotHost, ToolDispatcher> toolFactory) {
        EmbeddedMcpService service = null;
        try {
            McpConfig mcpConfig = new McpConfig(
                    config.bindHost(),
                    config.socketNumber(),
                    config.bearerToken(),
                    McpConfig.DEFAULT_MAX_REQUEST_BYTES,
                    DEFAULT_HTTP_TIMEOUT);
            ToolDispatcher tools = Objects.requireNonNull(toolFactory.apply(host), "tools");
            service = new EmbeddedMcpService(mcpConfig, tools);
            ServerControlRoutes routes = new ServerControlRoutes(host, clock);
            // 启动前在同端口挂载 /control/* 受保护前缀，与 /mcp 复用停服检查、来源检查与 Bearer 口令鉴权。
            service.registerProtectedRoute(ServerControlRoutes.PREFIX, request -> {
                ServerControlRoutes.Reply reply = routes.dispatch(
                        request.method(), request.path(), request.payload());
                return reply.allow() != null
                        ? ProtectedRoute.Response.json(reply.statusCode(), reply.json(), Map.of("Allow", reply.allow()))
                        : ProtectedRoute.Response.json(reply.statusCode(), reply.json());
            });
            service.start();
            LOG.info("服务端角色 HTTP 服务已启动（{}:{}，已挂载 /mcp 与 /control/*）",
                    config.bindHost(), service.port());
            return service;
        } catch (IOException | RuntimeException failure) {
            LOG.error("启动服务端角色 HTTP 服务失败（{}:{}），跳过启动 HTTP 服务",
                    config.bindHost(), config.socketNumber(), failure);
            if (service != null) {
                try {
                    service.close();
                } catch (RuntimeException suppressed) {
                    LOG.warn("清理启动失败的服务端 HTTP 服务时出错", suppressed);
                }
            }
            return null;
        }
    }
}
