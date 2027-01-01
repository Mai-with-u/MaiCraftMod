// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.settle;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.behavior.travel.planning.TravelDestination;

/**
 * 剩余距离：没走到时，脚下位置离目的地还差多少——水平格数、高低差与八向方位。
 * 全项目统一的方位说法：北、东北、东、东南、南、西南、西、西北（北是 -Z，东是 +X）。
 */
public record RemainingDistance(double horizontalBlocks, int verticalBlocks, String octant) {

    private static final String[] OCTANTS = {"北", "东北", "东", "东南", "南", "西南", "西", "西北"};
    /** 离上次记进展时至少要近满这么多（格）才算一次进展，挪不足一格不算。C 玩家常识：
     *  水里来回横跳、干地上厘米级蹭动每次都能把最优剩余距离压低一丝丝，一丝丝也算进展就会
     *  一直重置空转计时，角色在原地拉锯几小时。 */
    public static final double PROGRESS_STEP_BLOCKS = 1.0;

    /** 从脚下位置量到目的地；同一格给零距离。 */
    public static RemainingDistance measure(BlockPos from, BlockPos destination) {
        double dx = destination.getX() - from.getX();
        double dz = destination.getZ() - from.getZ();
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        if (horizontal == 0) {
            return new RemainingDistance(0, destination.getY() - from.getY(), "原地");
        }
        // 北是 -Z、东是 +X：以 -Z 为零度向 +X 转，得到罗盘角再折成八向。
        double angle = Math.toDegrees(Math.atan2(dx, -dz));
        int index = (int) Math.floor(Math.floorMod((long) Math.round(angle / 45.0), 8));
        return new RemainingDistance(horizontal, destination.getY() - from.getY(), OCTANTS[index]);
    }

    /** 出行结算用的剩余距离：只给 x/z 的目的地按脚下这层量，结果里的高低差不会拿占位 y=0 来算。 */
    static RemainingDistance from(TravelDestination destination, BlockPos feet) {
        return destination == null || feet == null ? null : measure(feet, destination.aimFrom(feet));
    }

    /**
     * 按格记进展（实数距离版）：这次剩的距离比上次记进展时真近了一格以上才算前进，
     * 恰好一格、不到一格都不算。出行走路按离目的地的剩余距离记进展、坐着的一段按离这段
     * 终点多远记，都用这一份：近不足一格不算，不记进展、不重置卡住计时，
     * 站着不动或来回横跳早晚按卡住收场。纯函数。
     *
     * @param bestSoFar    上次记进展时剩的距离（格）
     * @param remainingNow 这一刻剩的距离（格）
     */
    public static boolean closerByMoreThanABlock(double bestSoFar, double remainingNow) {
        return remainingNow < bestSoFar - PROGRESS_STEP_BLOCKS;
    }

    /**
     * 按格记进展（整数级数版）：这次还差的级数比上次记进展时近了一级（格）就算前进，
     * 恰好一级也算。拆段的爬升按还高几级、下掘按还深几格记账，都是一格一格走的——
     * 每近一级都要记进展刷新卡住计时，要求超出一级会让一级一级爬的楼梯全程攒不出进展。
     * 与实数距离版（{@link #closerByMoreThanABlock}）的差别只在这一步的边界。纯函数。
     *
     * @param bestSoFar    上次记进展时还差的级数
     * @param remainingNow 这一刻还差的级数
     */
    public static boolean closerByABlockOrMore(int bestSoFar, int remainingNow) {
        return bestSoFar - remainingNow >= 1;
    }

    /** 给结果与日志的一句话，例如"西北 12.3 格、高 3 格"。 */
    public String describe() {
        if (horizontalBlocks == 0 && verticalBlocks == 0) {
            return "已经站在目的地";
        }
        String vertical = verticalBlocks == 0 ? "同高"
                : verticalBlocks > 0 ? "高 " + verticalBlocks + " 格"
                : "低 " + (-verticalBlocks) + " 格";
        return octant + " " + String.format("%.1f", horizontalBlocks) + " 格、" + vertical;
    }
}
