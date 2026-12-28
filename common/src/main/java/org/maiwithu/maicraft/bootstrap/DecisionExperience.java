// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.stream.Stream;
import java.util.Map;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.maiwithu.maicraft.behavior.experience.ActionCosts.Situation;
import org.maiwithu.maicraft.behavior.experience.ActionCosts.Sample;
import org.maiwithu.maicraft.behavior.experience.ActionCosts.Activity;
import org.maiwithu.maicraft.behavior.experience.ActionCosts;
import org.maiwithu.maicraft.behavior.experience.ActionExperience;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.ActionAttempt;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.AttemptKey;
import org.maiwithu.maicraft.behavior.experience.CostAmount;
import org.maiwithu.maicraft.behavior.experience.CostPart;
import org.maiwithu.maicraft.behavior.experience.AttemptLog;
import org.maiwithu.maicraft.behavior.experience.ExperienceMode;
import org.maiwithu.maicraft.behavior.experience.ExperienceModel;
import org.maiwithu.maicraft.behavior.acquire.sources.OpeningHistory;
import org.maiwithu.maicraft.behavior.acquire.sources.OpeningHistory.Opening;
import org.maiwithu.maicraft.behavior.survival.beds.BedTrips;
import org.maiwithu.maicraft.behavior.survival.beds.BedTrips.Trip;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.storage.DeferredFlusher;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;

/** 角色的决策经验存档。世界现场持有这一份，开箱与夜休只在实际拿到新读数时通知它。 */
public final class DecisionExperience implements AutoCloseable {
    private static final Gson GSON = new Gson();
    private static final Logger LOG = LoggerFactory.getLogger(DecisionExperience.class);
    static final String SCOPE = "decision-experience";
    private static final int VERSION = 3;
    static final int MAX_BYTES = 2 * 1024 * 1024;
    static final String MODE_PROPERTY = "maicraft.experience.mode";

