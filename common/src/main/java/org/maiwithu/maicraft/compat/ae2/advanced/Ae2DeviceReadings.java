// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.ae2.advanced;

import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

import org.maiwithu.maicraft.compat.ServerNetworkReadings;
import org.maiwithu.maicraft.game.serverlink.ServerReads;

/**
 * 客户端向服务端只读操作 {@code ae2.device}（版本 1）询问单格设备或部件权威读数的缓存封装：
 * <ul>
 * <li>请求 JSON：{@code { "x": int, "y": int, "z": int, "side": "north|south|east|west|up|down"(可选) }}</li>
 * <li>响应 JSON：{@code { "found": boolean, "kind": string, "block_id": string, "side": string,
 * "part_id": string, "settings": { key: value }, "upgrades": [ itemId... ], "readings": { ... } }}</li>
 * </ul>
 * 问、收、保质期、失败重问与数据时刻说明交给 {@link ServerNetworkReadings}：问话按坐标加朝向区分，
 * 每台设备在短保质期内复用回答，过期或没答上时再问，避免查看同一台机器时每刻重复发包。
 * 服务端未装 MaiCraft 或策略关闭时安静返回空，让客户端平滑降级。
 */
public final class Ae2DeviceReadings {

    /** 服务端只读设备操作名：与服务端登记的 ae2.device 保持一致。 */
    public static final String DEVICE_OPERATION = "ae2.device";
    /** 服务端只读设备操作版本号。 */
    public static final int DEVICE_OPERATION_VERSION = 1;

    /** 读取键：同一格不同面的部件读数不同，按坐标加朝向区分。 */
    private record Key(BlockPos at, Direction side) {
    }

    private final ServerNetworkReadings<Key> server;

    public Ae2DeviceReadings(ServerReads serverReads) {
        this(serverReads, System::currentTimeMillis);
    }

    Ae2DeviceReadings(ServerReads serverReads, LongSupplier clock) {
        this.server = new ServerNetworkReadings<>(DEVICE_OPERATION, Objects.requireNonNull(serverReads, "serverReads"),
                Objects.requireNonNull(clock, "clock"));
    }

    /** 服务端此刻是否协商开放了 ae2.device 只读操作。 */
    public boolean available() {
        return server.available();
    }

    /**
     * 最近一次服务端设备回答与数据时刻说明：手里有回答就先交着，过期或没答上时在服务端可用前提下异步重问。
     * reply 只给答上且说这格有设备的回答（found == true），没答上或读不到为空。
     */
    public Latest latest(BlockPos at, Direction side) {
        if (!available() || at == null) return new Latest(Optional.empty(), "");
        ServerNetworkReadings.Latest answer = server.latest(new Key(at.immutable(), side), requestOf(at, side));
        return new Latest(usable(answer.reply()), answer.staleness());
    }

    /**
     * 最近一次服务端回答与它的数据时刻说明。
     *
     * @param reply     答上且说这格有设备的回答；没答上、读不到或服务端说这格没有设备为空
     * @param staleness 这一答不是当拍的时候接在说明后面的那半句（几秒前的、正在重读、正在重问）；当拍的为空字符串
     */
    public record Latest(Optional<JsonObject> reply, String staleness) {
    }

    /** 答上且说这格有设备的回答才算读数；没答上的回答里写的是原因，不冒充读数。 */
    private static Optional<JsonObject> usable(JsonObject reply) {
        if (reply == null || !reply.has("found") || !reply.get("found").getAsBoolean()) return Optional.empty();
        return Optional.of(reply);
    }

    /** 从服务端设备回答的 readings 子对象读取布尔字段。 */
    public static Optional<Boolean> readBoolean(JsonObject reply, String field) {
        JsonElement element = readingElement(reply, field);
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isBoolean()
                ? Optional.of(element.getAsBoolean()) : Optional.empty();
    }

    /** 从服务端设备回答的 readings 子对象读取长整型字段。 */
    public static Optional<Long> readLong(JsonObject reply, String field) {
        JsonElement element = readingElement(reply, field);
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber()
                ? Optional.of(element.getAsLong()) : Optional.empty();
    }

    /** 从服务端设备回答的 readings 子对象读取浮点字段。 */
    public static Optional<Double> readDouble(JsonObject reply, String field) {
        JsonElement element = readingElement(reply, field);
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber()
                ? Optional.of(element.getAsDouble()) : Optional.empty();
    }

    /** 从服务端设备回答的 readings 子对象读取字符串字段。 */
    public static Optional<String> readString(JsonObject reply, String field) {
        JsonElement element = readingElement(reply, field);
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()
                ? Optional.of(element.getAsString()) : Optional.empty();
    }

    private static JsonElement readingElement(JsonObject reply, String field) {
        if (reply == null || !reply.has("readings") || !reply.get("readings").isJsonObject()) return null;
        JsonObject readings = reply.getAsJsonObject("readings");
        return readings.has(field) ? readings.get(field) : null;
    }

    /** 问服务端要这台设备读数的请求体：报坐标，部件再报装在哪一面。 */
    private static JsonObject requestOf(BlockPos at, Direction side) {
        JsonObject req = new JsonObject();
        req.addProperty("x", at.getX());
        req.addProperty("y", at.getY());
        req.addProperty("z", at.getZ());
        if (side != null) {
            req.addProperty("side", side.getSerializedName());
        }
        return req;
    }
}
