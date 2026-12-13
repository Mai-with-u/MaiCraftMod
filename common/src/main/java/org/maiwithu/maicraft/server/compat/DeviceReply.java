// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.compat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import org.maiwithu.maicraft.network.ServerOperationException;

/**
 * 按格回答一台设备权威读数的只读操作骨架：先核问话的格在角色同维已加载且不超过 128 格，
 * 要面名的先解析面名，再经模组给的读取实现读出一份 {@link DeviceSnapshot}，答成
 * {@code found/kind/block_id/side/part_id/settings/upgrades/readings} 形状的 JSON；
 * 不是设备或读取实现交不出就答 {@code found=false}。回答 JSON 的写法全仓只有这一份，
 * ae2、extendedae、advanced_ae 三个设备读数操作共用：各模组登记自己的操作名、版本、
 * 读取实现与要不要面名，只有这格设备特有的读数由读取实现给出。
 */
public final class DeviceReply {

    private final ServerCompatModule module;
    private final String readDescription;
    private final boolean asksSide;
    private final Reader reader;

    /**
     * 服务端读取单格设备（或线缆部件某一面）权威状态的接口；直接调模组公开接口的实现
     * 在 NeoForge 模块。不要面名的模组，side 恒为 null，实现照整格设备读。
     */
    public interface Reader {

        /** 没接读取实现时的空实现：任何格子都返回空。 */
        Reader NONE = (level, at, side) -> Optional.empty();

        /**
         * 读取指定已加载格的设备或某面部件的权威快照；非本模组设备或指定面无部件时返回空。
         *
         * @param level 服务端世界
         * @param at    目标坐标
         * @param side  可选面方向；只给登记了要面名的模组，非空时优先读线缆宿主该面上的部件
         */
        Optional<DeviceSnapshot> read(ServerLevel level, BlockPos at, Direction side);
    }

    /**
     * 一台设备或一面线缆部件的权威只读快照。不要面名的模组用五个参数的构造，side 与 partId 记空串，
     * 回答里也不写这两键。
     *
     * @param kind     设备分类标识（如 cable_part、crystal_assembler、reaction_chamber）
     * @param blockId  方块注册 ID
     * @param side     查询的是线缆某面部件时为小写面名，否则为空串
     * @param partId   线缆部件注册 ID，否则为空串
     * @param settings 由配置项导出的权威设置键值
     * @param upgrades 已安装的升级卡物品注册 ID 列表（空槽为空串）
     * @param readings 该设备或部件特有的权威标量、列表或嵌套映射字段
     */
    public record DeviceSnapshot(String kind, String blockId, String side, String partId,
                                 Map<String, String> settings, List<String> upgrades,
                                 Map<String, Object> readings) {
        public DeviceSnapshot {
            kind = Objects.requireNonNull(kind, "kind");
            blockId = Objects.requireNonNull(blockId, "blockId");
            side = side == null ? "" : side;
            partId = partId == null ? "" : partId;
            settings = Map.copyOf(new LinkedHashMap<>(Objects.requireNonNull(settings, "settings")));
            upgrades = List.copyOf(Objects.requireNonNull(upgrades, "upgrades"));
            readings = Map.copyOf(new LinkedHashMap<>(Objects.requireNonNull(readings, "readings")));
        }

        /** 不要面名的整格设备用这个构造：回答里不带 side 与 part_id。 */
        public DeviceSnapshot(String kind, String blockId, Map<String, String> settings,
                              List<String> upgrades, Map<String, Object> readings) {
            this(kind, blockId, "", "", settings, upgrades, readings);
        }
    }

    public DeviceReply(ServerCompatModule module, String readDescription, boolean asksSide, Reader reader) {
        this.module = Objects.requireNonNull(module, "module");
        this.readDescription = Objects.requireNonNull(readDescription, "readDescription");
        this.asksSide = asksSide;
        this.reader = Objects.requireNonNull(reader, "reader");
    }

    /**
     * 向服务端联动登记表注册一个设备读数只读操作：操作名、版本、要不要面名、读动作的名字
     * 与读取实现一次给全，之后客户端问这个操作名就走同一份问答骨架。
     */
    public static void register(ServerCompatModule module, ServerCompatRegistry registry, String operation,
            int version, boolean asksSide, String readDescription, Reader reader) {
        Objects.requireNonNull(registry, "registry");
        DeviceReply reply = new DeviceReply(module, readDescription, asksSide, reader);
        registry.readOperation(module, operation, version, reply::answer);
    }

