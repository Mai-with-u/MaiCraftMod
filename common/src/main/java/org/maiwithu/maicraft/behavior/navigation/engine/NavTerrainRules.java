// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.BlockPos;
import org.maiwithu.maicraft.behavior.navigation.HazardEscapePolicy;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.util.SwimAirBudget;
import org.maiwithu.maicraft.game.player.FallDamage;
import org.maiwithu.maicraft.kernel.goal.Permissions;

/**
 * 寻路地形规则判别（纯函数）：集中校验某格是否可穿过、可站立、安全下落、允许水下呼吸、
 * 允许在当前许可下破坏或放置临时垫块，避免多处原语各自写一套不一致的判断。
 */
final class NavTerrainRules {

    /** 玩家不跳跃可直接迈上的最大高度差（格）。 */
    static final double MAX_STEP_UP_HEIGHT = 0.6;
    /** 玩家单次跳跃能踩上的最大高度差（格，拦截 1.5 格栅栏与石墙）。 */
    static final double MAX_JUMP_UP_HEIGHT = 1.25;
    /** 普通安全下落向下扫描落点的最大探测格数。 */
    static final int MAX_DROP_SCAN = 24;
    /** 启用空中刹车或落地救援时向下扫描落点的最大探测格数。 */
    static final int MAX_RESCUE_DROP_SCAN = 48;
    /** 水下向上探测透气水面的最大探测格数。 */
    static final int MAX_SURFACE_SCAN = 32;

    private NavTerrainRules() {}

    /** 判断该格是否可不经任何交互直接作为干燥脚位或头位穿过。 */
    static boolean isClearDry(NavWorldSnapshot snapshot, int x, int y, int z) {
        return NavCell.isFreelyPassableDry(snapshot.cell(x, y, z));
    }

    /** 判断某格是否为可安全站立的陆地支撑（或由上一步刚垫出的临时支撑）。 */
    static boolean hasSolidSupport(NavWorldSnapshot snapshot, int x, int y, int z, boolean virtualSupport) {
        if (virtualSupport) return true;
        return NavCell.canWalkOn(snapshot.cell(x, y, z));
    }

    /** 判断站在 (x, y, z) 时是否落在实心地面上（用于到达校验与起跳前提）。 */
    static boolean isStandingOnGround(NavWorldSnapshot snapshot, int x, int y, int z, boolean virtualSupport) {
        if (virtualSupport) return true;
        int support = snapshot.cell(x, y - 1, z);
        if (!NavCell.canWalkOn(support)) return false;
        // 攀爬在梯子半空且下方也是梯子时，不算站实地面；但下方是实心块时算站实。
        return !NavCell.isClimbable(support);
    }

    /** 判断 (x, y, z) 是否泡在水中（脚格或头格为水）。 */
    static boolean isInWater(NavWorldSnapshot snapshot, int x, int y, int z) {
        return NavCell.isWater(snapshot.cell(x, y, z)) || NavCell.isWater(snapshot.cell(x, y + 1, z));
    }

    /**
     * 判断角色能否在不破坏方块的前提下进入 (x, y, z) 站立，若经过门或活板门需要切换姿态，
     * 会在调用方单独记录交互目标。这里检查脚部与头部均为非危险且非静态阻挡格。
     */
    static boolean isSpaceClearForWalk(NavWorldSnapshot snapshot, int x, int y, int z) {
        int feet = snapshot.cell(x, y, z);
        int head = snapshot.cell(x, y + 1, z);
        return isWalkableInterior(feet) && isWalkableInterior(head);
    }

    /** 允许普通行走与开门穿越的格内状态：空气、可攀爬格、可手开门或打开的活板门。 */
    static boolean isWalkableInterior(int cell) {
        if (NavCell.isFreelyPassableDry(cell)) return true;
        if (NavCell.isDoor(cell) && !NavCell.hasFlag(cell, NavCell.FLAG_DYNAMIC_OBSTACLE) && !NavCell.isHazard(cell)) {
            return true;
        }
        return NavCell.isTrapdoor(cell) && !NavCell.hasFlag(cell, NavCell.FLAG_DYNAMIC_OBSTACLE) && !NavCell.isHazard(cell);
    }

