// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import java.util.Objects;

import org.maiwithu.maicraft.behavior.approach.UnreachableFromHere;
import org.maiwithu.maicraft.behavior.navigation.WalkTo;
import org.maiwithu.maicraft.behavior.travel.settle.ReadsPlacedBlocks;

/**
 * 把角色送到别处的走路入口与垫块账本，连同靠近记得的"从这里到不了"——
 * 出行、靠近、生存需求的撤离都从这一组拿走路。新加一条送角色的路，加在这里并传入所在组即可。
 */
record WalkSources(
        /** 走到：走路类请求都走这一份，起步坐在载具上时先按住潜行下来再交当前选中的寻路实现。 */
        WalkTo walksOnFoot,
        /** 垫块与挖路账本：供出行结算读回本段走路垫上的临时方块、落地救援与挖路记录。 */
        ReadsPlacedBlocks placedBlocks,
        /** 靠近记得的"从这里到不了"：同一个目标运行里各次靠近共用一份。 */
        UnreachableFromHere unreachable) {

    WalkSources {
        Objects.requireNonNull(walksOnFoot, "walksOnFoot");
        Objects.requireNonNull(placedBlocks, "placedBlocks");
        Objects.requireNonNull(unreachable, "unreachable");
    }
}
