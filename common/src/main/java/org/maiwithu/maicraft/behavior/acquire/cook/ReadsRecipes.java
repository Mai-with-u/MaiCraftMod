// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.cook;

import java.util.List;
import java.util.Set;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;

/**
 * 读配方的只读接口：某种东西有哪些做法。数据来自角色所在世界真实的配方管理器（含模组配方），
 * 实现在游戏接口层；这里不推演、不缓存配方之外的任何东西。
 */
public interface ReadsRecipes {

    /** 能做出想要的东西的全部配方；游戏里没有做法时给空列表。 */
    List<WorkstationRecipe> recipesProducing(WantedItem wanted);

    /** 成批备工具和挖到一半才做工具都按产出查同一份配方。木棍是柄，合并过的原料要按件数算。 */
    default int toolHeadCount(String tool) {
        for (WorkstationRecipe recipe : recipesProducing(WantedItem.ofItem(tool))) {
            if (recipe.kind() != WorkstationRecipe.Kind.CRAFTING) continue;
            int heads = 0;
            int sticks = 0;
            for (var part : recipe.ingredients()) {
                if (part.accepts("minecraft:stick", Set.of())) sticks += part.count();
                else heads += part.count();
            }
            // 修理或改造也能产出同名工具，不能拿旧工具当头料。只估带两根木棍的做法。
            if (sticks == 2 && heads > 0) return heads;
        }
        // 没有读到常规做法时，沿用镐斧的三件估值，实际制作仍由取物引擎按配方结算。
        return 3;
    }
}
