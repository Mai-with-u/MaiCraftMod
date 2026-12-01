// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.sable;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.behavior.approach.ApproachTarget;
import org.maiwithu.maicraft.behavior.interaction.FirstPersonScene;
import org.maiwithu.maicraft.behavior.interaction.spi.SubWorldBlockAccess;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.task.Action;

/**
 * Sable 物理结构（子世界）上的通用方块访问实现：按主世界坐标反查子世界方块、按方块 ID 或标签在附近结构上找最近一格
 * （如 #create:seats 坐垫）、走上甲板或船边靠近目标格，并复用 {@link StructureScene} 提供世界坐标转头与局部坐标发包。
 */
final class SableSubWorldBlocks implements SubWorldBlockAccess {

    /** 按主世界坐标反查子世界格时，对旋转或 observe 取整坐标偏移允许的中心距离容差（格）。 */
    static final double WORLD_LOOKUP_TOLERANCE = 1.5;

    private final StructureReads reads;
    private final PlayerServices services;

    SableSubWorldBlocks(StructureReads reads, PlayerServices services) {
        this.reads = Objects.requireNonNull(reads, "reads");
        this.services = Objects.requireNonNull(services, "services");
    }

    @Override public Optional<SubWorldBlock> blockAtWorld(BlockPos worldCell, Predicate<BlockState> preferredMatch) {
        PlayerContext current = services.context().get();
        ClientLevel level = current == null ? null : current.level();
        LocalPlayer player = current == null ? null : current.localPlayer();
        if (level == null || player == null) return Optional.empty();
        List<SableStructures.Structure> near = reads.structures(level, player, new AABB(worldCell).inflate(2.0));
        return matchAtWorld(near, (ship, local) -> reads.block(level, ship.id(), local), worldCell, preferredMatch);
    }

    @Override public Optional<SubWorldBlock> blockAtLocal(String structureId, BlockPos localCell) {
        PlayerContext current = services.context().get();
        ClientLevel level = current == null ? null : current.level();
        LocalPlayer player = current == null ? null : current.localPlayer();
        if (level == null || player == null) return Optional.empty();
        Optional<SableStructures.Structure> ship = StructureScene.find(reads, level, player, structureId);
        if (ship.isEmpty()) return Optional.empty();
        BlockState state = reads.block(level, structureId, localCell);
        if (state == null || state.isAir()) return Optional.empty();
        Vec3 worldCenter = ship.get().pose().toWorld(Vec3.atCenterOf(localCell));
        return Optional.of(new SubWorldBlock(structureId, localCell, BlockPos.containing(worldCenter), worldCenter, state));
    }

    @Override public Optional<SubWorldBlock> nearestBlock(BlockPos worldCenter, int radius, Predicate<BlockState> match,
            Predicate<BlockPos> skipWorldCell) {
        PlayerContext current = services.context().get();
        ClientLevel level = current == null ? null : current.level();
        LocalPlayer player = current == null ? null : current.localPlayer();
        if (level == null || player == null) return Optional.empty();
        List<SableStructures.Structure> near = reads.structures(level, player, new AABB(worldCenter).inflate(radius + 1.0));
        return findNearest(near, (ship, local) -> reads.block(level, ship.id(), local),
                worldCenter, radius, match, skipWorldCell);
    }

    @Override public Optional<Action> approach(String structureId, BlockPos localCell, Direction face,
            Permissions permissions) {
        ApproachTarget target = face != null
                ? ApproachTarget.ofBlockFace(localCell, face)
                : ApproachTarget.ofBlock(localCell);
        // 通用右键（如坐坐垫、开关门）不像挖掘那样排斥地面站位：船上甲板和船边地面按实际距离选最近可触达站位。
        return Optional.of(new StructureReach(reads, services, permissions, structureId, target,
                cell -> false, false, false));
    }

    @Override public Optional<Function<PlayerContext, FirstPersonScene>> scene(String structureId) {
        return Optional.of(StructureScene.of(reads, structureId));
    }

