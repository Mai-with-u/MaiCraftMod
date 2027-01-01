// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.inventory.containers;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

import org.maiwithu.maicraft.behavior.worldmemory.MemoryKind;
import org.maiwithu.maicraft.behavior.worldmemory.MemoryRecord;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.BlockVisibilityTable;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/**
 * 记得的容器里眼下还在的：一条"这里有只箱子"的记忆，角色亲眼看见那一格、现场却是别的东西，
 * 这条记忆就与现场对不上——当场从记忆里划掉，不再给取物、存物的路线引路，
 * 不然每一条要翻箱子的路都先奔着一个不存在的格子去（实机备床被一条坐标早已不对的
 * 记得箱拖着，十二种做法轮着走同一个死格子，临时任务迟迟收不了场）。
 *
 * <p>这是记忆不是事实的核对纪律：只有亲眼看清的格子才能证明记忆过时；格子只是加载着、
 * 被墙挡住或离得看不见时，读不到现场，记忆先算数，到场再核对。划掉的记忆如果箱子还在，
 * 感知看见后会重新记下，不丢事实。
 */
public final class StandingContainers {

    /**
     * 亲眼看清的格子读取接口：只有此刻从角色眼睛不带遮挡地看见、且属于当前维度的已加载格，
     * 才给出此刻的方块 ID；看不见、跨维度或没加载一律给空，避免拿墙后的事实误删记忆或构造候选。
     */
    public interface ReadsCells {
        /** 亲眼看清的那一格此刻是什么方块；没看清或看不了时返回空。 */
        Optional<String> blockIdAt(WorldPosition at);

        /** 按给定的观看判断读格子：加载、同维度、看得见三样都成立才给出当前方块 ID。 */
        static ReadsCells seenBy(Supplier<PlayerContext> player, BiPredicate<Player, BlockPos> visible) {
            Objects.requireNonNull(player, "player");
            Objects.requireNonNull(visible, "visible");
            return at -> {
                PlayerContext current = player.get();
                if (current == null || current.player() == null || current.gameLevel() == null) {
                    return Optional.empty();
                }
                Level level = current.gameLevel();
                String currentDimension = level.dimension().location().toString();
                if (at == null || (at.dimension() != null && !at.dimension().equals(currentDimension))) {
                    return Optional.empty();
                }
                BlockPos cell = new BlockPos(at.x(), at.y(), at.z());
                if (!level.isLoaded(cell) || !visible.test(current.player(), cell)) {
                    return Optional.empty();
                }
                BlockState state = level.getBlockState(cell);
                return Optional.of(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
            };
        }

        /** 一次性读世界记忆视图等请求：当刻从眼睛现算看得见与否，不依赖感知是否已驱动结论表。 */
        static ReadsCells seenNow(Supplier<PlayerContext> player) {
            return seenBy(player, BlockVisibilityTable::evaluate);
        }
    }

    private final WorldMemory memory;
    private final ReadsCells cells;
    /** 哪些方块 ID 算容器：按设施分类认（原版加联动证明过的），现场方块对不对按它判。 */
    private final Predicate<String> isContainer;

    public StandingContainers(WorldMemory memory, ReadsCells cells, Predicate<String> isContainer) {
        this.memory = memory;
        this.cells = cells;
        this.isContainer = isContainer;
    }

    /**
     * 给定范围里眼下还成立的记得容器，近的在前（与记忆查询同一把尺子）；
     * 到得了的格子现场对不上的，划掉后不给。
     */
    public List<MemoryRecord> near(WorldPosition center, double radiusBlocks) {
        return near(center, radiusBlocks, true);
    }

    // 询价只筛掉与可见现场不符的旧记录。真正观察或前往取货时才划掉记录。
    List<MemoryRecord> near(WorldPosition center, double radiusBlocks, boolean updateMemory) {
        return memory.recordsNear(center, radiusBlocks).stream()
                .filter(record -> record.kind() == MemoryKind.CONTAINER)
                .filter(record -> stillThere(record, updateMemory))
                .toList();
    }

    /** 腾背包自动挑箱子不回停用基地，点名存取仍能查原来的位置。 */
    List<MemoryRecord> forStorage(WorldPosition center, double radius) {
        return near(center, radius).stream()
                .filter(record -> !memory.inRetiredBase(record.position(), center.dimension())).toList();
    }

    /** 指定那一格的记得容器：现场对不上的划掉并给空；没加载的按记忆给，到场再核对。 */
    public Optional<MemoryRecord> at(WorldPosition position) {
        return memory.recordAt(MemoryKind.CONTAINER, position).filter(record -> stillThere(record, true));
    }

    /** 扫一遍世界记忆里的全部容器记录：区块已加载且现场确认已不再是该容器的，当场从记忆里淘汰；未加载区块原样保留。 */
    public void pruneLoaded() {
        for (MemoryRecord record : List.copyOf(memory.allRecords())) {
            if (record.kind() == MemoryKind.CONTAINER) {
                stillThere(record, true);
            }
        }
    }

    // 现场核对：只有亲眼看清那一格时才按此刻的方块判——不是容器、或不是记下的那种，这条记忆已错，划掉；
    // 记忆里没记方块类型的按"这里是容器就算数"认（开箱时以现场为准）。被挡住或没加载给不了现场，记忆先算数。
    private boolean stillThere(MemoryRecord record, boolean updateMemory) {
        String here = cells.blockIdAt(record.position()).orElse(null);
        if (here == null) return true;
        if (!isContainer.test(here) || (record.blockType() != null && !record.blockType().equals(here))) {
            // 到现场发现东西没了、搬走了，留着旧记录只会再骗一次：当场从记忆里划掉。
            if (updateMemory) memory.forget(MemoryKind.CONTAINER, record.position());
            return false;
        }
        return true;
    }
}
