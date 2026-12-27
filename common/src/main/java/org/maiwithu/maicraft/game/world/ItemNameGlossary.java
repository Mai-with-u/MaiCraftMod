// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.world;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 回执与终态摘要末尾的物品名对照行：正文一字不动，末尾按物品逐行追加
 * {@code 物品名对照：注册ID=当前语言显示名}，让对端拿到裸注册名（如 {@code ae2:silicon}）也能对上中文名。
 * 一行一个物品；不用内嵌括注——物品显示名可能自带括号与数字，内嵌会砸坏对端的文本解析。
 */
public final class ItemNameGlossary {

    /** 一条对照行的固定开头。 */
    static final String LINE_PREFIX = "物品名对照：";

    private ItemNameGlossary() {}

    /**
     * 在文本末尾追加对照行。只对 {@code itemIds} 里确实出现在 {@code text} 中的注册 ID 生成，
     * 当前语言查不到显示名的跳过；一条都生成不了时原文返回。
     *
     * @param text    已拼好的正文，一字不动
     * @param itemIds 这段文本可能出现的注册 ID 全集（调用方拼正文时用的那些；重复与 null 自动忽略）
     * @param names   当前游戏语言的名称读取接口；查不到名字的 ID 不生成对照行
     */
    public static String append(String text, Collection<String> itemIds, ReadsLocalizedNames names) {
        if (text == null || text.isBlank() || itemIds == null || itemIds.isEmpty() || names == null) {
            return text;
        }
        Set<String> mentioned = new LinkedHashSet<>();
        for (String id : itemIds) {
            if (id != null && !id.isBlank() && text.contains(id)) {
                mentioned.add(id);
            }
        }
        List<String> lines = new ArrayList<>();
        for (String id : mentioned) {
            names.labelOf(IdKind.ITEM, id)
                    .ifPresent(label -> lines.add(LINE_PREFIX + id + "=" + label));
        }
        if (lines.isEmpty()) {
            return text;
        }
        return text + "\n" + String.join("\n", lines);
    }
}
