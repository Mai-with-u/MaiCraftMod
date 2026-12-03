// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import org.maiwithu.maicraft.behavior.acquire.engine.ReadsItemRegistry;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;

/**
 * items 参数的共用读法：拿东西、预留、存东西点名的都是同一种对象数组，
 * 每项 {@code item} 是物品 ID 或 # 标签，第二键按能力各有名字（多拿几件、留够几件、只存几件）。
 * 数组形状、项数上限、逐项的位置说法（"items 第 2 项"）、写坏攒齐一次报全、重复项怎么合并、
 * 物品 ID 存在性校验，全仓只有这一份读法；各能力只声明自己的形状，不再各写一套。
 */
public final class WantedItemEntries {

    private WantedItemEntries() {}

    /**
     * 读出来的一项。
     *
     * @param specifier  想要的东西：物品 ID 或 # 标签（点名了药水种类的已是带种类的写法）
     * @param value      第二键的值；没写第二键时无意义
     * @param valueGiven 这一栏写没写第二键：没写的由能力按自己的默认算（多拿算 1 件、留够算全都留、只存算存全部）
     */
    public record Entry(String specifier, int value, boolean valueGiven) {}

    /** 同一样写两次怎么办：件数相加（多拿几件），或后写的算数（留够几件、只存几件）。 */
    public enum Duplicates { ADD, KEEP_LAST }

    /**
     * 一份 items 的形状声明：能力在参数说明里写的那套，读法本身在这里。
     *
     * @param maxEntries        一次最多几项；null 是不限
     * @param secondKey         每项的第二键名（件数那一个）；null 是这一项只有 item（如撤掉预留时不看件数）
     * @param duplicates        同一样写两次怎么合并
     * @param registry          物品注册表：给了就校验物品 ID 与 # 标签下真有物品，写岔的不收并给相近的名字；null 是不验
     * @param bareStringsAllowed 认不认直接写物品 ID 的字符串项（每项全是想要的东西、没有件数）
     * @param emptyRejected     空数组算不算写错
     * @param allowedKeys       除 item、第二键外还认的键；null 是不查不认识的字段
     * @param countKeyHint      项里写了 count 时的单独提醒（件数概念容易混的那个能力才有）；null 是不提醒
     */
    public record Declaration(Integer maxEntries, String secondKey, Duplicates duplicates,
            ReadsItemRegistry registry, boolean bareStringsAllowed, boolean emptyRejected,
            Set<String> allowedKeys, String countKeyHint) {

        public Declaration {
            allowedKeys = allowedKeys == null ? null
                    : Set.copyOf(new LinkedHashSet<>(allowedKeys));
        }
    }

    /**
     * 一项里想要的写法怎么读出来：默认读 item 键；带能力特有键的（药水种类）由能力自己读，
     * 读不出给 null 并把问题记下，这一项就不进清单。
     */
    public interface ItemKeys {

        /**
         * 读出来的一项想要的写法。
         *
         * @param specifier 物品 ID、# 标签或带种类的写法
         * @param checked   这一栏是不是能力自己已经校验过（药水键连瓶带种类一起验）；
         *                  验过的不再过物品注册表，免得同一项说两遍
         */
        record Named(String specifier, boolean checked) {}

        /** 从一项里读出想要的东西；读不出给 null，问题按位置说法记进 problems。 */
        Named specifier(JsonObject entry, String at, List<String> problems);

        /** 默认的读法：item 键，字符串，缺了记"缺少 item"；本身不做注册表校验。 */
        ItemKeys ITEM_KEY = (entry, at, problems) -> {
            JsonElement item = entry.get("item");
            if (item == null || !item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) {
                problems.add(at + "缺少 item（物品 ID 或 # 标签）");
                return null;
            }
            return new Named(item.getAsString(), false);
        };
    }

