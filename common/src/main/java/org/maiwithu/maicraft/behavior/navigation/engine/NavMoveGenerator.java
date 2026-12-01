// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.core.BlockPos;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.calc.HeuristicCosts;
import org.maiwithu.maicraft.game.player.FallDamage;

/**
 * 寻路动作原语展开器：在只读 {@link NavWorldSnapshot} 上从当前脚位生成所有合法单步动作，
 * 涵盖八向平走与防切角斜走、一格上坡（含楼梯、半砖与矮平顶）、安全下落与高空救援下落、
 * 一至三格跨沟跳、门与栅栏门及活板门通行、梯子藤蔓攀爬、水中游泳上浮与上岸、
 * 许可内挖挡路格、安全垂直下挖、向前搭桥、原地柱跳上高以及喷气背包飞升。
 */
final class NavMoveGenerator {

    private static final double WALK_COST = 4.63;
    private static final double DIAGONAL_COST = WALK_COST * HeuristicCosts.SQRT_2;
    private static final double LOW_STEP_COST = 5.2;
    private static final double JUMP_UP_COST = 7.4;
    private static final double DOOR_OPEN_EXTRA = 3.5;
    private static final double DOOR_PASS_EXTRA = 0.5;
    private static final double CLIMB_UP_COST = 6.5;
    private static final double CLIMB_DOWN_COST = 5.5;
    private static final double SWIM_FLAT_COST = 11.1;
    private static final double SWIM_ASCEND_COST = 8.0;
    private static final double SWIM_EXIT_COST = 9.5;
    private static final double PLACE_STEP_COST = 22.0;
    private static final double PILLAR_UP_COST = 26.0;
    private static final double DIG_DOWN_BASE_COST = HeuristicCosts.DESCEND_ONE_BLOCK + 2.0;
    private static final double RESCUE_BRAKE_EXTRA = 12.0;
    private static final double RESCUE_AID_EXTRA = 48.0;
    private static final double FLY_UP_OVERHEAD = 30.0;
    private static final double FALL_DAMAGE_WEIGHT = 15.0;

    private static final int[][] CARDINAL = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final int[][] DIAGONAL = {{1, 1}, {1, -1}, {-1, 1}, {-1, -1}};

    /** 到达当前节点时由前序步带来的局部地形变化（虚拟支撑及刚刚挖空的脚格/头格）。 */
    record ArrivalChanges(boolean virtualSupport, boolean feetCleared, boolean headCleared) {
        static final ArrivalChanges NONE = new ArrivalChanges(false, false, false);
    }

    /** 展开结果接收口：收集所有合法后继动作并回报是否触及未加载快照边界。 */
    interface ExpansionSink {
        void accept(NavMove move);
        void markUnloadedBoundary();
    }

    private NavMoveGenerator() {}

    /**
     * 从指定脚位展开所有合法的寻路动作原语。
     *
     * @param snapshot       只读地形快照
     * @param from           当前脚位
     * @param request        本次算路请求（许可、垫块标志、摔落、氧气、飞升与落地救援参数）
     * @param protectedFloor 终点脚下禁止挖塌的地板坐标（可为 null）
     * @param arrival        到达本节点前最近步骤产生的虚拟支撑与已挖空格
     * @param sink           动作接收口
     */
    static void expand(NavWorldSnapshot snapshot, BlockPos from, NavPlanRequest request,
                       BlockPos protectedFloor, ArrivalChanges arrival, ExpansionSink sink) {
        int x = from.getX();
        int y = from.getY();
        int z = from.getZ();
        int feetCell = snapshot.cell(x, y, z);
        boolean inWater = NavCell.isWater(feetCell);
        boolean onClimbable = NavCell.isClimbable(feetCell);
        boolean aboveClimbable = NavCell.isClimbable(snapshot.cell(x, y - 1, z));
        boolean onGround = NavTerrainRules.isStandingOnGround(snapshot, x, y, z, arrival.virtualSupport());

        if (inWater) {
            expandSwimMoves(snapshot, from, request, sink);
        }
        if (onClimbable || aboveClimbable) {
            expandClimbMoves(snapshot, from, sink);
        }
        if (onGround || onClimbable || aboveClimbable) {
            expandCardinalGround(snapshot, from, request, protectedFloor, arrival.virtualSupport(), sink);
            expandDiagonalWalk(snapshot, from, sink);
            if (onGround && request.permit().mayParkour() && !inWater) {
                expandParkourJumps(snapshot, from, sink);
            }
            expandTrapdoorDrop(snapshot, from, request, sink);
            if (onGround && !inWater) {
                expandPillarUp(snapshot, from, request, protectedFloor, arrival, sink);
                expandDigDown(snapshot, from, request, protectedFloor, arrival, sink);
                if (request.flyUp().available()) {
                    expandFlyUp(snapshot, from, request, sink);
                }
            }
        }
    }

