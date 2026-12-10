// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.mcp.transport;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.channels.ClosedChannelException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.maiwithu.maicraft.mcp.tool.ToolCatalog;
import org.maiwithu.maicraft.mcp.tool.ToolReply;
import org.maiwithu.maicraft.mcp.tool.ToolDispatcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 游戏进程里的内嵌 MCP 服务：接收请求、检查连接和格式，再把工具调用交给工具层。
 *
 * <p>这里只关心传输：端口与会话、协议版本协商、鉴权、请求大小与超时配置。
 * 一个网络连接不是一个游戏任务；断开连接或停止等回复，不等于取消已经开始的游戏任务。
 */
public final class EmbeddedMcpService implements AutoCloseable {
    private static final String ENDPOINT = "/mcp";
    private static final String SESSION_HEADER = "MCP-Session-Id";
    private static final String VERSION_HEADER = "MCP-Protocol-Version";
    private static final String LATEST_VERSION = "2025-11-25";
    private static final Set<String> SUPPORTED_VERSIONS = Set.of(
            LATEST_VERSION, "2025-06-18", "2025-03-26"
    );
    // 客户端没写版本请求头时按最早的兼容版本处理；只有仍受支持的头才允许带着会话继续。
    private static final String OLDEST_SUPPORTED_VERSION = "2025-03-26";
    private static final int MAX_SESSIONS = 64;
    private static final long DEFAULT_SESSION_TTL_NANOS = Duration.ofMinutes(10).toNanos();
    private static final long SESSION_REAP_SECONDS = 30L;
    private static final Logger LOG = LoggerFactory.getLogger(EmbeddedMcpService.class);

    private final McpConfig config;
    private final long sessionTtlNanos;
    /** 已经接上行为的工具；还没接上的工具照旧回答"还没接入"。 */
    private final ToolDispatcher tools;
    /** 资源层：随包的玩法技能这类只读资源；没有资源时不声明 resources。 */
    private final McpResources resources;
    private final ConcurrentMap<String, McpSession> sessions = new ConcurrentHashMap<>();
    /** 同端口附加的受保护 HTTP 路由前缀（例如 /control），与 /mcp 共用停服、来源与 Bearer 鉴权。 */
    private final ConcurrentMap<String, ProtectedRoute> extraRoutes = new ConcurrentHashMap<>();
    private final AtomicBoolean stopping = new AtomicBoolean();

    private HttpServer server;
    private ExecutorService executor;
    private ScheduledExecutorService maintenance;
    private Thread shutdownHook;

    public EmbeddedMcpService(McpConfig config) {
        this(config, DEFAULT_SESSION_TTL_NANOS, new ToolDispatcher(List.of()), null);
    }

    public EmbeddedMcpService(McpConfig config, ToolDispatcher tools) {
        this(config, DEFAULT_SESSION_TTL_NANOS, tools, null);
    }

    /** 带资源层的服务：有随包技能时握手声明 resources，并接上 resources/list 与 resources/read。 */
    public EmbeddedMcpService(McpConfig config, ToolDispatcher tools, McpResources resources) {
        this(config, DEFAULT_SESSION_TTL_NANOS, tools, resources);
    }

    /** 会话时限按纳秒注入，供离线测试把空闲回收压缩到可控时长。 */
    EmbeddedMcpService(McpConfig config, long sessionTtlNanos) {
        this(config, sessionTtlNanos, new ToolDispatcher(List.of()), null);
    }

    private EmbeddedMcpService(McpConfig config, long sessionTtlNanos, ToolDispatcher tools, McpResources resources) {
        this.config = Objects.requireNonNull(config, "config");
        this.sessionTtlNanos = sessionTtlNanos;
        this.tools = Objects.requireNonNull(tools, "tools");
        this.resources = resources;
    }

