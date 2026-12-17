// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.create;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

/**
 * 机械动力剪贴板的模组读写接口：一只剪贴板现在的内容（读物品数据组件），以及把一份内容经 Create 自己的
 * 编辑包写回那只剪贴板。内容一份存在物品数据组件里，手上的物品与贴成方块的方块实体存的是同一份；这里只走手上物品这条路。
 * 只用 Minecraft 与 Java 的类型；读写实现在 NeoForge 模块里，测试里用替身。
 */
public interface CreateClipboards {

    /** 这只剪贴板现在的内容；没有内容组件也是一只空剪贴板，按空内容给。 */
    Optional<Content> content(ItemStack stack);

    /**
     * 把一份内容写回主手角色快捷栏第 hotbarSlot 格那只剪贴板：经 Create 自己的编辑包（服务端核对距离与手上
     * 是剪贴板才收）。content 为 null 是清空——Create 收到空内容就移除内容组件。
     */
    void submitEdit(Player player, int hotbarSlot, Content content);

    /** 一条待办：勾没勾、文字（富文本转纯文字）、图标物品 ID（没有为 null）、记的数量（没记为 0）。 */
    record Entry(boolean checked, String text, String iconItem, int itemAmount) {
    }

    /**
     * 整份内容：每页一组条目、是不是只读（蓝图加农炮打印的材料清单）、上次翻到第几页（从 0 起）。
     * 空剪贴板 pages 为空。
     */
    record Content(List<List<Entry>> pages, boolean readOnly, int previouslyOpenedPage) {
        public Content {
            List<List<Entry>> copied = new ArrayList<>(pages.size());
            for (List<Entry> page : pages) copied.add(List.copyOf(page));
            pages = List.copyOf(copied);
        }

        /** 从 0 起数全部条目，页与页连着。 */
        public int totalCount() {
            return pages.stream().mapToInt(List::size).sum();
        }

        /** 第 index 条（从 1 起，全份顺序数）；越界给空。 */
        public Optional<Entry> entry(int index) {
            int seen = 0;
            for (List<Entry> page : pages) {
                for (Entry entry : page) {
                    if (++seen == index) return Optional.of(entry);
                }
            }
            return Optional.empty();
        }
    }
}