    // 正交四向：依次尝试平走与开门、一格上坡、安全下落、向前垫块过沟、挖开挡路格。
    private static void expandCardinalGround(NavWorldSnapshot snapshot, BlockPos from, NavPlanRequest request,
                                             BlockPos protectedFloor, boolean virtualSupport, ExpansionSink sink) {
        int x = from.getX();
        int y = from.getY();
        int z = from.getZ();
        BlockPos virtualSupportPos = virtualSupport ? from.below() : null;
        for (int[] dir : CARDINAL) {
            int nx = x + dir[0];
            int nz = z + dir[1];
            if (!NavCell.isLoaded(snapshot.cell(nx, y, nz))) {
                sink.markUnloadedBoundary();
                continue;
            }
            boolean walked = tryCardinalFlatOrDoor(snapshot, from, nx, y, nz, request, sink);
            tryStepUp(snapshot, from, nx, y, nz, virtualSupport, sink);
            if (!walked) {
                tryDescend(snapshot, from, nx, y, nz, request, sink);
                tryPlaceStepForward(snapshot, from, nx, y, nz, request, virtualSupportPos, sink);
            }
            if (request.permit().changes().digsBeyondOwn()) {
                tryDigCardinal(snapshot, from, nx, y, nz, request, protectedFloor, sink);
            }
        }
    }

    private static boolean tryCardinalFlatOrDoor(NavWorldSnapshot snapshot, BlockPos from,
                                                 int nx, int y, int nz, NavPlanRequest request,
                                                 ExpansionSink sink) {
        int nextFeet = snapshot.cell(nx, y, nz);
        int nextHead = snapshot.cell(nx, y + 1, nz);
        int nextSupport = snapshot.cell(nx, y - 1, nz);
        if (!NavCell.isLoaded(nextHead) || !NavCell.isLoaded(nextSupport)) {
            sink.markUnloadedBoundary();
            return false;
        }
        // 目标是静水面（上方空气）：允许涉水迈入，代价高于陆地平走。
        if (NavCell.isStillWater(nextFeet) && NavCell.isFreelyPassableDry(nextHead)) {
            sink.accept(NavMove.simple(NavMove.Kind.SWIM, from, new BlockPos(nx, y, nz), SWIM_FLAT_COST, 0, true));
            return true;
        }
        // 允许走上实心支撑、抓住正前方可攀爬格或步入梯井顶口（脚下为梯子/藤蔓准备下爬）。
        boolean hasSupport = NavCell.canWalkOn(nextSupport)
                || NavCell.isClimbable(nextSupport)
                || NavCell.isClimbable(nextFeet);
        if (!NavTerrainRules.isSpaceClearForWalk(snapshot, nx, y, nz) || !hasSupport) {
            return false;
        }
        // 高差检查：防止从矮平顶直接平走进超过一步高的异常支撑，或踩上不可踏及的高碰撞体。
        double fromY = snapshot.standingSurfaceY(from.getX(), y, from.getZ());
        double toY = snapshot.standingSurfaceY(nx, y, nz);
        if (toY - fromY > NavTerrainRules.MAX_STEP_UP_HEIGHT + 1.0e-4) {
            return false;
        }
        BlockPos doorPos = NavTerrainRules.requiredDoorInteraction(snapshot, from.getX(), from.getZ(), nx, y, nz);
        BlockPos dest = new BlockPos(nx, y, nz);
        if (doorPos != null) {
            // 优先交互开关门，代价显著低于绕大圈或挖墙。
            sink.accept(new NavMove(NavMove.Kind.OPEN_PASSAGE, from, dest,
                    WALK_COST + DOOR_OPEN_EXTRA, 0, List.of(), List.of(), List.of(doorPos), false));
            return true;
        }
        boolean passingDoor = NavCell.isDoor(nextFeet) || NavCell.isDoor(nextHead);
        double cost = passingDoor ? WALK_COST + DOOR_PASS_EXTRA : WALK_COST;
        NavMove.Kind kind = passingDoor ? NavMove.Kind.OPEN_PASSAGE : NavMove.Kind.WALK;
        sink.accept(NavMove.simple(kind, from, dest, cost, 0, false));
        return true;
    }

    // 四向斜走：严格校验两侧邻格的脚部与头部全部畅通且无危险，彻底防止切角卡墙与擦碰危险块。
    private static void expandDiagonalWalk(NavWorldSnapshot snapshot, BlockPos from, ExpansionSink sink) {
        int x = from.getX();
        int y = from.getY();
        int z = from.getZ();
        for (int[] dir : DIAGONAL) {
            int nx = x + dir[0];
            int nz = z + dir[1];
            int destFeet = snapshot.cell(nx, y, nz);
            if (!NavCell.isLoaded(destFeet)) {
                sink.markUnloadedBoundary();
                continue;
            }
            if (!NavCell.isFreelyPassableDry(destFeet)
                    || !NavCell.isFreelyPassableDry(snapshot.cell(nx, y + 1, nz))
                    || !NavCell.canWalkOn(snapshot.cell(nx, y - 1, nz))) {
                continue;
            }
            // 双侧防切角检查：两个正交夹角格均必须干燥可自由穿过，不允许穿过门框或擦边危险格。
            if (!NavTerrainRules.isClearDry(snapshot, x + dir[0], y, z)
                    || !NavTerrainRules.isClearDry(snapshot, x + dir[0], y + 1, z)
                    || !NavTerrainRules.isClearDry(snapshot, x, y, z + dir[1])
                    || !NavTerrainRules.isClearDry(snapshot, x, y + 1, z + dir[1])) {
                continue;
            }
            double fromY = snapshot.standingSurfaceY(x, y, z);
            double toY = snapshot.standingSurfaceY(nx, y, nz);
            if (Math.abs(toY - fromY) > NavTerrainRules.MAX_STEP_UP_HEIGHT + 1.0e-4) {
                continue;
            }
            sink.accept(NavMove.simple(NavMove.Kind.WALK, from, new BlockPos(nx, y, nz), DIAGONAL_COST, 0, false));
        }
    }

