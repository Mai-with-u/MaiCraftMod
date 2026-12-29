// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.AbstractSkullBlock;
import net.minecraft.world.level.block.AmethystClusterBlock;
import net.minecraft.world.level.block.AzaleaBlock;
import net.minecraft.world.level.block.BambooStalkBlock;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CarpetBlock;
import net.minecraft.world.level.block.CauldronBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.FarmBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.PointedDripstoneBlock;
import net.minecraft.world.level.block.ScaffoldingBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.piston.MovingPistonBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

import org.maiwithu.maicraft.behavior.navigation.HazardEscapePolicy;
import org.maiwithu.maicraft.behavior.navigation.spi.MovingStructure;
import org.maiwithu.maicraft.behavior.navigation.spi.NavSqueezableObstacles;
import org.maiwithu.maicraft.behavior.navigation.ObstacleShapes;
import org.maiwithu.maicraft.behavior.navigation.spi.ObstacleSource;
import org.maiwithu.maicraft.behavior.navigation.util.BlockPassability;
import org.maiwithu.maicraft.behavior.permission.FunctionalBlocks;
import org.maiwithu.maicraft.behavior.permission.LowValueTerrainBlocks;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.game.player.FallDamage;
import org.maiwithu.maicraft.game.world.InitTag;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 游戏主线程轻量区块快照采集器：按区块和区段快速扫描 {@code Level}、保护区、神圣保护格、
 * 临时障碍、吃过亏的方块及移动物理结构碰撞盒，生成供后台线程无锁算路的 {@link NavWorldSnapshot}。
 *
 * <p>本采集器直接按原版方块状态与调用方显式传入的 {@code painfulBlocks} 判断危险格，
 * 不触碰任何客户端或 Baritone 静态类，保证在纯服务端与无客户端环境中静态安全。
 */
final class NavSnapshotCollector {

    private static final Logger LOG = LoggerFactory.getLogger(NavSnapshotCollector.class);

    /** 默认水平采集半径（格）：单边 32 格覆盖 65×65 平面，主线程拷贝控制在毫秒级。 */
    public static final int DEFAULT_HORIZONTAL_RADIUS = 32;
    /** 默认向下采集高度（格）。 */
    public static final int DEFAULT_VERTICAL_DOWN = 20;
    /** 默认向上采集高度（格）。 */
    public static final int DEFAULT_VERTICAL_UP = 20;
    /** 无任何保护或障碍叠加时的纯空气编码值，用于整行快速填充。 */
    private static final int PLAIN_AIR_CELL = NavCell.pack(NavCell.AIR, 0, NavCell.FLAG_REPLACEABLE, 0);
    /** 主线程单次快照采集超过该耗时即记慢快照告警，便于实机定位寻路卡顿源。 */
    private static final long SLOW_CAPTURE_NANOS = 30_000_000L;

    private static final Direction[] HORIZONTAL = {
            Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST};

    private NavSnapshotCollector() {}

    /**
     * 单次快照采集参数：将主线程可读的全部外部事实显式打包传入，零全局静态依赖。
     */
    public record CaptureRequest(
            Level level,
            BlockPos center,
            int horizontalRadius,
            int verticalDown,
            int verticalUp,
            LongSet sacred,
            Protection protection,
            Set<String> protectedLandmarks,
            LongSet temporaryObstacles,
            List<ObstacleSource> obstacleSources,
            /** 这一段正坐着的结构（电梯）：轿厢与电梯井不进障碍网格。 */
            Set<String> riding,
            Player viewer,
            Container inventory,
            Set<Block> painfulBlocks,
            Predicate<BlockState> extraHazards) {

        public CaptureRequest {
            Objects.requireNonNull(level, "level");
            Objects.requireNonNull(center, "center");
            horizontalRadius = Math.max(4, Math.min(64, horizontalRadius));
            verticalDown = Math.max(4, Math.min(48, verticalDown));
            verticalUp = Math.max(4, Math.min(48, verticalUp));
            sacred = sacred == null ? LongSets.emptySet() : sacred;
            protectedLandmarks = protectedLandmarks == null ? Set.of() : Set.copyOf(protectedLandmarks);
            temporaryObstacles = temporaryObstacles == null ? LongSets.emptySet() : temporaryObstacles;
            obstacleSources = obstacleSources == null ? List.of() : List.copyOf(obstacleSources);
            riding = riding == null ? Set.of() : Set.copyOf(riding);
            painfulBlocks = painfulBlocks == null ? Set.of() : Set.copyOf(painfulBlocks);
            extraHazards = extraHazards == null ? state -> false : extraHazards;
        }

        /** 使用默认采集半径与最少必填项创建采集请求。 */
        public static CaptureRequest of(Level level, BlockPos center, LongSet sacred,
                                        Protection protection, Set<String> protectedLandmarks) {
            return new CaptureRequest(level, center, DEFAULT_HORIZONTAL_RADIUS, DEFAULT_VERTICAL_DOWN,
                    DEFAULT_VERTICAL_UP, sacred, protection, protectedLandmarks, LongSets.emptySet(),
                    List.of(), Set.of(), null, null, Set.of(), null);
        }
    }

