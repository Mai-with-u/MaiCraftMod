// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap.serverbot;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import org.jetbrains.annotations.Nullable;
import org.maiwithu.maicraft.bootstrap.InstanceConfig;
import org.maiwithu.maicraft.bootstrap.ServerStartup;
import org.maiwithu.maicraft.compat.CompatModule;
import org.maiwithu.maicraft.compat.SupportedMod;
import org.maiwithu.maicraft.game.loader.LoaderEnvironment;
import org.maiwithu.maicraft.game.world.FurnaceFuels;
import org.maiwithu.maicraft.kernel.event.StoredEventJournal;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.mcp.skill.SkillLibrary;
import org.maiwithu.maicraft.mcp.tool.ToolDispatcher;
import org.maiwithu.maicraft.mcp.transport.EmbeddedMcpService;
import org.maiwithu.maicraft.mcp.transport.McpConfig;
import org.maiwithu.maicraft.mcp.transport.McpResources;
import org.maiwithu.maicraft.mcp.transport.ProtectedRoute;
import org.maiwithu.maicraft.server.ServerOperationRegistry;
import org.maiwithu.maicraft.server.bot.ServerBotRoster;
import org.maiwithu.maicraft.server.bot.ServerBotServices;
import org.maiwithu.maicraft.server.control.ListeningSocketSwitchResult;
import org.maiwithu.maicraft.server.control.ServerBotConfig;
import org.maiwithu.maicraft.server.control.ServerControlRoutes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 单个 {@link MinecraftServer} 实例的服务端角色运行现场：
 * 负责容错读取配置、登记在线态名册、打开存档持久化事件日志、创建纯服务端世界作用域与五工具 MCP 转发器、
 * 启动同端口 {@code /mcp} 与 {@code /control/*} HTTP 服务、每刻推进角色物理步与任务循环、每 20 刻巡检自动休眠，
 * 以及停服时的彻底收尾释放。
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
    private final @Nullable ServerBotWorldScope worldScope;
    private final @Nullable DocumentStore ownedDocuments;
    private final Clock clock;
    private final Function<ServerBotHost, ToolDispatcher> toolFactory;
    private final McpResources resources;
    // 搬端口要停旧起新，运行期替换；配置未启用或启动失败时为 null。
    private @Nullable EmbeddedMcpService httpService;
    private final AtomicBoolean closed = new AtomicBoolean();

    private ServerBotRuntime(MinecraftServer server, ServerBotRoster roster, ServerBotHost host,
                             @Nullable ServerBotWorldScope worldScope, @Nullable DocumentStore ownedDocuments,
                             @Nullable EmbeddedMcpService httpService, Clock clock,
                             Function<ServerBotHost, ToolDispatcher> toolFactory, McpResources resources) {
        this.server = server;
        this.roster = roster;
        this.host = host;
        this.worldScope = worldScope;
        this.ownedDocuments = ownedDocuments;
        this.httpService = httpService;
        this.clock = clock;
        this.toolFactory = toolFactory;
        this.resources = resources;
    }

    /** 为指定服务端创建完整运行现场（启动时创建服务端世界作用域并登记首批 11 项能力五工具）。 */
    public static ServerBotRuntime create(MinecraftServer server, Path configDirectory, @Nullable String worldId) {
        return create(server, fallbackLoader(configDirectory), worldId, Clock.systemUTC());
    }

    /** 使用真实加载器环境创建完整运行现场，供服务端启动入口接入联动模组查询与完整五工具。 */
    public static ServerBotRuntime create(MinecraftServer server, LoaderEnvironment loader, @Nullable String worldId) {
        return create(server, loader, worldId, Clock.systemUTC());
    }

    /** 允许注入时钟与加载器环境的完整运行现场入口，自动构建服务端世界作用域并经动态转发器挂载五工具。 */
    public static ServerBotRuntime create(MinecraftServer server, LoaderEnvironment loader,
                                          @Nullable String worldId, Clock clock) {
        return create(server, loader, worldId, clock, null, ignored -> List.of());
    }

    /** 完整运行现场入口：额外透传本服操作注册表（供进程内直通只读查询）与纯服务端安全联动清单工厂。 */
    public static ServerBotRuntime create(MinecraftServer server, LoaderEnvironment loader,
                                          @Nullable String worldId, Clock clock,
                                          @Nullable ServerOperationRegistry operations,
                                          Function<Supplier<ServerPlayer>, List<SupportedMod<CompatModule>>> botCompatFactory) {
        return assemble(server, loader, worldId, clock, operations, botCompatFactory, null);
    }

    /** 允许注入时钟与自定义工具分发器工厂的重载，供测试按需替换 MCP 工具实现（不建世界作用域）。 */
    public static ServerBotRuntime create(MinecraftServer server, Path configDirectory, @Nullable String worldId,
                                          Clock clock, Function<ServerBotHost, ToolDispatcher> toolFactory) {
        Objects.requireNonNull(configDirectory, "configDirectory");
        Objects.requireNonNull(toolFactory, "toolFactory");
        return assemble(server, fallbackLoader(configDirectory), worldId, clock, null, null, toolFactory);
    }

    /**
     * 运行现场只从这里创建一次：名册、配置、世界键、文档库、事件日志与宿主六步逐序创建；
     * 传入自定义工具工厂时是测试特例——不建世界作用域、按加载器环境过滤技能库。
     */
    private static ServerBotRuntime assemble(MinecraftServer server, LoaderEnvironment loader,
                                             @Nullable String worldId, Clock clock,
                                             @Nullable ServerOperationRegistry operations,
                                             @Nullable Function<Supplier<ServerPlayer>, List<SupportedMod<CompatModule>>> botCompatFactory,
                                             @Nullable Function<ServerBotHost, ToolDispatcher> customToolFactory) {
        Objects.requireNonNull(server, "server");
        Objects.requireNonNull(loader, "loader");
        Objects.requireNonNull(clock, "clock");
        Path configDirectory = loader.configDirectory();
        ServerBotRoster roster = ServerBotServices.attachIfAbsent(server, () -> new ServerBotRoster(server));
        ServerBotConfig config = readConfigSafely(configDirectory);
        Path worldRoot = server.getWorldPath(LevelResource.ROOT);
        String worldKey = resolveWorldKey(worldRoot, worldId);
        // 优先复用 ServerLinkServices 挂接的同一份权威 DocumentStore，未挂接时自建常驻长连接并在停服时归属释放。
        DocumentStore sharedDocuments = ServerStartup.authorityStateStore(server);
        DocumentStore ownedDocuments = sharedDocuments == null ? openDocumentsSafely(worldRoot) : null;
        DocumentStore documents = sharedDocuments != null ? sharedDocuments : ownedDocuments;
        StoredEventJournal journal = openJournalSafely(documents, worldKey, clock);
        ServerBotHost host = ServerBotHost.forServer(server, roster, config, configDirectory, worldKey, journal, clock);
        ServerBotWorldScope scope;
        Function<ServerBotHost, ToolDispatcher> toolFactory;
        if (customToolFactory == null) {
            Function<Supplier<ServerPlayer>, List<SupportedMod<CompatModule>>> resolvedBotCompat =
                    botCompatFactory == null ? ignored -> List.of() : botCompatFactory;
            scope = createWorldScopeSafely(
                    server, roster, host, loader, configDirectory, documents, journal, clock, operations,
                    resolvedBotCompat);
            ServerBotToolRelay relay = new ServerBotToolRelay(host::recordActivity);
            if (scope != null) {
                relay.attach(scope.dispatcher());
            }
            toolFactory = ignored -> relay.dispatcher();
        } else {
            scope = null;
            toolFactory = customToolFactory;
        }
        // 挂载技能库资源：已创建的纯服务端作用域能反映实际已装模组，失败降级时按加载器环境过滤。
        McpResources resources = new SkillLibrary(
                modId -> scope != null ? scope.compat().installedModIds().contains(modId) : loader.isModLoaded(modId));
        EmbeddedMcpService httpService = config.enabled()
                ? startHttpServiceSafely(config, host, clock, toolFactory, resources)
                : null;
        return attachAndBuild(server, roster, host, scope, ownedDocuments, httpService, clock, toolFactory, resources);
    }

    /** 组装运行现场并把 HTTP 搬移能力登记到宿主，让 /mai bot port 能触达切换而宿主不持有 HTTP 服务。 */
    private static ServerBotRuntime attachAndBuild(MinecraftServer server, ServerBotRoster roster, ServerBotHost host,
            @Nullable ServerBotWorldScope scope, @Nullable DocumentStore ownedDocuments,
            @Nullable EmbeddedMcpService httpService, Clock clock,
            Function<ServerBotHost, ToolDispatcher> toolFactory, McpResources resources) {
        ServerBotRuntime runtime = new ServerBotRuntime(
                server, roster, host, scope, ownedDocuments, httpService, clock, toolFactory, resources);
        host.attachHttpServiceSwitch(runtime::switchHttpService);
        return runtime;
    }

    /** 每服务端刻结束调用：推进角色物理步、服务端世界作用域任务与事件同步，并每 20 刻巡检安全策略自动休眠。 */
    public void tickEnd(MinecraftServer currentServer) {
        if (closed.get() || currentServer != server) return;
        roster.tick();
        if (worldScope != null) {
            worldScope.tickEnd(currentServer);
        }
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

    /** 返回本服的服务端世界作用域（自定义工具工厂重载下为 null）。 */
    @Nullable ServerBotWorldScope worldScope() {
        return worldScope;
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
     * 把内嵌 HTTP 服务搬到新端口：停旧（断开全部 MCP 会话与在途请求）→ 按请求端口起新。服务端不做被占让行，
     * 服主指定的端口被占就失败并回退原端口；请求端口非法时在动现服务之前就拒绝。命令线程就是服务端主线程，
     * 直接调用，不再切线程。宿主连接、读数与工具分发器原样复用，只有监听端口变了。
     */
    public ListeningSocketSwitchResult switchHttpService(int socketNumber) {
        int previous = httpService != null && httpService.isRunning() ? httpService.port() : -1;
        if (socketNumber < 0 || socketNumber > 65_535) {
            return ListeningSocketSwitchResult.rejected(socketNumber, previous, "端口要在 0 到 65535 之间");
        }
        if (socketNumber == previous) {
            return ListeningSocketSwitchResult.unchanged(socketNumber, previous);
        }
        closeHttpSafely();
        httpService = null;
        try {
            httpService = startHttpService(currentConfig(), socketNumber, host, clock, toolFactory, resources);
            LOG.info("服务端角色 HTTP 服务已搬到 {}:{}（原端口 {}）",
                    currentConfig().bindHost(), httpService.port(), previous);
            return ListeningSocketSwitchResult.moved(socketNumber, previous, httpService.port());
        } catch (IOException | RuntimeException failure) {
            String reason = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
            LOG.error("服务端角色 HTTP 服务搬到端口 {} 失败（原端口 {}）", socketNumber, previous, failure);
            return restorePreviousSocket(socketNumber, previous, reason);
        }
    }

    /** 搬移失败后的回退：原来有监听就试着恢复它；恢复也失败就如实交出无监听的现场。 */
    private ListeningSocketSwitchResult restorePreviousSocket(int requested, int previous, String reason) {
        if (previous < 0) {
            return ListeningSocketSwitchResult.failed(requested, previous, -1, reason);
        }
        try {
            httpService = startHttpService(currentConfig(), previous, host, clock, toolFactory, resources);
            LOG.info("服务端角色 HTTP 服务已恢复监听原端口 {}", previous);
            return ListeningSocketSwitchResult.failed(requested, previous, previous, reason);
        } catch (IOException | RuntimeException restoreFailure) {
            LOG.error("恢复原端口 {} 也失败，当前无监听", previous, restoreFailure);
            httpService = null;
            String restoreReason = restoreFailure.getMessage() == null
                    ? restoreFailure.getClass().getSimpleName() : restoreFailure.getMessage();
            return ListeningSocketSwitchResult.failed(requested, previous, -1,
                    reason + "；恢复原端口也失败（" + restoreReason + "）");
        }
    }

    /** 搬移读的是宿主持有的运行态配置：bindHost 与 bearerToken 可能已被运行期改动过。 */
    private ServerBotConfig currentConfig() {
        return host.config();
    }

    /**
     * 关闭运行现场：先记录停服交接事件（保留当前目标摘要），再关闭世界作用域、下线角色、卸载钩子并关闭内嵌 HTTP 服务。
     *
     * @param detachSharedRoster true 表示停服全量清理（下线全服角色并从全局登记表注销该服）；
     *                           false 表示局部释放（仅下线本现场配置的角色，不拆同服共享登记项）
     */
    public void shutdown(boolean detachSharedRoster) {
        if (!closed.compareAndSet(false, true)) return;
        runShutdownSteps(detachSharedRoster, new ShutdownSteps(
                () -> {
                    try {
                        host.onServerStopping();
                    } catch (RuntimeException failure) {
                        LOG.warn("停服收尾服务端角色会话时出错", failure);
                    }
                },
                this::closeWorldScopeSafely,
                () -> {
                    try {
                        roster.shutdownAll();
                        ServerBotServices.detach(server);
                    } catch (RuntimeException failure) {
                        LOG.warn("停服下线服务端角色时出错", failure);
                    }
                },
                () -> {
                    try {
                        host.sleepConfiguredBotIfOnline("运行现场关闭");
                    } catch (RuntimeException failure) {
                        LOG.warn("停服下线服务端角色时出错", failure);
                    }
                },
                host::detachHooks, this::closeHttpSafely, this::closeJournalSafely,
                this::closeOwnedDocumentsSafely));
    }

    /** 停服收尾的固定顺序：会话收尾、关世界作用域、下线角色、摘宿主钩子、关 HTTP、关事件日志、关自建库长连接。 */
    record ShutdownSteps(Runnable onServerStopping, Runnable closeWorldScope, Runnable rosterTeardown,
                         Runnable localRelease, Runnable detachHooks, Runnable closeHttp,
                         Runnable closeJournal, Runnable closeOwnedDocuments) {}

    /** 按固定顺序走一遍停服收尾；detachSharedRoster 为真走全量下线，否则只休眠本现场配置的角色。 */
    static void runShutdownSteps(boolean detachSharedRoster, ShutdownSteps steps) {
        steps.onServerStopping().run();
        steps.closeWorldScope().run();
        if (detachSharedRoster) {
            steps.rosterTeardown().run();
        } else {
            steps.localRelease().run();
        }
        steps.detachHooks().run();
        steps.closeHttp().run();
        steps.closeJournal().run();
        steps.closeOwnedDocuments().run();
    }

    @Override
    public void close() {
        shutdown(false);
    }

    private void closeWorldScopeSafely() {
        if (worldScope == null) return;
        try {
            worldScope.close();
        } catch (RuntimeException failure) {
            LOG.warn("关闭服务端世界作用域时出错", failure);
        }
    }

    private void closeHttpSafely() {
        if (httpService == null) return;
        try {
            httpService.close();
        } catch (RuntimeException failure) {
            LOG.warn("关闭服务端角色内嵌 HTTP 服务时出错", failure);
        }
    }

    private void closeJournalSafely() {
        StoredEventJournal journal = host.journal();
        if (journal == null) return;
        try {
            journal.close();
        } catch (RuntimeException failure) {
            LOG.warn("关闭服务端角色持久化事件日志时出错", failure);
        }
    }

    private void closeOwnedDocumentsSafely() {
        if (ownedDocuments == null) return;
        try {
            ownedDocuments.close();
        } catch (RuntimeException failure) {
            LOG.warn("关闭服务端角色自建状态库长连接时出错", failure);
        }
    }

    private static String resolveWorldKey(Path worldRoot, @Nullable String worldId) {
        return worldId != null && !worldId.isBlank()
                ? worldId
                : ServerBotHost.fallbackWorldKey(worldRoot);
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

    private static @Nullable DocumentStore openDocumentsSafely(Path worldRoot) {
        Path storePath = worldRoot.resolve("data").resolve("maicraft").resolve(DocumentStore.FILE_NAME);
        try {
            return DocumentStore.persistent(storePath);
        } catch (RuntimeException failure) {
            LOG.error("打开服务端角色世界存储失败（{}），本次将跳过状态落盘", storePath, failure);
            return null;
        }
    }

    static @Nullable StoredEventJournal openJournalSafely(
            @Nullable DocumentStore documents, String worldKey, Clock clock) {
        return openJournalSafely(documents, worldKey, SELF_EVENT_TOPIC, clock);
    }

    static @Nullable StoredEventJournal openJournalSafely(
            @Nullable DocumentStore documents, String worldKey, String topic, Clock clock) {
        if (documents == null) return null;
        try {
            // 服务端事件日志改用后台合并异步落盘，避免每次事件同步写 SQLite 阻塞主刻线程。
            return StoredEventJournal.withAsyncFlush(documents, worldKey, topic,
                    StoredEventJournal.DEFAULT_CAPACITY, clock);
        } catch (RuntimeException failure) {
            LOG.error("打开服务端角色持久化事件日志失败（topic={}），本次将跳过事件落盘", topic, failure);
            return null;
        }
    }

    static String readLevelName(MinecraftServer server) {
        try {
            String name = server.getWorldData().getLevelName();
            return name == null ? "" : name;
        } catch (RuntimeException unavailable) {
            return "";
        }
    }

    static InstanceConfig readInstanceConfigSafely(Path configDirectory) {
        try {
            return InstanceConfig.read(configDirectory);
        } catch (RuntimeException failure) {
            LOG.warn("读取实例配置失败，纯服务端模式将使用默认配置", failure);
            return InstanceConfig.defaults();
        }
    }

    private static @Nullable ServerBotWorldScope createWorldScopeSafely(
            MinecraftServer server, ServerBotRoster roster, ServerBotHost host,
            LoaderEnvironment loader, Path configDirectory, @Nullable DocumentStore documents,
            @Nullable StoredEventJournal journal, Clock clock,
            @Nullable ServerOperationRegistry operations,
            Function<Supplier<ServerPlayer>, List<SupportedMod<CompatModule>>> botCompatFactory) {
        try {
            return new ServerBotWorldScope(server, roster, host, loader, configDirectory,
                    documents, journal, clock, operations, botCompatFactory);
        } catch (RuntimeException failure) {
            LOG.error("初始化纯服务端世界作用域失败，将退回仅开放 /control/* 端点", failure);
            return null;
        }
    }

    private static LoaderEnvironment fallbackLoader(Path configDirectory) {
        Path gameDir = configDirectory.getParent() != null ? configDirectory.getParent() : configDirectory;
        return new LoaderEnvironment() {
            @Override public String loaderName() { return "server"; }
            @Override public boolean isModLoaded(String modId) { return false; }
            @Override public Optional<String> modVersion(String modId) { return Optional.empty(); }
            @Override public Path gameDirectory() { return gameDir; }
            @Override public Path configDirectory() { return configDirectory; }
            @Override public boolean isDevelopment() { return false; }
            @Override public FurnaceFuels furnaceFuels() { return stack -> 0; }
        };
    }

    // 开服阶段容错起服务：失败只报错跳过，不拖崩正常启动；运行期搬移走 switchHttpService 的回退路径。
    private static @Nullable EmbeddedMcpService startHttpServiceSafely(
            ServerBotConfig config, ServerBotHost host, Clock clock,
            Function<ServerBotHost, ToolDispatcher> toolFactory, McpResources resources) {
        try {
            EmbeddedMcpService service = startHttpService(
                    config, config.socketNumber(), host, clock, toolFactory, resources);
            LOG.info("服务端角色 HTTP 服务已启动（{}:{}，已挂载 /mcp 与 /control/*）",
                    config.bindHost(), service.port());
            return service;
        } catch (IOException | RuntimeException failure) {
            LOG.error("启动服务端角色 HTTP 服务失败（{}:{}），跳过启动 HTTP 服务",
                    config.bindHost(), config.socketNumber(), failure);
            return null;
        }
    }

    /** 按给定端口新建 HTTP 现场（含 /control/* 受保护路由）；绑不上或启动失败关掉半成品并原样抛出。 */
    static EmbeddedMcpService startHttpService(
            ServerBotConfig config, int socketNumber, ServerBotHost host, Clock clock,
            Function<ServerBotHost, ToolDispatcher> toolFactory, McpResources resources) throws IOException {
        McpConfig mcpConfig = new McpConfig(config.bindHost(), socketNumber, config.bearerToken(),
                McpConfig.DEFAULT_MAX_REQUEST_BYTES, DEFAULT_HTTP_TIMEOUT);
        ToolDispatcher tools = Objects.requireNonNull(toolFactory.apply(host), "tools");
        EmbeddedMcpService service = new EmbeddedMcpService(mcpConfig, tools, resources);
        ServerControlRoutes routes = new ServerControlRoutes(host, clock);
        try {
            // 启动前在同端口挂载 /control/* 受保护前缀，与 /mcp 复用停服检查、来源检查与 Bearer 口令鉴权。
            service.registerProtectedRoute(ServerControlRoutes.PREFIX, request -> {
                ServerControlRoutes.Reply reply = routes.dispatch(
                        request.method(), request.path(), request.payload());
                return reply.allow() != null
                        ? ProtectedRoute.Response.json(reply.statusCode(), reply.json(), Map.of("Allow", reply.allow()))
                        : ProtectedRoute.Response.json(reply.statusCode(), reply.json());
            });
            service.start();
            return service;
        } catch (IOException | RuntimeException failure) {
            try {
                service.close();
            } catch (RuntimeException suppressed) {
                LOG.warn("清理启动失败的 HTTP 服务时出错", suppressed);
            }
            throw failure;
        }
    }
}