    /**
     * 校验从 (fromX, fromZ) 迈向目标格 (toX, toY, toZ) 时是否需要右键开关门或活板门。
     * 返回需要交互的目标格坐标；无需交互返回 null。
     */
    static BlockPos requiredDoorInteraction(NavWorldSnapshot snapshot, int fromX, int fromZ,
                                            int toX, int toY, int toZ) {
        int feetCell = snapshot.cell(toX, toY, toZ);
        if (NavCell.isDoor(feetCell)) {
            if (!NavCell.isDoorPassableAsIs(feetCell, toX, toZ, fromX, fromZ)) {
                return new BlockPos(toX, toY, toZ);
            }
            return null;
        }
        if (NavCell.isTrapdoor(feetCell) && !NavCell.hasFlag(feetCell, NavCell.FLAG_OPEN)) {
            return new BlockPos(toX, toY, toZ);
        }
        int headCell = snapshot.cell(toX, toY + 1, toZ);
        if (NavCell.isDoor(headCell) && !NavCell.isDoorPassableAsIs(headCell, toX, toZ, fromX, fromZ)) {
            return new BlockPos(toX, toY + 1, toZ);
        }
        if (NavCell.isTrapdoor(headCell) && !NavCell.hasFlag(headCell, NavCell.FLAG_OPEN)) {
            return new BlockPos(toX, toY + 1, toZ);
        }
        return null;
    }

    /** 读取落点支撑格对应的摔落缓冲类别（干草块、床或普通地面）。 */
    static FallDamage.Landing landingKindOf(int supportCell) {
        if (NavCell.hasFlag(supportCell, NavCell.FLAG_CUSHION_LANDING)) return FallDamage.Landing.CUSHIONED;
        if (NavCell.hasFlag(supportCell, NavCell.FLAG_BED_LANDING)) return FallDamage.Landing.BED;
        return FallDamage.Landing.ORDINARY;
    }

    /**
     * 校验某次下落是否安全：复用全仓唯一的 {@link FallDamage} 计算净伤害，
     * 要求落完既存活且保留至少一半最大生命值。
     */
    static boolean isSafeFall(FallDamage fallDamage, float maxHealth, double dropDistance, int supportCell) {
        FallDamage.Landing landing = landingKindOf(supportCell);
        float damage = fallDamage.damage(dropDistance, landing, false);
        if (!Float.isFinite(damage)) return false;
        if (damage <= 0.0f) return true;
        return fallDamage.survives(dropDistance, landing, false)
                && fallDamage.keepsHalf(maxHealth, dropDistance, landing, false);
    }

    /**
     * 计算某水下位置垂直上浮到最近空气格所需的上升高度（格）；
     * 若正上方被实心方块堵死无法直浮，返回极大值表示不能指望垂直换气。
     */
    static double verticalRiseToAir(NavWorldSnapshot snapshot, int x, int y, int z) {
        int headCell = snapshot.cell(x, y + 1, z);
        if (!NavCell.isWater(headCell) && NavCell.isFreelyPassableDry(headCell)) {
            return 0.0;
        }
        for (int dy = 1; dy <= MAX_SURFACE_SCAN; dy++) {
            int probe = snapshot.cell(x, y + 1 + dy, z);
            if (!NavCell.isLoaded(probe)) {
                return dy + 4.0;
            }
            if (NavCell.isFreelyPassableDry(probe)) {
                return dy;
            }
            if (!NavCell.isWater(probe)) {
                return Double.POSITIVE_INFINITY;
            }
        }
        return Double.POSITIVE_INFINITY;
    }

    /**
     * 结合 {@link SwimAirBudget} 判断角色是否拥有足够氧气进入目标水下格：
     * 目标头顶是空气可直接呼吸时始终允许；否则估算浮出所需氧气并与当前余量比对，
     * 已处于缺氧状态时仅放行能让上浮高度严格缩短的脱险步。
     */
    static boolean hasAirBudgetForSwim(NavWorldSnapshot snapshot, int fromX, int fromY, int fromZ,
                                       int toX, int toY, int toZ, int currentAir, double airPerTick) {
        double nextRise = verticalRiseToAir(snapshot, toX, toY, toZ);
        if (nextRise <= 0.0) return true;
        int needed = Double.isFinite(nextRise)
                ? SwimAirBudget.requiredAirForAscent(nextRise, airPerTick)
                : Integer.MAX_VALUE;
        if (currentAir >= needed) return true;
        // 氧气已经吃紧：只放行严格更靠近水面的步子（向上浮或游向无顶盖浅处），避免继续向深水或顶板下钻。
        double currentRise = verticalRiseToAir(snapshot, fromX, fromY, fromZ);
        return toY > fromY || nextRise + 0.5 < currentRise;
    }

