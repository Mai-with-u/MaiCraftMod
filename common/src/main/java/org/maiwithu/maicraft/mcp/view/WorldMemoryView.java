// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.mcp.view;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.maiwithu.maicraft.behavior.inventory.spi.NetworkStorage;
import org.maiwithu.maicraft.behavior.perception.FacilityKinds;
import org.maiwithu.maicraft.behavior.perception.SceneSelf;
import org.maiwithu.maicraft.behavior.permission.ContainerWhose;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.worldmemory.MemoryKind;
import org.maiwithu.maicraft.behavior.worldmemory.MemoryRecord;
import net.minecraft.world.phys.Vec3;
import org.maiwithu.maicraft.behavior.worldmemory.RememberedBase;
import org.maiwithu.maicraft.behavior.worldmemory.RememberedPortal;
import org.maiwithu.maicraft.behavior.worldmemory.RememberedRegion;
import org.maiwithu.maicraft.behavior.worldmemory.RememberedStation;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.game.world.ReadsLocalizedNames;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.knowledge.ShortVanillaIds;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * 世界记忆与命名地点的观察视图：
 * <ul>
 *   <li>{@code observe(what=places)}：紧凑列出按名字记的地点、建筑档案、机器档案、地盘与箱式加工站，以及自动记录的分类总数；</li>
 *   <li>{@code observe(what=world_memory)}：支持按 {@code radius}、{@code kind} 过滤，只出点名的节
 *       （places / regions / stations / portals / records / network_stock）；未过滤且六节都要时按由近到远装到回包上限以内，
 *       不触发整包 {@code too_large} 失败，超出的部分在 {@code records_not_listed} 与 {@code items_not_listed} 里如实报数。</li>
 * </ul>
 */
public final class WorldMemoryView {

    /** 留给外层信封与 notes 的余量：控制在 ToolDispatcher 50000 字符上限之内。 */
    public static final int MAX_VIEW_CHARS = 38_000;
    private static final Gson COMPACT = new GsonBuilder().disableHtmlEscaping().create();
    private static final List<MemoryKind> AUTO_KINDS = List.of(
            MemoryKind.CONTAINER, MemoryKind.WORKSTATION, MemoryKind.SITE, MemoryKind.TEMPORARY_BLOCK);

    private WorldMemoryView() {}

    /** 按位置、方块类型与是否开过断定容器是谁的。 */
    @FunctionalInterface
    public interface ContainerOrigin {
        ContainerWhose of(WorldPosition position, String blockType, boolean openedBySelf);
    }

    /** 生产与完整观察测试共用：按战利品方块标签、区块归属表与世界记忆断定容器来源，缺维度的坐标补上当前维度。 */
    public static ContainerOrigin originFrom(FacilityKinds kinds, Protection protection, String dimension) {
        return (position, blockType, openedBySelf) -> {
            WorldPosition located = position != null && position.dimension() == null && dimension != null
                    ? new WorldPosition(position.x(), position.y(), position.z(), dimension) : position;
            boolean naturalLoot = kinds != null && blockType != null && kinds.isNaturalLootContainer(blockType);
            return ContainerWhose.of(located, naturalLoot, protection, openedBySelf);
        };
    }

    static ContainerOrigin fromLegacyModifier(Function<WorldPosition, String> lastModifier) {
        if (lastModifier == null) {
            return (position, blockType, openedBySelf) ->
                    new ContainerWhose(ContainerWhose.Kind.UNKNOWN, null, openedBySelf);
        }
        return (position, blockType, openedBySelf) -> {
            String modifier = lastModifier.apply(position);
            return modifier != null
                    ? new ContainerWhose(ContainerWhose.Kind.PLAYER, modifier, openedBySelf)
                    : new ContainerWhose(ContainerWhose.Kind.NO_RECORD, null, openedBySelf);
        };
    }

