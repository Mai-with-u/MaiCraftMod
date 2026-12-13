// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.Test;

import org.maiwithu.maicraft.network.ServerOperationException;
import org.maiwithu.maicraft.server.ServerOperationRegistry;

/**
 * 设备读数问答骨架 DeviceReply：登记成只读操作、方向解析、128 格同维已加载边界、
 * 带与不带面名的快照 JSON 写出与未找到回答，三个模组的设备读数操作共用这一份。
 */
class DeviceReplyTest {

    @Test
    void 登记的设备读数操作进服务端登记表_要不要面名两种都能登记() {
        ServerOperationRegistry operations = new ServerOperationRegistry();
        ServerCompatRegistry compatRegistry = new ServerCompatRegistry(operations);
        ServerCompatModule withSide = new ServerCompatModule("ae2", "应用能源2") {
            @Override public void contribute(ServerCompatRegistry registry) {
                DeviceReply.register(this, registry, "ae2.device", 1, true, "读设备权威状态", DeviceReply.Reader.NONE);
            }
        };
        ServerCompatModule withoutSide = new ServerCompatModule("extendedae", "AE2 扩展") {
            @Override public void contribute(ServerCompatRegistry registry) {
                DeviceReply.register(this, registry, "extendedae.device", 1, false, "读设备权威状态",
                        DeviceReply.Reader.NONE);
            }
        };
        compatRegistry.add(withSide);
        compatRegistry.add(withoutSide);
        assertTrue(operations.registered("ae2.device"));
        assertTrue(operations.registered("extendedae.device"));
    }

    @Test
    void 解析请求里的可选方向并拒绝非法面名() {
        JsonObject missing = new JsonObject();
        assertNull(DeviceReply.parseSide(missing));

        JsonObject north = new JsonObject();
        north.addProperty("side", "NORTH");
        assertEquals(Direction.NORTH, DeviceReply.parseSide(north));

        JsonObject bad = new JsonObject();
        bad.addProperty("side", "diagonal");
        ServerOperationException thrown = assertThrows(ServerOperationException.class,
                () -> DeviceReply.parseSide(bad));
        assertEquals("bad_request", thrown.code());
    }

    @Test
    void 严格遵守128格距离与同维已加载边界() {
        BlockPos playerAt = new BlockPos(100, 64, 100);
        JsonObject atEdge = coords(100 + AskedCell.MAX_DISTANCE, 64, 100);
        assertEquals(new BlockPos(228, 64, 100),
                DeviceReply.validateNearCell(playerAt, true, true, atEdge));

        // 超过 128 格必须按 too_far 拒绝。
        JsonObject tooFar = coords(100 + AskedCell.MAX_DISTANCE + 1, 64, 100);
        ServerOperationException farError = assertThrows(ServerOperationException.class,
                () -> DeviceReply.validateNearCell(playerAt, true, true, tooFar));
        assertEquals("too_far", farError.code());

        // 未加载或跨维必须按 not_loaded 拒绝。
        ServerOperationException unloadedError = assertThrows(ServerOperationException.class,
                () -> DeviceReply.validateNearCell(playerAt, true, false, atEdge));
        assertEquals("not_loaded", unloadedError.code());

        ServerOperationException crossDimError = assertThrows(ServerOperationException.class,
                () -> DeviceReply.validateNearCell(playerAt, false, true, atEdge));
        assertEquals("not_loaded", crossDimError.code());

        // 缺坐标按 bad_request 拒绝。
        JsonObject incomplete = new JsonObject();
        incomplete.addProperty("x", 100);
        ServerOperationException badReq = assertThrows(ServerOperationException.class,
                () -> DeviceReply.validateNearCell(playerAt, true, true, incomplete));
        assertEquals("bad_request", badReq.code());
    }