    // 一格上坡：支持楼梯、半砖、矮平顶（免跳低代价）以及整格跳跃上坡，拒绝 1.5 格栅栏与石墙。
    // 起点泡在水中时，一格高岸沿必须经水中持续上浮翻岸（SWIM），不生成陆地点按起跳的 STEP_UP。
    private static void tryStepUp(NavWorldSnapshot snapshot, BlockPos from,
                                  int nx, int y, int nz, boolean virtualSupport, ExpansionSink sink) {
        if (NavCell.isWater(snapshot.cell(from))) return;
        int support = snapshot.cell(nx, y, nz);
        if (!NavCell.canWalkOn(support)) return;
        int destFeet = snapshot.cell(nx, y + 1, nz);
        int destHead = snapshot.cell(nx, y + 2, nz);
        if (!NavCell.isLoaded(destFeet) || !NavCell.isLoaded(destHead)) {
            sink.markUnloadedBoundary();
            return;
        }
        if (!NavTerrainRules.isSpaceClearForWalk(snapshot, nx, y + 1, nz)) return;

        double fromY = virtualSupport ? y : snapshot.standingSurfaceY(from.getX(), y, from.getZ());
        double toY = snapshot.standingSurfaceY(nx, y + 1, nz);
        double rise = toY - fromY;
        if (rise <= 0.0 || rise > NavTerrainRules.MAX_JUMP_UP_HEIGHT + 1.0e-4) {
            return;
        }
        boolean needsJump = rise > NavTerrainRules.MAX_STEP_UP_HEIGHT + 1.0e-4;
        if (needsJump && (!NavCell.isPassableWithoutAction(snapshot.cell(from.getX(), y + 1, from.getZ()))
                || !NavTerrainRules.isClearDry(snapshot, from.getX(), y + 2, from.getZ()))) {
            return;
        }
        BlockPos doorPos = NavTerrainRules.requiredDoorInteraction(snapshot, from.getX(), from.getZ(), nx, y + 1, nz);
        double baseCost = needsJump ? JUMP_UP_COST : LOW_STEP_COST;
        BlockPos dest = new BlockPos(nx, y + 1, nz);
        if (doorPos != null) {
            sink.accept(new NavMove(NavMove.Kind.OPEN_PASSAGE, from, dest,
                    baseCost + DOOR_OPEN_EXTRA, 0, List.of(), List.of(), List.of(doorPos), false));
        } else {
            sink.accept(NavMove.simple(NavMove.Kind.STEP_UP, from, dest, baseCost, 0, false));
        }
    }

    // 安全下落与高空救援下落：先保证迈出格净空，再向下探明落点并校验摔落伤害与耕地保护；
    // 若超出安全下落高度但具备空中刹车或受许可的落地救援道具，则放宽探测上限并展开 RESCUE_FALL。
    private static void tryDescend(NavWorldSnapshot snapshot, BlockPos from,
                                   int nx, int y, int nz, NavPlanRequest request, ExpansionSink sink) {
        if (!NavTerrainRules.isClearDry(snapshot, nx, y, nz)
                || !NavTerrainRules.isClearDry(snapshot, nx, y + 1, nz)) {
            return;
        }
        boolean rescueEnabled = request.landing().available(request.permit().mayUseLandingAids());
        int maxDropScan = rescueEnabled ? NavTerrainRules.MAX_RESCUE_DROP_SCAN : NavTerrainRules.MAX_DROP_SCAN;
        double fromY = snapshot.standingSurfaceY(from.getX(), y, from.getZ());
        for (int drop = 1; drop <= maxDropScan; drop++) {
            int probeY = y - drop;
            int probe = snapshot.cell(nx, probeY, nz);
            if (!NavCell.isLoaded(probe)) {
                sink.markUnloadedBoundary();
                return;
            }
            if (NavCell.isHazard(probe) || NavCell.isFlowingWater(probe)) {
                return;
            }
            if (NavCell.isStillWater(probe)) {
                // 落入安全静水缓冲无摔伤，但检查下方一格不是岩浆块等危险。
                if (NavCell.isHazard(snapshot.cell(nx, probeY - 1, nz))) return;
                double cost = WALK_COST + drop * HeuristicCosts.DESCEND_ONE_BLOCK + 3.0;
                sink.accept(NavMove.simple(NavMove.Kind.DESCEND, from, new BlockPos(nx, probeY, nz), cost, drop, true));
                return;
            }
            if (NavCell.isClimbable(probe)) {
                // 落入梯子或藤蔓可完全抵消摔落伤害，落点即为该可攀爬格本身。
                double cost = WALK_COST + drop * HeuristicCosts.DESCEND_ONE_BLOCK + 1.0;
                sink.accept(NavMove.simple(NavMove.Kind.DESCEND, from, new BlockPos(nx, probeY, nz), cost, 0, false));
                return;
            }
            if (NavCell.canWalkOn(probe)) {
                int landY = probeY + 1;
                int fallBlocks = y - landY;
                if (fallBlocks <= 0) return;
                // 禁止直接跳落踩塌耕地（无论安全下落还是高空救援下落）。
                if (NavCell.isFarmland(probe)) return;
                double toY = snapshot.standingSurfaceY(nx, landY, nz);
                double netDrop = Math.max(0.0, fromY - toY);
                if (NavTerrainRules.isSafeFall(request.fallDamage(), request.maxHealth(), netDrop, probe)) {
                    FallDamage.Landing landing = NavTerrainRules.landingKindOf(probe);
                    float dmg = request.fallDamage().damage(netDrop, landing, false);
                    double cost = WALK_COST + fallBlocks * HeuristicCosts.DESCEND_ONE_BLOCK + dmg * FALL_DAMAGE_WEIGHT;
                    sink.accept(NavMove.simple(NavMove.Kind.DESCEND, from, new BlockPos(nx, landY, nz),
                            cost, fallBlocks, false));
                    return;
                }
                if (rescueEnabled) {
                    tryRescueFall(snapshot, from, nx, landY, nz, fallBlocks, probe, request, sink);
                }
                return;
            }
            if (!NavCell.isFreelyPassableDry(probe)) {
                return;
            }
        }
    }