    /**
     * 判断指定格子在当前地形许可、目标脚下地板保护与脱困策略下是否允许挖开。
     */
    static boolean canBreakCell(NavWorldSnapshot snapshot, int x, int y, int z,
                                TerrainPermit permit, LongSet sacred,
                                BlockPos protectedFloor, BlockPos startPos) {
        Permissions.BlockChanges changes = permit.changes();
        if (!changes.digsBeyondOwn()) return false;
        int cell = snapshot.cell(x, y, z);
        if (!NavCell.isLoaded(cell) || !NavCell.hasFlag(cell, NavCell.FLAG_BREAKABLE)) return false;
        if (NavCell.hasFlag(cell, NavCell.FLAG_DYNAMIC_OBSTACLE)) return false;
        if (NavCell.hasFlag(cell, NavCell.FLAG_SACRED) || NavCell.hasFlag(cell, NavCell.FLAG_PROTECTED)) return false;
        if (sacred != null && sacred.contains(BlockPos.asLong(x, y, z))) return false;
        if (NavCell.hasFlag(cell, NavCell.FLAG_DO_NOT_BREAK)) return false;
        if (!NavCell.hasFlag(cell, NavCell.FLAG_CAN_HARVEST)) return false;
        if (NavCell.hasFlag(cell, NavCell.FLAG_BREAK_FALLING)) return false;
        if (changes == Permissions.BlockChanges.NATURAL && !NavCell.hasFlag(cell, NavCell.FLAG_NATURAL_BREAK)) {
            return false;
        }
        // 不为了靠近目标而挖塌终点自己脚下的地板。
        if (protectedFloor != null && protectedFloor.getX() == x
                && protectedFloor.getY() == y && protectedFloor.getZ() == z) {
            return false;
        }
        if (NavCell.hasFlag(cell, NavCell.FLAG_BREAK_FLUID)) {
            return permittedByHazardEscape(snapshot, startPos, x, y, z);
        }
        return true;
    }

    // 常规情况严禁挖开邻接流体的格；仅当起点已在岩浆致死邻域内、开口远离岩浆且不掀开头顶岩浆时放行脱困。
    private static boolean permittedByHazardEscape(NavWorldSnapshot snapshot, BlockPos startPos,
                                                   int x, int y, int z) {
        HazardEscapePolicy escape = snapshot.hazardEscape();
        if (!escape.active() || startPos == null) return false;
        if (NavCell.isHazard(snapshot.cell(x, y + 1, z))) return false;
        return escape.permitsBreakingBesideLava(startPos, x, y, z);
    }

    /** 计算挖开指定单格的附加惩罚代价（确保显著高于绕远走门）。 */
    static double breakCostOf(NavWorldSnapshot snapshot, int x, int y, int z) {
        int cell = snapshot.cell(x, y, z);
        double cost = 28.0 + NavCell.breakTier(cell) * 8.0;
        if (NavCell.hasFlag(cell, NavCell.FLAG_SOFT_AVOID_BREAK) || NavCell.hasFlag(cell, NavCell.FLAG_PAINFUL)) {
            cost += 60.0;
        }
        return cost;
    }

    /**
     * 判断指定格子是否允许放置临时垫块：
     * 需要许可允许动土、角色携带可用垫块、格内可替换（或刚被前面步骤挖空）且非神圣、非保护、非动态障碍，
     * 并存在至少一个可供贴面放置的坚固邻格（或刚垫出的虚拟支撑）。
     */
    static boolean canPlaceScaffoldAt(NavWorldSnapshot snapshot, int x, int y, int z,
                                      TerrainPermit permit, boolean hasScaffoldBlocks,
                                      LongSet sacred, BlockPos virtualSupportPos, boolean recentlyCleared) {
        if (!hasScaffoldBlocks || !permit.mayChangeTerrain()) return false;
        int cell = snapshot.cell(x, y, z);
        if (!NavCell.isLoaded(cell)) return false;
        if (!recentlyCleared && !NavCell.hasFlag(cell, NavCell.FLAG_REPLACEABLE)) return false;
        if (NavCell.isHazard(cell) || NavCell.hasFlag(cell, NavCell.FLAG_DYNAMIC_OBSTACLE)) return false;
        if (NavCell.hasFlag(cell, NavCell.FLAG_SACRED) || NavCell.hasFlag(cell, NavCell.FLAG_PROTECTED)) return false;
        if (sacred != null && sacred.contains(BlockPos.asLong(x, y, z))) return false;
        return hasPlaceSupportNeighbor(snapshot, x, y, z, virtualSupportPos);
    }

