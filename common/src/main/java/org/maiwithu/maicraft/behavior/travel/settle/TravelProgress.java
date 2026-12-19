// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.settle;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.behavior.navigation.WalkReport;

/**
 * 出行进展：逐刻向外面报告的一刻行程观察——走到进展到哪一步、脚下在哪、还差多远、
 * 到目前为止有没有泅渡。只报告观察事实，藏起路线与点击这些执行细节。
 *
 * @param stage        一句话说明此刻在做什么，例如"正在算路"、"在路上"、"到达"
 * @param feet         这一刻脚所在的方块格；正在算路还没有观察时为 null
 * @param remaining    离目的地还差多少；还没有目的地坐标可量时为 null
 * @param crossedWater 这段路到目前为止有没有泅渡
 */
public record TravelProgress(String stage, BlockPos feet, RemainingDistance remaining, boolean crossedWater) {

    /** 走到情况翻成进展显示的一句话；停步等随行实体时直接说明在等，不把等待显示成普通赶路或已停下。 */
    static String stageOf(WalkReport report, boolean stopRequested, boolean waiting) {
        if (waiting) return "停步等随行实体跟上";
        return switch (report.state()) {
            case PLANNING -> "正在算路";
            case ON_THE_WAY -> stopRequested ? "正在安全停下" : "在路上";
            case ARRIVED -> "到达";
            case STOPPED -> "已停下";
            case FAILED -> "走不过去";
        };
    }

    /** 方块格的短坐标写法；还没有位置时写"未知"。 */
    static String spot(BlockPos feet) {
        return feet == null ? "未知" : "(" + feet.getX() + ", " + feet.getY() + ", " + feet.getZ() + ")";
    }

    /** 阶段说明：在路上、挖楼梯爬一段、挖台阶往下走一段，或停步等随行实体时说明在等。 */
    static String phaseOf(TravelTask.Phase phase, boolean stopRequested, boolean waiting, String destinationText) {
        if (phase == TravelTask.Phase.CLIMB) return "在路上：挖楼梯爬一段，去" + destinationText;
        if (phase == TravelTask.Phase.DESCENT) return "在路上：挖台阶往下走一段，去" + destinationText;
        if (phase == TravelTask.Phase.WALK && waiting) return "在路上：停步等着随行实体跟上，去" + destinationText;
        return stopRequested ? "正在安全停下" : "在路上：去" + destinationText;
    }
}
