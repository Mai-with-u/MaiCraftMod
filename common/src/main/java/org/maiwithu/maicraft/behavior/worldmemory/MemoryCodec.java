// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.worldmemory;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.maiwithu.maicraft.behavior.travel.spi.PortalFace;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/**
 * 记忆的编解码：整册记忆与一段 JSON 文本互转，存进文档库的就是这段文本。
 *
 * <p>字段名和结构只属于这里：读不回来就当作记忆坏了报出来，不猜、不悄悄丢掉。
 * 内容列表用"有没有这个字段"区分"没确认过"和"确认过是空的"，两者编码后仍能区分开。
 */
final class MemoryCodec {

    private static final int FORMAT_VERSION = 1;
    private static final String FORMAT = "format";
    private static final String RECORDS = "records";
    private static final String PLACES = "places";
    private static final String BASES = "bases";
    private static final String REGIONS = "regions";
    private static final String STATIONS = "stations";
    private static final String PORTALS = "portals";
    private static final String VIA = "via";
    private static final String INPUT = "input";
    private static final String OUTPUT = "output";
    private static final String EXCLUDE = "exclude";
    private static final String RADIUS = "radius";
    private static final String KIND = "kind";
    private static final String X = "x";
    private static final String Y = "y";
    private static final String Z = "z";
    private static final String DIMENSION = "dimension";
    private static final String BLOCK_TYPE = "block";
    private static final String CONTENTS = "contents";
    private static final String ORIGIN = "origin";
    private static final String RECORDED_AT = "at";

    /** 把整册记忆编成存盘文本。 */
    String encode(MemoryBook book) {
        JsonObject root = new JsonObject();
        root.addProperty(FORMAT, FORMAT_VERSION);
        JsonArray recordArray = new JsonArray();
        for (MemoryRecord record : book.records()) {
            recordArray.add(toJson(record));
        }
        root.add(RECORDS, recordArray);
        JsonObject placeObject = new JsonObject();
        for (Map.Entry<String, WorldPosition> entry : book.places().entrySet()) {
            placeObject.add(entry.getKey(), toJson(entry.getValue()));
        }
        root.add(PLACES, placeObject);
        JsonObject regionObject = new JsonObject();
        for (RememberedRegion region : book.regions().values()) {
            JsonObject json = toJson(region.center());
            json.addProperty(RADIUS, region.radiusBlocks());
            regionObject.add(region.name(), json);
        }
        JsonObject bases = new JsonObject();
        for (RememberedBase base : book.bases().values()) {
            JsonObject json = toJson(base.center());
            json.addProperty(RADIUS, base.radius());
            json.addProperty("status", base.status().name());
            bases.add(base.name(), json);
        }
        root.add(BASES, bases);
        root.add(REGIONS, regionObject);
        JsonObject stationObject = new JsonObject();
        for (RememberedStation station : book.stations().values()) {
            stationObject.add(station.name(), toJson(station));
        }
        root.add(STATIONS, stationObject);
        JsonArray portals = new JsonArray();
        for (var portal : book.portals()) portals.add(toJson(portal));
        root.add(PORTALS, portals);
        return root.toString();
    }