    /**
     * 判断站在 (x, y, z) 时是否具备适合原地柱跳的全高实心支撑或前序步虚拟支撑：
     * 排除水中起跳、梯子、活板门以及矮半砖、床、耕地等非全高支撑面，避免原地对非整格支撑放块错位。
     */
    static boolean canPillarFrom(NavWorldSnapshot snapshot, int x, int y, int z, boolean virtualSupport) {
        if (isInWater(snapshot, x, y, z)) return false;
        if (NavCell.isClimbable(snapshot.cell(x, y, z))) return false;
        if (virtualSupport) return true;
        int support = snapshot.cell(x, y - 1, z);
        if (!NavCell.canWalkOn(support) || NavCell.isClimbable(support) || NavCell.isTrapdoor(support)) {
            return false;
        }
        return NavCell.topSixteenths(support) >= NavCell.FULL_TOP_SIXTEENTHS;
    }

    /** 判断安全下挖落点下方的地板是否可靠（已加载、可站立、非耕地且非危险格）。 */
    static boolean isSafeDigDownFloor(int belowTwoCell) {
        return NavCell.isLoaded(belowTwoCell)
                && NavCell.canWalkOn(belowTwoCell)
                && !NavCell.isFarmland(belowTwoCell)
                && !NavCell.isHazard(belowTwoCell);
    }

    /** 判断指定格子的水平四个正交邻格是否已全部加载。 */
    static boolean areCardinalNeighborsLoaded(NavWorldSnapshot snapshot, int x, int y, int z) {
        return NavCell.isLoaded(snapshot.cell(x + 1, y, z))
                && NavCell.isLoaded(snapshot.cell(x - 1, y, z))
                && NavCell.isLoaded(snapshot.cell(x, y, z + 1))
                && NavCell.isLoaded(snapshot.cell(x, y, z - 1));
    }

    /** 判断指定格子的水平四个正交邻格是否存在危险格（防止垂直下挖暴露岩浆、火焰或仙人掌）。 */
    static boolean hasHazardCardinalNeighbor(NavWorldSnapshot snapshot, int x, int y, int z) {
        return NavCell.isHazard(snapshot.cell(x + 1, y, z))
                || NavCell.isHazard(snapshot.cell(x - 1, y, z))
                || NavCell.isHazard(snapshot.cell(x, y, z + 1))
                || NavCell.isHazard(snapshot.cell(x, y, z - 1));
    }

    /**
     * 判断高空救援落点格是否允许放置落地救援道具（水桶、缓冲块或船）：
     * 必须已加载、可替换、非危险且非动态障碍，且不在保护区与目标神圣保护格范围内。
     */
    static boolean canPlaceLandingAidAt(NavWorldSnapshot snapshot, int x, int y, int z, LongSet sacred) {
        int cell = snapshot.cell(x, y, z);
        if (!NavCell.isLoaded(cell) || !NavCell.hasFlag(cell, NavCell.FLAG_REPLACEABLE)) return false;
        if (NavCell.isHazard(cell) || NavCell.hasFlag(cell, NavCell.FLAG_DYNAMIC_OBSTACLE)) return false;
        if (NavCell.hasFlag(cell, NavCell.FLAG_PROTECTED) || NavCell.hasFlag(cell, NavCell.FLAG_SACRED)) return false;
        return sacred == null || !sacred.contains(BlockPos.asLong(x, y, z));
    }

    /**
     * 判断指定落点是否允许喷气背包飞升落脚：支撑面必须可站立且不得为树叶（避免飞上树冠），
     * 落点脚格与头格均需干燥净空。
     */
    static boolean isSafeFlyUpLanding(NavWorldSnapshot snapshot, int tx, int ty, int tz) {
        int support = snapshot.cell(tx, ty - 1, tz);
        if (!NavCell.canWalkOn(support) || NavCell.isLeaves(support)) return false;
        return isClearDry(snapshot, tx, ty, tz) && isClearDry(snapshot, tx, ty + 1, tz);
    }

    private static boolean hasPlaceSupportNeighbor(NavWorldSnapshot snapshot, int x, int y, int z,
                                                   BlockPos virtualSupportPos) {
        int[][] offsets = {{0, -1, 0}, {1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}, {0, 1, 0}};
        for (int[] off : offsets) {
            int nx = x + off[0];
            int ny = y + off[1];
            int nz = z + off[2];
            if (virtualSupportPos != null && virtualSupportPos.getX() == nx
                    && virtualSupportPos.getY() == ny && virtualSupportPos.getZ() == nz) {
                return true;
            }
            if (NavCell.hasFlag(snapshot.cell(nx, ny, nz), NavCell.FLAG_PLACE_SUPPORT)) {
                return true;
            }
        }
        return false;
    }
}