    /** 启动本地端口和网络线程；已经启动时不重复开一个服务。 */
    public synchronized void start() throws IOException {
        if (server != null) return;
        stopping.set(false);

        // 先在局部变量里准备各部分；任何一步失败都关闭已创建的资源，全部成功后才记为服务已启动。
        ExecutorService newExecutor = Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual().name("maicraft-mcp-", 0).factory());
        ScheduledExecutorService newMaintenance = Executors.newSingleThreadScheduledExecutor(
                Thread.ofVirtual().name("maicraft-mcp-maintenance-", 0).factory());
        HttpServer newServer = null;
        try {
            newServer = HttpServer.create(new InetSocketAddress(config.host(), config.port()), 0);
            newServer.createContext(ENDPOINT, this::handle);
            // 启动前已登记的受保护路由挂在同一端口上，复用与 /mcp 相同的停服检查、来源检查与口令鉴权。
            for (Map.Entry<String, ProtectedRoute> entry : extraRoutes.entrySet()) {
                ProtectedRoute route = entry.getValue();
                newServer.createContext(entry.getKey(), exchange -> serveProtectedRoute(route, exchange));
            }
            newServer.setExecutor(newExecutor);
            newServer.start();
            newMaintenance.scheduleWithFixedDelay(
                    this::reapSessionsSafely, SESSION_REAP_SECONDS, SESSION_REAP_SECONDS, TimeUnit.SECONDS);

            executor = newExecutor;
            maintenance = newMaintenance;
            server = newServer;
            installShutdownHook();
        } catch (IOException | RuntimeException exception) {
            if (newServer != null) newServer.stop(0);
            newExecutor.shutdownNow();
            newMaintenance.shutdownNow();
            throw exception;
        }
    }

    /**
     * 按配置端口启动服务；端口已被占用时依次让行到后续端口，最多再试 {@code extraAttempts} 个。
     * 让行只针对绑定失败（端口不可用），服务自身的其他失败原样抛出；全部端口都不可用时抛出
     * 最后一次绑定异常。配置端口为 0 时由系统分配，不会触发让行。
     */
    public static EmbeddedMcpService startWithFallback(McpConfig config, int extraAttempts) throws IOException {
        return startWithFallback(config, extraAttempts, new ToolDispatcher(List.of()), null);
    }

    /** 同上，并把调用交给已经接上行为的工具。 */
    public static EmbeddedMcpService startWithFallback(McpConfig config, int extraAttempts, ToolDispatcher tools)
            throws IOException {
        return startWithFallback(config, extraAttempts, tools, null);
    }

    /** 同上，并带上资源层：随包技能经 MCP 资源接口读出。 */
    public static EmbeddedMcpService startWithFallback(McpConfig config, int extraAttempts, ToolDispatcher tools,
            McpResources resources) throws IOException {
        IOException lastBindFailure = null;
        for (int attempt = 0; attempt <= extraAttempts; attempt++) {
            int port = config.port() + attempt;
            if (port > 65_535) break;
            EmbeddedMcpService candidate = new EmbeddedMcpService(new McpConfig(
                    config.host(), port, config.bearerToken(), config.maxRequestBytes(), config.requestTimeout(),
                    config.versionIdentifier()),
                    DEFAULT_SESSION_TTL_NANOS, tools, resources);
            try {
                candidate.start();
                return candidate;
            } catch (IOException bindFailure) {
                closeQuietly(candidate);
                lastBindFailure = bindFailure;
                LOG.info("MCP 端口 {} 绑不上，改用下一个端口", port);
            }
        }
        throw lastBindFailure != null ? lastBindFailure
                : new IOException("no port to bind in range " + config.port() + "+");
    }

    /**
     * 在同端口注册附加受保护 HTTP 路由前缀（例如 {@code /control}）：复用停服检查、来源检查、
     * Bearer 口令鉴权与请求体上限控制，绝不覆盖 {@code /mcp}。
     */
    public synchronized void registerProtectedRoute(String pathPrefix, ProtectedRoute route) {
        Objects.requireNonNull(route, "route");
        String normalized = ProtectedRoute.normalizePrefix(pathPrefix, ENDPOINT);
        if (extraRoutes.putIfAbsent(normalized, route) != null) {
            throw new IllegalArgumentException("Protected route already registered for prefix: " + normalized);
        }
        if (server != null) {
            server.createContext(normalized, exchange -> serveProtectedRoute(route, exchange));
        }
    }

    public synchronized boolean isRunning() {
        return server != null;
    }

    /** 返回实际端口，包括指定端口为 0 时系统选择的临时端口。 */
    public synchronized int port() {
        if (server == null) return -1;
        return server.getAddress().getPort();
    }

    /** 返回当前活动的 MCP 传输会话数，供本地只读状态查询使用。 */
    public int sessionCount() {
        return sessions.size();
    }

    /** 停止接收网络请求并关闭所有会话；游戏任务的清理由启动层另外负责。 */
    public synchronized void stop() {
        if (server == null && executor == null && maintenance == null) return;
        stopping.set(true);

        ScheduledExecutorService currentMaintenance = maintenance;
        maintenance = null;
        if (currentMaintenance != null) currentMaintenance.shutdownNow();

        int closedSessions = sessions.size();
        sessions.values().forEach(McpSession::close);
        sessions.clear();

        HttpServer currentServer = server;
        server = null;
        if (currentServer != null) currentServer.stop(0);

        ExecutorService currentExecutor = executor;
        executor = null;
        if (currentExecutor != null) currentExecutor.shutdownNow();
        removeShutdownHook();
        LOG.info("MCP 服务停掉了，关掉了 {} 个会话", closedSessions);
    }

    @Override
    public void close() {
        stop();
    }

    void handle(HttpExchange exchange) throws IOException {
        // 先查是否停服、浏览器来源是否允许、口令是否正确，再按 POST／DELETE 处理请求。
        try {
            if (!checkAccess(exchange)) return;
            String method = exchange.getRequestMethod().toUpperCase(Locale.ROOT);
            switch (method) {
                case "POST" -> handlePost(exchange);
                case "DELETE" -> handleDelete(exchange);
                default -> {
                    // 浏览器/健康检查 GET 探测按 405 拒回并降为调试日志，其余非支持方法照旧记警告。
                    exchange.getResponseHeaders().set("Allow", "POST, DELETE");
                    if ("GET".equals(method)) LOG.debug("MCP 收到 GET 探测请求，按 405 拒回");
                    else LOG.warn("MCP 请求用了不支持的方法 {}", exchange.getRequestMethod());
                    sendStatus(exchange, 405, "Method not allowed");
                }
            }
        } catch (PayloadTooLargeException exception) {
            LOG.warn("MCP 请求体超过上限：{}", exception.getMessage());
            sendStatusSafely(exchange, 413, exception.getMessage());
        } catch (Exception exception) {
            if (isClientDisconnect(exception)) {
                // 客户端主动断开连接、取消等待或提前关闭流属传输常态：降为调试日志并交代请求与断流原因，不再往已关闭通道补写 500。
                LOG.debug("MCP 客户端已断开连接（{} {}）：{}",
                        exchange.getRequestMethod(), exchange.getRequestURI(), describeDisconnect(exception), exception);
                closeExchangeQuietly(exchange);
            } else {
                LOG.error("MCP 请求处理中出了没接住的错", exception);
                sendStatusSafely(exchange, 500, "Internal MCP transport error");
            }
        }
    }

    private void serveProtectedRoute(ProtectedRoute route, HttpExchange exchange) throws IOException {
        // 附加受保护路由先走同一套停服、Origin 与 Bearer 鉴权检查，再按请求大小上限读取正文并转发。
        try {
            if (!checkAccess(exchange)) return;
            String payload = readBody(exchange);
            URI requestUri = exchange.getRequestURI();
            ProtectedRoute.Request request = new ProtectedRoute.Request(
                    exchange.getRequestMethod().toUpperCase(Locale.ROOT),
                    requestUri.getPath(),
                    requestUri.getRawQuery(),
                    exchange.getRequestHeaders().getFirst("Content-Type"),
                    payload);
            ProtectedRoute.Response response = Objects.requireNonNull(route.serve(request), "route response");
            ProtectedRoute.writeResponse(exchange, response);
        } catch (PayloadTooLargeException exception) {
            LOG.warn("受保护路由请求体超过上限：{}", exception.getMessage());
            sendStatusSafely(exchange, 413, exception.getMessage());
        } catch (Exception exception) {
            if (isClientDisconnect(exception)) {
                LOG.debug("受保护路由客户端已断开连接（{} {}）：{}",
                        exchange.getRequestMethod(), exchange.getRequestURI(), describeDisconnect(exception), exception);
                closeExchangeQuietly(exchange);
            } else {
                LOG.error("受保护路由请求处理中出了没接住的错", exception);
                sendStatusSafely(exchange, 500, "Internal HTTP route error");
            }
        }
    }

    // 停服检查 -> 来源地址检查 -> Bearer 口令检查：/mcp 与同端口受保护路由共用同一道安全检查。
    private boolean checkAccess(HttpExchange exchange) throws IOException {
        if (stopping.get()) {
            LOG.info("MCP 服务正在停止，这次请求没有接着做");
            sendStatus(exchange, 503, "MCP endpoint is stopping");
            return false;
        }
        if (!validOrigin(exchange.getRequestHeaders().getFirst("Origin"))) {
            LOG.warn("MCP 请求的来源地址不在本机允许的范围里，这次请求没有接着做");
            sendStatus(exchange, 403, "Origin is not allowed");
            return false;
        }
        if (!authenticated(exchange.getRequestHeaders().getFirst("Authorization"))) {
            LOG.warn("MCP 请求没带对口令，这次请求没有接着做");
            exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
            sendStatus(exchange, 401, "Authentication required");
            return false;
        }
        return true;
    }

    private void handlePost(HttpExchange exchange) throws IOException {
        // 普通 MCP 请求用 JSON；先检查内容类型和大小，再解析 JSON-RPC 方法与请求编号。
        String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        if (contentType == null || !contentType.toLowerCase(Locale.ROOT).startsWith("application/json")) {
            LOG.warn("MCP 请求的内容类型不是 JSON，这次请求没有接着做");
            sendStatus(exchange, 415, "Content-Type must be application/json");
            return;
        }
        String accept = exchange.getRequestHeaders().getFirst("Accept");
        if (accept != null && !accept.contains("application/json") && !accept.contains("*/*")) {
            LOG.warn("MCP 请求没有接受 JSON 回话，这次请求没有接着做");
            sendStatus(exchange, 406, "Accept must include application/json");
            return;
        }

        JsonObject request;
        try {
            JsonElement parsed = JsonParser.parseString(readBody(exchange));
            if (!parsed.isJsonObject()) {
                LOG.warn("MCP 请求的正文不是一个对象，按非法请求回绝");
                sendJson(exchange, 200, JsonRpc.error(JsonNull.INSTANCE, -32600, "Invalid Request"), null);
                return;
            }
            request = parsed.getAsJsonObject();
        } catch (JsonParseException exception) {
            LOG.warn("MCP 请求的正文不是合法 JSON：{}", exception.getMessage());
            sendJson(exchange, 200, JsonRpc.error(JsonNull.INSTANCE, -32700, "Parse error"), null);
            return;
        }

        JsonElement id = request.has("id") ? request.get("id") : null;
        String method;
        try {
            if (!"2.0".equals(JsonRpc.requiredString(request, "jsonrpc"))) {
                throw new IllegalArgumentException("jsonrpc must be 2.0");
            }
            method = JsonRpc.requiredString(request, "method");
        } catch (IllegalArgumentException exception) {
            LOG.warn("MCP 请求不是合法的 JSON-RPC 请求：{}", exception.getMessage());
            sendJson(exchange, 200, JsonRpc.error(JsonRpc.idOrNull(id), -32600, "Invalid Request"), null);
            return;
        }

        // 没有请求编号的是通知，不返回调用结果；初始化完成通知在这里登记会话状态。
        if (id == null) {
            McpSession session = requireSession(exchange);
            if (session == null || !validVersionHeader(exchange, session)) return;
            exchange.sendResponseHeaders(202, -1);
            exchange.close();
            return;
        }

        if ("initialize".equals(method)) {
            handleInitialize(exchange, id, request.get("params"));
            return;
        }

        McpSession session = requireSession(exchange);
        if (session == null) return;
        if (!validVersionHeader(exchange, session)) return;

        JsonObject response;
        try {
            response = JsonRpc.success(id, dispatch(method, JsonRpc.optionalObject(request.get("params"))));
        } catch (JsonRpc.RpcException exception) {
            LOG.warn("MCP 请求 {} 没被受理（{}）：{}", method, exception.code(), exception.getMessage());
            response = JsonRpc.error(id, exception.code(), exception.getMessage());
        } catch (IllegalArgumentException exception) {
            LOG.warn("MCP 请求 {} 的参数不对：{}", method, exception.getMessage());
            response = JsonRpc.error(id, -32602, exception.getMessage());
        } catch (Exception exception) {
            LOG.error("MCP 请求 {} 处理中出了没接住的错", method, exception);
            response = JsonRpc.error(id, -32603, "Internal error");
        }
        sendJson(exchange, 200, response, session);
    }

    private void handleInitialize(HttpExchange exchange, JsonElement id, JsonElement rawParams) throws IOException {
        // 协商协议版本并分配连接编号；能力声明报告工具，有随包资源时再报告 resources。
        JsonObject params = JsonRpc.optionalObject(rawParams);
        String requested = params.has("protocolVersion") && params.get("protocolVersion").isJsonPrimitive()
                ? params.get("protocolVersion").getAsString()
                : LATEST_VERSION;
        String negotiated = SUPPORTED_VERSIONS.contains(requested) ? requested : LATEST_VERSION;

        McpSession session = createSession(negotiated);

        boolean hasResources = resources != null && !resources.isEmpty();
        JsonObject capabilities = new JsonObject();
        JsonObject tools = new JsonObject();
        tools.addProperty("listChanged", false);
        capabilities.add("tools", tools);
        if (hasResources) {
            capabilities.add("resources", new JsonObject());
        }

        JsonObject serverInfo = new JsonObject();
        serverInfo.addProperty("name", "maicraft");
        // 自报构建版本标识（发布版本 + 构建提交短哈希）：宿主拿它定位问题反馈记录发生时跑的是哪一份代码。
        serverInfo.addProperty("version", config.versionIdentifier());

        JsonObject result = new JsonObject();
        result.addProperty("protocolVersion", negotiated);
        result.add("capabilities", capabilities);
        result.add("serverInfo", serverInfo);
        result.addProperty("instructions", ToolCatalog.instructions(hasResources));
        sendJson(exchange, 200, JsonRpc.success(id, result), session);
    }

    private JsonElement dispatch(String method, JsonObject params) {
        // 工具列出与调用、资源列出与读取在这里分流；不知道的方法明确返回“不支持”。
        return switch (method) {
            case "ping" -> new JsonObject();
            case "tools/list" -> {
                JsonObject result = new JsonObject();
                result.add("tools", ToolCatalog.definitions());
                yield result;
            }
            case "tools/call" -> callTool(params);
            case "resources/list" -> listResources(params);
            case "resources/templates/list" -> templates();
            case "resources/read" -> readResource(params);
            default -> {
                LOG.warn("MCP 请求了不认识的接口方法：{}", method);
                throw new JsonRpc.RpcException(-32601, "Method not found");
            }
        };
    }

    private JsonObject listResources(JsonObject params) {
        // 随包技能的目录一次全给；没有分页，所以不接受旧游标，免得客户端拿着过期的页号反复问。
        JsonRpc.only(params, "cursor", "_meta");
        JsonRpc.optionalMeta(params);
        String cursor = JsonRpc.nullableString(params, "cursor");
        if (cursor != null && !cursor.isBlank()) {
            throw new IllegalArgumentException("Invalid cursor");
        }
        return requireResources().list();
    }

    private JsonObject readResource(JsonObject params) {
        JsonRpc.only(params, "uri", "_meta");
        JsonRpc.optionalMeta(params);
        String uri = JsonRpc.requiredString(params, "uri");
        if (uri.isBlank()) {
            throw new IllegalArgumentException("uri is required");
        }
        return requireResources().read(uri);
    }

    private static JsonObject templates() {
        JsonObject result = new JsonObject();
        result.add("resourceTemplates", new JsonArray());
        return result;
    }

    private McpResources requireResources() {
        if (resources == null || resources.isEmpty()) {
            throw new JsonRpc.RpcException(-32601, "Method not found");
        }
        return resources;
    }

    private JsonObject callTool(JsonObject params) {
        // 接上行为的工具在这里转交；工具自己的结果（含参数错误）放进一段文字内容，失败时标 isError。
        // 还没接上的工具明确说明尚未接入。
        JsonRpc.only(params, "name", "arguments", "_meta");
        JsonRpc.optionalMeta(params);
        String name = JsonRpc.requiredString(params, "name");
        if (!ToolCatalog.contains(name)) throw new JsonRpc.RpcException(-32602, "Unknown tool");
        if (!tools.has(name)) return ToolCatalog.notReadyResult(name);
        JsonElement arguments = params.get("arguments");
        if (arguments != null && !arguments.isJsonNull() && !arguments.isJsonObject()) {
            throw new JsonRpc.RpcException(-32602, "arguments must be an object");
        }
        ToolReply.WithImages answer = tools.answer(name, arguments == null || arguments.isJsonNull()
                ? new JsonObject() : arguments.getAsJsonObject());
        return ToolCatalog.wrap(answer.reply(), answer.images());
    }

    private void handleDelete(HttpExchange exchange) throws IOException {
        // 删除的是这个 MCP 连接，不影响游戏里正在进行的事。
        McpSession session = requireSession(exchange);
        if (session == null || !validVersionHeader(exchange, session)) return;
        sessions.remove(session.id, session);
        session.close();
        LOG.info("MCP 会话 {} 关掉了", shortId(session.id));
        exchange.sendResponseHeaders(204, -1);
        exchange.close();
    }

    private McpSession createSession(String negotiatedVersion) {
        // 每次初始化创建新连接编号；顺便清理过期连接，并保持连接总数有上限。
        reapSessions();
        McpSession created = new McpSession(UUID.randomUUID().toString(), negotiatedVersion);
        sessions.put(created.id, created);
        trimSessions();
        LOG.info("MCP 会话 {} 建好了，谈定的协议版本 {}", shortId(created.id), negotiatedVersion);
        return created;
    }

    private void reapSessionsSafely() {
        try {
            reapSessions();
        } catch (RuntimeException failure) {
            // 维护操作尽力执行；单个格式错误或过期会话不能取消周期性回收器。
            LOG.warn("回收空闲会话时出错，这一遍跳过", failure);
        }
    }

    /** 关闭空闲超过时限的会话，并把总数压回上限；测试直接调它，不等三十秒的周期。 */
    void reapSessions() {
        long now = System.nanoTime();
        int expired = 0;
        for (Map.Entry<String, McpSession> entry : sessions.entrySet()) {
            McpSession session = entry.getValue();
            if (session.expired(now, sessionTtlNanos) && sessions.remove(entry.getKey(), session)) {
                session.close();
                expired++;
            }
        }
        if (expired > 0) {
            LOG.info("回收了 {} 个空闲超时的 MCP 会话", expired);
        }
        trimSessions();
    }

    /** 超过上限时，关闭最久没活动的那些连接，不因连接一直增长而无限占用资源。 */
    private void trimSessions() {
        int overflow = sessions.size() - MAX_SESSIONS;
        if (overflow <= 0) return;
        List<McpSession> oldest = new ArrayList<>(sessions.values());
        oldest.sort(Comparator.comparingLong(McpSession::lastActivityNanos));
        int closed = 0;
        for (McpSession session : oldest) {
            if (overflow-- <= 0) break;
            if (sessions.remove(session.id, session)) {
                session.close();
                closed++;
            }
        }
        LOG.info("MCP 会话数超过 {}，关掉了最久没活动的 {} 个", MAX_SESSIONS, closed);
    }

    private McpSession requireSession(HttpExchange exchange) throws IOException {
        // 普通请求必须带初始化得到的连接编号；过期编号要重新初始化，不能当新连接直接使用。
        String id = exchange.getRequestHeaders().getFirst(SESSION_HEADER);
        if (id == null || id.isBlank()) {
            LOG.warn("MCP 请求没有带会话编号，这次请求没有接着做");
            sendStatus(exchange, 400, "MCP session header is required");
            return null;
        }
        McpSession session = sessions.get(id);
        if (session == null || session.closed()) {
            LOG.warn("MCP 会话 {} 不在了：可能空闲太久被回收，也可能从没建过", shortId(id));
            sendStatus(exchange, 404, "Unknown or expired MCP session");
            return null;
        }
        session.touch();
        return session;
    }

    private boolean validVersionHeader(HttpExchange exchange, McpSession session) throws IOException {
        // 已写明版本时必须与初始化协商的一致；未写时按最早的兼容版本处理。
        String supplied = exchange.getRequestHeaders().getFirst(VERSION_HEADER);
        String effective = supplied == null ? OLDEST_SUPPORTED_VERSION : supplied;
        if (!SUPPORTED_VERSIONS.contains(effective)) {
            LOG.warn("MCP 请求写的协议版本 {} 不受支持", effective);
            sendStatus(exchange, 400, "Unsupported MCP protocol version");
            return false;
        }
        if (supplied != null && !session.version.equals(supplied)) {
            LOG.warn("MCP 请求写的协议版本 {} 与会话谈定的 {} 不一致", supplied, session.version);
            sendStatus(exchange, 400, "MCP protocol version does not match the session");
            return false;
        }
        return true;
    }

    private String readBody(HttpExchange exchange) throws IOException {
        // 先看声明长度，再在读取过程中累计真实长度；不能只信请求头，否则分块请求可以绕过大小限制。
        String lengthHeader = exchange.getRequestHeaders().getFirst("Content-Length");
        if (lengthHeader != null) {
            try {
                if (Long.parseLong(lengthHeader) > config.maxRequestBytes()) {
                    throw new PayloadTooLargeException("MCP request body is too large");
                }
            } catch (NumberFormatException exception) {
                throw new IllegalArgumentException("Invalid Content-Length", exception);
            }
        }
        try (InputStream input = exchange.getRequestBody();
             ByteArrayOutputStream output = new ByteArrayOutputStream(
                     (int) Math.min(config.maxRequestBytes(), 16_384))) {
            byte[] buffer = new byte[8_192];
            // 大请求也按实际收到的字节累计；用 long 避免接近可配置上限时加法绕回。
            long total = 0;
            int read;
            while ((read = input.read(buffer)) >= 0) {
                total += read;
                if (total > config.maxRequestBytes()) {
                    throw new PayloadTooLargeException("MCP request body is too large");
                }
                output.write(buffer, 0, read);
            }
            return output.toString(StandardCharsets.UTF_8);
        }
    }

    private boolean authenticated(String authorization) {
        // 配置了口令才检查 Bearer；默认空口令表示不启用这一项检查。
        if (config.bearerToken().isBlank()) return true;
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) return false;
        byte[] expected = config.bearerToken().getBytes(StandardCharsets.UTF_8);
        byte[] supplied = authorization.substring(7).trim().getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expected, supplied);
    }

    private boolean validOrigin(String origin) {
        // 浏览器带来源时只允许本机的三个常用地址；没有来源头的普通 MCP 客户端继续走其他检查。
        if (origin == null || origin.isBlank()) return true;
        try {
            URI uri = URI.create(origin);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null
                    || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
                return false;
            }
            String literal = host.toLowerCase(Locale.ROOT);
            if (literal.length() > 2 && literal.charAt(0) == '['
                    && literal.charAt(literal.length() - 1) == ']') {
                literal = literal.substring(1, literal.length() - 1);
            }
            return "localhost".equals(literal)
                    || "127.0.0.1".equals(literal)
                    || "::1".equals(literal);
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private void installShutdownHook() {
        Thread hook = new Thread(this::stop, "maicraft-mcp-shutdown");
        hook.setDaemon(true);
        Runtime.getRuntime().addShutdownHook(hook);
        shutdownHook = hook;
    }

    private void removeShutdownHook() {
        Thread hook = shutdownHook;
        shutdownHook = null;
        if (hook == null || hook == Thread.currentThread()) return;
        try {
            Runtime.getRuntime().removeShutdownHook(hook);
        } catch (IllegalStateException ignored) {
            // 虚拟机已进入关闭流程，会正常完成此钩子。
        }
    }

    private static void sendJson(HttpExchange exchange, int status, JsonObject body, McpSession session)
            throws IOException {
        byte[] bytes = JsonRpc.GSON.toJson(body).getBytes(StandardCharsets.UTF_8);
        var headers = exchange.getResponseHeaders();
        headers.set("Content-Type", "application/json; charset=utf-8");
        headers.set("Cache-Control", "no-store");
        if (session != null) {
            headers.set(SESSION_HEADER, session.id);
            headers.set(VERSION_HEADER, session.version);
        }
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        } finally {
            exchange.close();
        }
    }

    private static void sendStatus(HttpExchange exchange, int status, String message) throws IOException {
        byte[] bytes = message.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        } finally {
            exchange.close();
        }
    }

    private static void sendStatusSafely(HttpExchange exchange, int status, String message) {
        // 响应头一旦发出（getResponseCode 不再是 -1），底层交换流已不允许重发状态码，直接安静收起，不制造二次异常。
        if (exchange.getResponseCode() != -1) {
            LOG.debug("MCP 响应通道已发出状态码 {}，跳过补写状态码 {}", exchange.getResponseCode(), status);
            closeExchangeQuietly(exchange);
            return;
        }
        try {
            sendStatus(exchange, status, message);
        } catch (IOException failure) {
            if (isClientDisconnect(failure)) {
                LOG.debug("回 MCP 状态码 {} 时客户端连接已断开：{}", status, describeDisconnect(failure), failure);
            } else {
                LOG.warn("回 MCP 状态码 {} 时连接已经断了，这条请求对方收不到", status, failure);
            }
            closeExchangeQuietly(exchange);
        }
    }

    /** 识别由对端断开 HTTP 或流式连接触发的传输异常（含嵌套异常链）。 */
    static boolean isClientDisconnect(Throwable throwable) {
        for (Throwable current = throwable; current != null; current = current.getCause()) {
            if (current instanceof PayloadTooLargeException) {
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

    private static String describeDisconnect(Throwable throwable) {
        String message = throwable.getMessage();
        return message == null || message.isBlank() ? throwable.getClass().getSimpleName() : message;
    }

    private static void closeExchangeQuietly(HttpExchange exchange) {
        try {
            exchange.close();
        } catch (RuntimeException failure) {
            LOG.debug("收起已断开的 MCP 交换通道时忽略异常：{}", failure.getMessage(), failure);
        }
    }

    private static void closeQuietly(AutoCloseable closeable) {
        if (closeable == null) return;
        try {
            closeable.close();
        } catch (Exception failure) {
            LOG.warn("关 MCP 服务时有一处没收干净", failure);
        }
    }

    /** 会话编号只留开头一段：日志里认得出是哪一次会话就够，不必把整串编号抄进去。 */
    private static String shortId(String id) {
        return id.length() <= 8 ? id : id.substring(0, 8);
    }

    /** 请求体超过配置上限；在读取过程中就拒绝，不把超限内容读进内存。 */
    private static final class PayloadTooLargeException extends IOException {
        private PayloadTooLargeException(String message) {
            super(message);
        }
    }
}
