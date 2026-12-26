// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.knowledge;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * 给模型的响应正文里原版注册 ID 的短名写法：{@code minecraft:} 前缀剥掉裸写
 * （{@code minecraft:iron_ingot} 写成 {@code iron_ingot}），原版路径全局唯一，少了前缀照样认得出；
 * 模组前缀保留（{@code create:gearbox} 原样，前缀是语义，剥掉就认不出是哪家模组的东西）。
 * 防歧义规矩：同一份响应里若还出现其他命名空间的同名裸 ID（既有 {@code iron_ingot} 又有
 * {@code mymod:iron_ingot}），原版那条保留全名，避免两种写法混在一份里读错。
 *
 * <p>只影响发给模型的字符串值；工具入参仍按全名（或中文名反查）解析，这条约定不改入参一侧。
 * 接口放在内核，是因为思索场景的资料在联动模组包里写（联动看不到 MCP 入口），观察视图与配方页
 * 又在 MCP 入口里写，两边要按同一条规矩写 ID。只认标准资源 ID（小写字母数字加一个冒号），
 * 其余字符串原样放行。
 */
public final class ShortVanillaIds {

    private static final String VANILLA_NAMESPACE = "minecraft";
    private static final Pattern REGISTRY_ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

    private ShortVanillaIds() {}

    /**
     * 一篇文本里出现的注册 ID 中，与原版同名撞在其他命名空间的裸名集合：用正文整篇算
     * （思索场景这类资料把 JSON 内嵌在正文里，旁白与操作提示里的模组物品 ID 也算进同一份响应）。
     * 文本是自然语言混着 ID，按出现位置找，抓到的零碎片段不沾原版裸名就不影响结论。
     */
    public static Set<String> ambiguousInText(String text) {
        if (text == null || text.isEmpty()) {
            return Set.of();
        }
        Map<String, Set<String>> namespacesByBareName = new HashMap<>();
        Matcher matched = REGISTRY_ID.matcher(text);
        while (matched.find()) {
            record(matched.group(), namespacesByBareName);
        }
        return ambiguous(namespacesByBareName);
    }

    /**
     * 一棵 JSON 里出现的注册 ID 中，与原版同名撞在其他命名空间的裸名集合：字符串值与对象键名
     * （例如 distant_entities 的键名本身是实体类型 ID）都算，整串完全长得像 ID 才算，时间戳这类混不进来。
     */
    public static Set<String> ambiguousIn(JsonElement tree) {
        if (tree == null || tree.isJsonNull()) {
            return Set.of();
        }
        Map<String, Set<String>> namespacesByBareName = new HashMap<>();
        scan(tree, namespacesByBareName);
        return ambiguous(namespacesByBareName);
    }

    /**
     * 一条注册 ID 的输出写法：原版且裸名不在歧义集里就裸写，其余（模组 ID、有歧义的原版 ID、
     * 不是 ID 的字符串）原样返回。
     */
    public static String shorten(String id, Set<String> ambiguous) {
        if (id == null || !id.startsWith(VANILLA_NAMESPACE + ":")) {
            return id;
        }
        String bareName = id.substring(VANILLA_NAMESPACE.length() + 1);
        return ambiguous.contains(bareName) ? id : bareName;
    }

    // 记一条候选 ID：第一个冒号前是命名空间，后面整段算裸名（模组的嵌套路径整段算）。
    private static void record(String id, Map<String, Set<String>> namespacesByBareName) {
        int split = id.indexOf(':');
        namespacesByBareName.computeIfAbsent(id.substring(split + 1), ignored -> new HashSet<>())
                .add(id.substring(0, split));
    }

    // 只有原版和其他命名空间同时叫这个裸名才算歧义：只有原版叫这个名的，裸写不会认错。
    private static Set<String> ambiguous(Map<String, Set<String>> namespacesByBareName) {
        Set<String> ambiguous = new HashSet<>();
        namespacesByBareName.forEach((bareName, namespaces) -> {
            if (namespaces.contains(VANILLA_NAMESPACE) && namespaces.size() > 1) {
                ambiguous.add(bareName);
            }
        });
        return Set.copyOf(ambiguous);
    }

    // 递归扫 JSON：字符串值与对象键名整串完全匹配注册 ID 才收，数字、时间戳这类不是纯 ID 的字符串进不来。
    private static void scan(JsonElement node, Map<String, Set<String>> namespacesByBareName) {
        if (node == null || node.isJsonNull()) {
            return;
        }
        if (node.isJsonPrimitive()) {
            if (node.getAsJsonPrimitive().isString()) {
                String raw = node.getAsString();
                if (REGISTRY_ID.matcher(raw).matches()) {
                    record(raw, namespacesByBareName);
                }
            }
            return;
        }
        if (node.isJsonArray()) {
            for (JsonElement element : node.getAsJsonArray()) {
                scan(element, namespacesByBareName);
            }
            return;
        }
        if (node.isJsonObject()) {
            JsonObject object = node.getAsJsonObject();
            for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
                if (REGISTRY_ID.matcher(entry.getKey()).matches()) {
                    record(entry.getKey(), namespacesByBareName);
                }
                scan(entry.getValue(), namespacesByBareName);
            }
        }
    }
}