    static void writeContainerOrigin(JsonObject json, ContainerWhose origin) {
        if (origin == null) return;
        json.addProperty("whose", origin.wire());
        if (origin.lastModifiedBy() != null) json.addProperty("last_modified_by", origin.lastModifiedBy());
        json.addProperty("opened_by_self", origin.openedBySelf());
    }

    /** 在渲染世界记忆与地点统计前，先按亲眼看清的方块读数淘汰已被敲掉或换掉的失效容器记忆；没看清的格子保留不动。 */
    public static void pruneLoadedContainers(WorldMemory memory,
            Function<WorldPosition, Optional<String>> observedBlockAt, FacilityKinds kinds) {
        if (memory == null || observedBlockAt == null || kinds == null) {
            return;
        }
        memory.pruneGoneContainers(observedBlockAt, kinds::isContainer);
    }

    /** 紧凑的命名地点视图（observe(what=places)）：速览读记住的地点、地盘与加工站用它，不再拉整份容器与产地记录。 */
    public static JsonObject placesView(WorldMemory memory, SceneSelf self, String dimension) {
        return placesView(memory, self, dimension, ReadsLocalizedNames.NONE);
    }

    /** 同上，并在尾部附上去重后的非原版模组短词表（全原版时不附）。 */
    public static JsonObject placesView(WorldMemory memory, SceneSelf self, String dimension,
            ReadsLocalizedNames localizedNames) {
        return placesView(memory, self, dimension, localizedNames, name -> true, name -> true);
    }

    /**
     * 紧凑的命名地点视图（observe(what=places)）：在自动剥离无名坐标档案（"建筑"/"建筑@..."/"机器"/"机器@..."）的基础上，
     * 允许调用方传入建筑与机器档案过滤回调（例如排除从未实际施工的历史只读勘查档与空施工档）；
     * 命名地点（place）、圈过的地盘（regions）与箱式加工站（stations）始终完整保留。
     */
    public static JsonObject placesView(WorldMemory memory, SceneSelf self, String dimension,
            ReadsLocalizedNames localizedNames,
            Predicate<String> includeBuilding, Predicate<String> includeMachine) {
        Predicate<String> buildingFilter = includeBuilding == null ? name -> true : includeBuilding;
        Predicate<String> machineFilter = includeMachine == null ? name -> true : includeMachine;
        JsonObject json = new JsonObject();
        showBases(json, memory, self, dimension);
        json.add("places", namedPlaces(memory, self, dimension, buildingFilter, machineFilter));
        json.add("regions", regions(memory.regions()));
        json.add("stations", stations(memory, self, dimension));
        JsonObject counts = new JsonObject();
        Map<MemoryKind, Integer> tally = new LinkedHashMap<>();
        for (MemoryRecord record : memory.allRecords()) {
            if (AUTO_KINDS.contains(record.kind())) {
                tally.merge(record.kind(), 1, Integer::sum);
            }
        }
        for (MemoryKind kind : AUTO_KINDS) {
            Integer count = tally.get(kind);
            if (count != null && count > 0) {
                counts.addProperty(SceneView.lower(kind), count);
            }
        }
        json.add("record_counts", counts);
        ModLabels.appendTo(json, localizedNames);
        return json;
    }

    // 历史自动生成的无名建筑档案名（"建筑" 或 "建筑@x,y,z"）：不进入 observe(what=places) 设施清单。
    static boolean isAutoNamedBuilding(String name) {
        String trimmed = name.trim();
        return trimmed.equals("建筑") || trimmed.startsWith("建筑@");
    }

    // 历史自动生成的无名机器档案名（"机器" 或 "机器@x,y,z"）：不进入 observe(what=places) 设施清单。
    static boolean isAutoNamedMachine(String name) {
        String trimmed = name.trim();
        return trimmed.equals("机器") || trimmed.startsWith("机器@");
    }

