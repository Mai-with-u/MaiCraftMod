// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.enderio;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.LongSupplier;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.compat.ServerDeviceReply;
import org.maiwithu.maicraft.compat.ServerNetworkReadings;
import org.maiwithu.maicraft.game.serverlink.ServerReads;

/**
 * 客户端向服务端只读操作 {@code enderio.machine}（版本 1）询问一台合金炉权威读数的缓存封装。
 * 问、收、保质期、失败重问与数据时刻说明交给 {@link ServerNetworkReadings}：问话按坐标区分，
 * 一台炉在短保质期内复用回答。服务端未开放只读操作时安静返回空，不阻塞离线与纯客户端模式。
 * 回答里各键的读法见 {@link ServerDeviceReply}，键名登记在 {@link EnderIOReplyFields}。
 */
public final class EnderIODeviceReadings {

    /** 单格合金炉权威只读操作名：与服务端登记的操作名一致。 */
    public static final String OPERATION = "enderio.machine";
    /** 单格合金炉只读操作的版本号。 */
    public static final int VERSION = 1;

    private final ServerNetworkReadings<BlockPos> server;

    public EnderIODeviceReadings(ServerReads serverReads) {
        this(serverReads, System::currentTimeMillis);
    }

    EnderIODeviceReadings(ServerReads serverReads, LongSupplier clock) {
        this.server = new ServerNetworkReadings<>(OPERATION, serverReads, clock);
    }

    /** 服务端此刻答不答 enderio.machine：握手协商到了、所有者没在策略里关掉。 */
    public boolean available() {
        return server.available();
    }

    /**
     * 最近一次服务端权威回答与数据时刻说明：手里有回答就先交着，过期或没答上时在服务端可用前提下异步重问。
     * reply 只给答上且说这格有合金炉的回答（found == true），没答上或读不到为空。
     */
    public Latest latest(BlockPos at) {
        if (!available() || at == null) return new Latest(Optional.empty(), "");
        ServerNetworkReadings.Latest answer = server.latest(at.immutable(), ServerDeviceReply.requestOf(at));
        return new Latest(ServerDeviceReply.usable(answer.reply()), answer.staleness());
    }

    /**
     * 最近一次服务端回答与它的数据时刻说明。
     *
     * @param reply     答上且说这格有合金炉的回答；没答上、读不到或服务端说这格不是合金炉为空
     * @param staleness 这一答不是当拍的时候接在说明后面的那半句；当拍的为空字符串
     */
    public record Latest(Optional<JsonObject> reply, String staleness) {
    }

    /** 把服务端回答 readings 里的键折进机器读数表：按登记字段的形状翻值，别的不认识的跳过。 */
    static void mergeReadings(JsonObject reply, Map<String, Object> target) {
        if (reply == null || !reply.has("readings") || !reply.get("readings").isJsonObject()) return;
        JsonObject readings = reply.getAsJsonObject("readings");
        for (Map.Entry<String, JsonElement> entry : readings.entrySet()) {
            Object converted = fromJson(entry.getValue());
            if (converted != null) target.put(entry.getKey(), converted);
        }
    }

    /** 服务端回答 readings 里的输出格列表翻成看得见的东西：空格不列。 */
    static List<MachineShown> outputsOf(JsonObject reply) {
        List<MachineShown> out = new ArrayList<>();
        for (String entry : ServerDeviceReply.textListOrEmpty(reply, EnderIOReplyFields.SLOTS_OUTPUT)) {
            parseShown(entry).ifPresent(out::add);
        }
        return List.copyOf(out);
    }

    /** "物品 ×数量"写成一样画出来的东西；形状不对的跳过。 */
    static Optional<MachineShown> parseShown(String entry) {
        int split = entry.lastIndexOf(" ×");
        if (split <= 0) return Optional.empty();
        try {
            return Optional.of(new MachineShown(entry.substring(0, split),
                    Integer.parseInt(entry.substring(split + 2))));
        } catch (NumberFormatException notCount) {
            return Optional.empty();
        }
    }

    /** 画出来的一样东西：什么、几件（避开与 spi 的 Shown 重名，翻译处转过去）。 */
    record MachineShown(String itemId, int count) {
    }

    // 回答里的 JSON 值翻成读数表收的形状：布尔、整数、小数、字符串与列表。
    private static Object fromJson(JsonElement element) {
        if (element == null || element.isJsonNull()) return null;
        if (element.isJsonPrimitive()) {
            var primitive = element.getAsJsonPrimitive();
            if (primitive.isBoolean()) return primitive.getAsBoolean();
            if (primitive.isNumber()) {
                String raw = primitive.getAsString();
                return raw.contains(".") || raw.contains("e") || raw.contains("E")
                        ? (Object) primitive.getAsDouble() : (Object) primitive.getAsLong();
            }
            return primitive.getAsString();
        }
        if (element.isJsonArray()) {
            List<Object> list = new ArrayList<>();
            for (JsonElement child : element.getAsJsonArray()) list.add(fromJson(child));
            return list;
        }
        if (element.isJsonObject()) {
            Map<String, Object> map = new LinkedHashMap<>();
            element.getAsJsonObject().entrySet().forEach(e -> map.put(e.getKey(), fromJson(e.getValue())));
            return map;
        }
        return null;
    }
}
