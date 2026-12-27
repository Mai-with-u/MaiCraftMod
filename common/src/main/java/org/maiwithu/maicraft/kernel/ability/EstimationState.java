// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.ability;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiPredicate;

import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/**
 * 估算推演中的变化：前面几步按估算做成以后，背包里大致会多出什么、人会在哪、已经花了多少刻、
 * 身上的工具被磨掉多少耐久与现做过几把。
 * 只给估算往下推演用，不改真实背包、世界记忆、任务或任何游戏现场；不可变，每加一笔返回新的一份。
 *
 * <p>位置为空表示还没有推演过（仍按此刻角色所在的位置起算）；有位置时带着可能偏出的范围，
 * 终点不明时保留原中心和已经扩大的范围，不把角色当成回到了出发点。
 */
public final class EstimationState {

    /**
     * 推演里留在世界的设施：方块类型、所在位置，以及设施上正在做的一批。
     * 用完收回的设施不记；{@code batch} 为空表示这台设施眼下没有推演里记着的在做批次。
     */
    public record Station(String blockType, WorldPosition at, Batch batch) {

        public Station {
            Objects.requireNonNull(blockType, "blockType");
            Objects.requireNonNull(at, "at");
        }

        /** 没在做事的设施。 */
        public Station(String blockType, WorldPosition at) {
            this(blockType, at, null);
        }

        /** 这台设施上有没有推演中在做的一批。 */
        public boolean making() {
            return batch != null;
        }

        /** 同一台设施上的这批做完取走，清掉批次只留位置。 */
        public Station collected() {
            return new Station(blockType, at);
        }

        /**
         * 设施上正在做的一批：这批的标识、做完出什么（按物品写法）、出几件、什么时候做完。
         * 内核不解释批次在做什么、也不判断两批是不是同一批；标识与成品写法怎么比对，由调用方按自己的领域规则定。
         */
        public record Batch(String id, String productSpecifier, int productCount, long readyAtElapsedTicks) {

            public Batch {
                Objects.requireNonNull(id, "id");
                Objects.requireNonNull(productSpecifier, "productSpecifier");
                if (productCount <= 0) {
                    throw new IllegalArgumentException("在做的一批件数至少为 1：" + productCount);
                }
                if (readyAtElapsedTicks < 0) {
                    throw new IllegalArgumentException("完成时刻不能为负：" + readyAtElapsedTicks);
                }
            }
        }
    }

    private static final EstimationState EMPTY =
            new EstimationState(Map.of(), null, 0, 0, List.of(), Map.of(), Map.of());

    /** 物品写法（具体物品 ID，或标签写法）到净变化件数的对应；只记非零的。 */
    private final Map<String, Long> itemChanges;
    /** 推演到的位置中心；null 表示还没有终点推演。 */
    private final WorldPosition position;
    /** 实际位置可能偏离中心的最大格数；确切位置为 0。 */
    private final double positionSpreadBlocks;
    /** 从第一次估算起已经推演过的游戏刻数。 */
    private final long elapsedTicks;
    /** 推演里留在世界的设施；同一方块类型只留最新的位置。 */
    private final List<Station> stations;
    /** 推演里各件工具（按物品写法）已经被磨掉的耐久点数；没记的不在其中，按 0 读。 */
    private final Map<String, Integer> toolWear;
    /** 推演里各件工具（按物品写法）耐久不够时现做的把数；挖完手上已是新做那把，读剩余时按满耐久补回。 */
    private final Map<String, Integer> toolsMade;

    private EstimationState(Map<String, Long> itemChanges, WorldPosition position, double positionSpreadBlocks,
            long elapsedTicks, List<Station> stations, Map<String, Integer> toolWear, Map<String, Integer> toolsMade) {
        this.itemChanges = Map.copyOf(itemChanges);
        this.position = position;
        this.positionSpreadBlocks = positionSpreadBlocks;
        this.elapsedTicks = elapsedTicks;
        this.stations = List.copyOf(stations);
        this.toolWear = Map.copyOf(toolWear);
        this.toolsMade = Map.copyOf(toolsMade);
    }