    /** 兼容无过滤调用：不限半径与种类、六节都出、不单独收说明。 */
    public static JsonObject of(WorldMemory memory, SceneSelf self, Function<WorldPosition, String> lastModifier) {
        return of(memory, self, null, null, null, fromLegacyModifier(lastModifier), ignored -> {}, null);
    }

    /** 兼容传最后放置者函数的调用：六节都出。 */
    public static JsonObject of(WorldMemory memory, SceneSelf self, String dimension,
            Integer radius, MemoryKind kindFilter,
            Function<WorldPosition, String> lastModifier, Consumer<String> notes) {
        return of(memory, self, dimension, radius, kindFilter, fromLegacyModifier(lastModifier), notes, null);
    }

    /** 兼容不传网络存货快照的调用：默认六节都出（network_stock 为空数组）。 */
    public static JsonObject of(WorldMemory memory, SceneSelf self, String dimension,
            Integer radius, MemoryKind kindFilter,
            ContainerOrigin containerOrigin, Consumer<String> notes, Set<String> sections) {
        return of(memory, self, dimension, radius, kindFilter, containerOrigin, notes, sections, List.of());
    }

    /**
     * 世界记忆视图：可按半径与种类过滤；records 与 network_stock 会随游玩变长，只要个别节的调用方按 sections 点名取那一节，
     * 不点名就六节都出。记录或网络存货太多时按优先级装到单次回包装得下为止，其余折算成计数汇报。
     *
     * @param self               角色此刻的位置，用来按远近排序；还没看清自己时为 null，按记录先后排
     * @param sections           只出哪几节（places / regions / stations / portals / records / network_stock）；null 出全部六节
     * @param rememberedNetworks 最近五分钟内点开终端记下的 ME 网络存货快照
     */
    public static JsonObject of(WorldMemory memory, SceneSelf self, String dimension,
            Integer radius, MemoryKind kindFilter,
            ContainerOrigin containerOrigin, Consumer<String> notes, Set<String> sections,
            List<NetworkStorage.RememberedNetwork> rememberedNetworks) {
        return of(memory, self, dimension, radius, kindFilter, containerOrigin, notes, sections,
                rememberedNetworks, ReadsLocalizedNames.NONE);
    }

    /** 同上，并在尾部附上去重后的非原版模组短词表（含 records 与 network_stock 里出现的模组 ID；全原版时不附）。 */
    public static JsonObject of(WorldMemory memory, SceneSelf self, String dimension,
            Integer radius, MemoryKind kindFilter,
            ContainerOrigin containerOrigin, Consumer<String> notes, Set<String> sections,
            List<NetworkStorage.RememberedNetwork> rememberedNetworks,
            ReadsLocalizedNames localizedNames) {
        return of(memory, self, dimension, radius, kindFilter, containerOrigin, notes, sections,
                rememberedNetworks, localizedNames, null);
    }

