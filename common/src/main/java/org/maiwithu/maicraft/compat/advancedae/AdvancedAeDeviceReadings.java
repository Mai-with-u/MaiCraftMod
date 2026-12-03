// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.advancedae;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongSupplier;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.compat.ServerNetworkReadings;
import org.maiwithu.maicraft.game.serverlink.ServerReads;

/**
 * 客户端向服务端只读操作 {@code advanced_ae.device}（版本 1）询问单格反应仓权威读数的轻量缓存：
 * 问、收、保质期、失败重问与数据时刻说明交给 {@link ServerNetworkReadings}，问话按设备坐标区分，
 * 仅在服务端协商开放该操作时发起请求，在短保质期内复用，避免查看机器时每刻重复发包；
 * 服务端未装 MaiCraft 或策略关闭时静默返回空，平滑退回客户端直读与开窗缓存。
 */
final class AdvancedAeDeviceReadings {

    /** 服务端设备只读操作名。 */
    static final String DEVICE_OPERATION = "advanced_ae.device";
    /** 服务端设备只读操作版本号。 */
    static final int DEVICE_OPERATION_VERSION = 1;

    private final ServerNetworkReadings<BlockPos> server;

    AdvancedAeDeviceReadings(ServerReads serverReads) {
        this(serverReads, System::currentTimeMillis);
    }

    AdvancedAeDeviceReadings(ServerReads serverReads, LongSupplier clock) {
        this.server = new ServerNetworkReadings<>(DEVICE_OPERATION, Objects.requireNonNull(serverReads, "serverReads"),
                Objects.requireNonNull(clock, "clock"));
    }

    /** 服务端此刻是否协商开放了 advanced_ae.device 只读操作。 */
    boolean available() {
        return server.available();
    }

    /** 主动失效单格缓存，供清罐等状态变更后立即向服务端拉取最新权威读数。 */
    void invalidate(BlockPos at) {
        if (at != null) server.forget(at.immutable());
    }

    /**
     * 最近一次服务端权威回答与数据时刻说明：手里有回答就先交着，过期或没答上时异步重问。
     * reply 只给答上且说这格有设备的回答（found == true），没答上或读不到为空。
     */
    Latest latest(BlockPos at) {
        if (!available() || at == null) return new Latest(Optional.empty(), "");
        ServerNetworkReadings.Latest answer = server.latest(at.immutable(), requestOf(at));
        return new Latest(usable(answer.reply()), answer.staleness());
    }

    /**
     * 最近一次服务端回答与它的数据时刻说明。
     *
     * @param reply     答上且说这格有设备的回答；没答上、读不到或服务端说这格没有设备为空
     * @param staleness 这一答不是当拍的时候接在说明后面的那半句（几秒前的、正在重读、正在重问）；当拍的为空字符串
     */
    record Latest(Optional<JsonObject> reply, String staleness) {
    }

    /** 答上且说这格有设备的回答才算读数；没答上的回答里写的是原因，不冒充读数。 */
    private static Optional<JsonObject> usable(JsonObject reply) {
        if (reply == null || !reply.has("found") || !reply.get("found").getAsBoolean()) return Optional.empty();
        return Optional.of(reply);
    }

    static Optional<Boolean> readBoolean(JsonObject reply, String field) {
        JsonElement el = readingElement(reply, field);
        return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isBoolean()
                ? Optional.of(el.getAsBoolean()) : Optional.empty();
    }

    static Optional<Long> readLong(JsonObject reply, String field) {
        JsonElement el = readingElement(reply, field);
        return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber()
                ? Optional.of(el.getAsLong()) : Optional.empty();
    }

    static Optional<Double> readDouble(JsonObject reply, String field) {
        JsonElement el = readingElement(reply, field);
        return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber()
                ? Optional.of(el.getAsDouble()) : Optional.empty();
    }

    static Optional<String> readString(JsonObject reply, String field) {
        JsonElement el = readingElement(reply, field);
        return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()
                ? Optional.of(el.getAsString()) : Optional.empty();
    }

    static List<String> readStringList(JsonObject reply, String field) {
        JsonElement el = readingElement(reply, field);
        if (el == null || !el.isJsonArray()) return List.of();
        JsonArray array = el.getAsJsonArray();
        List<String> out = new ArrayList<>(array.size());
        for (JsonElement item : array) {
            if (item.isJsonPrimitive()) out.add(item.getAsString());
        }
        return List.copyOf(out);
    }

    static Set<String> readStringSet(JsonObject reply, String field) {
        return Set.copyOf(new LinkedHashSet<>(readStringList(reply, field)));
    }

    static List<String> readUpgrades(JsonObject reply) {
        if (reply == null || !reply.has("upgrades") || !reply.get("upgrades").isJsonArray()) return List.of();
        JsonArray array = reply.getAsJsonArray("upgrades");
        List<String> out = new ArrayList<>(array.size());
        for (JsonElement item : array) {
            if (item.isJsonPrimitive()) {
                String value = item.getAsString();
                out.add(value.isEmpty() ? "empty" : value);
            }
        }
        return List.copyOf(out);
    }

    static Optional<String> readSetting(JsonObject reply, String key) {
        if (reply == null || !reply.has("settings") || !reply.get("settings").isJsonObject()) {
            return Optional.empty();
        }
        JsonObject settings = reply.getAsJsonObject("settings");
        if (!settings.has(key) || !settings.get(key).isJsonPrimitive()) return Optional.empty();
        return Optional.of(settings.get(key).getAsString());
    }

    private static JsonElement readingElement(JsonObject reply, String field) {
        if (reply == null || !reply.has("readings") || !reply.get("readings").isJsonObject()) return null;
        JsonObject readings = reply.getAsJsonObject("readings");
        return readings.has(field) ? readings.get(field) : null;
    }

    /** 问服务端要这台设备读数的请求体：报坐标。 */
    private static JsonObject requestOf(BlockPos at) {
        JsonObject req = new JsonObject();
        req.addProperty("x", at.getX());
        req.addProperty("y", at.getY());
        req.addProperty("z", at.getZ());
        return req;
    }
}