    /** 单次快照采集期内的本地缓存工作区：随调用创建、用完即丢，无跨快照静态状态。 */
    private static final class CaptureScratch {
        final IdentityHashMap<BlockState, Integer> staticCellCache = new IdentityHashMap<>(128);
        final IdentityHashMap<BlockState, Boolean> harvestCache = new IdentityHashMap<>(128);
        final LongArrayList fluidPositions = new LongArrayList(64);
        final LongArrayList fallingPositions = new LongArrayList(64);
        final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
    }

    /**
     * 在游戏主线程执行一次紧凑快照采集。未加载区块保持 {@link NavCell#UNLOADED}，
     * 绝不触发同步区块加载。
     */
    public static NavWorldSnapshot capture(CaptureRequest request) {
        long startNanos = System.nanoTime();
        Level level = request.level();
        BlockPos center = request.center();
        int minX = center.getX() - request.horizontalRadius();
        int maxX = center.getX() + request.horizontalRadius();
        int minY = Math.max(level.getMinBuildHeight(), center.getY() - request.verticalDown());
        int maxY = Math.min(level.getMaxBuildHeight() - 1, center.getY() + request.verticalUp());
        int minZ = center.getZ() - request.horizontalRadius();
        int maxZ = center.getZ() + request.horizontalRadius();

        int sizeX = maxX - minX + 1;
        int sizeY = maxY - minY + 1;
        int sizeZ = maxZ - minZ + 1;
        int[] cells = new int[sizeX * sizeY * sizeZ];
        String dimension = level.dimension().location().toString();
        boolean checkAreaProtection = hasNearbyAreaProtection(request, dimension);
        boolean checkStructureProtection = request.protection() != null
                && request.protection().hasStructureProtectionIn(dimension);
        LongSet dynamicBlocked = collectDynamicObstacles(request, minX, minY, minZ, maxX, maxY, maxZ);
        LongSet squeezableCells = collectSqueezableCells(request, minX, minY, minZ, maxX, maxY, maxZ);
        long obstacleDoneNanos = System.nanoTime();

        // 按区块与区段直读方块并按 BlockState 缓存静态编码，神圣格与动态障碍推迟至全图填完后稀疏叠加。
        CaptureScratch scratch = new CaptureScratch();
        int minChunkX = minX >> 4;
        int maxChunkX = maxX >> 4;
        int minChunkZ = minZ >> 4;
        int maxChunkZ = maxZ >> 4;
        for (int cx = minChunkX; cx <= maxChunkX; cx++) {
            for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) continue;
                fillChunk(request, scratch, chunk, dimension, checkAreaProtection, checkStructureProtection,
                        minX, minY, minZ, maxX, maxY, maxZ, sizeX, sizeZ, cells);
            }
        }
        long chunkDoneNanos = System.nanoTime();

        // 以稀疏推式传播流体与落沙破坏风险，再直接按坐标叠加神圣格与动态障碍标记，避免数十万次逐格邻接查表。
        propagateFluidAndFallingFlags(level, scratch, minX, minY, minZ, maxX, maxY, maxZ, sizeX, sizeY, sizeZ, cells);
        applySparsePointFlags(cells, minX, minY, minZ, sizeX, sizeY, sizeZ, request.sacred(), NavCell.FLAG_SACRED);
        applySparsePointFlags(cells, minX, minY, minZ, sizeX, sizeY, sizeZ, dynamicBlocked, NavCell.FLAG_DYNAMIC_OBSTACLE);
        long overlayDoneNanos = System.nanoTime();

        // 在已加载邻域内检测起点 3 格是否有岩浆，生成脱困放行策略。
        HazardEscapePolicy escape = HazardEscapePolicy.detect(level, center, level::isLoaded);
        long endNanos = System.nanoTime();
        long elapsedNanos = endNanos - startNanos;
        if (elapsedNanos >= SLOW_CAPTURE_NANOS) {
            LOG.warn("寻路快照采集耗时偏高：{}ms（障碍={}ms 区块={}ms 叠加={}ms 脱困={}ms，范围 {}×{}×{}，静态缓存={}种，动态障碍={} 格）",
                    elapsedNanos / 1_000_000L, (obstacleDoneNanos - startNanos) / 1_000_000L,
                    (chunkDoneNanos - obstacleDoneNanos) / 1_000_000L,
                    (overlayDoneNanos - chunkDoneNanos) / 1_000_000L,
                    (endNanos - overlayDoneNanos) / 1_000_000L,
                    sizeX, sizeY, sizeZ, scratch.staticCellCache.size(), dynamicBlocked.size());
        }
        return new NavWorldSnapshot(minX, minY, minZ, sizeX, sizeY, sizeZ, cells, escape, squeezableCells);
    }

    private static void fillChunk(CaptureRequest request, CaptureScratch scratch, LevelChunk chunk, String dimension,
                                  boolean checkAreaProtection, boolean checkStructureProtection,
                                  int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                                  int sizeX, int sizeZ, int[] cells) {
        int xStart = Math.max(minX, chunk.getPos().getMinBlockX());
        int xEnd = Math.min(maxX, chunk.getPos().getMaxBlockX());
        int zStart = Math.max(minZ, chunk.getPos().getMinBlockZ());
        int zEnd = Math.min(maxZ, chunk.getPos().getMaxBlockZ());
        int minSec = chunk.getSectionIndex(minY);
        int maxSec = chunk.getSectionIndex(maxY);
        boolean checkProtection = checkAreaProtection || checkStructureProtection;
        for (int secIdx = minSec; secIdx <= maxSec; secIdx++) {
            int secBaseY = chunk.getSectionYFromSectionIndex(secIdx) << 4;
            int secMinY = Math.max(minY, secBaseY);
            int secMaxY = Math.min(maxY, secBaseY + 15);
            LevelChunkSection section = chunk.getSection(secIdx);
            if (section.hasOnlyAir()) {
                fillAirSection(request, dimension, checkAreaProtection, checkStructureProtection,
                        xStart, xEnd, secMinY, secMaxY, zStart, zEnd, minX, minY, minZ, sizeX, sizeZ, cells);
                continue;
            }
            fillNonAirSection(request, scratch, section, dimension, checkProtection, checkAreaProtection,
                    checkStructureProtection, xStart, xEnd, secMinY, secMaxY, zStart, zEnd,
                    minX, minY, minZ, sizeX, sizeZ, cells);
        }
    }

    private static void fillAirSection(CaptureRequest request, String dimension,
                                       boolean checkAreaProtection, boolean checkStructureProtection,
                                       int xStart, int xEnd, int secMinY, int secMaxY, int zStart, int zEnd,
                                       int minX, int minY, int minZ, int sizeX, int sizeZ, int[] cells) {
        if (!checkAreaProtection && !checkStructureProtection) {
            // 无保护区时整段纯空气直接按行批填，不受动态实体障碍存在与否干扰。
            int fillFrom = xStart - minX;
            int fillTo = xEnd - minX + 1;
            for (int y = secMinY; y <= secMaxY; y++) {
                int yOffset = (y - minY) * sizeZ;
                for (int z = zStart; z <= zEnd; z++) {
                    int rowOffset = (yOffset + (z - minZ)) * sizeX;
                    Arrays.fill(cells, rowOffset + fillFrom, rowOffset + fillTo, PLAIN_AIR_CELL);
                }
            }
            return;
        }
        for (int y = secMinY; y <= secMaxY; y++) {
            int yOffset = (y - minY) * sizeZ;
            for (int z = zStart; z <= zEnd; z++) {
                int rowOffset = (yOffset + (z - minZ)) * sizeX;
                for (int x = xStart; x <= xEnd; x++) {
                    int encoded = isProtectedAt(request, dimension, checkAreaProtection, checkStructureProtection, x, y, z)
                            ? (PLAIN_AIR_CELL | NavCell.FLAG_PROTECTED) : PLAIN_AIR_CELL;
                    cells[rowOffset + (x - minX)] = encoded;
                }
            }
        }
    }

    private static void fillNonAirSection(CaptureRequest request, CaptureScratch scratch, LevelChunkSection section,
                                          String dimension, boolean checkProtection, boolean checkAreaProtection,
                                          boolean checkStructureProtection, int xStart, int xEnd,
                                          int secMinY, int secMaxY, int zStart, int zEnd,
                                          int minX, int minY, int minZ, int sizeX, int sizeZ, int[] cells) {
        BlockPos.MutableBlockPos cursor = scratch.cursor;
        for (int y = secMinY; y <= secMaxY; y++) {
            int localY = y & 15;
            int yOffset = (y - minY) * sizeZ;
            for (int z = zStart; z <= zEnd; z++) {
                int localZ = z & 15;
                int rowOffset = (yOffset + (z - minZ)) * sizeX;
                for (int x = xStart; x <= xEnd; x++) {
                    BlockState state = section.getBlockState(x & 15, localY, localZ);
                    int encoded;
                    if (state.isAir()) {
                        encoded = PLAIN_AIR_CELL;
                    } else {
                        if (!state.getFluidState().isEmpty()) {
                            scratch.fluidPositions.add(BlockPos.asLong(x, y, z));
                        }
                        if (state.getBlock() instanceof FallingBlock) {
                            scratch.fallingPositions.add(BlockPos.asLong(x, y, z));
                        }
                        encoded = encodeBlockState(request, scratch, state, cursor, x, y, z);
                    }
                    if (checkProtection && isProtectedAt(
                            request, dimension, checkAreaProtection, checkStructureProtection, x, y, z)) {
                        encoded |= NavCell.FLAG_PROTECTED;
                    }
                    cells[rowOffset + (x - minX)] = encoded;
                }
            }
        }
    }

    // 静态非流体、无方块实体、无动态形状的方块在单次快照内按 BlockState 单例缓存全部静态位域，省去数十万次重复查表与碰撞计算。
    private static int encodeBlockState(CaptureRequest request, CaptureScratch scratch, BlockState state,
                                        BlockPos.MutableBlockPos cursor, int x, int y, int z) {
        if (state.getFluidState().isEmpty() && !state.hasBlockEntity() && !state.getBlock().hasDynamicShape()) {
            Integer cached = scratch.staticCellCache.get(state);
            if (cached != null) return cached;
            cursor.set(x, y, z);
            int computed = encodeNonAirState(request, scratch, state, cursor);
            scratch.staticCellCache.put(state, computed);
            return computed;
        }
        cursor.set(x, y, z);
        return encodeNonAirState(request, scratch, state, cursor);
    }

    private static int encodeNonAirState(CaptureRequest request, CaptureScratch scratch,
                                         BlockState state, BlockPos.MutableBlockPos pos) {
        Level level = request.level();
        FluidState fluid = state.getFluidState();
        float hardness = state.getDestroySpeed(level, pos);
        int flags = collectStaticOverlayFlags(request, scratch, level, pos, state, fluid, hardness);
        if (!fluid.isEmpty()) {
            if (!fluid.is(FluidTags.WATER)) {
                return NavCell.pack(NavCell.HAZARD, 0, flags | NavCell.FLAG_PAINFUL, 0);
            }
            // 仅无碰撞箱的水体（纯水、海草等）编为可游泳水域；含水栅栏/半砖/楼梯/箱子走实心编码并标释液。
            if (BlockPassability.hasPassableEmptyCollision(level, pos, state)) {
                int kind = BlockPassability.isFlowingWater(level, pos) ? NavCell.WATER_FLOW : NavCell.WATER_STILL;
                return NavCell.pack(kind, 0, flags | NavCell.FLAG_REPLACEABLE, 0);
            }
            flags |= NavCell.FLAG_BREAK_FLUID;
        }
        if (isHazardBlock(request, state, level, pos)) {
            return NavCell.pack(NavCell.HAZARD, 0, flags | NavCell.FLAG_PAINFUL, 0);
        }
        return encodeSolidOrPassage(level, pos, state, flags, breakTierFromHardness(hardness));
    }

    private static int encodeSolidOrPassage(Level level, BlockPos pos, BlockState state, int baseFlags, int breakTier) {
        int flags = baseFlags;
        Block block = state.getBlock();
        if (BlockPassability.isOpenableDoor(state)) {
            return encodeDoor(state, flags, breakTier);
        }
        if (block instanceof TrapDoorBlock && !state.is(Blocks.IRON_TRAPDOOR)) {
            return encodeTrapdoor(state, flags, breakTier);
        }
        if (isClimbable(state)) {
            // 梯子与藤蔓无实心顶面，不置 FLAG_CAN_WALK_ON，由攀爬与梯井入口原语单独放行。
            return NavCell.pack(NavCell.CLIMBABLE, 0, flags, breakTier);
        }
        if (block instanceof CarpetBlock) {
            return NavCell.pack(NavCell.AIR, 1, flags, breakTier);
        }
        if (isForbiddenWalkThrough(state)) {
            int top = topSixteenthsOf(level, pos, state);
            if (BlockPassability.canWalkOn(level, pos)) flags |= NavCell.FLAG_CAN_WALK_ON;
            return NavCell.pack(NavCell.BLOCKED, top, flags, breakTier);
        }
        if (BlockPassability.hasPassableEmptyCollision(level, pos, state)) {
            return NavCell.pack(NavCell.AIR, 0, flags, breakTier);
        }
        return encodeCollidingBlock(level, pos, state, flags, breakTier);
    }

    private static int encodeDoor(BlockState state, int flags, int breakTier) {
        int doorFlags = flags | NavCell.FLAG_DO_NOT_BREAK;
        if (BlockPassability.isDoorOpen(state)) doorFlags |= NavCell.FLAG_OPEN;
        if (state.getBlock() instanceof FenceGateBlock) {
            doorFlags |= NavCell.FLAG_GATE_OR_TOP_HALF;
        } else if (state.hasProperty(HorizontalDirectionalBlock.FACING)
                && state.getValue(HorizontalDirectionalBlock.FACING).getAxis() == Direction.Axis.X) {
            doorFlags |= NavCell.FLAG_DOOR_AXIS_X;
        }
        return NavCell.pack(NavCell.DOOR, 0, doorFlags, breakTier);
    }

    private static int encodeTrapdoor(BlockState state, int flags, int breakTier) {
        boolean open = BlockPassability.isDoorOpen(state);
        boolean topHalf = state.hasProperty(TrapDoorBlock.HALF) && state.getValue(TrapDoorBlock.HALF) == Half.TOP;
        int tdFlags = flags | NavCell.FLAG_DO_NOT_BREAK
                | (open ? NavCell.FLAG_OPEN : NavCell.FLAG_CAN_WALK_ON)
                | (topHalf ? NavCell.FLAG_GATE_OR_TOP_HALF : 0);
        int top = open ? 0 : (topHalf ? NavCell.FULL_TOP_SIXTEENTHS : 3);
        return NavCell.pack(NavCell.TRAPDOOR, top, tdFlags, breakTier);
    }

    private static int encodeCollidingBlock(Level level, BlockPos pos, BlockState state, int flags, int breakTier) {
        int top = topSixteenthsOf(level, pos, state);
        boolean walkableTop = BlockPassability.canWalkOn(level, pos);
        if (walkableTop) flags |= NavCell.FLAG_CAN_WALK_ON;
        FallDamage.Landing landing = FallDamage.Landing.of(state);
        if (landing == FallDamage.Landing.CUSHIONED) flags |= NavCell.FLAG_CUSHION_LANDING;
        else if (landing == FallDamage.Landing.BED) flags |= NavCell.FLAG_BED_LANDING;

        if (!walkableTop) {
            return NavCell.pack(NavCell.BLOCKED, top, flags, breakTier);
        }
        Block block = state.getBlock();
        // 树叶与耕地保留可站立与挖掘标志位，单独编为专属类别供飞升避树冠与下落避踩耕地识别。
        if (block instanceof LeavesBlock) {
            return NavCell.pack(NavCell.LEAVES, top, flags, breakTier);
        }
        if (block instanceof FarmBlock) {
            return NavCell.pack(NavCell.FARMLAND, top, flags, breakTier);
        }
        boolean lowStep = block instanceof SlabBlock
                || block instanceof StairBlock
                || !Double.isNaN(BlockPassability.halfHighTop(level, pos, state));
        int kind = lowStep ? NavCell.LOW_STEP : NavCell.SOLID;
        return NavCell.pack(kind, top, flags, breakTier);
    }

    // 直接基于已取出的 BlockState 与缓存背包采收表计算静态叠加标志，不重复回查世界方块与邻接流体/落沙。
    private static int collectStaticOverlayFlags(CaptureRequest request, CaptureScratch scratch, Level level,
                                                 BlockPos pos, BlockState state, FluidState fluid, float hardness) {
        int flags = 0;
        if (state.canBeReplaced()) flags |= NavCell.FLAG_REPLACEABLE;
        if (canAttachScaffoldTo(level, pos, state)) flags |= NavCell.FLAG_PLACE_SUPPORT;
        if (fluid.isEmpty() && hardness >= 0.0f) {
            flags |= NavCell.FLAG_BREAKABLE;
            if (LowValueTerrainBlocks.isLowValueTerrain(state) || state.is(BlockTags.LOGS)
                    || state.is(BlockTags.LEAVES)) {
                flags |= NavCell.FLAG_NATURAL_BREAK;
            }
            if (canHarvestCached(request.inventory(), scratch, state)) {
                flags |= NavCell.FLAG_CAN_HARVEST;
            }
            if (state.is(InitTag.DO_NOT_BREAK)) {
                flags |= NavCell.FLAG_DO_NOT_BREAK;
            } else if (FunctionalBlocks.functional(state)) {
                flags |= NavCell.FLAG_SOFT_AVOID_BREAK;
            }
        }
        return flags;
    }

    private static boolean canHarvestCached(Container inventory, CaptureScratch scratch, BlockState state) {
        if (inventory == null) return true;
        Boolean cached = scratch.harvestCache.get(state);
        if (cached != null) return cached;
        boolean result = BlockPassability.canHarvest(inventory, state);
        scratch.harvestCache.put(state, result);
        return result;
    }

    private static boolean canAttachScaffoldTo(Level level, BlockPos pos, BlockState state) {
        Block block = state.getBlock();
        if (block instanceof BambooStalkBlock || block instanceof MovingPistonBlock
                || block instanceof ScaffoldingBlock || block instanceof ShulkerBoxBlock
                || block instanceof PointedDripstoneBlock || block instanceof AmethystClusterBlock) {
            return false;
        }
        if (state.isFaceSturdy(level, pos, Direction.UP)) return true;
        for (Direction dir : HORIZONTAL) {
            if (state.isFaceSturdy(level, pos, dir)) return true;
        }
        return false;
    }

    // 稀疏推式传播流体与落沙标记：先按快照内实际遇到的流体与重力方块回标邻格，再补检外缘 1 格边界保语义完全等价。
    private static void propagateFluidAndFallingFlags(Level level, CaptureScratch scratch,
                                                      int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                                                      int sizeX, int sizeY, int sizeZ, int[] cells) {
        propagateInternalFluidAndFalling(scratch.fluidPositions, scratch.fallingPositions,
                minX, minY, minZ, sizeX, sizeY, sizeZ, cells);
        scanOuterTopBorder(level, minX, minY, minZ, maxX, maxY, maxZ, sizeX, sizeZ, cells);
        scanOuterSideBorders(level, minX, minY, minZ, maxX, maxY, maxZ, sizeX, sizeZ, cells);
    }

    // 包级可见供离线单测验证：流体向下方及水平四邻传播释液标记，重力方块仅向正下方传播塌落标记。
    static void propagateInternalFluidAndFalling(LongArrayList fluidPositions, LongArrayList fallingPositions,
                                                 int minX, int minY, int minZ,
                                                 int sizeX, int sizeY, int sizeZ, int[] cells) {
        for (int i = 0; i < fluidPositions.size(); i++) {
            long packed = fluidPositions.getLong(i);
            int fx = BlockPos.getX(packed);
            int fy = BlockPos.getY(packed);
            int fz = BlockPos.getZ(packed);
            markBreakableFlag(cells, minX, minY, minZ, sizeX, sizeY, sizeZ, fx, fy - 1, fz, NavCell.FLAG_BREAK_FLUID);
            markBreakableFlag(cells, minX, minY, minZ, sizeX, sizeY, sizeZ, fx - 1, fy, fz, NavCell.FLAG_BREAK_FLUID);
            markBreakableFlag(cells, minX, minY, minZ, sizeX, sizeY, sizeZ, fx + 1, fy, fz, NavCell.FLAG_BREAK_FLUID);
            markBreakableFlag(cells, minX, minY, minZ, sizeX, sizeY, sizeZ, fx, fy, fz - 1, NavCell.FLAG_BREAK_FLUID);
            markBreakableFlag(cells, minX, minY, minZ, sizeX, sizeY, sizeZ, fx, fy, fz + 1, NavCell.FLAG_BREAK_FLUID);
        }
        for (int i = 0; i < fallingPositions.size(); i++) {
            long packed = fallingPositions.getLong(i);
            markBreakableFlag(cells, minX, minY, minZ, sizeX, sizeY, sizeZ,
                    BlockPos.getX(packed), BlockPos.getY(packed) - 1, BlockPos.getZ(packed),
                    NavCell.FLAG_BREAK_FALLING);
        }
    }

    private static void markBreakableFlag(int[] cells, int minX, int minY, int minZ,
                                          int sizeX, int sizeY, int sizeZ, int x, int y, int z, int flag) {
        int lx = x - minX;
        int ly = y - minY;
        int lz = z - minZ;
        if (lx < 0 || lx >= sizeX || ly < 0 || ly >= sizeY || lz < 0 || lz >= sizeZ) return;
        int idx = (ly * sizeZ + lz) * sizeX + lx;
        if ((cells[idx] & NavCell.FLAG_BREAKABLE) != 0) {
            cells[idx] |= flag;
        }
    }

    // 顶面外一层（maxY + 1）：补检可能从顶层外部灌入的流体或塌落的重力方块。
    private static void scanOuterTopBorder(Level level, int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                                           int sizeX, int sizeZ, int[] cells) {
        int topY = maxY + 1;
        if (topY >= level.getMaxBuildHeight()) return;
        int innerYOffset = (maxY - minY) * sizeZ;
        for (int cx = minX >> 4; cx <= maxX >> 4; cx++) {
            for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) continue;
                LevelChunkSection section = chunk.getSection(chunk.getSectionIndex(topY));
                if (section.hasOnlyAir()) continue;
                int xStart = Math.max(minX, chunk.getPos().getMinBlockX());
                int xEnd = Math.min(maxX, chunk.getPos().getMaxBlockX());
                int zStart = Math.max(minZ, chunk.getPos().getMinBlockZ());
                int zEnd = Math.min(maxZ, chunk.getPos().getMaxBlockZ());
                int localY = topY & 15;
                for (int z = zStart; z <= zEnd; z++) {
                    int rowOffset = (innerYOffset + (z - minZ)) * sizeX;
                    int localZ = z & 15;
                    for (int x = xStart; x <= xEnd; x++) {
                        int idx = rowOffset + (x - minX);
                        if ((cells[idx] & NavCell.FLAG_BREAKABLE) == 0) continue;
                        BlockState above = section.getBlockState(x & 15, localY, localZ);
                        if (!above.getFluidState().isEmpty()) cells[idx] |= NavCell.FLAG_BREAK_FLUID;
                        if (above.getBlock() instanceof FallingBlock) cells[idx] |= NavCell.FLAG_BREAK_FALLING;
                    }
                }
            }
        }
    }

    // 四侧面外一层：仅对内侧可破坏且尚未标释液的边界格检查相邻外部流体。
    private static void scanOuterSideBorders(Level level, int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                                             int sizeX, int sizeZ, int[] cells) {
        scanOuterXFace(level, minX - 1, minX, minX, minY, minZ, maxY, maxZ, sizeX, sizeZ, cells);
        scanOuterXFace(level, maxX + 1, maxX, minX, minY, minZ, maxY, maxZ, sizeX, sizeZ, cells);
        scanOuterZFace(level, minZ - 1, minZ, minX, minY, minZ, maxX, maxY, sizeX, sizeZ, cells);
        scanOuterZFace(level, maxZ + 1, maxZ, minX, minY, minZ, maxX, maxY, sizeX, sizeZ, cells);
    }

    private static void scanOuterXFace(Level level, int outerX, int innerX, int minX, int minY, int minZ,
                                       int maxY, int maxZ, int sizeX, int sizeZ, int[] cells) {
        int outerChunkX = outerX >> 4;
        int localX = outerX & 15;
        int innerLx = innerX - minX;
        for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
            LevelChunk chunk = level.getChunkSource().getChunkNow(outerChunkX, cz);
            if (chunk == null) continue;
            int zStart = Math.max(minZ, chunk.getPos().getMinBlockZ());
            int zEnd = Math.min(maxZ, chunk.getPos().getMaxBlockZ());
            for (int secIdx = chunk.getSectionIndex(minY); secIdx <= chunk.getSectionIndex(maxY); secIdx++) {
                LevelChunkSection section = chunk.getSection(secIdx);
                if (section.hasOnlyAir()) continue;
                int baseY = chunk.getSectionYFromSectionIndex(secIdx) << 4;
                int yStart = Math.max(minY, baseY);
                int yEnd = Math.min(maxY, baseY + 15);
                for (int y = yStart; y <= yEnd; y++) {
                    int localY = y & 15;
                    int yOffset = (y - minY) * sizeZ;
                    for (int z = zStart; z <= zEnd; z++) {
                        int idx = (yOffset + (z - minZ)) * sizeX + innerLx;
                        int cell = cells[idx];
                        if ((cell & NavCell.FLAG_BREAKABLE) == 0 || (cell & NavCell.FLAG_BREAK_FLUID) != 0) continue;
                        if (!section.getBlockState(localX, localY, z & 15).getFluidState().isEmpty()) {
                            cells[idx] = cell | NavCell.FLAG_BREAK_FLUID;
                        }
                    }
                }
            }
        }
    }

    private static void scanOuterZFace(Level level, int outerZ, int innerZ, int minX, int minY, int minZ,
                                       int maxX, int maxY, int sizeX, int sizeZ, int[] cells) {
        int outerChunkZ = outerZ >> 4;
        int localZ = outerZ & 15;
        int innerLz = innerZ - minZ;
        for (int cx = minX >> 4; cx <= maxX >> 4; cx++) {
            LevelChunk chunk = level.getChunkSource().getChunkNow(cx, outerChunkZ);
            if (chunk == null) continue;
            int xStart = Math.max(minX, chunk.getPos().getMinBlockX());
            int xEnd = Math.min(maxX, chunk.getPos().getMaxBlockX());
            for (int secIdx = chunk.getSectionIndex(minY); secIdx <= chunk.getSectionIndex(maxY); secIdx++) {
                LevelChunkSection section = chunk.getSection(secIdx);
                if (section.hasOnlyAir()) continue;
                int baseY = chunk.getSectionYFromSectionIndex(secIdx) << 4;
                int yStart = Math.max(minY, baseY);
                int yEnd = Math.min(maxY, baseY + 15);
                for (int y = yStart; y <= yEnd; y++) {
                    int localY = y & 15;
                    int rowOffset = ((y - minY) * sizeZ + innerLz) * sizeX;
                    for (int x = xStart; x <= xEnd; x++) {
                        int idx = rowOffset + (x - minX);
                        int cell = cells[idx];
                        if ((cell & NavCell.FLAG_BREAKABLE) == 0 || (cell & NavCell.FLAG_BREAK_FLUID) != 0) continue;
                        if (!section.getBlockState(x & 15, localY, localZ).getFluidState().isEmpty()) {
                            cells[idx] = cell | NavCell.FLAG_BREAK_FLUID;
                        }
                    }
                }
            }
        }
    }

    // 稀疏点集后置叠加（神圣格与动态障碍）：仅遍历实际命中的几十格，避免在全图循环里做数十万次哈希查询。
    static void applySparsePointFlags(int[] cells, int minX, int minY, int minZ,
                                      int sizeX, int sizeY, int sizeZ, LongSet points, int flag) {
        if (points.isEmpty()) return;
        LongIterator iterator = points.iterator();
        while (iterator.hasNext()) {
            long packed = iterator.nextLong();
            int lx = BlockPos.getX(packed) - minX;
            int ly = BlockPos.getY(packed) - minY;
            int lz = BlockPos.getZ(packed) - minZ;
            if (lx < 0 || lx >= sizeX || ly < 0 || ly >= sizeY || lz < 0 || lz >= sizeZ) continue;
            int idx = (ly * sizeZ + lz) * sizeX + lx;
            if (cells[idx] != NavCell.UNLOADED) {
                cells[idx] |= flag;
            }
        }
    }

    // 区块循环前先按包围球粗筛区域与额外保护地标交叠，无交叠时跳过全快照数十万次区域遍历。
    private static boolean hasNearbyAreaProtection(CaptureRequest request, String dimension) {
        Protection protection = request.protection();
        if (protection == null) return false;
        double hr = request.horizontalRadius();
        double vr = Math.max(request.verticalDown(), request.verticalUp());
        double radius = Math.sqrt(hr * hr * 2.0 + vr * vr) + 1.0;
        BlockPos center = request.center();
        WorldPosition centerWp = new WorldPosition(center.getX(), center.getY(), center.getZ(), dimension);
        return protection.protectedAreaNear(centerWp, radius, request.protectedLandmarks()).isPresent();
    }

    private static boolean isProtectedAt(CaptureRequest request, String dimension,
                                         boolean checkAreaProtection, boolean checkStructureProtection,
                                         int x, int y, int z) {
        if (!checkAreaProtection && !checkStructureProtection) return false;
        Protection protection = request.protection();
        if (protection == null) return false;
        WorldPosition wp = new WorldPosition(x, y, z, dimension);
        if (checkAreaProtection && protection.blockProtected(wp, null, request.protectedLandmarks())) {
            return true;
        }
        return checkStructureProtection && protection.structureBlockAt(wp).protects();
    }

    // 危险格识别：显式合并原版危险与调用方传入的吃过亏方块集合，绝不触碰 Baritone 静态表。
    private static boolean isHazardBlock(CaptureRequest request, BlockState state, Level level, BlockPos pos) {
        if (request.painfulBlocks().contains(state.getBlock()) || request.extraHazards().test(state)) {
            return true;
        }
        if (BlockPassability.hurtsToStandOn(state) || BlockPassability.hurtsToTouch(state)) {
            return true;
        }
        if (state.is(Blocks.END_PORTAL) || BlockPassability.portalSurface(state)
                || state.is(Blocks.COBWEB) || state.is(Blocks.BUBBLE_COLUMN)
                || state.is(Blocks.POINTED_DRIPSTONE)) {
            return true;
        }
        // 点着的营火或会招来监守者的幽匿尖啸体同样视为危险。
        return BlockPassability.whyNotStoodOn(level, pos, state).isPresent();
    }

    private static boolean isForbiddenWalkThrough(BlockState state) {
        Block block = state.getBlock();
        return state.is(Blocks.COCOA) || block instanceof AbstractSkullBlock
                || block instanceof ShulkerBoxBlock || state.is(Blocks.HONEY_BLOCK)
                || state.is(Blocks.END_ROD) || block instanceof AmethystClusterBlock
                || block instanceof AzaleaBlock || state.is(Blocks.BIG_DRIPLEAF)
                || state.is(Blocks.POWDER_SNOW) || block instanceof CauldronBlock;
    }

    private static boolean isClimbable(BlockState state) {
        Block block = state.getBlock();
        return state.is(BlockTags.CLIMBABLE) || block instanceof LadderBlock || block instanceof VineBlock;
    }

    private static int topSixteenthsOf(Level level, BlockPos pos, BlockState state) {
        try {
            VoxelShape shape = state.getCollisionShape(level, pos, CollisionContext.empty());
            if (shape.isEmpty()) return 0;
            return Math.min(31, (int) Math.round(shape.max(Direction.Axis.Y) * 16.0));
        } catch (RuntimeException unreadable) {
            return NavCell.FULL_TOP_SIXTEENTHS;
        }
    }

    private static int breakTierFromHardness(float hardness) {
        if (hardness < 0.0f) return 15;
        if (hardness <= 0.1f) return 0;
        if (hardness <= 0.8f) return 1;
        if (hardness <= 2.0f) return 2;
        if (hardness <= 4.0f) return 4;
        if (hardness <= 8.0f) return 7;
        return 12;
    }

    // 汇总临时障碍、移动物理结构碰撞盒与可碰撞实心实体，栅格化为只读不可入集合；包级可见供离线测试断言网格内容。
    static LongSet collectDynamicObstacles(CaptureRequest request,
                                                   int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        LongOpenHashSet blocked = new LongOpenHashSet(request.temporaryObstacles());
        AABB region = new AABB(minX, minY, minZ, maxX + 1.0, maxY + 1.0, maxZ + 1.0);
        if (request.viewer() != null) {
            // 实体障碍一律从障碍来源进来，载具链与乘船排除规则在来源里统一生效；这里不再直扫世界实体。
            for (ObstacleSource source : request.obstacleSources()) {
                source.obstacles(request.level(), request.viewer(), region, structure ->
                        rasterizeStructure(structure, request.riding(), minX, minY, minZ, maxX, maxY, maxZ, blocked));
            }
        }
        return blocked;
    }

    // 收集被动动物占据的格（可挤过的障碍）：不进不可入集合——动物挡不住身体，照常可走；
    // 另收一份给算路当绕行偏好，绕开密集羊群优先，绕不开照样允许穿过。
    static LongSet collectSqueezableCells(CaptureRequest request,
                                          int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        LongOpenHashSet cells = new LongOpenHashSet();
        if (request.viewer() == null) {
            return cells;
        }
        AABB region = new AABB(minX, minY, minZ, maxX + 1.0, maxY + 1.0, maxZ + 1.0);
        for (Entity animal : request.level().getEntities(request.viewer(), region,
                candidate -> NavSqueezableObstacles.isSqueezable(candidate, request.viewer()))) {
            rasterizeBox(animal.getBoundingBox(), minX, minY, minZ, maxX, maxY, maxZ, cells);
        }
        return cells;
    }

    private static void rasterizeStructure(MovingStructure structure, Set<String> riding,
                                           int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                                           LongOpenHashSet blocked) {
        // 角色正站在或坐在的结构不把脚下甲板当墙；这一段正乘的电梯（轿厢与电梯井）两条管线一并排除。
        if (structure.carriesPlayer() || riding.contains(structure.id())) return;
        // 读全了按逐格真实碰撞（门洞留着），读不全或逐格太多按整体范围，与障碍服务的统一读法一致。
        for (AABB box : ObstacleShapes.collision(structure)) {
            rasterizeBox(box, minX, minY, minZ, maxX, maxY, maxZ, blocked);
        }
    }

    private static void rasterizeBox(AABB box, int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                                     LongOpenHashSet blocked) {
        int bx1 = Math.max(minX, (int) Math.floor(box.minX));
        int bx2 = Math.min(maxX, (int) Math.floor(box.maxX - 1.0e-4));
        int by1 = Math.max(minY, (int) Math.floor(box.minY));
        int by2 = Math.min(maxY, (int) Math.floor(box.maxY - 1.0e-4));
        int bz1 = Math.max(minZ, (int) Math.floor(box.minZ));
        int bz2 = Math.min(maxZ, (int) Math.floor(box.maxZ - 1.0e-4));
        for (int y = by1; y <= by2; y++) {
            for (int z = bz1; z <= bz2; z++) {
                for (int x = bx1; x <= bx2; x++) {
                    blocked.add(BlockPos.asLong(x, y, z));
                }
            }
        }
    }
}