    /** 只在网络存货节应用物品筛选和条数限制，其余记忆照常读。 */
    public static JsonObject of(WorldMemory memory, SceneSelf self, String dimension,
            Integer radius, MemoryKind kindFilter, ContainerOrigin containerOrigin, Consumer<String> notes,
            Set<String> sections, List<NetworkStorage.RememberedNetwork> rememberedNetworks,
            ReadsLocalizedNames localizedNames, StockQuery query) {
        JsonObject json = new JsonObject();
        if (serves(sections, "places") || serves(sections, "stations") || serves(sections, "records")) {
            showBases(json, memory, self, dimension);
        }
        if (serves(sections, "places")) json.add("places", places(memory, self, dimension));
        if (serves(sections, "regions")) json.add("regions", regions(memory.regions()));
        if (serves(sections, "stations")) json.add("stations", stations(memory, self, dimension));

        // 门按入口查距离，记下的出口可能在尚未加载的远处。
        if (serves(sections, "portals")) {
            int budget = MAX_VIEW_CHARS - COMPACT.toJson(json).length() - 512;
            portals(json, memory.portals(), self, dimension, radius,
                    serves(sections, "records") || serves(sections, "network_stock") ? budget / 3 : budget);
        }
        List<MemoryRecord> filtered = new ArrayList<>();
        if (serves(sections, "records")) {
            for (MemoryRecord record : memory.allRecords()) {
                if (kindFilter != null && record.kind() != kindFilter) continue;
                if (radius != null) {
                    if (!sameDimension(record.position(), dimension)) continue;
                    if (self != null && SceneView.distance(self, record.position()) > radius) continue;
                }
                filtered.add(record);
            }
            if (self != null) {
                filtered.sort(Comparator
                        .<MemoryRecord>comparingInt(record -> sameDimension(record.position(), dimension) ? 0 : 1)
                        .thenComparingInt(record -> sameDimension(record.position(), dimension)
                                ? SceneView.distance(self, record.position()) : 0));
            }
        }

        int baseChars = COMPACT.toJson(json).length() + 256;
        JsonArray networkStock = null;
        int networkFieldChars = 0;
        if (serves(sections, "network_stock")) {
            int recordsReserve = reserveForRecords(memory, filtered, self, dimension, containerOrigin);
            int networkBudget = Math.max(1024, MAX_VIEW_CHARS - baseChars - recordsReserve - 64);
            networkStock = NetworkStockView.render(rememberedNetworks, self, dimension, radius, networkBudget, notes, query);
            networkFieldChars = "\"network_stock\":".length() + COMPACT.toJson(networkStock).length() + 2;
        }

        int recordsLimit = MAX_VIEW_CHARS - networkFieldChars;
        int usedChars = baseChars;
        JsonArray list = new JsonArray();
        Map<String, Integer> notListed = new LinkedHashMap<>();
        for (MemoryRecord entry : filtered) {
            JsonObject rendered = recordAtBase(memory, entry, self, dimension, containerOrigin);
            int itemChars = COMPACT.toJson(rendered).length() + 2;
            if (notListed.isEmpty() && usedChars + itemChars <= recordsLimit) {
                list.add(rendered);
                usedChars += itemChars;
            } else {
                notListed.merge(SceneView.lower(entry.kind()), 1, Integer::sum);
            }
        }
        if (serves(sections, "records")) {
            json.add("records", list);
            json.addProperty("records_total", filtered.size());
            json.addProperty("records_listed", list.size());
            if (!notListed.isEmpty()) {
                JsonObject omitted = new JsonObject();
                notListed.forEach(omitted::addProperty);
                json.add("records_not_listed", omitted);
                notes.accept("世界记忆共有 " + filtered.size() + " 条记录，按由近到远列出了最近的 " + list.size()
                        + " 条；只读记住的地点请用 observe(what=\"places\")，要看其余记录可传 radius 或 kind 收窄");
            }
        }
        // 逐项查询已逐行给出物品名，不再把同一批名字重复塞进模组词表。
        boolean detailed = query != null && query.requested();
        if (networkStock != null) json.add("network_stock", networkStock);
        shortenContents(list, ShortVanillaIds.ambiguousIn(json));
        if (detailed) json.remove("network_stock");
        ModLabels.appendTo(json, localizedNames);
        if (detailed && networkStock != null) json.add("network_stock", networkStock);
        return json;
    }

    /**
     * 记录的 contents 用原版 ID 短名写法输出（容器里逐件物品 ID 是观察回包的大头）：歧义集按整份响应算，
     * 同一份里模组还出现了同名裸 ID 的那条保留全名，混着读不会指错东西。
     */
    private static void shortenContents(JsonArray records, Set<String> ambiguous) {
        for (JsonElement entry : records) {
            JsonArray contents = entry.getAsJsonObject().getAsJsonArray("contents");
            if (contents == null) continue;
            JsonArray shortened = new JsonArray();
            for (JsonElement id : contents) {
                shortened.add(ShortVanillaIds.shorten(id.getAsString(), ambiguous));
            }
            entry.getAsJsonObject().add("contents", shortened);
        }
    }