    /** 从存盘文本读回整册记忆；还没有存过（文本为空）时给一册空记忆。 */
    MemoryBook decode(String json) {
        if (json == null || json.isBlank()) return MemoryBook.empty();
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        if (root.get(FORMAT).getAsInt() != FORMAT_VERSION) {
            throw new MemoryFormatException("记忆文档的格式版本不认识，拒绝当作自己的记忆读");
        }
        List<MemoryRecord> records = new ArrayList<>();
        for (var element : root.getAsJsonArray(RECORDS)) {
            records.add(toRecord(element.getAsJsonObject()));
        }
        Map<String, WorldPosition> places = new LinkedHashMap<>();
        for (var entry : root.getAsJsonObject(PLACES).entrySet()) {
            places.put(entry.getKey(), toPosition(entry.getValue().getAsJsonObject()));
        }
        // 早先存下的记忆文档没有区域一段：当没有记住过任何区域读，不当作坏文档。
        Map<String, RememberedRegion> regions = new LinkedHashMap<>();
        if (root.has(REGIONS)) {
            for (var entry : root.getAsJsonObject(REGIONS).entrySet()) {
                JsonObject regionJson = entry.getValue().getAsJsonObject();
                regions.put(entry.getKey(), new RememberedRegion(entry.getKey(), toPosition(regionJson),
                        regionJson.get(RADIUS).getAsInt()));
            }
        }
        // 早先存下的记忆文档没有箱式加工站一段：向后兼容为空集合，不当作坏文档。
        Map<String, RememberedStation> stations = new LinkedHashMap<>();
        if (root.has(STATIONS)) {
            for (var entry : root.getAsJsonObject(STATIONS).entrySet()) {
                stations.put(entry.getKey(), toStation(entry.getKey(), entry.getValue().getAsJsonObject()));
            }
        }
        // 没有门面记录的存档仍沿用原来的地点和设施。
        List<RememberedPortal> portals = new ArrayList<>();
        if (root.has(PORTALS)) {
            for (var entry : root.getAsJsonArray(PORTALS)) portals.add(toPortal(entry.getAsJsonObject()));
        }
        // 未登记基地的世界不从床或坐标猜测住址。
        Map<String, RememberedBase> bases = new LinkedHashMap<>();
        if (root.has(BASES)) {
            root.getAsJsonObject(BASES).entrySet().forEach(entry -> {
                JsonObject value = entry.getValue().getAsJsonObject();
                bases.put(entry.getKey(), new RememberedBase(entry.getKey(), toPosition(value),
                        value.get(RADIUS).getAsInt(), RememberedBase.Status.valueOf(value.get("status").getAsString())));
            });
        }
        return new MemoryBook(records, places, regions, stations, portals, bases);
    }

    // 门底、方向与出口要保留小数，按整格存会把半格内的改道认成没变化。
    private static JsonObject toJson(RememberedPortal portal) {
        PortalFace face = portal.face();
        AABB box = face.bounds();
        JsonObject json = new JsonObject();
        json.addProperty(DIMENSION, portal.dimension());
        json.addProperty("uuid", face.id().toString());
        json.add("min", vector(new Vec3(box.minX, box.minY, box.minZ)));
        json.add("max", vector(new Vec3(box.maxX, box.maxY, box.maxZ)));
        json.add("entrance", vector(face.entrance()));
        json.add("normal", vector(face.normal()));
        json.addProperty("destination", face.dimension());
        json.add("exit", vector(face.exit()));
        json.add("outward", vector(face.outward()));
        json.addProperty("scale", face.scale());
        json.addProperty("walkable", face.walkable());
        json.addProperty(RECORDED_AT, portal.recordedAt().toString());
        return json;
    }

    private static RememberedPortal toPortal(JsonObject json) {
        try {
            PortalFace face = new PortalFace(UUID.fromString(json.get("uuid").getAsString()),
                    new AABB(vector(json, "min"), vector(json, "max")), vector(json, "entrance"),
                    vector(json, "normal"), json.get("destination").getAsString(), vector(json, "exit"),
                    vector(json, "outward"), json.get("scale").getAsDouble(), json.get("walkable").getAsBoolean());
            return new RememberedPortal(json.get(DIMENSION).getAsString(), face,
                    Instant.parse(json.get(RECORDED_AT).getAsString()));
        } catch (IllegalArgumentException | DateTimeParseException | NullPointerException | IndexOutOfBoundsException failure) {
            throw new MemoryFormatException("记忆文档里有一条读不回来的传送门记录", failure);
        }
    }

    private static JsonArray vector(Vec3 v) {
        JsonArray values = new JsonArray();
        values.add(v.x);
        values.add(v.y);
        values.add(v.z);
        return values;
    }