    public static EstimationState empty() {
        return EMPTY;
    }

    /** 估算里前面某一步会多出几件这种物品（写标签时按标签写法存）。 */
    public EstimationState plus(String itemSpecifier, int count) {
        if (count <= 0) return this;
        Map<String, Long> next = new LinkedHashMap<>(itemChanges);
        // 多个步骤的总件数可能比一张要货单多，合并时不能翻成负数。
        next.merge(itemSpecifier, (long) count, Long::sum);
        return new EstimationState(next, position, positionSpreadBlocks, elapsedTicks, stations, toolWear, toolsMade);
    }

    /**
     * 在推演里的物品账上记一笔净变化：正数表示多出、负数表示用掉。
     * 同类的旧账先按正负抵消（例如前一步拿到原木，这一步合成把它用掉），抵不完的才落在本次写法上；
     * 是否属于同一类由调用方按物品与标签的规则判断，内核不认具体物品。
     */
    public EstimationState change(String itemSpecifier, long delta, BiPredicate<String, String> sameKind) {
        if (delta == 0) return this;
        Map<String, Long> next = new LinkedHashMap<>(itemChanges);
        long left = delta;
        for (var entry : new ArrayList<>(next.entrySet())) {
            if (left == 0) break;
            long value = entry.getValue();
            if (!sameKind.test(entry.getKey(), itemSpecifier)) continue;
            if (left < 0 && value > 0) {
                long take = Math.min(-left, value);
                next.put(entry.getKey(), value - take);
                left += take;
            } else if (left > 0 && value < 0) {
                long give = Math.min(left, -value);
                next.put(entry.getKey(), value + give);
                left -= give;
            }
        }
        if (left != 0) {
            long merged = next.getOrDefault(itemSpecifier, 0L) + left;
            if (merged == 0) next.remove(itemSpecifier); else next.put(itemSpecifier, merged);
        }
        next.values().removeIf(value -> value == 0);
        return new EstimationState(next, position, positionSpreadBlocks, elapsedTicks, stations, toolWear, toolsMade);
    }

    /** 取货单里相邻两样与两步之间按同一规则结算。未知库存不能当材料，已摆的设施留给后面复用。 */
    public EstimationState applyChanges(GoalEstimate estimate, BiPredicate<String, String> sameKind) {
        if (!estimate.effort().timed() || estimate.stillLooking() || estimate.uncertainQuantity()) return this;
        EstimationState after = this;
        for (var entry : estimate.stockChanges().entrySet()) {
            after = after.change(entry.getKey(), entry.getValue(), sameKind);
        }
        for (Station station : estimate.stations()) after = after.withStation(station);
        // 这一步挖方块磨掉的耐久与现做的把数也记进推演账：后面步骤再用这件工具时按累计磨损换算剩余。
        for (var entry : estimate.toolWear().entrySet()) {
            after = after.addToolWear(entry.getKey(), entry.getValue(), estimate.toolsMade().getOrDefault(entry.getKey(), 0));
        }
        return after;
    }

    /** 前面估算会多出的东西各是多少件；没有时为空。 */
    public Map<String, Long> itemChanges() {
        return itemChanges;
    }

    /** 推演里这件工具（按物品写法）已经被磨掉的耐久点数；账里没记过（前面步骤没用过它）为 0。 */
    public int toolWear(String toolSpecifier) {
        return toolWear.getOrDefault(toolSpecifier, 0);
    }

    /** 推演里这件工具（按物品写法）耐久不够时现做的把数；账里没记过为 0。 */
    public int toolsMade(String toolSpecifier) {
        return toolsMade.getOrDefault(toolSpecifier, 0);
    }

