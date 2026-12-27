// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.mcp.view;

import java.util.Locale;

import org.maiwithu.maicraft.behavior.acquire.ReadsItemTags;
import org.maiwithu.maicraft.game.world.IdKind;
import org.maiwithu.maicraft.game.world.ReadsLocalizedNames;

/** 存货筛选。物品名称按角色当前语言读，标签按本局加载的数据包查。 */
public record StockQuery(String query, Integer limit, ReadsLocalizedNames names, ReadsItemTags tags) {
    public StockQuery {
        query = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
    }

    /** 查最近存货时显式筛选才用逐项读数，普通世界记忆继续列各类摘要。 */
    boolean requested() {
        return !query.isEmpty() || limit != null;
    }

    String name(String item) {
        return names.labelOf(IdKind.ITEM, item).orElse(item);
    }

    // 普通文字既能找出同名物品，也能按命名空间找整个模组，标签只认完整名称。
    boolean matches(String item) {
        if (query.startsWith("#")) return tags.tagsOf(item).contains(query.substring(1));
        return query.isEmpty() || item.contains(query) || name(item).toLowerCase(Locale.ROOT).contains(query);
    }
}