    /**
     * 纯函数：给定附近物理结构与主世界目标格，反算出结构地块内与之对应的非空方块。
     * 先精确映射中心，再检查周围 1 格以吸收载具旋转或亚格偏移；指定 preferredMatch 时优先返回符合要求的方块。
     */
    static Optional<SubWorldBlock> matchAtWorld(List<SableStructures.Structure> structures,
            BiFunction<SableStructures.Structure, BlockPos, BlockState> blockReader,
            BlockPos worldCell, Predicate<BlockState> preferredMatch) {
        Vec3 wantedCenter = Vec3.atCenterOf(worldCell);
        SubWorldBlock bestMatched = null;
        double bestMatchedDistSq = Double.MAX_VALUE;
        SubWorldBlock bestAny = null;
        double bestAnyDistSq = Double.MAX_VALUE;
        double limitSq = WORLD_LOOKUP_TOLERANCE * WORLD_LOOKUP_TOLERANCE;
        for (SableStructures.Structure ship : structures) {
            BlockPos localGuess = BlockPos.containing(ship.pose().toLocal(wantedCenter));
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        BlockPos local = localGuess.offset(dx, dy, dz);
                        if (!withinBounds(ship, local)) continue;
                        BlockState state = blockReader.apply(ship, local);
                        if (state == null || state.isAir()) continue;
                        Vec3 center = ship.pose().toWorld(Vec3.atCenterOf(local));
                        double distSq = center.distanceToSqr(wantedCenter);
                        if (distSq > limitSq) continue;
                        SubWorldBlock candidate = new SubWorldBlock(ship.id(), local, BlockPos.containing(center),
                                center, state);
                        if (preferredMatch != null && preferredMatch.test(state) && distSq < bestMatchedDistSq) {
                            bestMatched = candidate;
                            bestMatchedDistSq = distSq;
                        }
                        if (distSq < bestAnyDistSq) {
                            bestAny = candidate;
                            bestAnyDistSq = distSq;
                        }
                    }
                }
            }
        }
        return Optional.ofNullable(bestMatched != null ? bestMatched : bestAny);
    }

    /**
     * 纯函数：扫描附近物理结构地块内满足 match 且未被 skipWorldCell 跳过的方块，按世界距离返回最近的一格。
     * 超过结构最大格数上限的超大结构跳过逐格遍历，避免卡顿渲染线程。
     */
    static Optional<SubWorldBlock> findNearest(List<SableStructures.Structure> structures,
            BiFunction<SableStructures.Structure, BlockPos, BlockState> blockReader,
            BlockPos worldCenter, int radius, Predicate<BlockState> match, Predicate<BlockPos> skipWorldCell) {
        Vec3 origin = Vec3.atCenterOf(worldCenter);
        double maxDistSq = (double) radius * radius;
        SubWorldBlock best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (SableStructures.Structure ship : structures) {
            if (cellCount(ship) > StructureGeometry.MAX_CELLS) continue;
            for (BlockPos local : BlockPos.betweenClosed(ship.localMin(), ship.localMax())) {
                BlockState state = blockReader.apply(ship, local);
                if (state == null || state.isAir() || !match.test(state)) continue;
                Vec3 center = ship.pose().toWorld(Vec3.atCenterOf(local));
                double distSq = center.distanceToSqr(origin);
                if (distSq > maxDistSq || distSq >= bestDistSq) continue;
                BlockPos worldCell = BlockPos.containing(center);
                if (skipWorldCell != null && skipWorldCell.test(worldCell)) continue;
                best = new SubWorldBlock(ship.id(), local.immutable(), worldCell, center, state);
                bestDistSq = distSq;
            }
        }
        return Optional.ofNullable(best);
    }

    private static boolean withinBounds(SableStructures.Structure ship, BlockPos local) {
        BlockPos min = ship.localMin();
        BlockPos max = ship.localMax();
        return local.getX() >= min.getX() && local.getX() <= max.getX()
                && local.getY() >= min.getY() && local.getY() <= max.getY()
                && local.getZ() >= min.getZ() && local.getZ() <= max.getZ();
    }

    private static long cellCount(SableStructures.Structure ship) {
        BlockPos min = ship.localMin();
        BlockPos max = ship.localMax();
        return (long) (max.getX() - min.getX() + 1)
                * (max.getY() - min.getY() + 1)
                * (max.getZ() - min.getZ() + 1);
    }
}