    @Test
    void 线缆部件快照带面名与部件号写出完整JSON() {
        Map<String, Object> readings = new LinkedHashMap<>();
        readings.put("p2p_output", true);
        readings.put("p2p_frequency", 12345);
        readings.put("enchantments", Map.of("minecraft:fortune", 3));
        DeviceReply.DeviceSnapshot part = new DeviceReply.DeviceSnapshot("cable_part", "ae2:cable_bus",
                "east", "ae2:me_p2p_tunnel",
                Map.of("redstone_controlled", "ignore"),
                List.of("ae2:speed_card", "ae2:capacity_card"),
                readings);

        JsonObject json = DeviceReply.toJson(part);
        assertTrue(json.get("found").getAsBoolean());
        assertEquals("cable_part", json.get("kind").getAsString());
        assertEquals("ae2:cable_bus", json.get("block_id").getAsString());
        assertEquals("east", json.get("side").getAsString());
        assertEquals("ae2:me_p2p_tunnel", json.get("part_id").getAsString());
        assertEquals("ignore", json.getAsJsonObject("settings").get("redstone_controlled").getAsString());
        assertEquals(2, json.getAsJsonArray("upgrades").size());
        JsonObject body = json.getAsJsonObject("readings");
        assertTrue(body.get("p2p_output").getAsBoolean());
        assertEquals(12345, body.get("p2p_frequency").getAsInt());
        assertEquals(3, body.getAsJsonObject("enchantments").get("minecraft:fortune").getAsInt());
    }

    @Test
    void 整格设备快照不带面名键_升级槽保留下标空槽与无符号频率() {
        Map<String, Object> readings = new LinkedHashMap<>();
        readings.put("p2p_frequency", Short.toUnsignedInt((short) 0x9A3C));
        readings.put("connected_to", "minecraft:chest");
        readings.put("has_redstone_card", true);
        // 不要面名的模组用五参构造：回答里不写 side 与 part_id。
        DeviceReply.DeviceSnapshot device = new DeviceReply.DeviceSnapshot("crystal_assembler",
                "extendedae:crystal_assembler",
                Map.of("access", "read_write"),
                List.of("ae2:speed_card", "", "ae2:capacity_card", ""),
                readings);

        JsonObject json = DeviceReply.toJson(device);
        assertFalse(json.has("side"), "整格设备不写 side");
        assertFalse(json.has("part_id"), "整格设备不写 part_id");
        assertEquals(4, json.getAsJsonArray("upgrades").size());
        assertEquals("ae2:speed_card", json.getAsJsonArray("upgrades").get(0).getAsString());
        assertEquals("", json.getAsJsonArray("upgrades").get(1).getAsString());
        assertEquals("ae2:capacity_card", json.getAsJsonArray("upgrades").get(2).getAsString());
        assertEquals("", json.getAsJsonArray("upgrades").get(3).getAsString());
        JsonObject body = json.getAsJsonObject("readings");
        assertEquals(39484, body.get("p2p_frequency").getAsInt());
        assertEquals("minecraft:chest", body.get("connected_to").getAsString());
        assertTrue(body.get("has_redstone_card").getAsBoolean());
    }

    @Test
    void 槽位介质映射表按嵌套映射写出() {
        Map<String, Object> readings = new LinkedHashMap<>();
        readings.put("config_slots", Map.of("0", "mekanism:hydrogen x16000", "1", "minecraft:iron_ingot x64"));
        readings.put("config_slot_types", Map.of("0", "chemical", "1", "item"));
        DeviceReply.DeviceSnapshot iface = new DeviceReply.DeviceSnapshot("cable_part", "ae2:cable_bus",
                "east", "ae2:cable_interface", Map.of(), List.of(), readings);

        JsonObject json = DeviceReply.toJson(iface);
        JsonObject body = json.getAsJsonObject("readings");
        assertEquals("mekanism:hydrogen x16000", body.getAsJsonObject("config_slots").get("0").getAsString());
        assertEquals("chemical", body.getAsJsonObject("config_slot_types").get("0").getAsString());
        assertEquals("item", body.getAsJsonObject("config_slot_types").get("1").getAsString());
    }

    @Test
    void 未找到与空读取实现按标准回答() {
        JsonObject notFound = DeviceReply.notFound();
        assertFalse(notFound.get("found").getAsBoolean());
        assertEquals(Optional.empty(), DeviceReply.Reader.NONE.read(null, BlockPos.ZERO, null));
    }

    private static JsonObject coords(int x, int y, int z) {
        JsonObject req = new JsonObject();
        req.addProperty("x", x);
        req.addProperty("y", y);
        req.addProperty("z", z);
        return req;
    }
}
