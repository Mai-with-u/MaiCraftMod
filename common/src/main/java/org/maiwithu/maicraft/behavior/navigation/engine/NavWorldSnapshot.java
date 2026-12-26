// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.Arrays;
import java.util.Objects;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import net.minecraft.core.BlockPos;
import org.maiwithu.maicraft.behavior.navigation.HazardEscapePolicy;

/**
 * 寻路轻量区块快照：在游戏主线程从真实世界或离线测试构造器一次性拷贝而成的不可变紧凑网格。
 *
 * <p>内部以单块平铺原语数组存储所有格子的 32 位通行编码，算路线程只读本快照、绝不回查实时 {@code Level}，
 * 既隔离线程安全，又让单测能在无游戏注册表与无真实世界的纯 JUnit 环境下构造任意地形场景。
 */
final class NavWorldSnapshot {

    /** 挤过动物占据格的额外代价比照开一扇门：绕开一小段就值得绕，绕不开照样允许穿过。 */
    static final double SQUEEZABLE_CROWD_COST = 3.0;

    private final int minX;
    private final int minY;
    private final int minZ;
    private final int sizeX;
    private final int sizeY;
    private final int sizeZ;
    private final int[] cells;
    private final HazardEscapePolicy hazardEscape;
    /** 被动动物占据的格（可挤过的障碍）：照常可走，进这些格在算路时多付一份挤羊群的代价。 */
    private final LongSet squeezableCells;

    NavWorldSnapshot(int minX, int minY, int minZ, int sizeX, int sizeY, int sizeZ,
                     int[] cells, HazardEscapePolicy hazardEscape, LongSet squeezableCells) {
        this.minX = minX;
        this.minY = minY;
        this.minZ = minZ;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        this.cells = cells;
        this.hazardEscape = Objects.requireNonNull(hazardEscape, "hazardEscape");
        this.squeezableCells = squeezableCells == null || squeezableCells.isEmpty()
                ? LongSets.emptySet() : LongSets.unmodifiable(new LongOpenHashSet(squeezableCells));
    }

    /** 创建离线网格快照构造器，区间两端均包含，默认所有格为未加载状态（调用 {@link Builder#fillAir} 可快速清为空）。 */
    public static Builder builder(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        return new Builder(minX, minY, minZ, maxX, maxY, maxZ);
    }

    public int minX() { return minX; }
    public int minY() { return minY; }
    public int minZ() { return minZ; }
    public int maxX() { return minX + sizeX - 1; }
    public int maxY() { return minY + sizeY - 1; }
    public int maxZ() { return minZ + sizeZ - 1; }
    public int sizeX() { return sizeX; }
    public int sizeY() { return sizeY; }
    public int sizeZ() { return sizeZ; }

    /** 起点邻域存在岩浆时的脱困放行策略；常规地形下为 {@link HazardEscapePolicy#INACTIVE}。 */
    public HazardEscapePolicy hazardEscape() {
        return hazardEscape;
    }

    /**
     * 走进这一格要不要多付一份代价：被动动物占着的格照常可走（可挤过的障碍不算墙），
     * 但算路绕开密集的羊群优先；不在这类格上时为零。
     */
    double squeezablePenalty(BlockPos pos) {
        return squeezableCells.contains(pos.asLong()) ? SQUEEZABLE_CROWD_COST : 0.0;
    }

    public boolean inBounds(int x, int y, int z) {
        int lx = x - minX;
        int ly = y - minY;
        int lz = z - minZ;
        return lx >= 0 && lx < sizeX && ly >= 0 && ly < sizeY && lz >= 0 && lz < sizeZ;
    }

    /** 读取指定世界坐标的格子位域；越界统一返回 {@link NavCell#UNLOADED}。 */
    public int cell(int x, int y, int z) {
        int lx = x - minX;
        int ly = y - minY;
        int lz = z - minZ;
        if (lx < 0 || lx >= sizeX || ly < 0 || ly >= sizeY || lz < 0 || lz >= sizeZ) {
            return NavCell.UNLOADED;
        }
        return cells[(ly * sizeZ + lz) * sizeX + lx];
    }

    public int cell(BlockPos pos) {
        return cell(pos.getX(), pos.getY(), pos.getZ());
    }

    public boolean isLoaded(int x, int y, int z) {
        return NavCell.isLoaded(cell(x, y, z));
    }

    public boolean isSacred(int x, int y, int z) {
        return NavCell.hasFlag(cell(x, y, z), NavCell.FLAG_SACRED);
    }

    public boolean isProtected(int x, int y, int z) {
        return NavCell.hasFlag(cell(x, y, z), NavCell.FLAG_PROTECTED);
    }