    /** 后台只碰已经确认且不会再变的读数，估算区间和选床结果每次重算。 */
    record Snapshot(int version, List<Opening> openings, List<Trip> trips, List<Sample> costs,
                    List<ActionAttempt> attempts) {
        Snapshot(int version, List<Opening> openings, List<Trip> trips, List<Sample> costs) {
            this(version, openings, trips, costs, List.of());
        }
        private static final Comparator<WorldPosition> POSITION = Comparator.comparing(
                WorldPosition::dimension, Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparingInt(WorldPosition::x).thenComparingInt(WorldPosition::y).thenComparingInt(WorldPosition::z);
        private static final Comparator<Opening> FIRST = Comparator.comparingLong(Opening::tick)
                .thenComparing(Opening::at, POSITION).thenComparing(Opening::type)
                .thenComparing(Opening::wanted).thenComparingInt(Opening::count);
        private static final Comparator<Trip> RETURNED = Comparator.comparingLong(Trip::tick)
                .thenComparing(Trip::from, POSITION).thenComparingInt(Trip::x).thenComparingInt(Trip::y)
                .thenComparingInt(Trip::z).thenComparingInt(Trip::walking);

        // 两端可能各自开过同一个箱子。先取同位置第一眼，再按时间保留最近的不同位置。
        Snapshot merge(Snapshot other) {
            Set<WorldPosition> places = new HashSet<>();
            var boxes = new OpeningHistory();
            boxes.restore(Stream.concat(openings.stream(), other.openings.stream()).sorted(FIRST)
                    .filter(sample -> places.add(sample.at())).toList());
            var walks = new BedTrips();
            walks.restore(Stream.concat(trips.stream(), other.trips.stream()).distinct().sorted(RETURNED).toList());
            return new Snapshot(VERSION, boxes.snapshot(), walks.snapshot(), ActionCosts.merge(costs, other.costs),
                    ActionExperience.merge(attempts, other.attempts));
        }

        Snapshot missingFrom(Snapshot known) {
            var boxes = new HashSet<>(known.openings);
            var walks = new HashSet<>(known.trips);
            var paid = new HashSet<>(known.costs);
            var tries = new HashSet<>(known.attempts);
            return new Snapshot(VERSION, openings.stream().filter(o -> !boxes.contains(o)).toList(),
                    trips.stream().filter(t -> !walks.contains(t)).toList(),
                    costs.stream().filter(c -> !paid.contains(c)).toList(),
                    attempts.stream().filter(a -> !tries.contains(a)).toList());
        }

        boolean empty() {
            return openings.isEmpty() && trips.isEmpty() && costs.isEmpty() && attempts.isEmpty();
        }

        String encode() {
            String text = GSON.toJson(this);
            if (text.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
                throw new IllegalArgumentException("决策经验超过读取上限");
            }
            return text;
        }
    }

    private final DocumentStore store;
    private final String world;
    private final OpeningHistory openings = new OpeningHistory(this::changed);
    private final BedTrips trips = new BedTrips(this::changed);
    private final ActionCosts costs;
    private final ActionExperience attempts;
    private final AttemptCollector collector;
    private long changes;
    private DeferredFlusher<Snapshot> writer;

    public DecisionExperience(DocumentStore store, String world) {
        this(store, world, () -> -1);
    }

    /** 角色按存档运行时间给实际付出的代价定年，跨端时不借用开服刻号。 */
    public DecisionExperience(DocumentStore store, String world, LongSupplier time) {
        this(store, world, time, configuredMode(), AttemptLog.NONE);
    }

    /** 指定扩展经验档位与本地诊断出口的构造入口；关闭档不采集新尝试，预测只返回原基线。 */
    public DecisionExperience(DocumentStore store, String world, LongSupplier time,
                              ExperienceMode mode, AttemptLog log) {
        this.attempts = new ActionExperience(time, this::changed, new ExperienceModel());
        this.collector = new AttemptCollector(this.attempts, log, time, mode);
        // 报价与领域尝试共用同一份历史与档位，避免关闭或观察档从报价入口绕过档位写扩展样本。
        this.costs = new ActionCosts(time, this::changed, this.collector);
        this.store = Objects.requireNonNull(store);
        this.world = Objects.requireNonNull(world);
    }

    public ActionCosts costs() { return costs; }
    public OpeningHistory openings() { return openings; }
    public BedTrips trips() { return trips; }
    public ActionExperience attempts() { return attempts; }
    public AttemptCollector collector() { return collector; }

    /** 真人接管时也能学到新经验，服务端角色每次醒来都要重读同一份存档。 */
    public void enter(UUID id) {
        close();
        openings.restore(List.of());
        trips.restore(List.of());
        costs.restore(List.of());
        attempts.restore(List.of());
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
        writer = new DeferredFlusher<>("maicraft-decision-experience", snapshot -> write(key, snapshot));
    }

    long changes() { return changes; }

    boolean available() { return writer != null; }

    Snapshot snapshot() {
        return new Snapshot(VERSION, openings.snapshot(), trips.snapshot(), costs.snapshot(), attempts.snapshot());
    }

    /** 只在完整读回后合并，使用此刻的内存，保留传输期间新学到的读数。 */
    void accept(Snapshot remote) {
        Snapshot local = snapshot();
        Snapshot combined = local.merge(remote);
        // 关闭档接收同步也不把对端的扩展尝试写回本地：旧倍率与其他读数照常合并，扩展样本保持本地原样。
        if (collector.mode() == ExperienceMode.OFF) {
            combined = new Snapshot(VERSION, combined.openings(), combined.trips(), combined.costs(),
                    local.attempts());
        }
        if (local.equals(combined)) return;
        openings.restore(combined.openings());
        trips.restore(combined.trips());
        costs.restore(combined.costs());
        attempts.restore(combined.attempts());
        changed();
    }

    private void changed() {
        changes++;
        if (writer != null) writer.submit(snapshot());
    }

    private boolean write(String key, Snapshot snapshot) {
        try {
            return store.write(SCOPE, world, key, snapshot.encode(), false);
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
    }

    private boolean restore(String saved) {
        Snapshot decoded = stored(saved);
        if (decoded == null) {
            LOG.warn("决策经验版本不认识，保留原件，本次只在内存中记录");
            return false;
        }
        openings.restore(decoded.openings());
        trips.restore(decoded.trips());
        costs.restore(decoded.costs());
        attempts.restore(decoded.attempts());
        return true;
    }

    private static ExperienceMode configuredMode() {
        try {
            return ExperienceMode.parse(System.getProperty(MODE_PROPERTY, "apply"));
        } catch (IllegalArgumentException invalid) {
            LOG.warn("扩展经验档位不认识，按关闭运行：{}", invalid.getMessage());
            return ExperienceMode.OFF;
        }
    }

    /** 本地和服务端用同一种损坏恢复规则，能读出的记录都保留，不认识的版本原样留下。 */
    static Snapshot stored(String saved) {
        try {
            return decode(saved, false);
        } catch (JsonParseException | IllegalStateException | IllegalArgumentException invalid) {
            LOG.warn("决策经验存档损坏，等角色再次确认后重新积累", invalid);
            return new Snapshot(VERSION, List.of(), List.of(), List.of());
        }
    }

    // 本地库可以跳过坏读数。网络上的一份增量必须整份有效，才允许双方确认已经合入。
    static Snapshot decode(String saved, boolean strict) {
        if (saved == null) return new Snapshot(VERSION, List.of(), List.of(), List.of());
        if (saved.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) throw new IllegalArgumentException("经验过大");
        JsonObject root = JsonParser.parseString(saved).getAsJsonObject();
        long version = number(root, "version");
        // 旧存档仍可读；传输只接受当前版本的整份格式，避免漏掉它不认识的读数。
        if (version < 1 || version > VERSION || (strict && version != VERSION)) return null;
        return new Snapshot(VERSION, readings(root, "openings", DecisionExperience::opening, strict),
                readings(root, "trips", DecisionExperience::trip, strict),
                version == 1 ? List.of() : readings(root, "costs", DecisionExperience::sample, strict),
                version < 3 ? List.of() : readings(root, "attempts", DecisionExperience::attempt, strict));
    }

    // 单条损坏只丢这一条。尤其不能把缺失的件数读成零，凭空学到一次扑空。
    private static <T> List<T> readings(JsonObject root, String field, Function<JsonObject, T> decode, boolean strict) {
        JsonElement entries = root.get(field);
        if (entries == null || !entries.isJsonArray()) {
            if (strict) throw new IllegalArgumentException("缺少有效读数");
            LOG.warn("决策经验缺少有效的 {} 记录，跳过这组读数", field);
            return List.of();
        }
        List<T> valid = new ArrayList<>();
        // 只记录所在条目和校验原因，不把经验内容写入日志。
        int skipped = 0;
        String firstProblem = "";
        for (JsonElement entry : entries.getAsJsonArray()) {
            try {
                valid.add(decode.apply(entry.getAsJsonObject()));
            } catch (IllegalStateException | IllegalArgumentException | ArithmeticException invalid) {
                if (strict) throw new IllegalArgumentException("无效经验读数", invalid);
                if (skipped == 0) firstProblem = "第 " + (valid.size() + 1) + " 条：" + invalid.getMessage();
                skipped++;
            }
        }
        if (skipped > 0) LOG.warn("决策经验跳过 {} 条损坏的 {} 记录，首处在{}", skipped, field, firstProblem);
        return List.copyOf(valid);
    }

    private static Sample sample(JsonObject entry) {
        if (!entry.has("situation") || !entry.has("failed") || !entry.get("failed").isJsonPrimitive()
                || !entry.getAsJsonPrimitive("failed").isBoolean()) throw new IllegalArgumentException("缺少尝试结果");
        JsonObject key = entry.get("situation").getAsJsonObject();
        var situation = new Situation(Activity.valueOf(text(key, "activity")), text(key, "dimension"),
                text(key, "subject"), text(key, "method"));
        int expected = Math.toIntExact(number(entry, "expected"));
        int actual = Math.toIntExact(number(entry, "actual"));
        if (expected <= 0 || actual <= 0) throw new IllegalArgumentException("尝试刻数无效");
        return new Sample(situation, tick(entry), expected, actual, entry.get("failed").getAsBoolean());
    }

    // 扩展尝试按编号、完整代价向量、结论与证据缺口恢复；缺测项保持原标记，不补成零。
    private static ActionAttempt attempt(JsonObject entry) {
        JsonObject key = object(entry, "key");
        var attemptKey = new AttemptKey(text(key, "dimension"), text(key, "task"), text(key, "method"),
                text(key, "equipment"), optionalText(key, "area"));
        JsonObject cost = object(entry, "cost");
        var amount = new CostAmount(decimal(cost, "ticks"), decimal(cost, "hp"), decimal(cost, "hunger"),
                decimal(cost, "wear"), amounts(cost.get("items")));
        Set<CostPart> unobserved = new HashSet<>();
        JsonElement marks = entry.get("unobserved");
        if (marks != null && marks.isJsonArray()) {
            for (JsonElement mark : marks.getAsJsonArray()) {
                unobserved.add(CostPart.valueOf(mark.getAsString()));
            }
        }
        WorldPosition anchor = entry.has("anchor") && entry.get("anchor").isJsonObject()
                ? position(entry, "anchor") : null;
        return new ActionAttempt(text(entry, "id"), optionalText(entry, "parentId"),
                optionalText(entry, "chainId"), attemptKey, decimal(entry, "rawTicks"),
                whole(entry, "decisionTick"), whole(entry, "startedTick"), whole(entry, "completedTick"),
                whole(entry, "activeTicks"), whole(entry, "includedTicks"), whole(entry, "elapsedTicks"),
                whole(entry, "parallelTicks"), amount, AttemptEnd.valueOf(text(entry, "end")),
                optionalText(entry, "failure"), flag(entry, "attributable"), whole(entry, "observedUntil"),
                amounts(entry.get("remaining")), anchor, optionalText(entry, "resumeBand"),
                optionalWhole(entry, "resumedAt", -1), optionalText(entry, "successor"), unobserved);
    }

    private static JsonObject object(JsonObject entry, String field) {
        JsonElement value = entry.get(field);
        if (value == null || !value.isJsonObject()) throw new IllegalArgumentException("缺少对象 " + field);
        return value.getAsJsonObject();
    }

    private static Map<String, Double> amounts(JsonElement value) {
        Map<String, Double> result = new LinkedHashMap<>();
        if (value == null || value.isJsonNull()) return Map.of();
        if (!value.isJsonObject()) throw new IllegalArgumentException("数量表格式无效");
        for (Map.Entry<String, JsonElement> item : value.getAsJsonObject().entrySet()) {
            if (item.getKey().isBlank() || !item.getValue().isJsonPrimitive()
                    || !item.getValue().getAsJsonPrimitive().isNumber()) {
                throw new IllegalArgumentException("数量表含无效项");
            }
            result.put(item.getKey(), Double.parseDouble(item.getValue().getAsString()));
        }
        return result;
    }

    private static double decimal(JsonObject entry, String field) {
        JsonElement value = entry.get(field);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("缺少数字 " + field);
        }
        return Double.parseDouble(value.getAsString());
    }

    private static long whole(JsonObject entry, String field) {
        return Math.round(decimal(entry, field));
    }

    private static long optionalWhole(JsonObject entry, String field, long fallback) {
        return entry.has(field) && !entry.get(field).isJsonNull() ? whole(entry, field) : fallback;
    }

    private static boolean flag(JsonObject entry, String field) {
        JsonElement value = entry.get(field);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException("缺少真假值 " + field);
        }
        return value.getAsBoolean();
    }

    private static String optionalText(JsonObject entry, String field) {
        JsonElement value = entry.get(field);
        if (value == null || value.isJsonNull()) return "";
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("文字格式无效 " + field);
        }
        return value.getAsString();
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
        // 眼前的方块和掉落物可以只记坐标。维度为空时存档省去该字段，读回仍保留原意，不能猜成登录时的维度。
        String dimension = at.has("dimension") ? text(at, "dimension") : null;
        return new WorldPosition(coordinate(at, "x"), coordinate(at, "y"), coordinate(at, "z"), dimension);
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
