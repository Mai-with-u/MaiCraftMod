// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.world;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;

/**
 * 物品名对照行：只对文本里实际出现的注册 ID 追加、查不到当前语言名字的不追加、
 * 没有物品就不追加；modded 与原版 ID、含空格的显示名都按同一形态出。
 */
class ItemNameGlossaryTest {

    /** 替身：一张固定的注册 ID → 当前语言显示名表。 */
    private static ReadsLocalizedNames namesOf(Map<String, String> labels) {
        return new ReadsLocalizedNames() {
            @Override public Optional<String> labelOf(IdKind kind, String id) {
                return kind == IdKind.ITEM ? Optional.ofNullable(labels.get(id)) : Optional.empty();
            }

            @Override public List<NamedId> entries(IdKind kind) {
                return List.of();
            }
        };
    }

    private static ReadsLocalizedNames namesOf(String... pairs) {
        Map<String, String> labels = new HashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            labels.put(pairs[i], pairs[i + 1]);
        }
        return namesOf(labels);
    }

    @Test
    void 末尾按文本里出现的注册ID逐行追加() {
        String text = "做出了 3 件 ae2:silicon，收进背包";
        String appended = ItemNameGlossary.append(text,
                List.of("ae2:silicon", "minecraft:coal"), namesOf("ae2:silicon", "硅", "minecraft:coal", "煤"));
        // 文本里没出现的 minecraft:coal 不生成对照行。
        assertEquals(text + "\n物品名对照：ae2:silicon=硅", appended);
    }

    @Test
    void 原版ID与moddedID同形态追加() {
        String text = "朝 ABC 扔出了 2 个 minecraft:coal";
        String appended = ItemNameGlossary.append(text, List.of("minecraft:coal"),
                namesOf("minecraft:coal", "煤"));
        assertEquals(text + "\n物品名对照：minecraft:coal=煤", appended);
    }

    @Test
    void 显示名自带空格时整段保留() {
        String text = "从 TAPOS:machine 里拿出了 1 件 taextras:fancy_thing";
        String appended = ItemNameGlossary.append(text, List.of("taextras:fancy_thing"),
                namesOf("taextras:fancy_thing", "Fancy Thing 2000"));
        assertEquals(text + "\n物品名对照：taextras:fancy_thing=Fancy Thing 2000", appended);
    }

    @Test
    void 当前语言查不到名字的不追加() {
        String text = "还差 4 个minecraft:amethyst";
        assertEquals(text, ItemNameGlossary.append(text, List.of("minecraft:amethyst"),
                namesOf("minecraft:coal", "煤")));
    }

    @Test
    void 没有物品ID或正文为空时原样返回() {
        ReadsLocalizedNames names = namesOf("minecraft:coal", "煤");
        assertEquals("没事发生", ItemNameGlossary.append("没事发生", List.of(), names));
        assertEquals("没事发生", ItemNameGlossary.append("没事发生", null, names));
        assertEquals("", ItemNameGlossary.append("", List.of("minecraft:coal"), names));
    }

    @Test
    void 重复ID只生成一条() {
        String text = "拿到了：2 个 minecraft:coal；还差 2 个minecraft:coal";
        String appended = ItemNameGlossary.append(text, List.of("minecraft:coal", "minecraft:coal"),
                namesOf("minecraft:coal", "煤"));
        assertEquals(text + "\n物品名对照：minecraft:coal=煤", appended);
    }

    @Test
    void 多个物品按给出去重后的先后逐行追加() {
        String text = "拿到了：这次经 mine 拿到 3 个 minecraft:coal、1 个 ae2:silicon";
        String appended = ItemNameGlossary.append(text,
                List.of("ae2:silicon", "minecraft:coal"),
                namesOf("ae2:silicon", "硅", "minecraft:coal", "煤"));
        assertEquals(text + "\n物品名对照：ae2:silicon=硅\n物品名对照：minecraft:coal=煤", appended);
    }
}
