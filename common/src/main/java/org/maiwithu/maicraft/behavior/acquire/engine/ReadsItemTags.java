// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import java.util.Set;
import java.util.function.Predicate;

import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;

/**
 * 读物品标签的只读接口：一个物品在游戏里挂着哪些标签。真正的标签数据在游戏的注册表里，
 * 实现在游戏接口层；测试里用替身摆标签。想要"标签下的任一物品"时，匹配全靠它。
 */
public interface ReadsItemTags {

    /** 这个物品挂着的全部标签，例如 minecraft:oak_log 挂着 minecraft:logs。 */
    Set<String> tagsOf(String itemId);

    /** 前面按标签取得的料与后面实际消耗的物品是否能互相抵扣，由游戏标签核对。 */
    default boolean sameKind(String key, String incoming) {
        if (key.equals(incoming)) return true;
        try {
            WantedItem left = new WantedItem(key);
            WantedItem right = new WantedItem(incoming);
            if (left.isTag() && !right.isTag()) return left.matches(right.itemId(), tagsOf(right.itemId()));
            if (!left.isTag() && right.isTag()) return right.matches(left.itemId(), tagsOf(left.itemId()));
            return left.isTag() && right.isTag() && left.tagId().equals(right.tagId());
        } catch (IllegalArgumentException malformed) {
            return false;
        }
    }

    /** 想要的东西按物品 ID 问的口：标签由这份读取接口查好。问价挑货、身上清点都经它，不再各处自建一遍。 */
    default Predicate<String> matching(WantedItem wanted) {
        return itemId -> wanted.matches(itemId, tagsOf(itemId));
    }
}
