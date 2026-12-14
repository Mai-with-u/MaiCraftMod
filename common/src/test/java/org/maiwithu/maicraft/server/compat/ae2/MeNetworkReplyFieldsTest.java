// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.compat.ae2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.compat.ServerReplyField;
import org.maiwithu.maicraft.compat.ae2.MeNetworkReplyFields;
import org.maiwithu.maicraft.server.compat.ae2.Ae2NetworkServerExtras.CpuEntry;
import org.maiwithu.maicraft.server.compat.ae2.Ae2NetworkServerExtras.MachineEntry;
import org.maiwithu.maicraft.server.compat.ae2.Ae2NetworkServerExtras.NetworkDetail;
import org.maiwithu.maicraft.server.compat.ae2.Ae2NetworkServerExtras.PatternGroupEntry;
import org.maiwithu.maicraft.server.compat.ae2.Ae2NetworkServerExtras.StockAmount;

/**
 * 钉住 ae2.network 两端键名一致的对照测试：客户端在 {@link MeNetworkReplyFields} 登记键名，
 * 服务端 {@link Ae2ServerCompat#json} 写基础摘要、{@link Ae2NetworkServerExtras#appendTo} 写扩展明细——
 * server 与 compat 不能互相引用，编译期两端共登记要等分层拍板，先用这份测试保证登记的每个键都出现在
 * 服务端回答里、回答里的每个键都已登记，任何一边改键名这里立刻变红。
 * 豁免的键：{@code found} 是回答元数据键，客户端只判真假不进读数表（mekanism 对照测试同款豁免）；
 * {@code machines[].item}、{@code pattern_containers[].icon} 是注册 ID，客户端折行按展示名报；
 * {@code cpus[].progress} 客户端折行只报总计划产出；{@code cpus[].active}、{@code cpus[].pending}
 * 是物料明细对象数组，网络读数表只收标量，折不进文本。请求退场时由请求框架写的 {@code failed}
 * 不是 ae2.network 的回答键，也不在登记之列。
 */
class MeNetworkReplyFieldsTest {

    /** 覆盖全部键的回答样例：基础摘要加扩展明细，化学品存量非空，条件键也写出来。 */
    private static JsonObject fullReply() {
        return Ae2ServerCompat.json(new Ae2GridReads.GridSummary(
                        "me@58,65,-48", 12, "online", false, "default", 9, 8, "", true,
                        48000.0, 96000.0, 6, 12345L, 2, 1),
                Optional.of(new NetworkDetail(
                        16.0, 32.0, 1.5,
                        List.of(new MachineEntry("ae2:energy_acceptor", "能量接收器", 4, 16.0, 0.0, false),
                                new MachineEntry("appmek:quantum_collector", "量子收集器", 1, 0.0, 512.0, true)),
                        List.of(new CpuEntry(0, "主控", 3072L, 4, "any", true, false, false,
                                        "ae2:logic_processor ×3", 3L, 4L,
                                        List.of(new StockAmount("minecraft:iron_ingot", 16L)),
                                        List.of(new StockAmount("minecraft:gold_ingot", 8L)))),
                        List.of(new PatternGroupEntry("冲压机样板", "ae2:pattern_encoding_terminal", 16, 5,
                                List.of("ae2:logic_processor"))),
                        3,
                        List.of(new StockAmount("appmek:hydrogen", 64000L)))));
    }

    /** 数组键到它元素里登记的行键的对应，跟登记类的分组一一对应。 */
    private static Map<String, List<ServerReplyField>> rowFields() {
        return Map.of(
                MeNetworkReplyFields.MACHINES.name(), MeNetworkReplyFields.machineRows(),
                MeNetworkReplyFields.CPUS.name(), MeNetworkReplyFields.cpuRows(),
                MeNetworkReplyFields.PATTERN_CONTAINERS.name(), MeNetworkReplyFields.patternRows(),
                MeNetworkReplyFields.STORED_CHEMICALS.name(), MeNetworkReplyFields.stockRows());
    }

    @Test
    void 登记的顶层键都出现在服务端回答里且取值类型相符() {
        JsonObject answer = fullReply();
        for (ServerReplyField field : MeNetworkReplyFields.topLevel()) {
            assertTrue(answer.has(field.name()), "服务端回答缺登记的键：" + field.name());
            assertTrue(answer.get(field.name()).isJsonPrimitive(), "回答里的键不是标量：" + field.name());
            switch (field.kind()) {
                case BOOLEAN -> assertTrue(answer.get(field.name()).getAsJsonPrimitive().isBoolean(),
                        "登记为布尔的键答成了别的类型：" + field.name());
                case INTEGER, DECIMAL -> assertTrue(answer.get(field.name()).getAsJsonPrimitive().isNumber(),
                        "登记为数的键答成了别的类型：" + field.name());
                case STRING -> assertTrue(answer.get(field.name()).getAsJsonPrimitive().isString(),
                        "登记为字符串的键答成了别的类型：" + field.name());
                default -> throw new IllegalStateException("顶层读数键不该登记为数组形状：" + field.name());
            }
        }
    }

