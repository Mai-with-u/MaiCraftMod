// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.extendedae;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.compat.ServerDeviceReply;
import org.maiwithu.maicraft.compat.ServerNetworkReadings;
import org.maiwithu.maicraft.game.serverlink.ServerReads;

/**
 * 客户端向服务端只读操作 {@code extendedae.device}（版本 1）询问单格设备权威读数的缓存封装，
 * 同时维护开窗读回的本地菜单缓存。问、收、保质期、失败重问与数据时刻说明交给 {@link ServerNetworkReadings}：
 * 问话按设备坐标区分，每台设备在短保质期内复用回答。服务端未开放只读操作时安静返回空，不阻塞离线与纯客户端模式。
 * 回答里各键的读法见 {@link ServerDeviceReply}，键名登记在 {@link ExtendedAeReplyFields}。
 */
public final class ExtendedAeDeviceReadings {

    public static final String DEVICE_OPERATION = "extendedae.device";
    public static final int DEVICE_OPERATION_VERSION = 1;

    private final ServerNetworkReadings<BlockPos> server;
    private final Map<BlockPos, ExtendedAeReads.CrystalAssemblerMenuView> crystalAssemblerCache = new LinkedHashMap<>();
    private final Map<BlockPos, ExtendedAeReads.CircuitCutterMenuView> circuitCutterCache = new LinkedHashMap<>();
    private final Map<BlockPos, ExtendedAeReads.ExInscriberMenuView> exInscriberCache = new LinkedHashMap<>();
    private final Map<BlockPos, ExtendedAeReads.PatternProviderMenuView> providerCache = new LinkedHashMap<>();
    private final Map<BlockPos, Integer> priorityCache = new LinkedHashMap<>();
    private final Map<BlockPos, ExtendedAeReads.CellTransferMenuView> transferCache = new LinkedHashMap<>();
    private final Map<BlockPos, ExtendedAeReads.CanerMenuView> canerCache = new LinkedHashMap<>();
    private final Map<BlockPos, ExtendedAeReads.WirelessHubMenuView> wirelessHubCache = new LinkedHashMap<>();

    public ExtendedAeDeviceReadings(ServerReads serverReads) {
        this(serverReads, System::currentTimeMillis);
    }

    ExtendedAeDeviceReadings(ServerReads serverReads, LongSupplier clock) {
        this.server = new ServerNetworkReadings<>(DEVICE_OPERATION, Objects.requireNonNull(serverReads, "serverReads"),
                Objects.requireNonNull(clock, "clock"));
    }

    /** 服务端此刻是否协商开放了 extendedae.device 只读操作。 */
    public boolean available() {
        return server.available();
    }

    /**
     * 最近一次服务端权威回答与数据时刻说明：手里有回答就先交着，过期或没答上时在服务端可用前提下异步重问。
     * reply 只给答上且说这格有设备的回答（found == true），没答上或读不到为空。
     */
    public Latest latest(BlockPos at) {
        if (!available() || at == null) return new Latest(Optional.empty(), "");
        ServerNetworkReadings.Latest answer = server.latest(at.immutable(), ServerDeviceReply.requestOf(at));
        return new Latest(ServerDeviceReply.usable(answer.reply()), answer.staleness());
    }

    /**
     * 最近一次服务端回答与它的数据时刻说明。
     *
     * @param reply     答上且说这格有设备的回答；没答上、读不到或服务端说这格没有设备为空
     * @param staleness 这一答不是当拍的时候接在说明后面的那半句（几秒前的、正在重读、正在重问）；当拍的为空字符串
     */
    public record Latest(Optional<JsonObject> reply, String staleness) {
    }

    public void putCrystalAssembler(BlockPos at, ExtendedAeReads.CrystalAssemblerMenuView view) {
        crystalAssemblerCache.put(at.immutable(), Objects.requireNonNull(view, "view"));
    }

    public Optional<ExtendedAeReads.CrystalAssemblerMenuView> crystalAssembler(BlockPos at) {
        return Optional.ofNullable(crystalAssemblerCache.get(at.immutable()));
    }

    public void putCircuitCutter(BlockPos at, ExtendedAeReads.CircuitCutterMenuView view) {
        circuitCutterCache.put(at.immutable(), Objects.requireNonNull(view, "view"));
    }

    public Optional<ExtendedAeReads.CircuitCutterMenuView> circuitCutter(BlockPos at) {
        return Optional.ofNullable(circuitCutterCache.get(at.immutable()));
    }