    private static Vec3 vector(JsonObject json, String name) {
        JsonArray v = json.getAsJsonArray(name);
        return new Vec3(v.get(0).getAsDouble(), v.get(1).getAsDouble(), v.get(2).getAsDouble());
    }

    private static JsonObject toJson(RememberedStation station) {
        JsonObject json = new JsonObject();
        json.addProperty(VIA, station.via());
        json.add(INPUT, toJson(station.input()));
        json.add(OUTPUT, toJson(station.output()));
        JsonArray excluded = new JsonArray();
        for (String item : station.exclude()) excluded.add(item);
        json.add(EXCLUDE, excluded);
        return json;
    }

    private static RememberedStation toStation(String name, JsonObject json) {
        try {
            List<String> excluded = json.has(EXCLUDE) ? readContents(json.getAsJsonArray(EXCLUDE)) : List.of();
            return new RememberedStation(name, json.get(VIA).getAsString(),
                    toPosition(json.getAsJsonObject(INPUT)),
                    toPosition(json.getAsJsonObject(OUTPUT)),
                    excluded);
        } catch (IllegalArgumentException | NullPointerException failure) {
            throw new MemoryFormatException("记忆文档里有一条读不回来的箱式加工站记录：" + name, failure);
        }
    }

    private static JsonObject toJson(MemoryRecord record) {
        JsonObject json = new JsonObject();
        json.addProperty(KIND, record.kind().name());
        fillPosition(json, record.position());
        if (record.blockType() != null) json.addProperty(BLOCK_TYPE, record.blockType());
        // 只有真正打开过的容器才写内容字段：字段在不在，就是"开过没有"。
        if (record.openedBefore()) {
            JsonArray contents = new JsonArray();
            for (String itemId : record.contents()) contents.add(itemId);
            json.add(CONTENTS, contents);
        }
        json.addProperty(ORIGIN, record.origin().name());
        json.addProperty(RECORDED_AT, record.recordedAt().toString());
        return json;
    }

    private static MemoryRecord toRecord(JsonObject json) {
        try {
            return new MemoryRecord(
                    MemoryKind.valueOf(json.get(KIND).getAsString()),
                    toPosition(json),
                    json.has(BLOCK_TYPE) ? json.get(BLOCK_TYPE).getAsString() : null,
                    json.has(CONTENTS) ? readContents(json.getAsJsonArray(CONTENTS)) : null,
                    MemoryOrigin.valueOf(json.get(ORIGIN).getAsString()),
                    Instant.parse(json.get(RECORDED_AT).getAsString()));
        } catch (IllegalArgumentException | DateTimeParseException failure) {
            throw new MemoryFormatException("记忆文档里有一条读不回来的记录", failure);
        }
    }

    private static List<String> readContents(JsonArray array) {
        List<String> contents = new ArrayList<>();
        for (var element : array) contents.add(element.getAsString());
        return contents;
    }

    private static JsonObject toJson(WorldPosition position) {
        JsonObject json = new JsonObject();
        fillPosition(json, position);
        return json;
    }

    private static void fillPosition(JsonObject json, WorldPosition position) {
        json.addProperty(X, position.x());
        json.addProperty(Y, position.y());
        json.addProperty(Z, position.z());
        if (position.dimension() != null) json.addProperty(DIMENSION, position.dimension());
    }

    private static WorldPosition toPosition(JsonObject json) {
        return new WorldPosition(json.get(X).getAsInt(), json.get(Y).getAsInt(),
                json.get(Z).getAsInt(),
                json.has(DIMENSION) ? json.get(DIMENSION).getAsString() : null);
    }

    /** 记忆文档读不回来：宁可报错让上层知道记忆坏了，也不当空记忆把旧记忆悄悄盖掉。 */
    static final class MemoryFormatException extends IllegalStateException {
        MemoryFormatException(String message) { super(message); }

        MemoryFormatException(String message, Throwable cause) { super(message, cause); }
    }
}
