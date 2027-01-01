// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.inventory.containers;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;

import net.minecraft.world.level.Level;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.animal.Cat;
import net.minecraft.world.level.block.AbstractChestBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

import org.maiwithu.maicraft.behavior.perception.FacilityKinds;
import org.maiwithu.maicraft.behavior.permission.ContainerWhose;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.worldmemory.MemoryKind;
import org.maiwithu.maicraft.behavior.worldmemory.MemoryRecord;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.game.world.BlockVisibilityTable;
import org.maiwithu.maicraft.game.world.ScanTargets;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/**
 * 找容器的读取接口：现场扫描出这一片看得见的容器方块，再把世界记忆里记过的并进来，
 * 按存东西挑选需要的事实（盖子上方、有没有猫坐着、开过没有）把每只候选读好。
 *
 * <p>扫描命中不等于亲眼看见：索引只说明区块里有这个方块，埋在地下、隔墙的箱子还要过
 * {@link BlockVisibilityTable} 的视线闸；看不见的命中既不进候选也不吞掉世界记忆里同一格的记录。
 * 记得的容器只在亲眼看清那一格、现场确实不再是它时才划掉，被遮挡时按记忆保留、到场再核对。
 * 明确给坐标只提供按记忆走到的目的地，不拿遮挡物后的方块读数验证那里有什么。
 *
 * <p>方块索引按维度补登记容器方块，之后每刻只花小预算；没扫完如实标出，"没扫完"不冒充"没有"。
 * 是不是别人的箱子、压住盖子的方块是不是别人放的，都问这个世界的那一份保护判断；
 * 盖子压不压得住按原版的规矩读：只有箱子类会被上方的实心方块压住，树叶、台阶压不住，木桶不看上方。
 */
public final class ClientSpotsContainers implements SpotsContainers {

    // 与附近搜索同一套预算：一刻扫不完就分刻扫，不冒充扫完。
    private static final int MAX_CHUNK_RADIUS = 4;
    private static final int BUILD_BUDGET = 4096;

    private final BlockScanService scans;
    private final Supplier<PlayerContext> context;
    private final WorldMemory memory;
    /** 容器方块按维度登记进扫描索引：去了下界、末地照样认得出那里的箱子。 */
    private final ScanTargets registered;
    /** 这个世界的保护判断：容器与压住盖子的方块是不是别人的。 */
    private final Protection protection;
    /** 设施分类：哪些方块算容器按标签认，模组的箱子也在内，末影箱不在内。 */
    private final FacilityKinds kinds;
    /** 方块看得见结论表：扫描命中的容器与记得的容器都按它核对视线，和观察、采掘同一条规矩。 */
    private final BlockVisibilityTable blockSight;
    private boolean lastScanComplete;

    public ClientSpotsContainers(BlockScanService scans, Supplier<PlayerContext> context, WorldMemory memory,
            Protection protection, FacilityKinds kinds, BlockVisibilityTable blockSight) {
        this.scans = Objects.requireNonNull(scans, "scans");
        this.context = Objects.requireNonNull(context, "context");
        this.kinds = Objects.requireNonNull(kinds, "kinds");
        this.memory = Objects.requireNonNull(memory, "memory");
        this.protection = Objects.requireNonNull(protection, "protection");
        this.blockSight = Objects.requireNonNull(blockSight, "blockSight");
        this.registered = new ScanTargets(scans);
    }

    @Override
    public List<ContainerChooser.Candidate> around(BlockPos center, int radius) {
        return around(center, radius, true);
    }

    // 同一只箱子无论刚看见还是凭记忆找到，按所在基地作相同判断。
    @Override public boolean retired(WorldPosition at) {
        PlayerContext current = context.get();
        String dimension = current == null || current.gameLevel() == null ? null
                : current.gameLevel().dimension().location().toString();
        return memory.inRetiredBase(at, dimension);
    }

    @Override public List<ContainerChooser.Candidate> preview(BlockPos center, int radius) {
        return around(center, radius, false);
    }