    /**
     * 计算脚位在 {@code (x, y, z)} 时角色脚底的实际世界 Y 高度：
     * 支撑格为整格实心时等于 {@code y}；支撑格为下半砖或矮平顶时等于 {@code (y - 1) + 顶高}，
     * 便于统一计算上坡高差与真实摔落距离。
     */
    public double standingSurfaceY(int x, int y, int z) {
        int support = cell(x, y - 1, z);
        if (!NavCell.canWalkOn(support)) {
            return y;
        }
        int top = NavCell.topSixteenths(support);
        if (top <= 0) {
            return y;
        }
        return (y - 1) + (top / 16.0);
    }

    /** 判断从正交邻格走向门格时当前姿态是否可直接通行。 */
    public boolean isDoorPassableAsIs(int doorX, int doorY, int doorZ, int fromX, int fromZ) {
        return NavCell.isDoorPassableAsIs(cell(doorX, doorY, doorZ), doorX, doorZ, fromX, fromZ);
    }

    /**
     * 离线网格快照构造器：不依赖任何 Minecraft 方块注册表或实时世界，便于快速构建平地、楼梯、门、
     * 沟壑、水域、保护区与密闭矿坑等单测场景。
     */
    public static final class Builder {
        private final int minX;
        private final int minY;
        private final int minZ;
        private final int sizeX;
        private final int sizeY;
        private final int sizeZ;
        private final int[] cells;
        private final LongOpenHashSet squeezableCells = new LongOpenHashSet();
        private HazardEscapePolicy hazardEscape = HazardEscapePolicy.INACTIVE;

        private Builder(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
            if (maxX < minX || maxY < minY || maxZ < minZ) {
                throw new IllegalArgumentException("快照边界无效");
            }
            this.minX = minX;
            this.minY = minY;
            this.minZ = minZ;
            this.sizeX = maxX - minX + 1;
            this.sizeY = maxY - minY + 1;
            this.sizeZ = maxZ - minZ + 1;
            long total = (long) sizeX * sizeY * sizeZ;
            if (total > 2_000_000L) {
                throw new IllegalArgumentException("快照体积过大：" + total);
            }
            this.cells = new int[(int) total];
        }

        /** 将整个快照范围填充为可自由通行的空气格（可放置垫块）。 */
        public Builder fillAir() {
            Arrays.fill(cells, defaultAir());
            return this;
        }

        /** 在指定区域铺设一整层可站立天然实心方块。 */
        public Builder fillFloor(int y) {
            return fillBox(minX, y, minZ, minX + sizeX - 1, y, minZ + sizeZ - 1, defaultSolid(true));
        }

        /** 在闭区间内批量写入同一格子编码。 */
        public Builder fillBox(int x1, int y1, int z1, int x2, int y2, int z2, int encoded) {
            int lx1 = Math.max(minX, Math.min(x1, x2));
            int lx2 = Math.min(minX + sizeX - 1, Math.max(x1, x2));
            int ly1 = Math.max(minY, Math.min(y1, y2));
            int ly2 = Math.min(minY + sizeY - 1, Math.max(y1, y2));
            int lz1 = Math.max(minZ, Math.min(z1, z2));
            int lz2 = Math.min(minZ + sizeZ - 1, Math.max(z1, z2));
            for (int y = ly1; y <= ly2; y++) {
                int yOffset = (y - minY) * sizeZ;
                for (int z = lz1; z <= lz2; z++) {
                    int rowOffset = (yOffset + (z - minZ)) * sizeX;
                    for (int x = lx1; x <= lx2; x++) {
                        cells[rowOffset + (x - minX)] = encoded;
                    }
                }
            }
            return this;
        }

        public Builder setCell(int x, int y, int z, int encoded) {
            int idx = indexOf(x, y, z);
            if (idx >= 0) cells[idx] = encoded;
            return this;
        }

        public Builder setAir(int x, int y, int z) {
            return setCell(x, y, z, defaultAir());
        }

        /** 设置一格可站立的天然实心方块（默认可挖、工具可采收、可附着垫块）。 */
        public Builder setSolid(int x, int y, int z) {
            return setCell(x, y, z, defaultSolid(true));
        }

        /** 设置一格人工建造的实心方块（仅 ANY 许可档可挖，NATURAL 档不主动硬凿）。 */
        public Builder setManMadeSolid(int x, int y, int z) {
            return setCell(x, y, z, defaultSolid(false));
        }

        /** 设置一格不可破坏的基岩类实心方块。 */
        public Builder setUnbreakableSolid(int x, int y, int z) {
            return setCell(x, y, z, NavCell.pack(NavCell.SOLID, NavCell.FULL_TOP_SIXTEENTHS,
                    NavCell.FLAG_CAN_WALK_ON | NavCell.FLAG_PLACE_SUPPORT, 15));
        }

