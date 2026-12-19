// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.mining;

import java.util.Optional;

import org.maiwithu.maicraft.behavior.acquire.cook.ReadsWorkTools;
import org.maiwithu.maicraft.behavior.acquire.cook.WorkTools;
import org.maiwithu.maicraft.behavior.acquire.engine.CarriedItems;
import org.maiwithu.maicraft.behavior.acquire.engine.OffhandContents;
import org.maiwithu.maicraft.behavior.acquire.engine.ReadsItemTags;
import org.maiwithu.maicraft.behavior.acquire.field.DropsFrom;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/**
 * 备一把建议用的工具的料账（纯判断）：石料在身上够一把的头料、附近看得见能挖、或者现成的这把有来路
 * （箱子、网络里放着），才备石制的；不然改备同类木制的（身上已有就直接用，木料不够就徒手干）。
 * 料按身上的件数算，正在攒的那种也算（为砍原木做斧头，原木能做木板）；不为一把只是建议用的工具去挖楼梯找石头。
 */
public final class WorkToolStock {

    /** 做石制工具的料：圆石、深板岩圆石、黑石这类（原版的石质工具材料标签）。 */
    private static final WantedItem STONE_TOOL_MATERIALS = WantedItem.ofTag("minecraft:stone_tool_materials");

    private final ReadsWorkTools workTools;
    private final ScansMinables minables;
    private final ItemNeeds needs;
    private final BackpackView backpack;
    private final OffhandContents offhand;
    private final ReadsItemTags tags;

    public WorkToolStock(ReadsWorkTools workTools, ScansMinables minables, ItemNeeds needs,
            BackpackView backpack, OffhandContents offhand, ReadsItemTags tags) {
        this.workTools = workTools;
        this.minables = minables;
        this.needs = needs;
        this.backpack = backpack;
        this.offhand = offhand;
        this.tags = tags;
    }

    /**
     * 这一刻建议备哪把：石制备不了就给同类木制的，木制的身上没有或备不出也照样给——
     * 调用方把它当建议，备不来徒手干。
     */
    public Optional<String> affordable(String tool, WorldPosition here, Permissions permissions, int searchRadius) {
        if (!WorkTools.stoneTier(tool)) return Optional.of(tool);
        ToolMaking.Stock stock = new ToolMaking.Stock(
                carried(WantedItem.ofTag("minecraft:planks")),
                carried(WantedItem.ofTag("minecraft:logs")),
                carried(WantedItem.ofItem("minecraft:stick")),
                carried(STONE_TOOL_MATERIALS),
                carried(WantedItem.ofItem("minecraft:crafting_table")) > 0, 0, 0);
        // 石锹与石斧用料不同。石料不足而改备木制时，按木制工具自己的做法算。
        boolean stoneAtHand = stock.stone() >= workTools.headCount(tool)
                || !minables.minable(STONE_TOOL_MATERIALS, DropsFrom.NONE, here, searchRadius).isEmpty()
                || needs.cheapestCost(new ItemRequest(WantedItem.ofItem(tool), 1, "看现成的这把有没有来路"),
                        permissions, false).isPresent();
        if (stoneAtHand) return Optional.of(tool);
        String wooden = WorkTools.woodenOf(tool);
        return WorkTools.affordable(tool, false, carried(WantedItem.ofItem(wooden)) > 0,
                ToolMaking.shortOf(ToolMaking.Head.PLANKS, workTools.headCount(wooden), stock).isEmpty());
    }

    private int carried(WantedItem wanted) {
        return CarriedItems.matching(backpack, offhand, wanted, tags);
    }
}
