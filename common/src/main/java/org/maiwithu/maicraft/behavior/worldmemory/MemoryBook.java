// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.worldmemory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/**
 * 一册记忆：一个世界里的全部记忆记录，加上按名字记住的地点（家、床这类）、记住的区域（玩家的地盘）
 * 与人工标注的箱式加工站（投料与取货容器）。
 *
 * <p>它是一次修改的最小单位：每次记住或忘记都整册重新编码存盘，避免半新半旧的记忆。
 */
record MemoryBook(List<MemoryRecord> records, Map<String, WorldPosition> places,
        Map<String, RememberedRegion> regions, Map<String, RememberedStation> stations,
        List<RememberedPortal> portals) {

    MemoryBook {
        records = List.copyOf(records);
        places = Map.copyOf(places);
        regions = Map.copyOf(regions);
        portals = List.copyOf(portals);
        stations = stations == null ? Map.of() : Map.copyOf(stations);
    }

    MemoryBook(List<MemoryRecord> records, Map<String, WorldPosition> places,
            Map<String, RememberedRegion> regions) {
        this(records, places, regions, Map.of(), List.of());
    }

    static MemoryBook empty() {
        return new MemoryBook(List.of(), Map.of(), Map.of(), Map.of(), List.of());
    }

    /**
     * 记下或更新一条记忆：说的是同一个东西的已有记录（同一片产地可能早先记了好几条）按先后并成一条，
     * 再并进这次的观察（来源取更强、确认过的内容覆盖），放回册子；别的记录不动。
     */
    MemoryBook withRecord(MemoryRecord incoming) {
        List<MemoryRecord> next = new ArrayList<>();
        MemoryRecord earlier = null;
        for (MemoryRecord existing : records) {
            if (existing.sameThing(incoming)) {
                earlier = earlier == null ? existing : earlier.mergedWith(existing);
            } else {
                next.add(existing);
            }
        }
        next.add(earlier == null ? incoming : earlier.mergedWith(incoming));
        return new MemoryBook(next, places, regions, stations, portals);
    }

    /**
     * 把册子里说的是同一个东西的记录并成一条：同一片产地按片认之前存下的记忆里，
     * 同一片树林可能记了上百条，读进来时收拢一次，之后的查询和存盘都只看并好的。没有可并的原册返回。
     */
    MemoryBook withDuplicatesMerged() {
        MemoryBook merged = new MemoryBook(List.of(), places, regions, stations, portals);
        for (MemoryRecord record : records) {
            merged = merged.withRecord(record);
        }
        return merged.records().size() == records.size() ? this : merged;
    }

    /** 门的正反面可以在同一格，更新门面时保留其余所有世界记忆。 */
    MemoryBook withPortals(List<RememberedPortal> seen) {
        return new MemoryBook(records, places, regions, stations, seen);
    }

    /** 记住一个按名字叫的地点；同名地点用新位置覆盖旧位置。 */
    MemoryBook withPlace(String name, WorldPosition position) {
        var next = new HashMap<>(places);
        next.put(name, position);
        return new MemoryBook(records, next, regions, stations, portals);
    }

    /** 记住一块区域；同名区域用新范围覆盖旧范围。 */
    MemoryBook withRegion(RememberedRegion region) {
        var next = new HashMap<>(regions);
        next.put(region.name(), region);
        return new MemoryBook(records, places, next, stations, portals);
    }

    /** 记住一座命名箱式加工站；同名覆盖。 */
    MemoryBook withStation(RememberedStation station) {
        var next = new HashMap<>(stations);
        next.put(station.name(), station);
        return new MemoryBook(records, places, regions, next, portals);
    }

    /** 忘掉一条记忆：那个东西搬走了、不见了，留着只会误导。其他记忆不动；原本没有则返回原册。 */
    MemoryBook without(MemoryKind kind, WorldPosition position) {
        List<MemoryRecord> next = new ArrayList<>(records.size());
        boolean removed = false;
        for (MemoryRecord record : records) {
            if (record.kind() == kind && MemoryRecord.sameSpot(record.position(), position)) {
                removed = true;
            } else {
                next.add(record);
            }
        }
        return removed ? new MemoryBook(next, places, regions, stations, portals) : this;
    }

    /** 批量忘掉同一类、多格位置的失效记忆（如已加载区块确认被拆掉的多只容器），未命中任何一条时返回原册。 */
    MemoryBook withoutAll(MemoryKind kind, List<WorldPosition> positions) {
        if (positions == null || positions.isEmpty()) return this;
        List<MemoryRecord> next = new ArrayList<>(records.size());
        boolean removed = false;
        for (MemoryRecord record : records) {
            if (record.kind() == kind && anySameSpot(record.position(), positions)) {
                removed = true;
            } else {
                next.add(record);
            }
        }
        return removed ? new MemoryBook(next, places, regions, stations, portals) : this;
    }

    private static boolean anySameSpot(WorldPosition target, List<WorldPosition> positions) {
        for (WorldPosition pos : positions) {
            if (MemoryRecord.sameSpot(target, pos)) return true;
        }
        return false;
    }

    /** 忘掉一块区域：地界变了或记错了，留着只会把能干活的格子一直锁住。其他记忆不动。 */
    MemoryBook withoutRegion(String name) {
        var next = new HashMap<>(regions);
        next.remove(name);
        return new MemoryBook(records, places, next, stations, portals);
    }

    /** 忘掉一座命名箱式加工站；名字没记过时原册返回。 */
    MemoryBook withoutStation(String name) {
        if (!stations.containsKey(name)) return this;
        var next = new HashMap<>(stations);
        next.remove(name);
        return new MemoryBook(records, places, regions, next, portals);
    }

    /** 忘掉一个按名字记的地点：名字没记过时原册返回，别的记忆不动。 */
    MemoryBook withoutPlace(String name) {
        if (!places.containsKey(name)) return this;
        var next = new HashMap<>(places);
        next.remove(name);
        return new MemoryBook(records, next, regions, stations, portals);
    }

    /**
     * 按范围清掉一片失效记忆：清掉落在范围内的命名地点与容器、工作站、产地线索；
     * 圈的地盘、标注的箱式加工站、建筑档案、机器档案与还没收回的临时方块原样保留。
     */
    AreaRemoval withoutArea(Predicate<WorldPosition> inArea) {
        var keptPlaces = new HashMap<String, WorldPosition>();
        List<WorldMemory.ForgottenPlace> removedPlaces = new ArrayList<>();
        for (Map.Entry<String, WorldPosition> entry : places.entrySet()) {
            if (inArea.test(entry.getValue())) {
                removedPlaces.add(new WorldMemory.ForgottenPlace(entry.getKey(), entry.getValue()));
            } else {
                keptPlaces.put(entry.getKey(), entry.getValue());
            }
        }
        removedPlaces.sort(Comparator.comparing(WorldMemory.ForgottenPlace::name));
        List<MemoryRecord> keptRecords = new ArrayList<>(records.size());
        int containers = 0;
        int workstations = 0;
        int sites = 0;
        for (MemoryRecord record : records) {
            boolean removable = (record.kind() == MemoryKind.CONTAINER
                    || record.kind() == MemoryKind.WORKSTATION
                    || record.kind() == MemoryKind.SITE)
                    && inArea.test(record.position());
            if (!removable) {
                keptRecords.add(record);
            } else if (record.kind() == MemoryKind.CONTAINER) {
                containers++;
            } else if (record.kind() == MemoryKind.WORKSTATION) {
                workstations++;
            } else {
                sites++;
            }
        }
        boolean changed = !removedPlaces.isEmpty() || keptRecords.size() != records.size();
        MemoryBook next = changed ? new MemoryBook(keptRecords, keptPlaces, regions, stations, portals) : this;
        return new AreaRemoval(next, new WorldMemory.AreaForgotten(removedPlaces, containers, workstations, sites), changed);
    }

    record AreaRemoval(MemoryBook book, WorldMemory.AreaForgotten forgotten, boolean changed) {}
}