        /** 设置一格树叶（可常规站立与天然挖掘，顶高 16/16，供飞升避树冠测试使用）。 */
        public Builder setLeaves(int x, int y, int z) {
            int flags = NavCell.FLAG_CAN_WALK_ON
                    | NavCell.FLAG_BREAKABLE
                    | NavCell.FLAG_NATURAL_BREAK
                    | NavCell.FLAG_CAN_HARVEST
                    | NavCell.FLAG_PLACE_SUPPORT;
            return setCell(x, y, z, NavCell.pack(NavCell.LEAVES, NavCell.FULL_TOP_SIXTEENTHS, flags, 1));
        }

        /** 设置一格耕地（可平走站立，顶高 15/16，供下落与安全下挖禁踩耕地测试使用）。 */
        public Builder setFarmland(int x, int y, int z) {
            int flags = NavCell.FLAG_CAN_WALK_ON
                    | NavCell.FLAG_BREAKABLE
                    | NavCell.FLAG_CAN_HARVEST;
            return setCell(x, y, z, NavCell.pack(NavCell.FARMLAND, 15, flags, 1));
        }

        /** 设置一格半砖、楼梯或矮平顶（顶高单位 1/16 格，例如半砖 8、床 9、楼梯 16）。 */
        public Builder setLowStep(int x, int y, int z, int topSixteenths) {
            int flags = NavCell.FLAG_CAN_WALK_ON | NavCell.FLAG_BREAKABLE | NavCell.FLAG_CAN_HARVEST;
            if (topSixteenths >= NavCell.FULL_TOP_SIXTEENTHS) {
                flags |= NavCell.FLAG_PLACE_SUPPORT;
            }
            return setCell(x, y, z, NavCell.pack(NavCell.LOW_STEP, topSixteenths, flags, 2));
        }

        /** 设置一格高碰撞阻挡物（如 1.5 格栅栏/石墙，顶高 24/16，不能 1 格跳上）。 */
        public Builder setFence(int x, int y, int z) {
            return setCell(x, y, z, NavCell.pack(NavCell.BLOCKED, NavCell.FENCE_TOP_SIXTEENTHS,
                    NavCell.FLAG_BREAKABLE | NavCell.FLAG_CAN_HARVEST, 2));
        }

        /** 设置双格高可手开木门（同时写入脚部和头部两格，自动标硬禁挖防止寻路拆门）。 */
        public Builder setDoor(int x, int y, int z, boolean axisX, boolean open) {
            int flags = NavCell.FLAG_DO_NOT_BREAK | (open ? NavCell.FLAG_OPEN : 0)
                    | (axisX ? NavCell.FLAG_DOOR_AXIS_X : 0);
            int encoded = NavCell.pack(NavCell.DOOR, 0, flags, 2);
            setCell(x, y, z, encoded);
            setCell(x, y + 1, z, encoded);
            return this;
        }

        /** 设置单格可手开栅栏门（自动标硬禁挖）。 */
        public Builder setFenceGate(int x, int y, int z, boolean open) {
            int flags = NavCell.FLAG_DO_NOT_BREAK | NavCell.FLAG_GATE_OR_TOP_HALF
                    | (open ? NavCell.FLAG_OPEN : 0);
            return setCell(x, y, z, NavCell.pack(NavCell.DOOR, 0, flags, 2));
        }

        /** 设置单格可手开活板门（关闭时可站立，打开时可上下穿过）。 */
        public Builder setTrapdoor(int x, int y, int z, boolean topHalf, boolean open) {
            int flags = NavCell.FLAG_DO_NOT_BREAK
                    | (open ? NavCell.FLAG_OPEN : NavCell.FLAG_CAN_WALK_ON)
                    | (topHalf ? NavCell.FLAG_GATE_OR_TOP_HALF : 0);
            int top = open ? 0 : (topHalf ? NavCell.FULL_TOP_SIXTEENTHS : 3);
            return setCell(x, y, z, NavCell.pack(NavCell.TRAPDOOR, top, flags, 2));
        }

        /** 设置可攀爬格（梯子或藤蔓；本身无实心顶面，不置可站立地面标记）。 */
        public Builder setClimbable(int x, int y, int z) {
            return setCell(x, y, z, NavCell.pack(NavCell.CLIMBABLE, 0,
                    NavCell.FLAG_BREAKABLE | NavCell.FLAG_CAN_HARVEST, 1));
        }

