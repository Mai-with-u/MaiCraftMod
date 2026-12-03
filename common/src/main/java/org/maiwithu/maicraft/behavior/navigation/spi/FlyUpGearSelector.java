// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.spi;

import java.util.List;
import java.util.Optional;

import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.task.Action;

/**
 * 挑选随身飞升装备的纯函数：在登记的装备列表里挑一次可飞升格数最多的一件。
 * 算路探测能力与现场开启装备共用这一份挑选规则，保证规划时以为能飞多高
 * 与现场实际开起来的装备一致。
 */
public final class FlyUpGearSelector {

    private FlyUpGearSelector() {}

    /** 遍历装备列表，取一次可飞升格数最多的可达能力；列表为空或全都够不着时返回空。 */
    public static Optional<FlyUpGear.Reach> bestReach(List<FlyUpGear> gears, PlayerContext context) {
        if (context == null || gears == null || gears.isEmpty()) return Optional.empty();
        Optional<FlyUpGear.Reach> best = Optional.empty();
        for (FlyUpGear gear : gears) {
            if (gear == null) continue;
            Optional<FlyUpGear.Reach> reach = gear.reach(context);
            if (reach.isPresent() && (best.isEmpty() || reach.get().maxBlocks() > best.get().maxBlocks())) {
                best = reach;
            }
        }
        return best;
    }

    /**
     * 挑可飞升格数最多的装备并拉起它的开启动作：已有装备开好就绪时不再重复拨开关，
     * 返回空；全都够不着时也返回空。
     */
    public static Optional<Action> prepareBest(List<FlyUpGear> gears, PlayerContext context) {
        if (context == null || gears == null || gears.isEmpty()) return Optional.empty();
        // 已有装备开好就绪时不再重复拉起开关动作。
        for (FlyUpGear gear : gears) {
            if (gear != null && gear.ready(context)) return Optional.empty();
        }
        FlyUpGear chosen = null;
        int maxBlocks = Integer.MIN_VALUE;
        for (FlyUpGear gear : gears) {
            if (gear == null) continue;
            Optional<FlyUpGear.Reach> reach = gear.reach(context);
            if (reach.isPresent() && reach.get().maxBlocks() > maxBlocks) {
                maxBlocks = reach.get().maxBlocks();
                chosen = gear;
            }
        }
        return chosen == null ? Optional.empty() : Optional.ofNullable(chosen.prepare(context));
    }
}