    // 超出安全摔落高度时的救援下落：优先使用不改方块的空中刹车；否则在许可放行且落点可安全放置救援道具时展开。
    private static void tryRescueFall(NavWorldSnapshot snapshot, BlockPos from, int nx, int landY, int nz,
                                      int fallBlocks, int supportCell, NavPlanRequest request, ExpansionSink sink) {
        if (NavCell.isFarmland(supportCell) || NavCell.isHazard(supportCell)) return;
        if (!NavTerrainRules.isClearDry(snapshot, nx, landY, nz)
                || !NavTerrainRules.isClearDry(snapshot, nx, landY + 1, nz)) {
            return;
        }
        NavPlanRequest.LandingCapability landing = request.landing();
        BlockPos dest = new BlockPos(nx, landY, nz);
        if (landing.hasFallBrake()) {
            // 穿戴充气喷气背包可在落地前空中刹车，无需放置方块或水，不受保护区和落地改方块许可限制。
            double cost = WALK_COST + fallBlocks * HeuristicCosts.DESCEND_ONE_BLOCK + RESCUE_BRAKE_EXTRA;
            sink.accept(NavMove.simple(NavMove.Kind.RESCUE_FALL, from, dest, cost, fallBlocks, false));
            return;
        }
        if (!request.permit().mayUseLandingAids() || !landing.hasAnyAid()) return;
        if (!NavTerrainRules.canPlaceLandingAidAt(snapshot, nx, landY, nz, request.target().sacred())) return;
        // 附带较高落地与收回代价，确保有安全楼梯或近路时优先走安全路，无安全路或绕远过高时才救援跳落。
        double cost = WALK_COST + fallBlocks * HeuristicCosts.DESCEND_ONE_BLOCK + RESCUE_AID_EXTRA;
        sink.accept(NavMove.simple(NavMove.Kind.RESCUE_FALL, from, dest, cost, fallBlocks, false));
    }

    // 一至三格跨沟跑酷跳：仅当 permit.mayParkour() 为真且起跳头顶及跨越净空满足时生成。
    private static void expandParkourJumps(NavWorldSnapshot snapshot, BlockPos from, ExpansionSink sink) {
        int x = from.getX();
        int y = from.getY();
        int z = from.getZ();
        if (!NavTerrainRules.isClearDry(snapshot, x, y + 2, z)) return;
        for (int[] dir : CARDINAL) {
            int dx = dir[0];
            int dz = dir[1];
            boolean hasGap = false;
            for (int gap = 1; gap <= 3; gap++) {
                int gx = x + dx * gap;
                int gz = z + dz * gap;
                if (!NavCell.isLoaded(snapshot.cell(gx, y, gz))) {
                    sink.markUnloadedBoundary();
                    break;
                }
                // 跨越段脚、头、头顶三格必须完全净空无碰撞、无危险。
                if (!NavTerrainRules.isClearDry(snapshot, gx, y, gz)
                        || !NavTerrainRules.isClearDry(snapshot, gx, y + 1, gz)
                        || !NavTerrainRules.isClearDry(snapshot, gx, y + 2, gz)) {
                    break;
                }
                int belowGap = snapshot.cell(gx, y - 1, gz);
                if (!NavCell.canWalkOn(belowGap) || NavCell.isHazard(belowGap)) {
                    hasGap = true;
                }
                if (!hasGap) continue;
                tryParkourLanding(snapshot, from, x + dx * (gap + 1), y, z + dz * (gap + 1), gap, sink);
            }
        }
    }

    private static void tryParkourLanding(NavWorldSnapshot snapshot, BlockPos from,
                                          int lx, int y, int lz, int gap, ExpansionSink sink) {
        double baseCost = gap == 1 ? 9.5 : (gap == 2 ? 13.5 : 19.0);
        // 平跳落点。
        if (isSafeParkourStand(snapshot, lx, y, lz)) {
            sink.accept(NavMove.simple(NavMove.Kind.PARKOUR, from, new BlockPos(lx, y, lz), baseCost, 0, false));
        }
        // 跨度两格以内允许跳高一格落到高台。
        if (gap <= 2 && isSafeParkourStand(snapshot, lx, y + 1, lz)) {
            sink.accept(NavMove.simple(NavMove.Kind.PARKOUR, from, new BlockPos(lx, y + 1, lz),
                    baseCost + 2.5, 0, false));
        }
        // 允许跳下低一格落点（无摔落伤害）。
        if (isSafeParkourStand(snapshot, lx, y - 1, lz)
                && NavTerrainRules.isClearDry(snapshot, lx, y + 1, lz)) {
            sink.accept(NavMove.simple(NavMove.Kind.PARKOUR, from, new BlockPos(lx, y - 1, lz),
                    baseCost + 1.5, 1, false));
        }
    }

