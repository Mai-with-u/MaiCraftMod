// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

/**
 * 寻路快照单个方块的 32 位紧凑位域编码与解码：在主线程建快照时将方块通行类别、碰撞顶高、
 * 门与活板门姿态、保护与挖掘约束压缩为单个原语整数，使后台算路线程全程零对象分配、零回查实时世界。
 *
 * <p>位布局：
 * <ul>
 *   <li>0..3 位：主通行类别（0=未加载，1=空气，2=整格实心，3=矮平顶/台阶，4=可开门/栅栏门，5=活板门，
 *       6=可攀爬，7=静水，8=流动水，9=危险格，10=非完整阻挡，11=树叶，12=耕地）。</li>
 *   <li>4..8 位：碰撞顶高（单位 1/16 格，范围 0..31，如半砖 8、整格 16、栅栏 24）。</li>
 *   <li>9..11 位：门与活板门姿态（开启标志、X 轴朝向、栅栏门或上半活板门标记）。</li>
 *   <li>12..27 位：站立、挖掘、保护、流体、落沙、替换与减伤落点等布尔标志。</li>
 *   <li>28..31 位：挖掘耗时档位（0..15）。</li>
 * </ul>
 */
public final class NavCell {

    public static final int KIND_MASK = 0xF;
    public static final int UNLOADED = 0;
    public static final int AIR = 1;
    public static final int SOLID = 2;
    public static final int LOW_STEP = 3;
    public static final int DOOR = 4;
    public static final int TRAPDOOR = 5;
    public static final int CLIMBABLE = 6;
    public static final int WATER_STILL = 7;
    public static final int WATER_FLOW = 8;
    public static final int HAZARD = 9;
    public static final int BLOCKED = 10;
    /** 树叶格：可常规站立与天然挖掘，但喷气背包飞升禁止落在树冠上。 */
    public static final int LEAVES = 11;
    /** 耕地格：可平走站立（顶高 15/16），但下落与安全下挖禁止踩塌耕地。 */
    public static final int FARMLAND = 12;

    private static final int TOP_SHIFT = 4;
    private static final int TOP_MASK = 0x1F;
    private static final int BREAK_TIER_SHIFT = 28;
    private static final int BREAK_TIER_MASK = 0xF;

    /** 门、栅栏门或活板门当前处于打开状态。 */
    public static final int FLAG_OPEN = 1 << 9;
    /** 门朝向轴为 X 轴（未置位表示 Z 轴）。 */
    public static final int FLAG_DOOR_AXIS_X = 1 << 10;
    /** 对门类别表示栅栏门；对活板门类别表示位于格子上半部。 */
    public static final int FLAG_GATE_OR_TOP_HALF = 1 << 11;

    /** 角色可踩在该格顶部稳定站立。 */
    public static final int FLAG_CAN_WALK_ON = 1 << 12;
    /** 方块本身可破坏（非空气、非液体、硬度非负）。 */
    public static final int FLAG_BREAKABLE = 1 << 13;
    /** 属于天然或低价值散装地形（天然方块许可档放行挖掘）。 */
    public static final int FLAG_NATURAL_BREAK = 1 << 14;
    /** 角色当前工具可正常挖通并取得掉落物。 */
    public static final int FLAG_CAN_HARVEST = 1 << 15;
    /** 硬禁挖：命中禁挖标签或重要功能设施。 */
    public static final int FLAG_DO_NOT_BREAK = 1 << 16;
    /** 受保护区或额外保护地标保护，禁止破坏或垫块掩埋。 */
    public static final int FLAG_PROTECTED = 1 << 17;
    /** 目标编译声明的神圣格，途中不得破坏或掩埋。 */
    public static final int FLAG_SACRED = 1 << 18;
    /** 挖开该格会从上方或水平四周放出液体。 */
    public static final int FLAG_BREAK_FLUID = 1 << 19;
    /** 挖开该格会导致正上方沙子、沙砾等重力方块塌落。 */
    public static final int FLAG_BREAK_FALLING = 1 << 20;
    /** 可直接作为放置临时垫块的目标空位（空气或可替换花草）。 */
    public static final int FLAG_REPLACEABLE = 1 << 21;
    /** 具有坚固侧面或顶面，可贴面附着放置临时垫块。 */
    public static final int FLAG_PLACE_SUPPORT = 1 << 22;
    /** 软避挖高惩罚（例如有价值容器或吃过亏的方块）。 */
    public static final int FLAG_SOFT_AVOID_BREAK = 1 << 23;
    /** 临时障碍或动态实体、移动物理结构占据的阻挡格。 */
    public static final int FLAG_DYNAMIC_OBSTACLE = 1 << 24;
    /** 减伤缓冲落点（干草块）。 */
    public static final int FLAG_CUSHION_LANDING = 1 << 25;
    /** 床落点（摔落距离减半）。 */
    public static final int FLAG_BED_LANDING = 1 << 26;
    /** 吃过亏或触碰即受伤的危险来源。 */
    public static final int FLAG_PAINFUL = 1 << 27;

    /** 薄层顶高上限（2/16 格，如地毯），不视作抬高脚位。 */
    public static final int THIN_TOP_SIXTEENTHS = 2;
    /** 整格顶高（16/16 格）。 */
    public static final int FULL_TOP_SIXTEENTHS = 16;
    /** 栅栏与石墙顶高（24/16 格，超出一步跳跃极限）。 */
    public static final int FENCE_TOP_SIXTEENTHS = 24;

    private NavCell() {}