    /** 只报告记下的门面，不把未复核的出口说成现在可用的路线。 */
    private static void portals(JsonObject json, List<RememberedPortal> all, SceneSelf self,
            String dimension, Integer radius, int budget) {
        var nearby = all.stream()
                .filter(p -> radius == null || sameDimension(p.position(), dimension)
                        && (self == null || SceneView.distance(self, p.position()) <= radius))
                .sorted(Comparator.comparingInt(p -> self != null && sameDimension(p.position(), dimension)
                        ? SceneView.distance(self, p.position()) : Integer.MAX_VALUE)).toList();
        JsonArray list = new JsonArray();
        for (var portal : nearby) {
            var face = portal.face();
            JsonObject item = new JsonObject();
            item.add("entrance", point(portal.dimension(), face.entrance()));
            item.add("normal", point(null, face.normal()));
            item.add("exit", point(face.dimension(), face.exit()));
            item.add("outward", point(null, face.outward()));
            item.addProperty("scale", face.scale());
            item.addProperty("recorded_at", portal.recordedAt().toString());
            budget -= COMPACT.toJson(item).length() + 2;
            if (budget < 0) break;
            list.add(item);
        }
        json.add("portals", list);
        if (list.size() < nearby.size()) json.addProperty("portals_total", nearby.size());
    }

    private static JsonObject point(String dimension, Vec3 point) {
        JsonObject json = new JsonObject();
        if (dimension != null) json.addProperty("dimension", dimension);
        json.addProperty("x", point.x);
        json.addProperty("y", point.y);
        json.addProperty("z", point.z);
        return json;
    }

    // 同时输出 records 与 network_stock 时，为近处的容器与产地记录最多预留一半预算，避免超长网络存货挤空全部 records。
    private static int reserveForRecords(WorldMemory memory, List<MemoryRecord> filtered, SceneSelf self, String dimension,
            ContainerOrigin containerOrigin) {
        if (filtered.isEmpty()) return 0;
        int cap = MAX_VIEW_CHARS / 2;
        int total = 64;
        for (MemoryRecord entry : filtered) {
            total += COMPACT.toJson(recordAtBase(memory, entry, self, dimension, containerOrigin)).length() + 2;
            if (total >= cap) return cap;
        }
        return total;
    }

    /** 这一节这回出不出：没点名任何节（null）就全部六节都出。 */
    private static boolean serves(Set<String> sections, String section) {
        return sections == null || sections.contains(section);
    }

    private record NamedEntry(String name, String kind, WorldPosition position) {}

    /** 每次按角色当下位置说明距离，离开基地时不把主基地误报成脚下。 */
    public static void showBases(JsonObject view, WorldMemory memory, SceneSelf self, String dimension) {
        List<RememberedBase> bases = memory.bases();
        if (bases.isEmpty()) return;
        JsonArray list = new JsonArray();
        for (RememberedBase base : bases) {
            JsonObject item = new JsonObject();
            item.addProperty("name", base.name());
            item.addProperty("status", SceneView.lower(base.status()));
            item.add("center", SceneView.position(base.center()));
            item.addProperty("radius", base.radius());
            if (self != null && sameDimension(base.center(), dimension)) {
                item.addProperty("distance", SceneView.distance(self, base.center()));
            }
            list.add(item);
        }
        view.add("bases", list);
        if (self != null && dimension != null) {
            WorldPosition here = new WorldPosition((int) Math.floor(self.x()), (int) Math.floor(self.y()),
                    (int) Math.floor(self.z()), dimension);
            memory.baseAt(here, dimension).ifPresent(base -> view.addProperty("current_base", base.name()));
        }
        // 只解释游戏给出的重生点，保留原有确认程度，不用主基地猜重生点。
        if (view.has("respawn")) {
            JsonObject spot = view.getAsJsonObject("respawn");
            if (spot.has("dimension")) {
                WorldPosition at = new WorldPosition(spot.get("x").getAsInt(), spot.get("y").getAsInt(),
                        spot.get("z").getAsInt(), spot.get("dimension").getAsString());
                memory.baseAt(at, dimension).ifPresent(base -> spot.addProperty("base", base.name()));
            }
        }
    }