    private static boolean isSafeParkourStand(NavWorldSnapshot snapshot, int x, int y, int z) {
        int support = snapshot.cell(x, y - 1, z);
        return NavTerrainRules.isClearDry(snapshot, x, y, z)
                && NavTerrainRules.isClearDry(snapshot, x, y + 1, z)
                && NavCell.canWalkOn(support)
                && !NavCell.isFarmland(support);
    }

    // 脚下是可开关活板门时，允许交互打开活板门向下进入下方梯子或安全空间。
    private static void expandTrapdoorDrop(NavWorldSnapshot snapshot, BlockPos from,
                                           NavPlanRequest request, ExpansionSink sink) {
        int x = from.getX();
        int y = from.getY();
        int z = from.getZ();
        int belowCell = snapshot.cell(x, y - 1, z);
        if (!NavCell.isTrapdoor(belowCell) || NavCell.hasFlag(belowCell, NavCell.FLAG_OPEN)) return;
        int underTwo = snapshot.cell(x, y - 2, z);
        if (!NavCell.isLoaded(underTwo)) {
            sink.markUnloadedBoundary();
            return;
        }
        BlockPos trapPos = new BlockPos(x, y - 1, z);
        if (NavCell.isClimbable(underTwo)) {
            sink.accept(new NavMove(NavMove.Kind.OPEN_PASSAGE, from, trapPos,
                    CLIMB_DOWN_COST + DOOR_OPEN_EXTRA, 1, List.of(), List.of(), List.of(trapPos), false));
        } else if (NavCell.canWalkOn(underTwo) && !NavCell.isHazard(underTwo)
                && NavTerrainRules.isSafeFall(request.fallDamage(), request.maxHealth(), 1.0, underTwo)) {
            sink.accept(new NavMove(NavMove.Kind.OPEN_PASSAGE, from, trapPos,
                    WALK_COST + DOOR_OPEN_EXTRA, 1, List.of(), List.of(), List.of(trapPos), false));
        }
    }

    // 梯子与藤蔓上下攀爬：支持向上爬（含顶口打开活板门）与向下安全攀爬。
    private static void expandClimbMoves(NavWorldSnapshot snapshot, BlockPos from, ExpansionSink sink) {
        int x = from.getX();
        int y = from.getY();
        int z = from.getZ();
        int feetCell = snapshot.cell(x, y, z);
        if (NavCell.isClimbable(feetCell)) {
            int upFeet = snapshot.cell(x, y + 1, z);
            int upHead = snapshot.cell(x, y + 2, z);
            if (!NavCell.isLoaded(upFeet) || !NavCell.isLoaded(upHead)) {
                sink.markUnloadedBoundary();
            } else if (NavTerrainRules.isWalkableInterior(upFeet) && NavTerrainRules.isWalkableInterior(upHead)) {
                BlockPos trap = findClosedTrapdoor(snapshot, x, y + 1, z, x, y + 2, z);
                BlockPos dest = new BlockPos(x, y + 1, z);
                if (trap != null) {
                    sink.accept(new NavMove(NavMove.Kind.OPEN_PASSAGE, from, dest,
                            CLIMB_UP_COST + DOOR_OPEN_EXTRA, 0, List.of(), List.of(), List.of(trap), false));
                } else {
                    sink.accept(NavMove.simple(NavMove.Kind.CLIMB_UP, from, dest, CLIMB_UP_COST, 0, false));
                }
            }
        }
        int downFeet = snapshot.cell(x, y - 1, z);
        if (!NavCell.isLoaded(downFeet)) {
            sink.markUnloadedBoundary();
        } else if (NavCell.isClimbable(downFeet) && !NavCell.isHazard(downFeet)) {
            sink.accept(NavMove.simple(NavMove.Kind.CLIMB_DOWN, from, new BlockPos(x, y - 1, z),
                    CLIMB_DOWN_COST, 0, false));
        }
    }

    private static BlockPos findClosedTrapdoor(NavWorldSnapshot snapshot,
                                               int x1, int y1, int z1, int x2, int y2, int z2) {
        int c1 = snapshot.cell(x1, y1, z1);
        if (NavCell.isTrapdoor(c1) && !NavCell.hasFlag(c1, NavCell.FLAG_OPEN)) return new BlockPos(x1, y1, z1);
        int c2 = snapshot.cell(x2, y2, z2);
        if (NavCell.isTrapdoor(c2) && !NavCell.hasFlag(c2, NavCell.FLAG_OPEN)) return new BlockPos(x2, y2, z2);
        return null;
    }