    /** 按通行类别、顶高（1/16 格）、标志位与挖掘耗时档位组装 32 位格子编码。 */
    public static int pack(int kind, int topSixteenths, int flags, int breakTier) {
        int clampedTop = Math.max(0, Math.min(TOP_MASK, topSixteenths));
        int clampedTier = Math.max(0, Math.min(BREAK_TIER_MASK, breakTier));
        return (kind & KIND_MASK)
                | (clampedTop << TOP_SHIFT)
                | (flags & ~0x1FF & ~(BREAK_TIER_MASK << BREAK_TIER_SHIFT))
                | (clampedTier << BREAK_TIER_SHIFT);
    }

    /** 保留已有类别、顶高与挖掘档位，叠加额外标志位。 */
    public static int withFlags(int cell, int extraFlags) {
        return cell | (extraFlags & ~0x1FF & ~(BREAK_TIER_MASK << BREAK_TIER_SHIFT));
    }

    /** 保留已有属性，清除指定标志位。 */
    public static int withoutFlags(int cell, int removedFlags) {
        return cell & ~(removedFlags & ~0x1FF & ~(BREAK_TIER_MASK << BREAK_TIER_SHIFT));
    }

    public static int kind(int cell) {
        return cell & KIND_MASK;
    }

    public static int topSixteenths(int cell) {
        return (cell >>> TOP_SHIFT) & TOP_MASK;
    }

    /** 以方块格为单位的碰撞顶高（0.0 ~ 1.9375）。 */
    public static double topHeight(int cell) {
        return topSixteenths(cell) / 16.0;
    }

    public static int breakTier(int cell) {
        return (cell >>> BREAK_TIER_SHIFT) & BREAK_TIER_MASK;
    }

    public static boolean hasFlag(int cell, int flag) {
        return (cell & flag) != 0;
    }

    public static boolean isLoaded(int cell) {
        return kind(cell) != UNLOADED;
    }

    public static boolean isWater(int cell) {
        int k = kind(cell);
        return k == WATER_STILL || k == WATER_FLOW;
    }

    public static boolean isStillWater(int cell) {
        return kind(cell) == WATER_STILL;
    }

    public static boolean isFlowingWater(int cell) {
        return kind(cell) == WATER_FLOW;
    }

    public static boolean isHazard(int cell) {
        return kind(cell) == HAZARD || hasFlag(cell, FLAG_PAINFUL);
    }

    public static boolean isDoor(int cell) {
        return kind(cell) == DOOR;
    }

    public static boolean isTrapdoor(int cell) {
        return kind(cell) == TRAPDOOR;
    }

    public static boolean isClimbable(int cell) {
        return kind(cell) == CLIMBABLE;
    }

    /** 是否为树叶格（用于喷气背包飞升拒绝落上树冠）。 */
    public static boolean isLeaves(int cell) {
        return kind(cell) == LEAVES;
    }

    /** 是否为耕地格（用于下落与安全下挖禁止踩塌农田）。 */
    public static boolean isFarmland(int cell) {
        return kind(cell) == FARMLAND;
    }

    public static boolean canWalkOn(int cell) {
        return hasFlag(cell, FLAG_CAN_WALK_ON) && !isHazard(cell) && !hasFlag(cell, FLAG_DYNAMIC_OBSTACLE);
    }

    /** 是否不借助开门、挖格即可直接穿过的干燥无碰撞格（空气、薄地毯、可攀爬格）。 */
    public static boolean isFreelyPassableDry(int cell) {
        if (hasFlag(cell, FLAG_DYNAMIC_OBSTACLE) || isHazard(cell)) return false;
        int k = kind(cell);
        return k == AIR || k == CLIMBABLE;
    }

    /** 是否为静水或可直接穿过的干燥格（供水下、水面与普通通行共用检查）。 */
    public static boolean isPassableWithoutAction(int cell) {
        if (hasFlag(cell, FLAG_DYNAMIC_OBSTACLE) || isHazard(cell)) return false;
        int k = kind(cell);
        return k == AIR || k == CLIMBABLE || k == WATER_STILL;
    }

    /** 该格是否为可手动开关的通行口（木门、栅栏门或可开关活板门）。 */
    public static boolean isInteractivePassage(int cell) {
        if (hasFlag(cell, FLAG_DYNAMIC_OBSTACLE) || isHazard(cell)) return false;
        int k = kind(cell);
        return k == DOOR || k == TRAPDOOR;
    }

    /**
     * 判断从正交邻格 {@code (fromX, fromZ)} 走向门格 {@code (doorX, doorZ)} 时，
     * 当前门姿态是否已经畅通无阻（与原版门板朝向和栅栏门开关规则一致）。
     */
    public static boolean isDoorPassableAsIs(int cell, int doorX, int doorZ, int fromX, int fromZ) {
        if (kind(cell) != DOOR) return true;
        boolean open = hasFlag(cell, FLAG_OPEN);
        if (hasFlag(cell, FLAG_GATE_OR_TOP_HALF)) {
            // 栅栏门只有处于打开状态才可直接穿过。
            return open;
        }
        int dx = Math.abs(doorX - fromX);
        int dz = Math.abs(doorZ - fromZ);
        if (dx + dz != 1) {
            return open;
        }
        // 门板朝向轴与接近轴一致时，必须打开才放行；垂直时，关闭态门板紧贴侧框反而放行。
        boolean approachX = dx == 1;
        boolean doorAxisX = hasFlag(cell, FLAG_DOOR_AXIS_X);
        return (doorAxisX == approachX) == open;
    }
}
