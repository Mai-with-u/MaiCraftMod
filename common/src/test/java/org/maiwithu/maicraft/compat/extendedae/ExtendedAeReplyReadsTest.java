// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.extendedae;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import org.maiwithu.maicraft.compat.ServerDeviceReply;
import org.maiwithu.maicraft.compat.ServerReplyField;

/**
 * 读一份 extendedae.device 服务端回答的基线：标量与列表读法在 found、缺键、类型不符时交空；
 * mergeServerReply 把 readings/settings/upgrades 并进机器读数表并保持现行为；请求体保持 {x,y,z} 原样。
 */
class ExtendedAeReplyReadsTest {

    @Test
    void 答上且有读数的回答_按键取到各类型标量与列表() {
        JsonObject reply = assemblerReply();
        assertEquals(Optional.of("lava"), ServerDeviceReply.text(reply, ExtendedAeReplyFields.TANK_FLUID));
        assertEquals(Optional.of(4000L), ServerDeviceReply.integer(reply, ExtendedAeReplyFields.TANK_AMOUNT_MB));
        assertEquals(Optional.of("yes"),
                ServerDeviceReply.setting(reply, ExtendedAeReplyFields.SETTING_AUTO_EXPORT));
        assertEquals(Optional.of(List.of("north", "up")),
                ServerDeviceReply.textList(reply, ExtendedAeReplyFields.OUTPUT_SIDES));
        assertEquals(List.of("ae2:speed_card", "empty"), ServerDeviceReply.upgrades(reply));
    }

    @Test
    void 说这格没有设备_usable不给读数() {
        JsonObject notFound = new JsonObject();
        notFound.addProperty("found", false);
        assertEquals(Optional.empty(), ServerDeviceReply.usable(notFound));
        assertEquals(Optional.of(assemblerReply()), ServerDeviceReply.usable(assemblerReply()));
    }

    @Test
    void 键缺失或类型不符_读不到() {
        JsonObject reply = assemblerReply();
        assertEquals(Optional.empty(), ServerDeviceReply.text(reply, ServerReplyField.text("missing_key")));
        assertEquals(Optional.empty(),
                ServerDeviceReply.integer(reply, ExtendedAeReplyFields.TANK_FLUID));
        assertEquals(Optional.empty(), ServerDeviceReply.text(reply, ExtendedAeReplyFields.TANK_AMOUNT_MB));
        // 列表键缺失交空，不是 null。
        assertEquals(Optional.empty(),
                ServerDeviceReply.textList(reply, ServerReplyField.textList("missing_list")));
        // 列表里的非字符串项跳过。
        assertEquals(Optional.of(List.of("north")),
                ServerDeviceReply.textList(reply, ServerReplyField.textList("mixed_list")));
        // 设置键缺失交空。
        assertEquals(Optional.empty(), ServerDeviceReply.setting(reply, "missing_setting"));
        // 升级卡数组缺失交空列表。
        JsonObject noUpgrades = new JsonObject();
        noUpgrades.addProperty("found", true);
        assertEquals(List.of(), ServerDeviceReply.upgrades(noUpgrades));
    }

    @Test
    void 并入机器读数表_readings按类型_settings不覆盖_upgrades按编号() {
        Map<String, Object> target = new LinkedHashMap<>();
        target.put("tank_fluid", "water");
        target.put("auto_export", "local");
        ExtendedAeDeviceReadings.mergeServerReply(target, assemblerReply());
        // readings：布尔进布尔、整数进 Long、小数进 Double、字符串进 String。
        assertEquals("lava", target.get("tank_fluid"));
        assertEquals(4000L, target.get("tank_amount_mb"));
        assertEquals(0.5d, target.get("progress"));
        assertEquals(true, target.get("working"));
        // settings 已有的键不被服务端值覆盖（putIfAbsent）。
        assertEquals("local", target.get("auto_export"));
        // upgrades 折成 upgrade.编号，空槽记 empty。
        assertEquals("ae2:speed_card", target.get("upgrade.0"));
        assertEquals("empty", target.get("upgrade.1"));
        assertEquals(10, target.size());
    }

    @Test
    void 并入空回答或null不动目标表() {
        Map<String, Object> target = new LinkedHashMap<>();
        ExtendedAeDeviceReadings.mergeServerReply(target, null);
        assertTrue(target.isEmpty());
        ExtendedAeDeviceReadings.mergeServerReply(target, new JsonObject());
        assertFalse(target.containsKey("readings"));
    }

    @Test
    void 请求体只报坐标() {
        assertEquals("{\"x\":3,\"y\":64,\"z\":7}",
                ServerDeviceReply.requestOf(new BlockPos(3, 64, 7)).toString());
    }

    /** 往目标对象里加一个字符串数组字段。 */
    private static void addStrings(JsonObject target, String field, String... values) {
        JsonArray array = new JsonArray();
        for (String value : values) {
            array.add(value);
        }
        target.add(field, array);
    }

    /** 一份答上的晶体组装器回答：标量、小数、布尔、列表、设置与升级卡。 */
    private static JsonObject assemblerReply() {
        JsonObject reply = new JsonObject();
        reply.addProperty("found", true);
        JsonObject readings = new JsonObject();
        readings.addProperty("tank_fluid", "lava");
        readings.addProperty("tank_amount_mb", 4000L);
        readings.addProperty("progress", 0.5d);
        readings.addProperty("working", true);
        addStrings(readings, "output_sides", "north", "up");
        addStrings(readings, "mixed_list", "north");
        readings.addProperty("mixed_number_list", 7);
        reply.add("readings", readings);
        JsonObject settings = new JsonObject();
        settings.addProperty("auto_export", "yes");
        reply.add("settings", settings);
        JsonArray upgrades = new JsonArray();
        upgrades.add("ae2:speed_card");
        upgrades.add("");
        reply.add("upgrades", upgrades);
        return reply;
    }
}