    // 水中游泳、上浮与上岸：结合 SwimAirBudget 限制缺氧下潜，优先上浮透气与爬上岸边。
    private static void expandSwimMoves(NavWorldSnapshot snapshot, BlockPos from,
                                        NavPlanRequest request, ExpansionSink sink) {
        int x = from.getX();
        int y = from.getY();
        int z = from.getZ();
        // 垂直上浮：水下头顶是水且再上方可穿过时向上浮一格。
        int aboveFeet = snapshot.cell(x, y + 1, z);
        int aboveHead = snapshot.cell(x, y + 2, z);
        if (!NavCell.isLoaded(aboveFeet) || !NavCell.isLoaded(aboveHead)) {
            sink.markUnloadedBoundary();
        } else if (NavCell.isWater(aboveFeet) && NavCell.isPassableWithoutAction(aboveHead)) {
            sink.accept(NavMove.simple(NavMove.Kind.SWIM, from, new BlockPos(x, y + 1, z), SWIM_ASCEND_COST, 0, true));
        }

        // 水下下潜（氧气充裕时允许进入水底站位）。
        int below = snapshot.cell(x, y - 1, z);
        if (NavCell.isStillWater(below)
                && NavTerrainRules.hasAirBudgetForSwim(snapshot, x, y, z, x, y - 1, z,
                request.currentAir(), request.airPerTick())) {
            sink.accept(NavMove.simple(NavMove.Kind.SWIM, from, new BlockPos(x, y - 1, z),
                    SWIM_FLAT_COST + 2.0, 0, true));
        }

        // 四向水中平游、同高涉水上岸与高一格上岸。
        for (int[] dir : CARDINAL) {
            int nx = x + dir[0];
            int nz = z + dir[1];
            int nextFeet = snapshot.cell(nx, y, nz);
            int nextHead = snapshot.cell(nx, y + 1, nz);
            if (!NavCell.isLoaded(nextFeet) || !NavCell.isLoaded(nextHead)) {
                sink.markUnloadedBoundary();
                continue;
            }
            if (NavCell.isStillWater(nextFeet) && NavCell.isPassableWithoutAction(nextHead)
                    && NavTerrainRules.hasAirBudgetForSwim(snapshot, x, y, z, nx, y, nz,
                    request.currentAir(), request.airPerTick())) {
                sink.accept(NavMove.simple(NavMove.Kind.SWIM, from, new BlockPos(nx, y, nz), SWIM_FLAT_COST, 0, true));
            } else if (NavTerrainRules.isClearDry(snapshot, nx, y, nz)
                    && NavTerrainRules.isClearDry(snapshot, nx, y + 1, nz)
                    && NavCell.canWalkOn(snapshot.cell(nx, y - 1, nz))) {
                sink.accept(NavMove.simple(NavMove.Kind.SWIM, from, new BlockPos(nx, y, nz), SWIM_EXIT_COST, 0, false));
            }
            // 水中爬上高一格岸边：同时确认当前头格与再上一格均无顶板阻挡，防止矮顶水洞穿顶上岸。
            if (NavCell.canWalkOn(nextFeet)
                    && NavTerrainRules.isClearDry(snapshot, nx, y + 1, nz)
                    && NavTerrainRules.isClearDry(snapshot, nx, y + 2, nz)
                    && NavCell.isPassableWithoutAction(aboveFeet)
                    && NavCell.isPassableWithoutAction(aboveHead)) {
                sink.accept(NavMove.simple(NavMove.Kind.SWIM, from, new BlockPos(nx, y + 1, nz),
                        SWIM_EXIT_COST, 0, false));
            }
        }
    }

    // 向前垫临时方块过沟（仅在许可允许动土且角色携带垫块时启用）。
    private static void tryPlaceStepForward(NavWorldSnapshot snapshot, BlockPos from,
                                            int nx, int y, int nz, NavPlanRequest request,
                                            BlockPos virtualSupportPos, ExpansionSink sink) {
        if (!NavTerrainRules.isClearDry(snapshot, nx, y, nz)
                || !NavTerrainRules.isClearDry(snapshot, nx, y + 1, nz)) {
            return;
        }
        int supportBelow = snapshot.cell(nx, y - 1, nz);
        if (NavCell.canWalkOn(supportBelow)) return;
        if (!NavTerrainRules.canPlaceScaffoldAt(snapshot, nx, y - 1, nz, request.permit(),
                request.hasScaffoldBlocks(), request.target().sacred(), virtualSupportPos, false)) {
            return;
        }
        BlockPos placePos = new BlockPos(nx, y - 1, nz);
        sink.accept(new NavMove(NavMove.Kind.PLACE_AND_MOVE, from, new BlockPos(nx, y, nz),
                WALK_COST + PLACE_STEP_COST, 0, List.of(), List.of(placePos), List.of(), false));
    }

