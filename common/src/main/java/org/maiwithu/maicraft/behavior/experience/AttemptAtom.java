// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

/** 联合经验分布里的一个确定分支：同一概率下同时带着时间、损耗与结局，不能拆开独立抽样。 */
public record AttemptAtom(double probability, CostAmount cost, AttemptEnd end) {

    public AttemptAtom {
        if (!Double.isFinite(probability) || probability <= 0) {
            throw new IllegalArgumentException("分支必须有正概率");
        }
        if (cost == null) throw new IllegalArgumentException("分支缺少代价");
        if (end == null || !end.resolved()) {
            throw new IllegalArgumentException("分支必须有确定结局");
        }
    }
}
