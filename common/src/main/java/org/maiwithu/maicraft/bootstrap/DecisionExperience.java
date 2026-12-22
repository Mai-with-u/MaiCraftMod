// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.maiwithu.maicraft.behavior.acquire.sources.OpeningHistory;
import org.maiwithu.maicraft.behavior.acquire.sources.OpeningHistory.Opening;
import org.maiwithu.maicraft.behavior.survival.beds.BedTrips;
import org.maiwithu.maicraft.behavior.survival.beds.BedTrips.Trip;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.storage.DeferredFlusher;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;

/** 角色本地的决策经验存档。世界现场持有这一份，开箱与夜休只在实际拿到新读数时通知它。 */
public final class DecisionExperience implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(DecisionExperience.class);
    private static final String SCOPE = "decision-experience";
    private static final int VERSION = 1;
    private static final int MAX_BYTES = 2 * 1024 * 1024;

    /** 后台只碰已经确认且不会再变的读数，估算区间和选床结果每次重算。 */
    private record Snapshot(int version, List<Opening> openings, List<Trip> trips) {}

    private final DocumentStore store;
    private final String world;
    private final Gson gson = new Gson();
    private final OpeningHistory openings = new OpeningHistory(this::changed);
    private final BedTrips trips = new BedTrips(this::changed);
    private UUID player;
    private DeferredFlusher<Snapshot> writer;

    public DecisionExperience(DocumentStore store, String world) {
        this.store = Objects.requireNonNull(store);
        this.world = Objects.requireNonNull(world);
    }

    public OpeningHistory openings() { return openings; }
    public BedTrips trips() { return trips; }

    /** 同角色休眠后再醒来沿用内存中的最新读数，切角色先写完旧角色再读新角色。 */
    public void enter(UUID id) {
        if (writer != null && player.equals(id)) return;
        close();
        openings.restore(List.of());
        trips.restore(List.of());
        if (id == null) return;
        String key = id.toString();
        try {
            String saved = store.read(SCOPE, world, key, MAX_BYTES);
            if (saved != null && !restore(saved)) return;
        } catch (IOException unavailable) {
            // 库暂时读不到时，不能把空白经验覆盖到可能还完好的原件上。
            LOG.warn("读取决策经验失败，本次只在内存中记录", unavailable);
            return;
        }
        player = id;
        writer = new DeferredFlusher<>("maicraft-decision-experience", snapshot -> write(key, snapshot));
    }

    private void changed() {
        if (writer != null) writer.submit(new Snapshot(VERSION, openings.snapshot(), trips.snapshot()));
    }

    private boolean write(String key, Snapshot snapshot) {
        try {
            String json = gson.toJson(snapshot);
            if (json.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
                throw new IOException("决策经验超过读取上限");
            }
            return store.write(SCOPE, world, key, json, false);
        } catch (IOException | RuntimeException failure) {
            LOG.warn("决策经验写入失败，下次刷盘重试", failure);
            return false;
        }
    }

    /** 交接时在释放数据库之前写完最后一次确认的开箱或往返。 */
    public void flush() {
        if (writer != null) writer.flush();
    }

    @Override public void close() {
        if (writer != null) writer.close();
        writer = null;
        player = null;
    }

    private boolean restore(String saved) {
        try {
            JsonObject root = JsonParser.parseString(saved).getAsJsonObject();
            if (number(root, "version") != VERSION) {
                LOG.warn("决策经验版本不认识，保留原件，本次只在内存中记录");
                return false;
            }
            openings.restore(readings(root, "openings", DecisionExperience::opening));
            trips.restore(readings(root, "trips", DecisionExperience::trip));
        } catch (JsonParseException | IllegalStateException | IllegalArgumentException invalid) {
            LOG.warn("决策经验存档损坏，等角色再次确认后重新积累", invalid);
        }
        return true;
    }

    // 单条损坏只丢这一条。尤其不能把缺失的件数读成零，凭空学到一次扑空。
    private static <T> List<T> readings(JsonObject root, String field, Function<JsonObject, T> decode) {
        JsonElement entries = root.get(field);
        if (entries == null || !entries.isJsonArray()) {
            LOG.warn("决策经验缺少有效的 {} 记录，跳过这组读数", field);
            return List.of();
        }
        List<T> valid = new ArrayList<>();
        int skipped = 0;
        for (JsonElement entry : entries.getAsJsonArray()) {
            try {
                valid.add(decode.apply(entry.getAsJsonObject()));
            } catch (IllegalStateException | IllegalArgumentException | ArithmeticException invalid) {
                skipped++;
            }
        }
        if (skipped > 0) LOG.warn("决策经验跳过 {} 条损坏的 {} 记录", skipped, field);
        return valid;
    }

    private static Opening opening(JsonObject entry) {
        int count = Math.toIntExact(number(entry, "count"));
        if (count < 0) throw new IllegalArgumentException("开箱件数不能为负");
        return new Opening(position(entry, "at"), text(entry, "type"), text(entry, "wanted"), count, tick(entry));
    }

    private static Trip trip(JsonObject entry) {
        int walking = Math.toIntExact(number(entry, "walking"));
        if (walking <= 0) throw new IllegalArgumentException("往返没有行路刻数");
        return new Trip(position(entry, "from"), coordinate(entry, "x"), coordinate(entry, "y"),
                coordinate(entry, "z"), tick(entry), walking);
    }

    private static WorldPosition position(JsonObject entry, String field) {
        JsonElement value = entry.get(field);
        if (value == null) throw new IllegalArgumentException("缺少位置");
        JsonObject at = value.getAsJsonObject();
        return new WorldPosition(coordinate(at, "x"), coordinate(at, "y"), coordinate(at, "z"), text(at, "dimension"));
    }

    private static int coordinate(JsonObject entry, String axis) {
        return Math.toIntExact(number(entry, axis));
    }

    private static long tick(JsonObject entry) {
        long tick = number(entry, "tick");
        if (tick < 0) throw new IllegalArgumentException("世界运行刻不能为负");
        return tick;
    }

    private static long number(JsonObject entry, String field) {
        JsonElement value = entry.get(field);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("缺少数字 " + field);
        }
        return Long.parseLong(value.getAsString());
    }

    private static String text(JsonObject entry, String field) {
        JsonElement value = entry.get(field);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
                || value.getAsString().isBlank()) throw new IllegalArgumentException("缺少文字 " + field);
        return value.getAsString();
    }
}