    /**
     * 记一笔工具耐久账：这一步把这件工具磨掉这么多耐久、耐久不够时现做了几把；同一件工具的账接着累加。
     * 记磨损不记剩余，几段账相加才不会漏掉前面几段磨掉的；「还剩多少」由读的一方拿真身与这两笔换算。
     */
    public EstimationState addToolWear(String toolSpecifier, int wornUses, int made) {
        if (wornUses == 0 && made == 0) return this;
        Map<String, Integer> nextWear = new LinkedHashMap<>(toolWear);
        Map<String, Integer> nextMade = new LinkedHashMap<>(toolsMade);
        if (wornUses != 0) nextWear.merge(toolSpecifier, wornUses, Integer::sum);
        if (made != 0) nextMade.merge(toolSpecifier, made, Integer::sum);
        return new EstimationState(itemChanges, position, positionSpreadBlocks, elapsedTicks, stations,
                nextWear, nextMade);
    }

    public long extra(String itemSpecifier) {
        return itemChanges.getOrDefault(itemSpecifier, 0L);
    }

    /** 前面步骤做完以后估算到的位置中心；还没有推演过时为空，调用方按真实现场起算。 */
    public Optional<WorldPosition> position() {
        return Optional.ofNullable(position);
    }

    /** 实际位置可能偏离位置中心的最大格数；确切位置与还没有推演过时为 0。 */
    public double positionSpreadBlocks() {
        return positionSpreadBlocks;
    }

    /** 前面的步骤一共估算要花多少游戏刻。 */
    public long elapsedTicks() {
        return elapsedTicks;
    }

    /** 推演里留在世界的设施各在哪；用完收回的设施不在里面。 */
    public List<Station> stations() {
        return stations;
    }

    /** 推演里各件工具已经被磨掉的耐久点数（按物品写法）；给后面步骤备工具的判断读，不对外写出。 */
    public Map<String, Integer> toolWear() {
        return toolWear;
    }

    /** 推演里各件工具耐久不够时现做的把数（按物品写法）；不对外写出。 */
    public Map<String, Integer> toolsMade() {
        return toolsMade;
    }

    /** 推演里这种方块类型的设施在哪；没有时为空。 */
    public Optional<Station> station(String blockType) {
        return stations.stream().filter(station -> station.blockType().equals(blockType)).findFirst();
    }

    /** 记下一台留在世界的设施；同一种方块只留它，位置换成这一台。 */
    public EstimationState withStation(Station station) {
        Objects.requireNonNull(station, "station");
        List<Station> next = new ArrayList<>(stations);
        next.removeIf(existing -> existing.blockType().equals(station.blockType()));
        next.add(station);
        return new EstimationState(itemChanges, position, positionSpreadBlocks, elapsedTicks, next, toolWear, toolsMade);
    }

    /**
     * 接着这一步的估算终点往下推：位置与范围换成终点，耗时累加上这一步的估算刻数。
     * 这一步没推演出终点（例如弄不到、没估完）时保持原来的位置和范围，只累加说得准的耗时。
     */
    public EstimationState advance(GoalEstimate.Ending ending) {
        if (ending == null) return this;
        WorldPosition nextPosition = ending.at() != null ? ending.at() : position;
        double nextSpread = ending.at() != null ? ending.withinBlocks()
                : (nextPosition == null ? 0 : positionSpreadBlocks);
        long nextElapsed = Math.addExact(elapsedTicks, ending.ticks());
        if (nextPosition == position && nextSpread == positionSpreadBlocks && nextElapsed == elapsedTicks) return this;
        return new EstimationState(itemChanges, nextPosition, nextSpread, nextElapsed, stations, toolWear, toolsMade);
    }

    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof EstimationState state)) return false;
        return elapsedTicks == state.elapsedTicks
                && Double.compare(positionSpreadBlocks, state.positionSpreadBlocks) == 0
                && itemChanges.equals(state.itemChanges)
                && Objects.equals(position, state.position)
                && stations.equals(state.stations)
                && toolWear.equals(state.toolWear)
                && toolsMade.equals(state.toolsMade);
    }

    @Override public int hashCode() {
        return Objects.hash(itemChanges, position, positionSpreadBlocks, elapsedTicks, stations, toolWear, toolsMade);
    }
}
