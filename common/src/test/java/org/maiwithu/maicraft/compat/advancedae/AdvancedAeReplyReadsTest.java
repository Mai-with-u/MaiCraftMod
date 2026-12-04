// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.advancedae;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import org.maiwithu.maicraft.compat.ServerDeviceReply;
import org.maiwithu.maicraft.compat.ServerReplyField;

/**
 * 读一份 advanced_ae.device 服务端回答的基线：found、缺键、类型不符交空或交空集合；
 * 列表读法跳过非字符串项，升级卡空槽记 empty；请求体保持 {x,y,z} 原样。
 */
class AdvancedAeReplyReadsTest {

    @Test
    void 答上且有读数的回答_按键取到各类型标量与集合() {
        JsonObject reply = chamberReply();
        assertEquals(Optional.of(true), ServerDeviceReply.flag(reply, AdvancedAeReplyFields.WORKING));
        assertEquals(Optional.of(1200L), ServerDeviceReply.integer(reply, AdvancedAeReplyFields.PROCESSING_TIME));
        assertEquals(Optional.of(812.5d), ServerDeviceReply.decimal(reply, AdvancedAeReplyFields.ENERGY_STORED));
        assertEquals(Optional.of("minecraft:water"), ServerDeviceReply.text(reply, AdvancedAeReplyFields.INPUT_FLUID));
        assertEquals(List.of("north", "up"),
                ServerDeviceReply.textListOrEmpty(reply, AdvancedAeReplyFields.OUTPUT_SIDES));
        assertEquals(Set.of("north", "up"), ServerDeviceReply.textSet(reply, AdvancedAeReplyFields.OUTPUT_SIDES));
        assertEquals(Optional.of("yes"), ServerDeviceReply.setting(reply, AdvancedAeReplyFields.SETTING_AUTO_EXPORT));
        assertEquals(List.of("ae2:speed_card", "empty"), ServerDeviceReply.upgrades(reply));
    }

    @Test
    void 说这格没有设备_usable不给读数() {
        JsonObject notFound = new JsonObject();
        notFound.addProperty("found", false);
        assertEquals(Optional.empty(), ServerDeviceReply.usable(notFound));
        assertEquals(Optional.of(chamberReply()), ServerDeviceReply.usable(chamberReply()));
    }

    @Test
    void 键缺失或类型不符_读不到或交空集合() {
        JsonObject reply = chamberReply();
        assertEquals(Optional.empty(),
                ServerDeviceReply.integer(reply, ServerReplyField.integer("missing_key")));
        assertEquals(Optional.empty(), ServerDeviceReply.flag(reply, AdvancedAeReplyFields.PROCESSING_TIME));
        assertEquals(Optional.empty(), ServerDeviceReply.text(reply, AdvancedAeReplyFields.WORKING));
        assertEquals(Optional.empty(), ServerDeviceReply.decimal(reply, AdvancedAeReplyFields.INPUT_FLUID));
        // 列表键缺失交空集合，不是 null。
        assertEquals(List.of(),
                ServerDeviceReply.textListOrEmpty(reply, ServerReplyField.textList("missing_list")));
        assertEquals(Set.of(),
                ServerDeviceReply.textSet(reply, ServerReplyField.textList("missing_list")));
        // 列表里的非字符串项跳过，不硬转。
        assertEquals(List.of("north"),
                ServerDeviceReply.textListOrEmpty(reply, ServerReplyField.textList("mixed_list")));
        // 设置键缺失交空。
        assertEquals(Optional.empty(),
                ServerDeviceReply.setting(reply, "missing_setting"));
        // 升级卡数组缺失交空列表。
        JsonObject noUpgrades = new JsonObject();
        noUpgrades.addProperty("found", true);
        assertEquals(List.of(), ServerDeviceReply.upgrades(noUpgrades));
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

    /** 一份答上的反应仓回答：各类型各一个键，外加列表、设置与升级卡。 */
    private static JsonObject chamberReply() {
        JsonObject reply = new JsonObject();
        reply.addProperty("found", true);
        JsonObject readings = new JsonObject();
        readings.addProperty("working", true);
        readings.addProperty("processing_time", 1200L);
        readings.addProperty("energy_stored", 812.5d);
        readings.addProperty("input_fluid", "minecraft:water");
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
