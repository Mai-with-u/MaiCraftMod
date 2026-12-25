// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.mcp.transport;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.Set;
import org.maiwithu.maicraft.mcp.tool.ToolCatalog;
import org.maiwithu.maicraft.mcp.tool.ToolReply;
import org.maiwithu.maicraft.mcp.tool.ToolDispatcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * MCP 方法应答：initialize 握手与协议版本协商、ping、工具的列出与调用、资源的列出与读取。
 *
 * <p>只认 MCP 的 JSON-RPC 方法，不碰 HTTP、会话与鉴权；会话的建立经 {@link CreatesSessions}
 * 回到传输服务，由它顺手清理过期会话并限制总数。
 */
final class McpMethodHandlers {

    // 握手时客户端可以请求的协议版本；不受支持的请求按最新版本协商。
    static final String LATEST_VERSION = "2025-11-25";
    static final Set<String> SUPPORTED_VERSIONS = Set.of(
            LATEST_VERSION, "2025-06-18", "2025-03-26"
    );

    private static final Logger LOG = LoggerFactory.getLogger(McpMethodHandlers.class);

    /** 握手自报的构建版本标识（发布版本 + 构建提交短哈希）：宿主拿它定位问题反馈。 */
    private final String versionIdentifier;
    /** 已经接上行为的工具；还没接上的工具照旧回答“还没接入”。 */
    private final ToolDispatcher tools;
    /** 资源层：随包的玩法技能这类只读资源；没有资源时不声明 resources。 */
    private final McpResources resources;
    /** 会话视图：握手时经它建立新会话，建立动作仍在传输服务里与会话清理咬合。 */
    private final CreatesSessions sessions;

    McpMethodHandlers(String versionIdentifier, ToolDispatcher tools, McpResources resources,
            CreatesSessions sessions) {
        this.versionIdentifier = versionIdentifier;
        this.tools = tools;
        this.resources = resources;
        this.sessions = sessions;
    }

    /** 会话视图：MCP 方法层建立新会话的口子；会话表与过期清理仍由传输服务持有。 */
    interface CreatesSessions {
        McpSession createSession(String negotiatedVersion);
    }

    /** initialize 的应答：新建的会话（响应头要带它的编号与版本）和回给客户端的结果信封。 */
    record InitializeAnswer(McpSession session, JsonObject response) {}

    InitializeAnswer initialize(JsonElement id, JsonElement rawParams) {
        // 协商协议版本并分配连接编号；能力声明报告工具，有随包资源时再报告 resources。
        JsonObject params = JsonRpc.optionalObject(rawParams);
        String requested = params.has("protocolVersion") && params.get("protocolVersion").isJsonPrimitive()
                ? params.get("protocolVersion").getAsString()
                : LATEST_VERSION;
        String negotiated = SUPPORTED_VERSIONS.contains(requested) ? requested : LATEST_VERSION;

        McpSession session = sessions.createSession(negotiated);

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
        serverInfo.addProperty("version", versionIdentifier);

        JsonObject result = new JsonObject();
        result.addProperty("protocolVersion", negotiated);
        result.add("capabilities", capabilities);
        result.add("serverInfo", serverInfo);
        result.addProperty("instructions", ToolCatalog.instructions(hasResources));
        return new InitializeAnswer(session, JsonRpc.success(id, result));
    }

    JsonElement dispatch(String method, JsonObject params) {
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
}
