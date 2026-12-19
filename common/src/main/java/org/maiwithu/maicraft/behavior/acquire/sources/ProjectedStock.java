// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.sources;

import java.util.Map;
import java.util.Optional;

import org.maiwithu.maicraft.behavior.acquire.cook.WorkstationRecipe;
import org.maiwithu.maicraft.behavior.acquire.engine.ReadsItemTags;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.kernel.ability.EstimationState;

/**
 * 估算推演里的库存账：把前面步骤会多出、会用掉的物品按物品与标签规则对上，
 * 用来判断这一步还缺什么，不读真实背包、也不改真实库存。
 */
final class ProjectedStock {

    private ProjectedStock() {}

    /** 推演账上某种想要的东西净多出几件；为负表示前面步骤会用掉得比拿回来的多。 */
    static long netMatching(WantedItem wanted, EstimationState before, ReadsItemTags tags) {
        long net = 0;
        for (Map.Entry<String, Long> entry : before.itemChanges().entrySet()) {
            if (matches(entry.getKey(), wanted, tags)) net += entry.getValue();
        }
        return net;
    }

    /** 推演账上摆得进这一格原料的净件数（可以互换的几种都算）。 */
    static long netForIngredient(WorkstationRecipe.IngredientStack ingredient, EstimationState before,
            ReadsItemTags tags) {
        long net = 0;
        for (Map.Entry<String, Long> entry : before.itemChanges().entrySet()) {
            for (WantedItem option : ingredient.options()) {
                if (matches(entry.getKey(), option, tags)) {
                    net += entry.getValue();
                    break;
                }
            }
        }
        return net;
    }

    /** 一条还要去弄的请求经推演抵扣后还剩多少；不用再弄时为空。 */
    static Optional<ItemRequest> reduce(ItemRequest request, EstimationState before, ReadsItemTags tags) {
        long left = (long) request.count() - netMatching(request.wanted(), before, tags);
        if (left <= 0) return Optional.empty();
        return Optional.of(request.just((int) Math.min(Integer.MAX_VALUE, left)));
    }

    // 推演账上的写法与想要的东西算不算同一类：具体物品按 ID，标签按挂着的标签，可以两边互相认。
    private static boolean matches(String specifier, WantedItem wanted, ReadsItemTags tags) {
        if (specifier.equals(wanted.specifier())) return true;
        WantedItem seen;
        try {
            seen = new WantedItem(specifier);
        } catch (IllegalArgumentException malformed) {
            return false;
        }
        if (wanted.isTag() && !seen.isTag()) return wanted.matches(seen.itemId(), tags.tagsOf(seen.itemId()));
        if (!wanted.isTag() && seen.isTag()) return seen.matches(wanted.itemId(), tags.tagsOf(wanted.itemId()));
        return seen.isTag() && wanted.isTag() && seen.tagId().equals(wanted.tagId());
    }
}