    public void putExInscriber(BlockPos at, ExtendedAeReads.ExInscriberMenuView view) {
        exInscriberCache.put(at.immutable(), Objects.requireNonNull(view, "view"));
    }

    public Optional<ExtendedAeReads.ExInscriberMenuView> exInscriber(BlockPos at) {
        return Optional.ofNullable(exInscriberCache.get(at.immutable()));
    }

    public void putProvider(BlockPos at, ExtendedAeReads.PatternProviderMenuView view) {
        providerCache.put(at.immutable(), Objects.requireNonNull(view, "view"));
    }

    public Optional<ExtendedAeReads.PatternProviderMenuView> provider(BlockPos at) {
        return Optional.ofNullable(providerCache.get(at.immutable()));
    }

    public void putPriority(BlockPos at, int priority) {
        priorityCache.put(at.immutable(), priority);
    }

    public Optional<Integer> priority(BlockPos at) {
        return Optional.ofNullable(priorityCache.get(at.immutable()));
    }

    public void putCellTransfer(BlockPos at, ExtendedAeReads.CellTransferMenuView view) {
        transferCache.put(at.immutable(), Objects.requireNonNull(view, "view"));
    }

    public Optional<ExtendedAeReads.CellTransferMenuView> cellTransfer(BlockPos at) {
        return Optional.ofNullable(transferCache.get(at.immutable()));
    }

    public void putCaner(BlockPos at, ExtendedAeReads.CanerMenuView view) {
        canerCache.put(at.immutable(), Objects.requireNonNull(view, "view"));
    }

    public Optional<ExtendedAeReads.CanerMenuView> caner(BlockPos at) {
        return Optional.ofNullable(canerCache.get(at.immutable()));
    }

    public void putWirelessHub(BlockPos at, ExtendedAeReads.WirelessHubMenuView view) {
        wirelessHubCache.put(at.immutable(), Objects.requireNonNull(view, "view"));
    }

    public Optional<ExtendedAeReads.WirelessHubMenuView> wirelessHub(BlockPos at) {
        return Optional.ofNullable(wirelessHubCache.get(at.immutable()));
    }

    /** 将服务端回复里的 readings、settings 与 upgrades 合并进机器读数表。 */
    public static void mergeServerReply(Map<String, Object> target, JsonObject reply) {
        if (reply == null) return;
        if (reply.has("readings") && reply.get("readings").isJsonObject()) {
            JsonObject readings = reply.getAsJsonObject("readings");
            for (Map.Entry<String, JsonElement> entry : readings.entrySet()) {
                Object converted = fromJson(entry.getValue());
                if (converted != null) target.put(entry.getKey(), converted);
            }
        }
        if (reply.has("settings") && reply.get("settings").isJsonObject()) {
            JsonObject settings = reply.getAsJsonObject("settings");
            for (Map.Entry<String, JsonElement> entry : settings.entrySet()) {
                if (entry.getValue().isJsonPrimitive()) {
                    target.putIfAbsent(entry.getKey(), entry.getValue().getAsString());
                }
            }
        }
        if (reply.has("upgrades") && reply.get("upgrades").isJsonArray()) {
            JsonArray arr = reply.getAsJsonArray("upgrades");
            for (int i = 0; i < arr.size(); i++) {
                String card = arr.get(i).isJsonPrimitive() ? arr.get(i).getAsString() : "";
                target.put("upgrade." + i, card.isEmpty() ? "empty" : card);
            }
        }
    }

    private static Object fromJson(JsonElement el) {
        if (el == null || el.isJsonNull()) return null;
        if (el.isJsonPrimitive()) {
            var p = el.getAsJsonPrimitive();
            if (p.isBoolean()) return p.getAsBoolean();
            if (p.isNumber()) {
                String raw = p.getAsString();
                if (raw.contains(".") || raw.contains("e") || raw.contains("E")) return p.getAsDouble();
                return p.getAsLong();
            }
            return p.getAsString();
        }
        if (el.isJsonArray()) {
            List<Object> list = new ArrayList<>();
            for (JsonElement child : el.getAsJsonArray()) list.add(fromJson(child));
            return list;
        }
        if (el.isJsonObject()) {
            Map<String, Object> map = new LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> entry : el.getAsJsonObject().entrySet()) {
                map.put(entry.getKey(), fromJson(entry.getValue()));
            }
            return map;
        }
        return null;
    }

}
