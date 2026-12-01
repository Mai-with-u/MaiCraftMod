// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.List;
import java.util.Objects;

import net.minecraft.core.BlockPos;

/**
 * 寻路单步动作原语：描述角色从起点脚位移动到终点脚位需要执行的具体动作类别、代价，
 * 以及移动前需要配合完成的挖掘、垫块或开门交互坐标。
 *
 * <p>本类型只表达纯算路决策，不持有世界引用或输入状态，由分端薄驱动逐刻落实。
 *
 * @param kind            动作原语类别
 * @param from            本步起点脚位格
 * @param to              本步终点脚位格
 * @param cost            本步估价代价（与寻路启发式代价同量纲）
 * @param fallDistance    本步净下落格数，非下落步为 0
 * @param breakTargets    本步前需按序挖开的挡路格，通常为空
 * @param placeTargets    本步需放置临时垫块的格子，通常为空
 * @param interactTargets 本步需右键切换的门、栅栏门或活板门格子，通常为空
 * @param inWater         本步终点或过程是否涉水
 */
public record NavMove(
        Kind kind,
        BlockPos from,
        BlockPos to,
        double cost,
        int fallDistance,
        List<BlockPos> breakTargets,
        List<BlockPos> placeTargets,
        List<BlockPos> interactTargets,
        boolean inWater) {

    /** 支持的寻路动作原语类别。 */
    public enum Kind {
        /** 平走（四向正交或防切角四向斜走）。 */
        WALK,
        /** 上坡一格（含楼梯、半砖、矮平顶迈步与整格跳上）。 */
        STEP_UP,
        /** 安全下落（校验摔落伤害与落点安全）。 */
        DESCEND,
        /** 一至三格跨沟跑酷跳。 */
        PARKOUR,
        /** 穿过可手动开关的门、栅栏门或活板门。 */
        OPEN_PASSAGE,
        /** 沿梯子或藤蔓向上攀爬。 */
        CLIMB_UP,
        /** 沿梯子或藤蔓向下攀爬。 */
        CLIMB_DOWN,
        /** 水中平游、上浮或水中上岸。 */
        SWIM,
        /** 许可范围内挖开挡路格后通行。 */
        DIG_AND_MOVE,
        /** 许可范围内向前垫临时方块搭桥过沟。 */
        PLACE_AND_MOVE,
        /** 许可范围内原地起跳并在脚下垫临时方块柱跳上高（含先挖盖顶再垫高）。 */
        PILLAR_UP,
        /** 许可范围内垂直挖开脚下方块并安全下落一格。 */
        DIG_DOWN,
        /** 超出安全摔落高度的下落，依靠空中刹车或落地救援道具保命。 */
        RESCUE_FALL,
        /** 借助联动喷气背包垂直飞升并横向落上高台。 */
        FLY_UP
    }

    public NavMove {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        if (!Double.isFinite(cost) || cost <= 0.0) {
            throw new IllegalArgumentException("单步代价必须为有限正数：" + cost);
        }
        if (fallDistance < 0) {
            throw new IllegalArgumentException("下落格数不能为负：" + fallDistance);
        }
        from = from.immutable();
        to = to.immutable();
        breakTargets = breakTargets == null ? List.of() : List.copyOf(breakTargets);
        placeTargets = placeTargets == null ? List.of() : List.copyOf(placeTargets);
        interactTargets = interactTargets == null ? List.of() : List.copyOf(interactTargets);
    }

    /** 构造不含挖、垫、交互副作用的常规移动原语。 */
    public static NavMove simple(Kind kind, BlockPos from, BlockPos to, double cost,
                                 int fallDistance, boolean inWater) {
        return new NavMove(kind, from, to, cost, fallDistance, List.of(), List.of(), List.of(), inWater);
    }

    /** 本步是否在终点脚下放置了新的临时垫块（覆盖向前搭桥 PLACE_AND_MOVE 与原地柱跳 PILLAR_UP）。 */
    public boolean placedSupportUnderDestination() {
        if (placeTargets.isEmpty()) return false;
        BlockPos supportPos = to.below();
        for (BlockPos placed : placeTargets) {
            if (placed.equals(supportPos)) return true;
        }
        return false;
    }

    /** 本步是否挖开了指定坐标的方块（供后续步跳过已挖格的原快照实心拦截）。 */
    public boolean brokeCell(BlockPos pos) {
        for (BlockPos broken : breakTargets) {
            if (broken.equals(pos)) return true;
        }
        return false;
    }
}