    private static JsonArray namedPlaces(WorldMemory memory, SceneSelf self, String dimension,
            Predicate<String> includeBuilding, Predicate<String> includeMachine) {
        Map<String, NamedEntry> merged = new LinkedHashMap<>();
        memory.places().forEach((name, pos) -> merged.put("place:" + name, new NamedEntry(name, "place", pos)));
        for (MemoryRecord record : memory.allRecords()) {
            if ((record.kind() == MemoryKind.BUILDING || record.kind() == MemoryKind.MACHINE)
                    && record.blockType() != null && !record.blockType().isBlank()) {
                String name = record.blockType();
                // 在合并覆盖同名 place 之前先过滤掉无名自动档与无效档案，避免把同地点的真实 place 记录一并删掉。
                if (record.kind() == MemoryKind.BUILDING
                        && (isAutoNamedBuilding(name) || !includeBuilding.test(name))) {
                    continue;
                }
                if (record.kind() == MemoryKind.MACHINE
                        && (isAutoNamedMachine(name) || !includeMachine.test(name))) {
                    continue;
                }
                String kind = SceneView.lower(record.kind());
                NamedEntry plain = merged.get("place:" + name);
                if (plain != null && MemoryRecord.sameSpot(plain.position(), record.position())) {
                    merged.remove("place:" + name);
                }
                merged.put(kind + ":" + name, new NamedEntry(name, kind, record.position()));
            }
        }
        List<NamedEntry> entries = new ArrayList<>(merged.values());
        entries.sort(Comparator
                .<NamedEntry>comparingInt(entry -> sameDimension(entry.position(), dimension) ? 0 : 1)
                .thenComparingInt(entry -> self != null && sameDimension(entry.position(), dimension)
                        ? SceneView.distance(self, entry.position()) : 0)
                .thenComparing(NamedEntry::name));
        JsonArray list = new JsonArray();
        for (NamedEntry entry : entries) {
            JsonObject item = new JsonObject();
            item.addProperty("name", entry.name());
            item.addProperty("kind", entry.kind());
            memory.baseAt(entry.position(), dimension).ifPresent(base -> item.addProperty("base", base.name()));
            item.add("position", SceneView.position(entry.position()));
            if (self != null && sameDimension(entry.position(), dimension)) {
                item.addProperty("distance", SceneView.distance(self, entry.position()));
            }
            list.add(item);
        }
        return list;
    }

    private static JsonArray regions(List<RememberedRegion> remembered) {
        JsonArray regions = new JsonArray();
        for (RememberedRegion region : remembered) {
            JsonObject item = new JsonObject();
            item.addProperty("name", region.name());
            item.add("center", SceneView.position(region.center()));
            item.addProperty("radius", region.radiusBlocks());
            regions.add(item);
        }
        return regions;
    }

