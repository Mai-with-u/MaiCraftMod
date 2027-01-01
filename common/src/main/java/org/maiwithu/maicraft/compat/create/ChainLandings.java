// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.create;

import java.util.Map;
import java.util.Optional;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;

import org.maiwithu.maicraft.behavior.navigation.util.BlockPassability;
import org.maiwithu.maicraft.behavior.navigation.util.SpotScan;

/**
 * 下索台的挑选（纯函数）：到了尽头落差大，就先挪到矮的那台再下。
 * 候选是下索台自己与它连着的几台，每台带按摔落伤害估算出的这一落差扣多少血；
 * 不扣血的优先（即使离目的地远一点，候选只有隔壁几台绕不远），里面挑离目的地近的；
 * 都会扣血就挑扣得最少的，一样少挑离目的地近的。估算只用来挑台，实摔多少照实另报。
 */
final class ChainLandings {

    /** 下索落点找多大的水平圈：塔柱四周 3 格，与挂索站位同一量级（真人下索就落在线柱旁边这点范围）。 */
    static final int LANDING_RADIUS = 3;

    private ChainLandings() {}

    /**
     * 下索台的落点：塔柱四周水平 3 格、从台底往下逐层找落差最小的干站位，一层里挑离塔柱最近的那格；
     * 细杆柱、水边这类柱列被立柱和水占满的，落点在柱旁的能站格上；四周都没有给空，如实答送不到。
     * 报价答送不送得到、挑低估算各台落差，都用这一份落点。
     */
    static Optional<BlockPos> landingAround(BlockGetter level, BlockPos conveyor, int maxDrop) {
        return SpotScan.downwardAround(conveyor.below(), LANDING_RADIUS, maxDrop,
                feet -> BlockPassability.isDryStandable(level, feet));
    }

    /** 候选里挑哪个下索：每台带它估算的摔落伤害（不扣血为 0），候选至少要有下索台自己。 */
    static BlockPos pick(BlockPos destination, Map<BlockPos, Double> damageByCandidate) {
        BlockPos best = null;
        double bestDamage = Double.MAX_VALUE;
        double bestDistance = Double.MAX_VALUE;
        for (Map.Entry<BlockPos, Double> candidate : damageByCandidate.entrySet()) {
            double damage = Math.max(candidate.getValue(), 0.0);
            double distance = candidate.getKey().distSqr(destination);
            boolean better = best == null || damage < bestDamage - 1.0e-9
                    || (Math.abs(damage - bestDamage) <= 1.0e-9 && distance < bestDistance);
            if (better) {
                best = candidate.getKey().immutable();
                bestDamage = damage;
                bestDistance = distance;
            }
        }
        return best;
    }
}
