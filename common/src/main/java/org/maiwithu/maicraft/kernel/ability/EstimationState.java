// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.ability;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.BiPredicate;

import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/**
 * 估算推演中的变化：前面几步按估算做成以后，背包里大致会多出什么、人会在哪、已经花了多少刻。
 * 只给估算往下推演用，不改真实背包、世界记忆、任务或任何游戏现场；不可变，每加一笔返回新的一份。
 *
 * <p>位置为空表示还没有推演过（仍按此刻角色所在的位置起算）；有位置时带着可能偏出的范围，
 * 终点不明时保留原中心和已经扩大的范围，不把角色当成回到了出发点。
 */
public final class EstimationState {

    /**
     * 推演里留在世界或正留在世界烧着的设施：方块类型、所在位置，以及正在烧的那一炉。
     * 工作台这类用完收回的不记；{@code recipeId} 为空表示这台设施眼下没在烧推演里记着的批次。
     */
    public record Station(String blockType, WorldPosition at, String recipeId, String resultSpecifier, int makes,
            long readyAtElapsedTicks) {

        public Station {
            Objects.requireNonNull(blockType, "blockType");
            Objects.requireNonNull(at, "at");
            if (recipeId == null && (resultSpecifier != null || makes != 0 || readyAtElapsedTicks != 0)) {
                throw new IllegalArgumentException("没有在烧的批次时不能带成品或完成时刻");
            }
            if (recipeId != null && (resultSpecifier == null || makes <= 0 || readyAtElapsedTicks < 0)) {
                throw new IllegalArgumentException("在烧的批次要有配方、成品、件数与非负完成时刻");
            }
        }

        /** 没在烧东西的设施。 */
        public Station(String blockType, WorldPosition at) {
            this(blockType, at, null, null, 0, 0);
        }

        /** 这台设施里有没有推演中还在烧的批次。 */
        public boolean cooking() {
            return recipeId != null;
        }

        /** 同一台设施烧完取走，清掉批次只留位置。 */
        public Station collected() {
            return new Station(blockType, at);
        }
    }

    private static final EstimationState EMPTY = new EstimationState(Map.of(), null, 0, 0, List.of(), Map.of());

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
    /** 推演里做完各步后身上各件工具（按物品写法）还剩多少耐久；没记的不在其中，调用方按真身算。 */
    private final Map<String, Integer> toolUsesLeft;

    private EstimationState(Map<String, Long> itemChanges, WorldPosition position, double positionSpreadBlocks,
            long elapsedTicks, List<Station> stations, Map<String, Integer> toolUsesLeft) {
        this.itemChanges = Map.copyOf(itemChanges);
        this.position = position;
        this.positionSpreadBlocks = positionSpreadBlocks;
        this.elapsedTicks = elapsedTicks;
        this.stations = List.copyOf(stations);
        this.toolUsesLeft = Map.copyOf(toolUsesLeft);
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
        return new EstimationState(next, position, positionSpreadBlocks, elapsedTicks, stations, toolUsesLeft);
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
        return new EstimationState(next, position, positionSpreadBlocks, elapsedTicks, stations, toolUsesLeft);
    }

    /** 取货单里相邻两样与两步之间按同一规则结算。未知库存不能当材料，已摆的设施留给后面复用。 */
    public EstimationState applyChanges(GoalEstimate estimate, BiPredicate<String, String> sameKind) {
        if (!estimate.effort().timed() || estimate.stillLooking() || estimate.uncertainQuantity()) return this;
        EstimationState after = this;
        for (var entry : estimate.stockChanges().entrySet()) {
            after = after.change(entry.getKey(), entry.getValue(), sameKind);
        }
        for (Station station : estimate.stations()) after = after.withStation(station);
        // 这一步挖方块磨掉的耐久也记进推演账：后面步骤再用这件工具时按扣过的算。
        for (var entry : estimate.toolUsesLeft().entrySet()) {
            after = after.withToolUsesLeft(entry.getKey(), entry.getValue());
        }
        return after;
    }

    /** 前面估算会多出的东西各是多少件；没有时为空。 */
    public Map<String, Long> itemChanges() {
        return itemChanges;
    }

    /**
     * 推演里做完前面步骤后这件工具（按物品写法）还剩多少耐久；推演账没记过（前面步骤没用过它）时为空，
     * 调用方按此刻真身算，不把没推演过的工具当成已经磨光。
     */
    public OptionalInt toolUsesLeft(String toolSpecifier) {
        Integer left = toolUsesLeft.get(toolSpecifier);
        return left == null ? OptionalInt.empty() : OptionalInt.of(left);
    }

    /** 记下一笔：这一步做完，这件工具还剩这么多耐久；同一件工具按最新的一步算。 */
    public EstimationState withToolUsesLeft(String toolSpecifier, int usesLeft) {
        if (toolUsesLeft.get(toolSpecifier) != null && toolUsesLeft.get(toolSpecifier) == usesLeft) return this;
        Map<String, Integer> next = new LinkedHashMap<>(toolUsesLeft);
        next.put(toolSpecifier, usesLeft);
        return new EstimationState(itemChanges, position, positionSpreadBlocks, elapsedTicks, stations, next);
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

    /** 推演里留在世界的设施各在哪；用完收回的临时工作台不在里面。 */
    public List<Station> stations() {
        return stations;
    }

    /** 推演里做完各步后身上各件工具还剩多少耐久；给后面步骤备工具的判断读，不对外写出。 */
    public Map<String, Integer> toolUsesLeft() {
        return toolUsesLeft;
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
        return new EstimationState(itemChanges, position, positionSpreadBlocks, elapsedTicks, next, toolUsesLeft);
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
        return new EstimationState(itemChanges, nextPosition, nextSpread, nextElapsed, stations, toolUsesLeft);
    }

    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof EstimationState state)) return false;
        return elapsedTicks == state.elapsedTicks
                && Double.compare(positionSpreadBlocks, state.positionSpreadBlocks) == 0
                && itemChanges.equals(state.itemChanges)
                && Objects.equals(position, state.position)
                && stations.equals(state.stations)
                && toolUsesLeft.equals(state.toolUsesLeft);
    }

    @Override public int hashCode() {
        return Objects.hash(itemChanges, position, positionSpreadBlocks, elapsedTicks, stations, toolUsesLeft);
    }
}