    // 同一批扫描与记忆分别供问价和现场取用，问价不写记忆。
    private List<ContainerChooser.Candidate> around(BlockPos center, int radius, boolean updateMemory) {
        PlayerContext current = context.get();
        Level level = current == null ? null : current.gameLevel();
        if (level == null || current.player() == null) {
            lastScanComplete = false;
            return List.of();
        }
        beginSight(level, current);
        Set<Block> kinds = containerBlocks();
        registered.ensure(level, kinds);
        var result = scans.query(level, center, kinds, Integer.MAX_VALUE,
                Math.min(MAX_CHUNK_RADIUS, Math.max(1, radius / 16 + 1)), BUILD_BUDGET);
        lastScanComplete = result.complete();
        List<ContainerChooser.Candidate> found = new ArrayList<>();
        Set<BlockPos> seen = new HashSet<>();
        for (BlockPos hit : visibleHits(result.hits(), center, radius,
                hit -> blockSight.visible(current.player(), hit))) {
            seen.add(hit);
            candidateFromWorld(level, hit, center).ifPresent(found::add);
        }
        // 世界记忆里记过的容器补进来：亲眼看清的按现场读，被挡住或没加载的按记忆读（到场还要核对）。
        // 记得的位置亲眼看清了、现场却不是那个容器：这条记忆已与现场对不上，按着它走只会白奔一趟，
        // 由 StandingContainers 当场从记忆里划掉，不再补进候选；看不见时不删、照记忆保留。
        for (MemoryRecord record : remembered(current)
                .near(positionOf(level, center), radius, updateMemory)) {
            BlockPos at = new BlockPos(record.position().x(), record.position().y(), record.position().z());
            if (seen.contains(at)) continue;
            if (level.isLoaded(at) && blockSight.visible(current.player(), at)) {
                candidateFromWorld(level, at, center).ifPresent(found::add);
            } else {
                found.add(candidateFromMemory(record, center));
            }
        }
        // 由近及远给出去，挑选的排序再按内容与空位细分。
        found.sort(Comparator.comparingDouble(candidate -> candidate.walkCost()));
        return List.copyOf(found);
    }

    /** 扫到的容器算不算在半径内：直线距离不超过半径，和世界记忆找附近记过的同一把尺子。 */
    static boolean withinRadius(BlockPos hit, BlockPos center, int radius) {
        return Math.sqrt(hit.distSqr(center)) <= radius;
    }

    /**
     * 扫描命中里能进候选的那几格：在半径内、而且从角色眼睛真看得见。
     * 索引命中只代表区块里有这个方块，地下或墙后的命中看不见，不得当成已知容器。
     */
    static List<BlockPos> visibleHits(List<BlockPos> hits, BlockPos center, int radius,
            Predicate<BlockPos> visible) {
        List<BlockPos> visibleHits = new ArrayList<>();
        for (BlockPos hit : hits) {
            if (!withinRadius(hit, center, radius)) continue;
            if (!visible.test(hit)) continue;
            visibleHits.add(hit);
        }
        return visibleHits;
    }

    @Override
    public boolean scanComplete() {
        return lastScanComplete;
    }

    @Override
    public Optional<ContainerChooser.Candidate> at(WorldPosition position) {
        PlayerContext current = context.get();
        Level level = current == null ? null : current.gameLevel();
        if (level == null || current.player() == null) {
            return Optional.empty();
        }
        BlockPos at = new BlockPos(position.x(), position.y(), position.z());
        String currentDimension = level.dimension().location().toString();
        boolean sameDimension = position.dimension() == null || position.dimension().equals(currentDimension);
        if (sameDimension && level.isLoaded(at)) {
            beginSight(level, current);
            if (blockSight.visible(current.player(), at)) {
                String blockTypeId = blockTypeIdOf(level.getBlockState(at));
                if (kinds.isContainer(blockTypeId)) {
                    return candidateFromWorld(level, at, at);
                }
                // 亲眼看清这里已不是容器：划掉对不上的记忆，别让下一次再找来这里。
                remembered(current).at(position);
                return Optional.empty();
            }
            // 格子加载着却被挡住：看不见那里现在是什么，只按记忆给目的地，不拿墙后的方块验证。
            return remembered(current).at(position).map(record -> candidateFromMemory(record, at));
        }
        // 没加载或别的维度到不了现场：按记忆给，到场再核对。
        return remembered(current).at(position).map(record -> candidateFromMemory(record, at));
    }

    // 扫容器前按当刻眼位开一遍视线表，后续逐格询问沿用同刻结论，不重复算射线。
    private void beginSight(Level level, PlayerContext current) {
        blockSight.beginTick(level, level.getGameTime(), current.player().getEyePosition());
    }

    // 记得的容器与现场核对的读取接口：只在亲眼看清时读现场，记忆与现场对不上的当场划掉。
    private StandingContainers remembered(PlayerContext current) {
        return new StandingContainers(memory,
                StandingContainers.ReadsCells.seenBy(() -> current, blockSight::visible),
                kinds::isContainer);
    }

