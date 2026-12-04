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
 * 读一份 advanced_ae.device 服务端回答的基线：found、缺键、类型不符按现行为交空或交空集合；
 * 列表读法跳过非字符串项，升级卡空槽记 empty；请求体保持 {x,y,z} 原样。
 */
class AdvancedAeReplyReadsTest {

    @Test
    void 答上且有读数的回答_按键取到各类型标量与集合() {
        JsonObject reply = chamberReply();
        assertEquals(Optional.of(true), AdvancedAeDeviceReadings.readBoolean(reply, "working"));
        assertEquals(Optional.of(1200L), AdvancedAeDeviceReadings.readLong(reply, "processing_time"));
        assertEquals(Optional.of(812.5d), AdvancedAeDeviceReadings.readDouble(reply, "energy_stored"));
        assertEquals(Optional.of("minecraft:water"), AdvancedAeDeviceReadings.readString(reply, "input_fluid"));
        assertEquals(List.of("north", "up"), AdvancedAeDeviceReadings.readStringList(reply, "output_sides"));
        assertEquals(Set.of("north", "up"), AdvancedAeDeviceReadings.readStringSet(reply, "output_sides"));
        assertEquals(Optional.of("yes"), AdvancedAeDeviceReadings.readSetting(reply, "auto_export"));
        assertEquals(List.of("ae2:speed_card", "empty"), AdvancedAeDeviceReadings.readUpgrades(reply));
    }

    @Test
    void 说这格没有设备_usable不给读数() {
        JsonObject notFound = new JsonObject();
        notFound.addProperty("found", false);
        assertEquals(Optional.empty(), AdvancedAeDeviceReadings.usable(notFound));
        assertEquals(Optional.of(chamberReply()), AdvancedAeDeviceReadings.usable(chamberReply()));
    }

    @Test
    void 键缺失或类型不符_读不到或交空集合() {
        JsonObject reply = chamberReply();
        assertEquals(Optional.empty(), AdvancedAeDeviceReadings.readLong(reply, "missing_key"));
        assertEquals(Optional.empty(), AdvancedAeDeviceReadings.readBoolean(reply, "processing_time"));
        assertEquals(Optional.empty(), AdvancedAeDeviceReadings.readString(reply, "working"));
        assertEquals(Optional.empty(), AdvancedAeDeviceReadings.readDouble(reply, "input_fluid"));
        // 列表键缺失交空集合，不是 null。
        assertEquals(List.of(), AdvancedAeDeviceReadings.readStringList(reply, "missing_list"));
        assertEquals(Set.of(), AdvancedAeDeviceReadings.readStringSet(reply, "missing_list"));
        // 列表里的非字符串项跳过，不硬转。
        assertEquals(List.of("north"), AdvancedAeDeviceReadings.readStringList(reply, "mixed_list"));
        // 设置键缺失交空。
        assertEquals(Optional.empty(), AdvancedAeDeviceReadings.readSetting(reply, "missing_setting"));
        // 升级卡数组缺失交空列表。
        JsonObject noUpgrades = new JsonObject();
        noUpgrades.addProperty("found", true);
        assertEquals(List.of(), AdvancedAeDeviceReadings.readUpgrades(noUpgrades));
    }

    @Test
    void 值类型与旧读法对同一份回答读出同样的答案() {
        JsonObject reply = chamberReply();
        JsonObject notFound = new JsonObject();
        notFound.addProperty("found", false);
        BlockPos at = new BlockPos(3, 64, 7);
        // 答上、说这格没设备、键缺失、类型不符四条路径，旧读法与值类型答案一致。
        assertEquals(AdvancedAeDeviceReadings.usable(reply), ServerDeviceReply.usable(reply));
        assertEquals(AdvancedAeDeviceReadings.usable(notFound), ServerDeviceReply.usable(notFound));
        assertEquals(AdvancedAeDeviceReadings.readBoolean(reply, "working"),
                ServerDeviceReply.flag(reply, AdvancedAeReplyFields.WORKING));
        assertEquals(AdvancedAeDeviceReadings.readLong(reply, "processing_time"),
                ServerDeviceReply.integer(reply, AdvancedAeReplyFields.PROCESSING_TIME));
        assertEquals(AdvancedAeDeviceReadings.readDouble(reply, "energy_stored"),
                ServerDeviceReply.decimal(reply, AdvancedAeReplyFields.ENERGY_STORED));
        assertEquals(AdvancedAeDeviceReadings.readString(reply, "input_fluid"),
                ServerDeviceReply.text(reply, AdvancedAeReplyFields.INPUT_FLUID));
        assertEquals(AdvancedAeDeviceReadings.readStringList(reply, "output_sides"),
                ServerDeviceReply.textListOrEmpty(reply, AdvancedAeReplyFields.OUTPUT_SIDES));
        assertEquals(AdvancedAeDeviceReadings.readStringSet(reply, "output_sides"),
                ServerDeviceReply.textSet(reply, AdvancedAeReplyFields.OUTPUT_SIDES));
        assertEquals(AdvancedAeDeviceReadings.readUpgrades(reply), ServerDeviceReply.upgrades(reply));
        assertEquals(AdvancedAeDeviceReadings.readSetting(reply, "auto_export"),
                ServerDeviceReply.setting(reply, AdvancedAeReplyFields.SETTING_AUTO_EXPORT));
        assertEquals(AdvancedAeDeviceReadings.readLong(reply, "missing_key"),
                ServerDeviceReply.integer(reply, ServerReplyField.integer("missing_key")));
        assertEquals(AdvancedAeDeviceReadings.readString(reply, "working"),
                ServerDeviceReply.text(reply, ServerReplyField.text("working")));
        // 请求体逐字节一致。
        assertEquals(AdvancedAeDeviceReadings.requestOf(at).toString(),
                ServerDeviceReply.requestOf(at).toString());
    }

    @Test
    void 请求体只报坐标() {
        assertEquals("{\"x\":3,\"y\":64,\"z\":7}",
                AdvancedAeDeviceReadings.requestOf(new BlockPos(3, 64, 7)).toString());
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
