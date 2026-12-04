// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/**
 * 读一份服务端设备回答（found/readings/settings/upgrades 形状）的一份值类型：
 * found 判认、按键取标量与列表的带类型读法、升级卡与设置的读法、问读数的请求体拼装都在这一处，
 * 供各模组的服务端设备读数缓存共用。要读哪个键由各模组的回答字段登记给
 * {@link ServerReplyField}：键名与取值类型两端引用同一条，不各自写字符串。
 * 键缺失、类型不符、列表含非字符串项时如实交空或跳过，不硬转出错的值。
 */
public final class ServerDeviceReply {

    private ServerDeviceReply() {
    }

    /** 答上且说这格有设备的回答才算读数；没答上的回答里写的是原因，不冒充读数。 */
    public static Optional<JsonObject> usable(JsonObject reply) {
        if (reply == null || !reply.has("found") || !reply.get("found").getAsBoolean()) return Optional.empty();
        return Optional.of(reply);
    }

    /** 按登记读布尔字段：键缺失、类型不符都交空。 */
    public static Optional<Boolean> flag(JsonObject reply, ServerReplyField field) {
        JsonElement element = readingElement(reply, field);
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isBoolean()
                ? Optional.of(element.getAsBoolean()) : Optional.empty();
    }

    /** 按登记读整数字段：键缺失、类型不符都交空。 */
    public static Optional<Long> integer(JsonObject reply, ServerReplyField field) {
        JsonElement element = readingElement(reply, field);
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber()
                ? Optional.of(element.getAsLong()) : Optional.empty();
    }

    /** 按登记读小数字段：键缺失、类型不符都交空。 */
    public static Optional<Double> decimal(JsonObject reply, ServerReplyField field) {
        JsonElement element = readingElement(reply, field);
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber()
                ? Optional.of(element.getAsDouble()) : Optional.empty();
    }

    /** 按登记读字符串字段：键缺失、类型不符都交空。 */
    public static Optional<String> text(JsonObject reply, ServerReplyField field) {
        JsonElement element = readingElement(reply, field);
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()
                ? Optional.of(element.getAsString()) : Optional.empty();
    }

    /** 按登记读字符串数组：键缺失或不是数组交空，非字符串项跳过。 */
    public static Optional<List<String>> textList(JsonObject reply, ServerReplyField field) {
        JsonElement element = readingElement(reply, field);
        if (element == null || !element.isJsonArray()) return Optional.empty();
        return Optional.of(copyStrings(element.getAsJsonArray()));
    }

    /** 按登记读字符串数组：键缺失或不是数组交空列表，非字符串项跳过。 */
    public static List<String> textListOrEmpty(JsonObject reply, ServerReplyField field) {
        return textList(reply, field).orElse(List.of());
    }

    /** 按登记读字符串数组并去重：键缺失或不是数组交空集合，非字符串项跳过。 */
    public static Set<String> textSet(JsonObject reply, ServerReplyField field) {
        return Set.copyOf(new LinkedHashSet<>(textListOrEmpty(reply, field)));
    }

    /** 读升级卡列表：数组缺失交空列表，空槽记 empty，让读数里看得见这个槽。 */
    public static List<String> upgrades(JsonObject reply) {
        if (reply == null || !reply.has("upgrades") || !reply.get("upgrades").isJsonArray()) return List.of();
        List<String> out = new ArrayList<>();
        for (JsonElement element : reply.getAsJsonArray("upgrades")) {
            String value = element.isJsonPrimitive() ? element.getAsString() : "";
            out.add(value.isEmpty() ? "empty" : value);
        }
        return List.copyOf(out);
    }

    /** 读设置键值对里的一个字符串设置：设置对象缺失、键缺失或非字符串都交空。 */
    public static Optional<String> setting(JsonObject reply, String key) {
        if (reply == null || !reply.has("settings") || !reply.get("settings").isJsonObject()) {
            return Optional.empty();
        }
        JsonObject settings = reply.getAsJsonObject("settings");
        if (!settings.has(key) || !settings.get(key).isJsonPrimitive()) return Optional.empty();
        return Optional.of(settings.get(key).getAsString());
    }

    /** 问服务端要一台整格设备读数的请求体：报坐标。 */
    public static JsonObject requestOf(BlockPos at) {
        JsonObject req = new JsonObject();
        req.addProperty("x", at.getX());
        req.addProperty("y", at.getY());
        req.addProperty("z", at.getZ());
        return req;
    }

    /** 问服务端要一格设备读数的请求体：报坐标，线缆部件再报装在哪一面。 */
    public static JsonObject requestOf(BlockPos at, Direction side) {
        JsonObject req = requestOf(at);
        if (side != null) {
            req.addProperty("side", side.getSerializedName());
        }
        return req;
    }

    // 取 readings 子对象里登记的那个键；回答没答上、没有 readings 或键缺失时都交 null，由读法交空。
    private static JsonElement readingElement(JsonObject reply, ServerReplyField field) {
        if (reply == null || !reply.has("readings") || !reply.get("readings").isJsonObject()) return null;
        JsonObject readings = reply.getAsJsonObject("readings");
        return readings.has(field.name()) ? readings.get(field.name()) : null;
    }

    // 数组里的字符串按顺序收下，非字符串项跳过不硬转。
    private static List<String> copyStrings(JsonArray array) {
        List<String> out = new ArrayList<>(array.size());
        for (JsonElement item : array) {
            if (item.isJsonPrimitive()) out.add(item.getAsString());
        }
        return List.copyOf(out);
    }
}