        /** 设置静水源格。 */
        public Builder setWater(int x, int y, int z) {
            return setCell(x, y, z, NavCell.pack(NavCell.WATER_STILL, 0, NavCell.FLAG_REPLACEABLE, 0));
        }

        /** 设置流动水格。 */
        public Builder setFlowingWater(int x, int y, int z) {
            return setCell(x, y, z, NavCell.pack(NavCell.WATER_FLOW, 0, NavCell.FLAG_REPLACEABLE, 0));
        }

        /** 设置危险格（岩浆、火、仙人掌、甜浆果丛或吃过亏的方块）。 */
        public Builder setHazard(int x, int y, int z) {
            return setCell(x, y, z, NavCell.pack(NavCell.HAZARD, 0, NavCell.FLAG_PAINFUL, 0));
        }

        /** 设置普通不可穿过、不可站立的阻挡格（如细雪、蜘蛛网、蜂蜜块等）。 */
        public Builder setBlocked(int x, int y, int z) {
            return setCell(x, y, z, NavCell.pack(NavCell.BLOCKED, NavCell.FULL_TOP_SIXTEENTHS, 0, 0));
        }

        /** 标记为减伤缓冲地面（干草块）。 */
        public Builder setCushionFloor(int x, int y, int z) {
            return setCell(x, y, z, NavCell.withFlags(defaultSolid(true), NavCell.FLAG_CUSHION_LANDING));
        }

        /** 标记为床落点（摔落距离减半、矮平顶）。 */
        public Builder setBedFloor(int x, int y, int z) {
            return setCell(x, y, z, NavCell.pack(NavCell.LOW_STEP, 9,
                    NavCell.FLAG_CAN_WALK_ON | NavCell.FLAG_DO_NOT_BREAK | NavCell.FLAG_BED_LANDING, 2));
        }

        /** 叠加任意标志位（如保护区、神圣格、释液、落沙、动态障碍等）。 */
        public Builder addFlags(int x, int y, int z, int flags) {
            int idx = indexOf(x, y, z);
            if (idx >= 0) cells[idx] = NavCell.withFlags(cells[idx], flags);
            return this;
        }

        /** 移除指定标志位（如移除 {@link NavCell#FLAG_CAN_HARVEST} 模拟缺少合适工具）。 */
        public Builder removeFlags(int x, int y, int z, int flags) {
            int idx = indexOf(x, y, z);
            if (idx >= 0) cells[idx] = NavCell.withoutFlags(cells[idx], flags);
            return this;
        }

        public Builder setProtected(int x, int y, int z) {
            return addFlags(x, y, z, NavCell.FLAG_PROTECTED);
        }

        public Builder setSacred(int x, int y, int z) {
            return addFlags(x, y, z, NavCell.FLAG_SACRED);
        }

        public Builder setDynamicObstacle(int x, int y, int z) {
            return addFlags(x, y, z, NavCell.FLAG_DYNAMIC_OBSTACLE);
        }

        /** 标记一格被被动动物占着（可挤过的障碍）：照常可走，算路进这一格多付一份挤羊群的代价。 */
        public Builder addSqueezableCell(int x, int y, int z) {
            int idx = indexOf(x, y, z);
            if (idx >= 0) squeezableCells.add(BlockPos.asLong(x, y, z));
            return this;
        }

        public Builder hazardEscape(HazardEscapePolicy policy) {
            this.hazardEscape = Objects.requireNonNull(policy, "policy");
            return this;
        }

        public NavWorldSnapshot build() {
            return new NavWorldSnapshot(minX, minY, minZ, sizeX, sizeY, sizeZ,
                    cells.clone(), hazardEscape, squeezableCells);
        }

        private int indexOf(int x, int y, int z) {
            int lx = x - minX;
            int ly = y - minY;
            int lz = z - minZ;
            if (lx < 0 || lx >= sizeX || ly < 0 || ly >= sizeY || lz < 0 || lz >= sizeZ) {
                return -1;
            }
            return (ly * sizeZ + lz) * sizeX + lx;
        }

        public static int defaultAir() {
            return NavCell.pack(NavCell.AIR, 0, NavCell.FLAG_REPLACEABLE, 0);
        }

        public static int defaultSolid(boolean natural) {
            int flags = NavCell.FLAG_CAN_WALK_ON
                    | NavCell.FLAG_BREAKABLE
                    | NavCell.FLAG_CAN_HARVEST
                    | NavCell.FLAG_PLACE_SUPPORT
                    | (natural ? NavCell.FLAG_NATURAL_BREAK : 0);
            return NavCell.pack(NavCell.SOLID, NavCell.FULL_TOP_SIXTEENTHS, flags, natural ? 2 : 3);
        }
    }
}
