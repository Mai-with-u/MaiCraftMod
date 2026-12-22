// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.behavior.experience.ActionCosts.Activity;
import org.maiwithu.maicraft.behavior.experience.ActionCosts.Situation;

/** 用出发区域与八个方向区分路况，走过北面的陡坡不影响向南走的报价。 */
public record RouteCost(Situation situation, int expected) {
    /** 四个区块见方内相似走向的路共享读数，行程长短的差异再由实测代价折算。 */
    public static RouteCost of(Activity activity, String dimension, String via, BlockPos from, BlockPos to, long ticks) {
        double angle = Math.atan2((double) to.getZ() - from.getZ(), (double) to.getX() - from.getX());
        int direction = Math.floorMod((int) Math.round(4 * angle / Math.PI), 8);
        int climb = activity == Activity.EXPLORE ? 0 : Integer.compare(to.getY(), from.getY());
        String area = Math.floorDiv(from.getX(), 64) + "/" + Math.floorDiv(from.getZ(), 64)
                + "/" + direction + "/" + climb;
        return new RouteCost(new Situation(activity, dimension, area, via), (int) Math.min(Integer.MAX_VALUE, ticks));
    }

    public double price(ActionCosts costs) {
        return costs.forecast(situation, expected).total();
    }

    /** 只有动作真实结束时结算，主动叫停留空。 */
    public void finish(ActionCosts costs, int ticks, boolean failed) {
        if (situation.dimension() != null && !situation.dimension().isBlank()) {
            costs.record(situation, expected, ticks, failed);
        }
    }
}
