// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.control;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 服务端角色配置：读写 {@code config/maicraft-server.json} 里的 {@code serverBot} 配置段。
 *
 * <p>默认关闭、默认只监听本机回环地址 {@code 127.0.0.1} 与端口 {@value #DEFAULT_SOCKET_NUMBER}。
 * 当监听地址不是本机回环地址时，强制要求配置非空的 {@code bearerToken}，避免把无鉴权管理端点暴露到局域网或公网。
 * 写回配置文件时先读取原有顶层 JSON 对象，保留 {@code characterAccounts} 等其他已有顶层字段不丢失。
 *
 * @param enabled                   是否启用纯服务端角色与管理端点（默认 false）
 * @param bindHost                  内嵌服务端 HTTP 监听地址（默认 127.0.0.1）
 * @param socketNumber              内嵌服务端 HTTP 监听端口号（配置文件键为 port，默认 8767）
 * @param bearerToken               HTTP Bearer 鉴权口令；非本机绑定地址时强制非空
 * @param characterName             服务端角色玩家名（可选）
 * @param characterUuid             服务端角色玩家 UUID（与直播客户端共用同一存档身份；可选）
 * @param botViewDistance           服务端角色独立区块视距上限（默认 6）
 * @param defaultIdleTimeoutSeconds 默认空闲自动休眠秒数（默认 1800）
 * @param guardrail                 安全运行策略（允许时段、最长在线时长、空闲阈值、低 TPS 门槛）
 */
public record ServerBotConfig(
        boolean enabled,
        String bindHost,
        int socketNumber,
        String bearerToken,
        String characterName,
        UUID characterUuid,
        int botViewDistance,
        int defaultIdleTimeoutSeconds,
        ServerBotGuardrail guardrail
) {
    private static final Logger LOG = LoggerFactory.getLogger(ServerBotConfig.class);

    /** 服务端配置文件名，与角色账号名单共用同一文件。 */
    public static final String FILE_NAME = "maicraft-server.json";
    /** 本配置段在服务端配置文件中的顶层键名。 */
    public static final String KEY = "serverBot";
    /** 默认本机回环监听地址。 */
    public static final String DEFAULT_BIND_HOST = "127.0.0.1";
    /** 默认监听端口号（错开本机客户端默认 8766）。 */
    public static final int DEFAULT_SOCKET_NUMBER = 8767;
    /** 默认服务端角色区块视距上限。 */
    public static final int DEFAULT_BOT_VIEW_DISTANCE = 6;
    /** 默认空闲自动休眠秒数（30 分钟）。 */
    public static final int DEFAULT_IDLE_TIMEOUT_SECONDS = 1_800;

    public ServerBotConfig {
        Objects.requireNonNull(bindHost, "bindHost");
        bindHost = bindHost.trim();
        if (bindHost.isEmpty()) {
            throw new IllegalArgumentException("bindHost 不能为空");
        }
        if (socketNumber < 0 || socketNumber > 65_535) {
            throw new IllegalArgumentException("port 必须在 0 到 65535 之间：" + socketNumber);
        }
        bearerToken = bearerToken == null ? "" : bearerToken.trim();
        characterName = characterName == null ? "" : characterName.trim();
        if (botViewDistance < 2 || botViewDistance > 32) {
            throw new IllegalArgumentException("botViewDistance 必须在 2 到 32 之间：" + botViewDistance);
        }
        if (defaultIdleTimeoutSeconds < 1) {
            throw new IllegalArgumentException("defaultIdleTimeoutSeconds 必须为正整数：" + defaultIdleTimeoutSeconds);
        }
        guardrail = guardrail == null
                ? ServerBotGuardrail.defaultsWithIdleTimeout(defaultIdleTimeoutSeconds)
                : guardrail;
        // 非本机回环绑定（如 0.0.0.0 或局域网 IP）必须配置非空 bearerToken，启动前即强制拒绝裸奔配置。
        if (!isLoopbackHost(bindHost) && bearerToken.isEmpty()) {
            throw new IllegalArgumentException("非本机绑定地址 " + bindHost + " 必须配置非空的 bearerToken");
        }
    }

    /** 返回默认关闭的服务端角色配置。 */
    public static ServerBotConfig defaults() {
        return new ServerBotConfig(
                false,
                DEFAULT_BIND_HOST,
                DEFAULT_SOCKET_NUMBER,
                "",
                "",
                null,
                DEFAULT_BOT_VIEW_DISTANCE,
                DEFAULT_IDLE_TIMEOUT_SECONDS,
                ServerBotGuardrail.defaultsWithIdleTimeout(DEFAULT_IDLE_TIMEOUT_SECONDS));
    }

    /** 返回更换安全策略后的新配置副本。 */
    public ServerBotConfig withGuardrail(ServerBotGuardrail nextGuardrail) {
        Objects.requireNonNull(nextGuardrail, "nextGuardrail");
        return new ServerBotConfig(
                enabled,
                bindHost,
                socketNumber,
                bearerToken,
                characterName,
                characterUuid,
                botViewDistance,
                defaultIdleTimeoutSeconds,
                nextGuardrail);
    }

    /** 返回更换监听端口后的新配置副本；端口越界由紧凑构造器拒绝。 */
    public ServerBotConfig withSocketNumber(int nextSocketNumber) {
        return new ServerBotConfig(
                enabled,
                bindHost,
                nextSocketNumber,
                bearerToken,
                characterName,
                characterUuid,
                botViewDistance,
                defaultIdleTimeoutSeconds,
                guardrail);
    }

    /** 判断给定监听地址是否属于本机回环地址。 */
    public static boolean isLoopbackHost(String host) {
        if (host == null || host.isBlank()) return false;
        try {
            return InetAddress.getByName(host.trim()).isLoopbackAddress();
        } catch (UnknownHostException invalid) {
            throw new IllegalArgumentException("无法解析的监听地址：" + host, invalid);
        }
    }

    /**
     * 从配置目录读取 {@code maicraft-server.json} 的 {@code serverBot} 段；
     * 文件不存在或不含该段时返回默认关闭配置；字段非法（如非本机绑定缺 bearerToken）时立即抛出异常。
     */
    public static ServerBotConfig read(Path configDirectory) throws IOException {
        Objects.requireNonNull(configDirectory, "configDirectory");
        Path file = configDirectory.resolve(FILE_NAME);
        if (!Files.exists(file)) return defaults();
        JsonElement parsed = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
        if (!parsed.isJsonObject()) {
            throw new IllegalArgumentException("服务端配置文件顶层必须是 JSON 对象：" + file);
        }
        JsonObject root = parsed.getAsJsonObject();
        if (!root.has(KEY) || root.get(KEY).isJsonNull()) return defaults();
        if (!root.get(KEY).isJsonObject()) {
            throw new IllegalArgumentException(KEY + " 配置段必须是 JSON 对象：" + file);
        }
        return fromJson(root.getAsJsonObject(KEY));
    }

    /**
     * 把 {@code serverBot} 段写回配置目录的 {@code maicraft-server.json}，
     * 保留文件中已有的 {@code characterAccounts} 等其他顶层字段。
     */
    public void save(Path configDirectory) throws IOException {
        Objects.requireNonNull(configDirectory, "configDirectory");
        Path file = configDirectory.resolve(FILE_NAME);
        JsonObject root = readExistingRoot(file);
        root.add(KEY, toJson());
        Files.createDirectories(file.getParent());
        String formatted = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root) + "\n";
        Files.writeString(file, formatted, StandardCharsets.UTF_8);
    }

    /** 序列化为配置文件里的 {@code serverBot} JSON 对象。 */
    public JsonObject toJson() {
        JsonObject json = new JsonObject();
        json.addProperty("enabled", enabled);
        json.addProperty("bindHost", bindHost);
        json.addProperty("port", socketNumber);
        json.addProperty("bearerToken", bearerToken);
        json.addProperty("characterName", characterName);
        if (characterUuid != null) {
            json.addProperty("characterUuid", characterUuid.toString());
        }
        json.addProperty("botViewDistance", botViewDistance);
        json.addProperty("defaultIdleTimeoutSeconds", defaultIdleTimeoutSeconds);
        json.add("guardrail", guardrail.toJson());
        return json;
    }

    /** 从 {@code serverBot} JSON 对象解析并校验配置。 */
    public static ServerBotConfig fromJson(JsonObject json) {
        Objects.requireNonNull(json, "json");
        boolean enabled = readBoolean(json, "enabled", false);
        String bindHost = readString(json, "bindHost", DEFAULT_BIND_HOST);
        int socketNumber = readInt(json, "port", DEFAULT_SOCKET_NUMBER);
        String bearerToken = readString(json, "bearerToken", "");
        String characterName = readCharacterName(json);
        UUID characterUuid = readCharacterUuid(json);
        int viewDistance = readInt(json, "botViewDistance", DEFAULT_BOT_VIEW_DISTANCE);
        int idleTimeout = readInt(json, "defaultIdleTimeoutSeconds", DEFAULT_IDLE_TIMEOUT_SECONDS);
        ServerBotGuardrail fallbackGuardrail = ServerBotGuardrail.defaultsWithIdleTimeout(idleTimeout);
        ServerBotGuardrail guardrail = json.has("guardrail") && !json.get("guardrail").isJsonNull()
                ? parseGuardrail(json.get("guardrail"), fallbackGuardrail)
                : fallbackGuardrail;
        return new ServerBotConfig(
                enabled,
                bindHost,
                socketNumber,
                bearerToken,
                characterName,
                characterUuid,
                viewDistance,
                idleTimeout,
                guardrail);
    }

    private static ServerBotGuardrail parseGuardrail(JsonElement element, ServerBotGuardrail fallback) {
        if (!element.isJsonObject()) throw new IllegalArgumentException("guardrail 必须是 JSON 对象");
        return ServerBotGuardrail.fromJson(element.getAsJsonObject(), fallback);
    }

    private static String readCharacterName(JsonObject json) {
        if (json.has("characterName")) return readString(json, "characterName", "");
        if (json.has("character") && json.get("character").isJsonObject()) {
            return readString(json.getAsJsonObject("character"), "name", "");
        }
        return "";
    }

    private static UUID readCharacterUuid(JsonObject json) {
        String raw = "";
        if (json.has("characterUuid")) {
            raw = readString(json, "characterUuid", "");
        } else if (json.has("character") && json.get("character").isJsonObject()) {
            raw = readString(json.getAsJsonObject("character"), "uuid", "");
        }
        if (raw.isEmpty()) return null;
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("characterUuid 不是合法的 UUID：" + raw, invalid);
        }
    }

    // 写回前读回已有顶层对象，避免冲掉同文件里的 characterAccounts 或服主保留的其他字段。
    private static JsonObject readExistingRoot(Path file) {
        if (!Files.exists(file)) return new JsonObject();
        try {
            JsonElement parsed = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
            if (parsed.isJsonObject()) return parsed.getAsJsonObject();
            LOG.warn("服务端配置顶层不是 JSON 对象，写回 serverBot 时将重新生成：{}", file);
        } catch (Exception exception) {
            LOG.warn("服务端配置已有内容读不出来，写回 serverBot 时将重新生成：{}", file, exception);
        }
        return new JsonObject();
    }

    private static boolean readBoolean(JsonObject json, String key, boolean fallback) {
        if (!json.has(key) || json.get(key).isJsonNull()) return fallback;
        JsonElement element = json.get(key);
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException(key + " 必须是布尔值");
        }
        return element.getAsBoolean();
    }

    private static String readString(JsonObject json, String key, String fallback) {
        if (!json.has(key) || json.get(key).isJsonNull()) return fallback;
        JsonElement element = json.get(key);
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException(key + " 必须是字符串");
        }
        return element.getAsString().trim();
    }

    private static int readInt(JsonObject json, String key, int fallback) {
        if (!json.has(key) || json.get(key).isJsonNull()) return fallback;
        JsonElement element = json.get(key);
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException(key + " 必须是整数");
        }
        double value = element.getAsDouble();
        if (value != Math.floor(value) || value > Integer.MAX_VALUE || value < Integer.MIN_VALUE) {
            throw new IllegalArgumentException(key + " 必须是有效整数");
        }
        return (int) value;
    }
}