    /**
     * 把 items 参数读成条目清单：形状与声明不符的、单项写坏的，问题攒齐一次报全，立得住的照常读出来。
     * 调用方拿到问题非空时应当整体收场，一条都不动手。
     */
    public static List<Entry> read(JsonElement raw, Declaration declaration, ItemKeys keys,
            List<String> problems) {
        if (!raw.isJsonArray()) {
            problems.add("items 必须是数组，每项 {\"item\": …" + secondKeyNote(declaration) + "}");
            return List.of();
        }
        JsonArray array = raw.getAsJsonArray();
        if (declaration.emptyRejected() && array.isEmpty()) {
            problems.add("items 是空的：至少写一样");
        }
        if (declaration.maxEntries() != null && array.size() > declaration.maxEntries()) {
            problems.add("items 最多 " + declaration.maxEntries() + " 项，这次写了 " + array.size() + " 项");
        }
        Map<String, Entry> merged = new LinkedHashMap<>();
        for (int i = 0; i < array.size(); i++) {
            String at = "items 第 " + (i + 1) + " 项";
            JsonElement element = array.get(i);
            String specifier = null;
            Integer value = null;
            boolean checked = false;
            if (declaration.bareStringsAllowed() && element.isJsonPrimitive()
                    && element.getAsJsonPrimitive().isString()) {
                specifier = element.getAsString();
            } else if (element.isJsonObject()) {
                JsonObject entry = element.getAsJsonObject();
                ItemKeys.Named named = keys.specifier(entry, at, problems);
                if (named == null) continue;
                specifier = named.specifier();
                checked = named.checked();
                if (extraKeysWrong(entry, declaration, at, problems)) continue;
                // 第二键没写是合法的（各能力有自己的默认）；写了但写坏才算这一项不合格。
                if (declaration.secondKey() != null && entry.has(declaration.secondKey())) {
                    value = secondValue(entry, declaration.secondKey(), at, problems);
                    if (value == null) continue;
                }
            } else {
                problems.add(at + "必须是对象，写 {\"item\": …" + secondKeyNote(declaration) + "}");
                continue;
            }
            if (!checked && declaration.registry() != null
                    && !known(specifier, declaration.registry(), at, problems)) continue;
            Entry entry = new Entry(specifier, value == null ? 0 : value, value != null);
            switch (declaration.duplicates()) {
                case KEEP_LAST -> merged.put(specifier, entry);
                // 同一样写两次件数相加：拿东西的一张单子上同一样只去弄一回。
                case ADD -> {
                    Entry first = merged.get(specifier);
                    merged.put(specifier, first == null ? entry
                            : new Entry(specifier, first.value() + entry.value(), true));
                }
            }
        }
        return List.copyOf(merged.values());
    }

    /** 第二键在形状示例里的写法："count": …；没有第二键的声明不给示例。 */
    private static String secondKeyNote(Declaration declaration) {
        return declaration.secondKey() == null ? "" : ", \"" + declaration.secondKey() + "\": …";
    }

    /** 不认识的字段与件数键写错的提醒：有就各记一句，仍然照常读这一项；写了 count 的项由调用方决定收不收。 */
    private static boolean extraKeysWrong(JsonObject entry, Declaration declaration, String at,
            List<String> problems) {
        boolean wrong = false;
        if (declaration.countKeyHint() != null && entry.has("count")) {
            problems.add(at + declaration.countKeyHint());
            wrong = true;
        }
        if (declaration.allowedKeys() != null) {
            for (String key : entry.keySet()) {
                if (key.equals("item") || key.equals("count") || key.equals(declaration.secondKey())
                        || declaration.allowedKeys().contains(key)) continue;
                problems.add(at + "有不认识的字段 " + key + "：只认 " + recognizedKeys(declaration));
                wrong = true;
            }
        }
        return wrong;
    }

    /** 声明里认的键怎么读：item 在前，其余按声明顺序。 */
    private static String recognizedKeys(Declaration declaration) {
        List<String> names = new ArrayList<>();
        names.add("item");
        for (String key : declaration.allowedKeys()) {
            if (!names.contains(key)) names.add(key);
        }
        return String.join("、", names);
    }

    /**
     * 第二键的件数：整数、至少 1；没写给 null（由能力按自己的默认算），写坏的记一句并给 null，这一项不进清单。
     */
    private static Integer secondValue(JsonObject entry, String key, String at, List<String> problems) {
        JsonElement raw = entry.get(key);
        if (raw == null) return null;
        if (!raw.isJsonPrimitive() || !raw.getAsJsonPrimitive().isNumber()
                || raw.getAsDouble() != Math.rint(raw.getAsDouble())) {
            problems.add(at + "的 " + key + " 必须是整数");
            return null;
        }
        long value = raw.getAsLong();
        if (value < 1) {
            problems.add(at + "的 " + key + " 至少为 1");
            return null;
        }
        if (value > Integer.MAX_VALUE - 1) {
            problems.add(at + "的 " + key + " 太大了");
            return null;
        }
        return (int) value;
    }

    /** 物品或标签在游戏里立不立得住：写岔的不收，说成"…不存在；你是不是要 …"，照着改一次就对。 */
    private static boolean known(String specifier, ReadsItemRegistry registry, String at,
            List<String> problems) {
        WantedItem wanted;
        try {
            wanted = new WantedItem(specifier);
        } catch (IllegalArgumentException wrong) {
            problems.add(at + "写法不对：" + wrong.getMessage());
            return false;
        }
        boolean exists = wanted.isTag() ? registry.tagHasItems(wanted.tagId()) : registry.itemExists(wanted.itemId());
        if (!exists) problems.add(registry.missing(wanted.specifier()));
        return exists;
    }
}
