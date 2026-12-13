// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.compat.mekanism;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.compat.ServerReplyField;
import org.maiwithu.maicraft.compat.mekanism.MekanismReplyFields;

/**
 * 钉住 mekanism.machine 两端键名一致的对照测试：客户端在 {@link MekanismReplyFields} 登记键名，
 * 服务端 {@link MekanismServerCompat#machineJson} 写读数——server 与 compat 不能互相引用，
 * 编译期两端共登记要等分层拍板，先用这份测试保证登记的每个键都出现在服务端回答里、
 * 回答里的每个键都已登记，任何一边改键名这里立刻变红。
 */
class MekanismMachineReplyFieldsTest {

    /** 覆盖全部键的回答样例：加工机带进度、电量与四组格都在，键一个不缺。 */
    private static JsonObject fullReply() {
        return MekanismServerCompat.machineJson(new MekanismMachineReads.MachineRuntime(true,
                Optional.of(0.35),
                Optional.of(new MekanismMachineReads.Energy(48_000, 96_000)),
                List.of(new MekanismMachineReads.Slots("input", List.of()),
                        new MekanismMachineReads.Slots("output", List.of()),
                        new MekanismMachineReads.Slots("power", List.of()),
                        new MekanismMachineReads.Slots("extra", List.of()))));
    }

    @Test
    void 登记的每个键都出现在服务端回答里且取值类型相符() {
        JsonObject answer = fullReply();
        for (ServerReplyField field : MekanismReplyFields.all()) {
            assertTrue(answer.has(field.name()), "服务端回答缺登记的键：" + field.name());
            assertTrue(answer.get(field.name()).isJsonPrimitive(), "回答里的键不是标量：" + field.name());
            switch (field.kind()) {
                case BOOLEAN -> assertTrue(answer.get(field.name()).getAsJsonPrimitive().isBoolean(),
                        "登记为布尔的键答成了别的类型：" + field.name());
                case INTEGER, DECIMAL -> assertTrue(answer.get(field.name()).getAsJsonPrimitive().isNumber(),
                        "登记为数的键答成了别的类型：" + field.name());
                case STRING -> assertTrue(answer.get(field.name()).getAsJsonPrimitive().isString(),
                        "登记为字符串的键答成了别的类型：" + field.name());
                default -> { /* 格内容键是字符串，ANY 形状登记用不上 */ }
            }
        }
    }

    @Test
    void 回答里除found外的每个键都已登记() {
        JsonObject answer = fullReply();
        Set<String> registered = new HashSet<>();
        for (ServerReplyField field : MekanismReplyFields.all()) registered.add(field.name());
        for (String key : answer.keySet()) {
            assertTrue(key.equals("found") || registered.contains(key),
                    "服务端回答写了没登记的键：" + key);
        }
    }

    @Test
    void 格角色对应到回答键的拼法与服务端一致() {
        JsonObject answer = fullReply();
        for (String kind : List.of("input", "output", "power", "extra")) {
            String key = MekanismReplyFields.slotField(kind).name();
            assertTrue(answer.has(key), "服务端回答缺格角色的键：" + key);
            assertEquals(key, "slot_" + kind, "回答键按 slot_ 加格角色拼成");
        }
    }
}