    // 渲染已标注的箱式加工站：同维度优先、按投料口由近到远排序，列出名字、途径、进出料口与排除列表。
    private static JsonArray stations(WorldMemory memory, SceneSelf self, String dimension) {
        List<RememberedStation> remembered = memory.stations();
        List<RememberedStation> sorted = new ArrayList<>(remembered);
        if (self != null) {
            sorted.sort(Comparator
                    .<RememberedStation>comparingInt(station -> sameDimension(station.input(), dimension) ? 0 : 1)
                    .thenComparingInt(station -> sameDimension(station.input(), dimension)
                            ? SceneView.distance(self, station.input()) : 0)
                    .thenComparing(RememberedStation::name));
        }
        JsonArray list = new JsonArray();
        for (RememberedStation station : sorted) {
            JsonObject item = new JsonObject();
            item.addProperty("name", station.name());
            item.addProperty("via", station.via());
            memory.baseAt(station.input(), dimension).ifPresent(base -> item.addProperty("base", base.name()));
            item.add("input", SceneView.position(station.input()));
            memory.baseAt(station.output(), dimension).ifPresent(base -> item.addProperty("output_base", base.name()));
            item.add("output", SceneView.position(station.output()));
            JsonArray excluded = new JsonArray();
            station.exclude().forEach(excluded::add);
            item.add("exclude", excluded);
            if (self != null && sameDimension(station.input(), dimension)) {
                item.addProperty("distance", SceneView.distance(self, station.input()));
            }
            list.add(item);
        }
        return list;
    }

    private static JsonArray places(WorldMemory memory, SceneSelf self, String dimension) {
        Map<String, WorldPosition> places = memory.places();
        List<Map.Entry<String, WorldPosition>> entries = new ArrayList<>(places.entrySet());
        if (self != null) {
            entries.sort(Comparator
                    .<Map.Entry<String, WorldPosition>>comparingInt(
                            entry -> sameDimension(entry.getValue(), dimension) ? 0 : 1)
                    .thenComparingInt(entry -> sameDimension(entry.getValue(), dimension)
                            ? SceneView.distance(self, entry.getValue()) : 0)
                    .thenComparing(Map.Entry::getKey));
        }
        JsonArray list = new JsonArray();
        for (Map.Entry<String, WorldPosition> entry : entries) {
            JsonObject item = new JsonObject();
            item.addProperty("name", entry.getKey());
            memory.baseAt(entry.getValue(), dimension).ifPresent(base -> item.addProperty("base", base.name()));
            item.add("position", SceneView.position(entry.getValue()));
            if (self != null && sameDimension(entry.getValue(), dimension)) {
                item.addProperty("distance", SceneView.distance(self, entry.getValue()));
            }
            list.add(item);
        }
        return list;
    }

    // 详细记忆也标明所属基地，读到旧库存时能区分回访与日常备料。
    private static JsonObject recordAtBase(WorldMemory memory, MemoryRecord entry, SceneSelf self, String dimension,
            ContainerOrigin origin) {
        JsonObject result = record(entry, self, dimension, origin);
        memory.baseAt(entry.position(), dimension).ifPresent(base -> result.addProperty("base", base.name()));
        return result;
    }

    static JsonObject record(MemoryRecord record, SceneSelf self, Function<WorldPosition, String> lastModifier) {
        return record(record, self, null, fromLegacyModifier(lastModifier));
    }

    static JsonObject record(MemoryRecord record, SceneSelf self, String dimension,
            ContainerOrigin containerOrigin) {
        JsonObject item = new JsonObject();
        item.addProperty("kind", SceneView.lower(record.kind()));
        if (record.blockType() != null) item.addProperty("block", record.blockType());
        item.add("position", SceneView.position(record.position()));
        if (self != null && sameDimension(record.position(), dimension)) {
            item.addProperty("distance", SceneView.distance(self, record.position()));
        }
        // 容器记录统一带 whose、last_modified_by（仅 player 时）与 opened_by_self。
        if (record.kind() == MemoryKind.CONTAINER && containerOrigin != null) {
            writeContainerOrigin(item, containerOrigin.of(record.position(), record.blockType(), record.openedBefore()));
        }
        if (record.contents() != null) {
            JsonArray contents = new JsonArray();
            record.contents().forEach(contents::add);
            item.add("contents", contents);
        }
        item.addProperty("origin", SceneView.lower(record.origin()));
        item.addProperty("recorded_at", record.recordedAt().toString());
        return item;
    }

    static boolean sameDimension(WorldPosition position, String currentDimension) {
        return position.dimension() == null || currentDimension == null
                || position.dimension().equals(currentDimension);
    }
}