    // 原地柱跳上高：仅在全高实心支撑或前序虚拟支撑上展开（排除半砖、耕地、梯子与水中起跳），
    // 支持连续多层柱跳及先挖开封顶再垫高一格，统一产出 PILLAR_UP 原语。
    private static void expandPillarUp(NavWorldSnapshot snapshot, BlockPos from, NavPlanRequest request,
                                       BlockPos protectedFloor, ArrivalChanges arrival, ExpansionSink sink) {
        if (!request.hasScaffoldBlocks() || !request.permit().mayChangeTerrain()) return;
        int x = from.getX();
        int y = from.getY();
        int z = from.getZ();
        if (!NavTerrainRules.canPillarFrom(snapshot, x, y, z, arrival.virtualSupport())) {
            return;
        }
        BlockPos virtualSupportPos = arrival.virtualSupport() ? from.below() : null;
        if (!NavTerrainRules.canPlaceScaffoldAt(snapshot, x, y, z, request.permit(), true,
                request.target().sacred(), virtualSupportPos, arrival.feetCleared())) {
            return;
        }
        int upFeet = snapshot.cell(x, y + 1, z);
        int upHead = snapshot.cell(x, y + 2, z);
        if (!NavCell.isLoaded(upFeet) || !NavCell.isLoaded(upHead)) {
            sink.markUnloadedBoundary();
            return;
        }
        if (!arrival.headCleared() && !NavCell.isFreelyPassableDry(upFeet)) return;

        List<BlockPos> breaks = List.of();
        double cost = PILLAR_UP_COST;
        if (!NavCell.isFreelyPassableDry(upHead)) {
            // 头顶被封盖时，仅当许可允许挖格且通过全套保护检查才允许挖开盖顶再垫高。
            if (!NavTerrainRules.canBreakCell(snapshot, x, y + 2, z, request.permit(),
                    request.target().sacred(), protectedFloor, request.start())) {
                return;
            }
            breaks = List.of(new BlockPos(x, y + 2, z));
            cost += NavTerrainRules.breakCostOf(snapshot, x, y + 2, z);
        }
        sink.accept(new NavMove(NavMove.Kind.PILLAR_UP, from, new BlockPos(x, y + 1, z),
                cost, 0, breaks, List.of(from), List.of(), false));
    }

    // 安全垂直下挖：挖开脚下一格并直落 1 格，严禁直挖掉入深渊、岩浆、耕地或暴露侧方危险格。
    private static void expandDigDown(NavWorldSnapshot snapshot, BlockPos from, NavPlanRequest request,
                                      BlockPos protectedFloor, ArrivalChanges arrival, ExpansionSink sink) {
        if (!request.permit().changes().digsBeyondOwn() || arrival.virtualSupport()) return;
        int x = from.getX();
        int y = from.getY();
        int z = from.getZ();
        if (NavTerrainRules.isInWater(snapshot, x, y, z)) return;
        int below = snapshot.cell(x, y - 1, z);
        if (!NavCell.isLoaded(below)) {
            sink.markUnloadedBoundary();
            return;
        }
        // 梯子、藤蔓、活板门与门应由攀爬或开关通行处理，不允许垂直下挖拆掉。
        if (NavCell.isClimbable(below) || NavCell.isTrapdoor(below) || NavCell.isDoor(below)) return;
        // 即使岩浆脱困策略已激活，也不允许向下直挖会释放流体的脚下方块，避免直落入流体或淹没竖井。
        if (NavCell.hasFlag(below, NavCell.FLAG_BREAK_FLUID)) return;
        // 先确认脚下方块确实允许挖开，再探测更深一层地板与四周，避免在快照底边界的不可挖地板上误报未加载。
        if (!NavTerrainRules.canBreakCell(snapshot, x, y - 1, z, request.permit(),
                request.target().sacred(), protectedFloor, request.start())) {
            return;
        }
        int belowTwo = snapshot.cell(x, y - 2, z);
        if (!NavCell.isLoaded(belowTwo)) {
            sink.markUnloadedBoundary();
            return;
        }
        if (!NavTerrainRules.isSafeDigDownFloor(belowTwo)) return;
        if (!NavTerrainRules.areCardinalNeighborsLoaded(snapshot, x, y - 1, z)) {
            sink.markUnloadedBoundary();
            return;
        }
        if (NavTerrainRules.hasHazardCardinalNeighbor(snapshot, x, y - 1, z)) return;

        BlockPos to = new BlockPos(x, y - 1, z);
        double cost = DIG_DOWN_BASE_COST + NavTerrainRules.breakCostOf(snapshot, x, y - 1, z);
        sink.accept(new NavMove(NavMove.Kind.DIG_DOWN, from, to, cost, 1, List.of(to), List.of(), List.of(), false));
    }

    // 联动喷气背包飞升：沿当前垂直列向上扫描头顶净空，在四个正交方向找首个非树冠合法高台落脚。
    private static void expandFlyUp(NavWorldSnapshot snapshot, BlockPos from,
                                    NavPlanRequest request, ExpansionSink sink) {
        int maxBlocks = request.flyUp().maxBlocks();
        double ticksPerBlock = request.flyUp().ticksPerBlock();
        for (int[] dir : CARDINAL) {
            tryFlyUpDirection(snapshot, from, dir[0], dir[1], maxBlocks, ticksPerBlock, sink);
        }
    }

    private static void tryFlyUpDirection(NavWorldSnapshot snapshot, BlockPos from, int dx, int dz,
                                          int maxBlocks, double ticksPerBlock, ExpansionSink sink) {
        int x = from.getX();
        int y = from.getY();
        int z = from.getZ();
        for (int up = 1; up <= maxBlocks; up++) {
            int colFeet = snapshot.cell(x, y + up, z);
            int colHead = snapshot.cell(x, y + up + 1, z);
            if (!NavCell.isLoaded(colFeet) || !NavCell.isLoaded(colHead)) {
                sink.markUnloadedBoundary();
                return;
            }
            // 上升通道每一层头顶必须干燥净空，脚位不得为危险格或动态障碍。
            if (!NavCell.isFreelyPassableDry(colHead)
                    || NavCell.isHazard(colFeet)
                    || NavCell.hasFlag(colFeet, NavCell.FLAG_DYNAMIC_OBSTACLE)) {
                return;
            }
            if (up < 2) continue;
            int tx = x + dx;
            int ty = y + up;
            int tz = z + dz;
            if (!NavCell.isLoaded(snapshot.cell(tx, ty - 1, tz))
                    || !NavCell.isLoaded(snapshot.cell(tx, ty, tz))
                    || !NavCell.isLoaded(snapshot.cell(tx, ty + 1, tz))) {
                sink.markUnloadedBoundary();
                return;
            }
            if (NavTerrainRules.isSafeFlyUpLanding(snapshot, tx, ty, tz)) {
                double cost = FLY_UP_OVERHEAD + up * ticksPerBlock;
                sink.accept(NavMove.simple(NavMove.Kind.FLY_UP, from, new BlockPos(tx, ty, tz), cost, 0, false));
                return;
            }
        }
    }