    /**
     * 回答一次设备读数查询：先核坐标在角色同维已加载 128 格内，登记了要面名的解析可选面名，
     * 再经模组的读取实现读快照；读取实现交不出按未找到回答。
     */
    public JsonObject answer(ServerPlayer player, JsonObject request) {
        AskedCell cell = AskedCell.nearPlayer(player, request);
        Direction side = asksSide ? parseSide(request) : null;
        Optional<DeviceSnapshot> snapshot = module.call(readDescription,
                () -> reader.read(cell.level(), cell.at(), side));
        return snapshot.map(DeviceReply::toJson).orElseGet(DeviceReply::notFound);
    }

    /** 构造"该格不是本模组的设备"的标准回答。 */
    public static JsonObject notFound() {
        JsonObject out = new JsonObject();
        out.addProperty("found", false);
        return out;
    }

    /** 把设备快照写成回答 JSON：统一元信息在顶层，设备特有的读数写进 readings。 */
    public static JsonObject toJson(DeviceSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        JsonObject out = new JsonObject();
        out.addProperty("found", true);
        out.addProperty("kind", snapshot.kind());
        out.addProperty("block_id", snapshot.blockId());
        if (!snapshot.side().isEmpty()) {
            out.addProperty("side", snapshot.side());
        }
        if (!snapshot.partId().isEmpty()) {
            out.addProperty("part_id", snapshot.partId());
        }
        JsonObject settings = new JsonObject();
        snapshot.settings().forEach(settings::addProperty);
        out.add("settings", settings);
        JsonArray upgrades = new JsonArray();
        for (String upgrade : snapshot.upgrades()) {
            upgrades.add(upgrade);
        }
        out.add("upgrades", upgrades);
        JsonObject readings = new JsonObject();
        snapshot.readings().forEach((key, value) -> readings.add(key, toElement(value)));
        out.add("readings", readings);
        return out;
    }

    /** 从请求体解析可选面方向；缺省返回 null，给了非法方向按 bad_request 拒绝。 */
    public static Direction parseSide(JsonObject request) {
        if (!request.has("side") || request.get("side").isJsonNull()) return null;
        if (!request.get("side").isJsonPrimitive()) {
            throw ServerOperationException.notApplied("bad_request", "side 必须是方向字符串");
        }
        String raw = request.get("side").getAsString().trim().toLowerCase(Locale.ROOT);
        if (raw.isEmpty()) return null;
        Direction side = Direction.byName(raw);
        if (side == null) {
            throw ServerOperationException.notApplied("bad_request", "不认识的方向 side：" + raw);
        }
        return side;
    }

    /**
     * 离线复用与 {@link AskedCell#nearPlayer} 相同的同维已加载 128 格约束：坐标齐不齐、
     * 那一格加载了没有、离角色多远都按同一套规矩核，测试拿它覆盖边界。
     */
    public static BlockPos validateNearCell(BlockPos playerAt, boolean sameDimension, boolean loaded,
            JsonObject request) {
        BlockPos at = new BlockPos(readInt(request, "x"), readInt(request, "y"), readInt(request, "z"));
        if (!sameDimension || !loaded) {
            throw ServerOperationException.notApplied("not_loaded", "那一格没加载或不在角色当前维度");
        }
        if (playerAt.distSqr(at) > (double) AskedCell.MAX_DISTANCE * AskedCell.MAX_DISTANCE) {
            throw ServerOperationException.notApplied("too_far", "那一格离角色太远，只答附近的设备");
        }
        return at;
    }

    private static int readInt(JsonObject request, String key) {
        if (request == null || !request.has(key) || !request.get(key).isJsonPrimitive()) {
            throw ServerOperationException.notApplied("bad_request", "请求缺坐标 " + key);
        }
        return request.get(key).getAsInt();
    }

    // readings 里的值按它实际是什么写：布尔、数、字符串照写，列表与嵌套映射递归，别的不认识的翻成字符串如实带上。
    private static JsonElement toElement(Object value) {
        if (value instanceof Boolean flag) return new JsonPrimitive(flag);
        if (value instanceof Number number) return new JsonPrimitive(number);
        if (value instanceof String text) return new JsonPrimitive(text);
        if (value instanceof List<?> list) {
            JsonArray array = new JsonArray();
            for (Object item : list) {
                array.add(toElement(item));
            }
            return array;
        }
        if (value instanceof Map<?, ?> map) {
            JsonObject obj = new JsonObject();
            map.forEach((k, v) -> obj.add(String.valueOf(k), toElement(v)));
            return obj;
        }
        return new JsonPrimitive(String.valueOf(value));
    }
}
