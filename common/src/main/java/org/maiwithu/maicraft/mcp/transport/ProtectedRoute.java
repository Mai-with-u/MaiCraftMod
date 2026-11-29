// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.mcp.transport;

import com.google.gson.JsonElement;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;

/**
 * 挂载在内嵌 MCP 服务同端口上的附加受保护 HTTP 路由：由传输层先完成停服检查、来源检查、
 * Bearer 口令鉴权与请求大小校验，再把解析后的请求交给路由实现处理。
 *
 * <p>传输层不认识具体业务层（例如服务端角色控制），只通过本函数式接口转发受保护请求。
 */
@FunctionalInterface
public interface ProtectedRoute {

    /** 处理一条已通过传输层鉴权与大小校验的 HTTP 请求。 */
    Response serve(Request request);

    /** 校验并规整挂载路径前缀，禁止覆盖保留的 {@code /mcp} 端点。 */
    static String normalizePrefix(String pathPrefix, String reservedEndpoint) {
        if (pathPrefix == null || pathPrefix.isBlank()) {
            throw new IllegalArgumentException("Protected route prefix must not be blank");
        }
        String normalized = pathPrefix.trim();
        if (!normalized.startsWith("/")) {
            throw new IllegalArgumentException("Protected route prefix must start with '/': " + normalized);
        }
        while (normalized.length() > 1 && normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        if (reservedEndpoint.equals(normalized) || normalized.startsWith(reservedEndpoint + "/")) {
            throw new IllegalArgumentException("Protected route may not override " + reservedEndpoint);
        }
        return normalized;
    }

    /** 把受保护路由返回的响应写出到 HTTP 交换通道并关闭通道。 */
    static void writeResponse(HttpExchange exchange, Response response) throws IOException {
        byte[] bytes = response.payload().getBytes(StandardCharsets.UTF_8);
        var headers = exchange.getResponseHeaders();
        headers.set("Content-Type", response.contentType());
        headers.set("Cache-Control", "no-store");
        response.headers().forEach(headers::set);
        exchange.sendResponseHeaders(response.statusCode(), bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        } finally {
            exchange.close();
        }
    }

    /** 交给受保护路由的 HTTP 请求快照。 */
    record Request(String method, String path, String query, String contentType, String payload) {
        public Request {
            Objects.requireNonNull(method, "method");
            Objects.requireNonNull(path, "path");
            payload = payload == null ? "" : payload;
        }
    }

    /** 受保护路由返回的 HTTP 响应。 */
    record Response(int statusCode, String contentType, String payload, Map<String, String> headers) {
        public Response {
            if (statusCode < 100 || statusCode > 599) {
                throw new IllegalArgumentException("statusCode must be a valid HTTP status: " + statusCode);
            }
            contentType = contentType == null || contentType.isBlank()
                    ? "application/json; charset=utf-8"
                    : contentType;
            payload = payload == null ? "" : payload;
            headers = headers == null ? Map.of() : Map.copyOf(headers);
        }

        /** 构造 JSON 响应。 */
        public static Response json(int statusCode, JsonElement json) {
            return json(statusCode, json, Map.of());
        }

        /** 构造附带自定义响应头的 JSON 响应。 */
        public static Response json(int statusCode, JsonElement json, Map<String, String> headers) {
            Objects.requireNonNull(json, "json");
            return new Response(statusCode, "application/json; charset=utf-8", JsonRpc.GSON.toJson(json), headers);
        }

        /** 构造纯文本响应。 */
        public static Response text(int statusCode, String text) {
            return new Response(statusCode, "text/plain; charset=utf-8", text == null ? "" : text, Map.of());
        }
    }
}