    // 现场的一格容器读成候选：盖子、坐着的猫、开过的内容都按当刻的事实读；名字带上容器来源说明（最后由谁放下或自然战利品容器）。
    private Optional<ContainerChooser.Candidate> candidateFromWorld(Level level, BlockPos at, BlockPos from) {
        String blockTypeId = blockTypeIdOf(level.getBlockState(at));
        if (!kinds.isContainer(blockTypeId)) {
            return Optional.empty();
        }
        // 记忆里开过的内容跟位置走：现场还在，上次看到的清单仍可当"已经放着同种东西"的线索。
        Optional<MemoryRecord> known = memory.recordAt(MemoryKind.CONTAINER, WorldPosition.here(
                at.getX(), at.getY(), at.getZ()));
        WorldPosition position = positionOf(level, at);
        // 同一位置的木桶换成了箱子时，不能把木桶的存货记在新箱子上。
        boolean openedBefore = known.filter(record -> record.blockType() == null || blockTypeId.equals(record.blockType()))
                .map(MemoryRecord::openedBefore).orElse(false);
        ContainerWhose origin = ContainerWhose.of(position, kinds.isNaturalLootContainer(blockTypeId),
                protection, openedBefore);
        return Optional.of(new ContainerChooser.Candidate(
                describe(blockTypeId, at) + origin.labelSuffix(),
                blockTypeId,
                position,
                openedBefore ? known.get().contents() : null,
                true,
                Math.sqrt(at.distSqr(from)),
                // 存东西与取材只跳过圈起来的地盘与额外保护地标里的容器；归属不拦。
                !protection.mayUseStorage(position, blockTypeId, Set.of()),
                true,
                lidOf(level, at),
                catSitting(level, at)));
    }

    // 记忆里的一只容器读成候选：没加载的只给记忆里的事实，盖子与猫到场再核对；名字带上容器来源说明。
    private ContainerChooser.Candidate candidateFromMemory(MemoryRecord record, BlockPos from) {
        BlockPos at = new BlockPos(record.position().x(), record.position().y(), record.position().z());
        String blockTypeId = record.blockType() == null ? "minecraft:chest" : record.blockType();
        ContainerWhose origin = ContainerWhose.of(record.position(), kinds.isNaturalLootContainer(blockTypeId),
                protection, record.openedBefore());
        return new ContainerChooser.Candidate(
                describe(blockTypeId, at) + origin.labelSuffix(),
                blockTypeId,
                record.position(),
                record.openedBefore() ? record.contents() : null,
                true,
                Math.sqrt(at.distSqr(from)),
                !protection.mayUseStorage(record.position(), blockTypeId, Set.of()),
                true,
                ContainerChooser.Lid.CLEAR,
                false);
    }

    // 盖子压没压住按原版：箱子类上方是实心导电方块才打不开，其余容器不看上方。
    // 压住的方块受圈地保护或属于建筑/机器结构保护区时不自动挖盖；不受保护的天然顶盖才可挖开。
    private ContainerChooser.Lid lidOf(Level level, BlockPos at) {
        if (!(level.getBlockState(at).getBlock() instanceof AbstractChestBlock<?>)) {
            return ContainerChooser.Lid.CLEAR;
        }
        BlockPos lid = at.above();
        BlockState above = level.getBlockState(lid);
        if (!above.isRedstoneConductor(level, lid)) {
            return ContainerChooser.Lid.CLEAR;
        }
        return lidStatus(protection, positionOf(level, lid), blockTypeIdOf(above));
    }

    /** 判断压住箱盖的实心方块能不能自动挖开：圈地保护或结构保护区（建筑/机器）上的绝不挖。 */
    static ContainerChooser.Lid lidStatus(Protection protection, WorldPosition lidPos, String blockTypeId) {
        return protection.blockProtected(lidPos, blockTypeId, Set.of())
                || protection.structureBlockAt(lidPos).protects()
                ? ContainerChooser.Lid.BLOCKED_BY_FOREIGN : ContainerChooser.Lid.BLOCKED_BY_NATURAL;
    }

    private static WorldPosition positionOf(Level level, BlockPos at) {
        return new WorldPosition(at.getX(), at.getY(), at.getZ(), level.dimension().location().toString());
    }

    // 上面坐着猫的箱子开不了：按盖子那一格附近的猫找。
    private boolean catSitting(Level level, BlockPos at) {
        AABB lidCell = new AABB(at.above());
        return !level.getEntitiesOfClass(Cat.class, lidCell.inflate(0.5)).isEmpty();
    }

    private String describe(String blockTypeId, BlockPos at) {
        return blockTypeId.substring(blockTypeId.indexOf(':') + 1) + "（" + at.getX() + ", "
                + at.getY() + ", " + at.getZ() + "）";
    }

    private static String blockTypeIdOf(BlockState state) {
        return BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
    }

    private Set<Block> containerBlocks() {
        Set<Block> blocks = new HashSet<>();
        for (String id : kinds.containerBlockTypes()) {
            BuiltInRegistries.BLOCK.getOptional(ResourceLocation.parse(id.toLowerCase(Locale.ROOT)))
                    .ifPresent(blocks::add);
        }
        return Set.copyOf(blocks);
    }

}
