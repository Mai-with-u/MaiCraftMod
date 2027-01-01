// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.create;

import java.util.Map;

import net.minecraft.core.BlockPos;

/**
 * 下索台的挑选（纯函数）：到了尽头落差大，就先挪到矮的那台再下。
 * 候选是下索台自己与它连着的几台，每台带按摔落伤害估算出的这一落差扣多少血；
 * 不扣血的优先（即使离目的地远一点，候选只有隔壁几台绕不远），里面挑离目的地近的；
 * 都会扣血就挑扣得最少的，一样少挑离目的地近的。估算只用来挑台，实摔多少照实另报。
 */
final class ChainLandings {

    private ChainLandings() {}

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