    // 许可范围内挖开挡路格：覆盖平走破障、挖阶梯上坡一格与挖阶梯下坡一格。
    private static void tryDigCardinal(NavWorldSnapshot snapshot, BlockPos from,
                                       int nx, int y, int nz, NavPlanRequest request,
                                       BlockPos protectedFloor, ExpansionSink sink) {
        tryDigFlat(snapshot, from, nx, y, nz, request, protectedFloor, sink);
        tryDigAscend(snapshot, from, nx, y, nz, request, protectedFloor, sink);
        tryDigDescend(snapshot, from, nx, y, nz, request, protectedFloor, sink);
    }

    private static void tryDigFlat(NavWorldSnapshot snapshot, BlockPos from,
                                   int nx, int y, int nz, NavPlanRequest request,
                                   BlockPos protectedFloor, ExpansionSink sink) {
        if (!NavCell.canWalkOn(snapshot.cell(nx, y - 1, nz))) return;
        List<BlockPos> breaks = new ArrayList<>(2);
        double extra = collectBreaksIfNeeded(snapshot, nx, y, nz, request, protectedFloor, breaks);
        if (extra < 0.0) return;
        double headExtra = collectBreaksIfNeeded(snapshot, nx, y + 1, nz, request, protectedFloor, breaks);
        if (headExtra < 0.0 || breaks.isEmpty()) return;
        sink.accept(new NavMove(NavMove.Kind.DIG_AND_MOVE, from, new BlockPos(nx, y, nz),
                WALK_COST + extra + headExtra, 0, breaks, List.of(), List.of(), false));
    }

    private static void tryDigAscend(NavWorldSnapshot snapshot, BlockPos from,
                                     int nx, int y, int nz, NavPlanRequest request,
                                     BlockPos protectedFloor, ExpansionSink sink) {
        if (!NavCell.canWalkOn(snapshot.cell(nx, y, nz))) return;
        List<BlockPos> breaks = new ArrayList<>(3);
        double c1 = collectBreaksIfNeeded(snapshot, from.getX(), y + 2, from.getZ(), request, protectedFloor, breaks);
        if (c1 < 0.0) return;
        double c2 = collectBreaksIfNeeded(snapshot, nx, y + 1, nz, request, protectedFloor, breaks);
        if (c2 < 0.0) return;
        double c3 = collectBreaksIfNeeded(snapshot, nx, y + 2, nz, request, protectedFloor, breaks);
        if (c3 < 0.0 || breaks.isEmpty()) return;
        sink.accept(new NavMove(NavMove.Kind.DIG_AND_MOVE, from, new BlockPos(nx, y + 1, nz),
                JUMP_UP_COST + c1 + c2 + c3, 0, breaks, List.of(), List.of(), false));
    }

    private static void tryDigDescend(NavWorldSnapshot snapshot, BlockPos from,
                                      int nx, int y, int nz, NavPlanRequest request,
                                      BlockPos protectedFloor, ExpansionSink sink) {
        if (!NavCell.canWalkOn(snapshot.cell(nx, y - 2, nz))) return;
        List<BlockPos> breaks = new ArrayList<>(3);
        double c1 = collectBreaksIfNeeded(snapshot, nx, y + 1, nz, request, protectedFloor, breaks);
        if (c1 < 0.0) return;
        double c2 = collectBreaksIfNeeded(snapshot, nx, y, nz, request, protectedFloor, breaks);
        if (c2 < 0.0) return;
        double c3 = collectBreaksIfNeeded(snapshot, nx, y - 1, nz, request, protectedFloor, breaks);
        if (c3 < 0.0 || breaks.isEmpty()) return;
        sink.accept(new NavMove(NavMove.Kind.DIG_AND_MOVE, from, new BlockPos(nx, y - 1, nz),
                WALK_COST + HeuristicCosts.DESCEND_ONE_BLOCK + c1 + c2 + c3, 1,
                breaks, List.of(), List.of(), false));
    }

    // 需要穿过某格时：已可自由穿过返回 0；挡路且可挖加入列表并返回挖格代价；不可挖返回 -1。
    private static double collectBreaksIfNeeded(NavWorldSnapshot snapshot, int x, int y, int z,
                                                NavPlanRequest request, BlockPos protectedFloor,
                                                List<BlockPos> breaks) {
        if (NavTerrainRules.isClearDry(snapshot, x, y, z)) return 0.0;
        if (!NavTerrainRules.canBreakCell(snapshot, x, y, z, request.permit(),
                request.target().sacred(), protectedFloor, request.start())) {
            return -1.0;
        }
        breaks.add(new BlockPos(x, y, z));
        return NavTerrainRules.breakCostOf(snapshot, x, y, z);
    }
}