    @Test
    void 登记的数组键都在服务端回答里且元素里的行键都已登记并相符() {
        JsonObject answer = fullReply();
        for (Map.Entry<String, List<ServerReplyField>> group : rowFields().entrySet()) {
            String arrayKey = group.getKey();
            assertTrue(answer.has(arrayKey), "服务端回答缺登记的数组键：" + arrayKey);
            assertTrue(answer.get(arrayKey).isJsonArray(), "回答里的键不是数组：" + arrayKey);
            JsonArray rows = answer.getAsJsonArray(arrayKey);
            assertTrue(!rows.isEmpty() && rows.get(0).isJsonObject(),
                    "样例里这个数组要有对象元素才对照得了行键：" + arrayKey);
            for (ServerReplyField field : group.getValue()) {
                for (int i = 0; i < rows.size(); i++) {
                    JsonObject row = rows.get(i).getAsJsonObject();
                    assertTrue(row.has(field.name()), "数组 " + arrayKey + " 的元素缺登记的行键：" + field.name());
                    核对类型(row.get(field.name()), field, arrayKey);
                }
            }
        }
    }

    @Test
    void 回答里除found外的每个顶层键都已登记() {
        JsonObject answer = fullReply();
        Set<String> registered = new HashSet<>();
        for (ServerReplyField field : MeNetworkReplyFields.topLevel()) registered.add(field.name());
        for (ServerReplyField field : MeNetworkReplyFields.arrays()) registered.add(field.name());
        for (String key : answer.keySet()) {
            assertTrue(key.equals("found") || registered.contains(key),
                    "服务端回答写了没登记的键：" + key);
        }
    }

    @Test
    void 数组元素里除豁免清单外的每个键都已登记() {
        JsonObject answer = fullReply();
        Map<String, List<ServerReplyField>> groups = rowFields();
        // 豁免清单的键是服务端写了、客户端折读不读的：理由写在类注释里，登记键名变了这里要跟着认。
        Map<String, Set<String>> exempt = Map.of(
                MeNetworkReplyFields.MACHINES.name(), Set.of("item"),
                MeNetworkReplyFields.CPUS.name(), Set.of("progress", "active", "pending"),
                MeNetworkReplyFields.PATTERN_CONTAINERS.name(), Set.of("icon"),
                MeNetworkReplyFields.STORED_CHEMICALS.name(), Set.of());
        for (Map.Entry<String, List<ServerReplyField>> group : groups.entrySet()) {
            Set<String> known = new HashSet<>();
            for (ServerReplyField field : group.getValue()) known.add(field.name());
            known.addAll(exempt.get(group.getKey()));
            JsonArray rows = answer.getAsJsonArray(group.getKey());
            for (int i = 0; i < rows.size(); i++) {
                for (String key : rows.get(i).getAsJsonObject().keySet()) {
                    assertTrue(known.contains(key),
                            "数组 " + group.getKey() + " 的元素写了没登记也没豁免的键：" + key);
                }
            }
        }
    }

    /** 按登记的取值类型核对回答里的值。 */
    private static void 核对类型(JsonElement value, ServerReplyField field, String arrayKey) {
        switch (field.kind()) {
            case BOOLEAN -> assertTrue(value.getAsJsonPrimitive().isBoolean(),
                    "数组 " + arrayKey + " 里登记为布尔的行键答成了别的类型：" + field.name());
            case INTEGER, DECIMAL -> assertTrue(value.getAsJsonPrimitive().isNumber(),
                    "数组 " + arrayKey + " 里登记为数的行键答成了别的类型：" + field.name());
            case STRING -> assertTrue(value.getAsJsonPrimitive().isString(),
                    "数组 " + arrayKey + " 里登记为字符串的行键答成了别的类型：" + field.name());
            case STRING_LIST -> {
                assertTrue(value.isJsonArray(),
                        "数组 " + arrayKey + " 里登记为字符串数组的行键答成了别的类型：" + field.name());
                for (int i = 0; i < value.getAsJsonArray().size(); i++) {
                    assertTrue(value.getAsJsonArray().get(i).isJsonPrimitive()
                                    && value.getAsJsonArray().get(i).getAsJsonPrimitive().isString(),
                            "登记为字符串数组的行键里有不是字符串的项：" + field.name());
                }
            }
            default -> { /* 对象形状的行键由读取处自己翻，这里只核对键在不在 */ }
        }
    }

    @Test
    void 顶层与数组登记不含元数据键() {
        Set<String> registered = new HashSet<>();
        for (ServerReplyField field : MeNetworkReplyFields.topLevel()) registered.add(field.name());
        for (ServerReplyField field : MeNetworkReplyFields.arrays()) registered.add(field.name());
        assertTrue(!registered.contains("found"), "found 是回答元数据键，不进读数登记");
        assertTrue(!registered.contains("failed"), "failed 是请求框架的退场键，不是 ae2.network 的回答键");
    }
}
