// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.settle;

import org.maiwithu.maicraft.behavior.navigation.OthersBlockBroken;
import org.maiwithu.maicraft.behavior.travel.LeashCompanion;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.ResultDetails;

import java.util.List;

/**
 * 出行的结果细节：这次行程走到没有、实测位置、没走到时差多远、垫了哪些方块、落地救援的经过、有没有泅渡。
 * 垫上的临时方块不自动收回，只如实列出；要不要收回由玩家决定。
 *
 * @param arrivedAt    实测到达的位置；没走到时为 null
 * @param remaining    没走到时的剩余水平与垂直距离、八向方位；走到时为 null
 * @param placedBlocks 这次垫上的临时方块格子（短坐标写法）；没垫过为空
 * @param landings     这次每次落地救援的经过（放了什么、收没收回、掉没掉血）；没有为空
 * @param trapEscapes  这次每次卡坑自动脱困的经过（没等许可垫方块或挖天然方块出坑，垫了几块、挖开几格）；没有为空
 * @param crossedWater 这段行程有没有泅渡
 * @param othersBlocksBroken 被别人的方块封死在小坑里时挖开的别人的方块（在哪、什么方块、谁放的）；没挖过为 null，结果里不出现
 * @param leashedCompanions 本趟随行的被拴实体逐只一行：编号、类型、最后目击位置、结束原因、拴绳物品去向；
 *                          手里没牵动物时为 null，结果里不出现
 */
public record TravelSettlement(WorldPosition arrivedAt, RemainingDistance remaining,
        List<String> placedBlocks, List<String> landings, List<String> trapEscapes, boolean crossedWater,
        List<OthersBlockBroken> othersBlocksBroken, List<LeashCompanion.Report> leashedCompanions)
        implements ResultDetails {

    public TravelSettlement {
        placedBlocks = List.copyOf(placedBlocks);
        landings = List.copyOf(landings);
        trapEscapes = List.copyOf(trapEscapes);
        othersBlocksBroken = othersBlocksBroken == null || othersBlocksBroken.isEmpty() ? null : List.copyOf(othersBlocksBroken);
        leashedCompanions = leashedCompanions == null || leashedCompanions.isEmpty() ? null : List.copyOf(leashedCompanions);
    }
}
