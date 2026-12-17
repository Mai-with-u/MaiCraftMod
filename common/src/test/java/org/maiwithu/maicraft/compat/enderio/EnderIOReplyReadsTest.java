// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.enderio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.compat.MachineStateComposer;
import org.maiwithu.maicraft.compat.ServerDeviceReply;
import org.maiwithu.maicraft.server.compat.DeviceReply;
import org.maiwithu.maicraft.compat.enderio.EnderIOReads.AlloySmelterView;
import net.minecraft.core.Direction;

/**
 * 服务端读数：回答字段与折进读数的键一一对应；不是合金炉答"不在"；
 * 没协商到时状态说明写明读不到与原因，不出现搪塞话。
 */
class EnderIOReplyReadsTest {

    /** 服务端读数齐全的回答（neoforge 侧写什么键，客户端就按什么键读）。 */
    private static JsonObject alloyReply() {
        JsonObject reply = new JsonObject();
        reply.addProperty("found", true);
        JsonObject readings = new JsonObject();
        readings.addProperty(EnderIOReplyFields.ACTIVITY.name(), "RUNNING");
        readings.addProperty(EnderIOReplyFields.PROGRESS.name(), 0.5);
        readings.addProperty(EnderIOReplyFields.ENERGY_STORED.name(), 32_000);
        readings.addProperty(EnderIOReplyFields.ENERGY_MAX.name(), 64_000);
        readings.addProperty(EnderIOReplyFields.MODE.name(), "all");
        readings.add(EnderIOReplyFields.SLOTS_CAPACITOR.name(), listOf("enderio:basic_capacitor ×1"));
        readings.add(EnderIOReplyFields.SLOTS_INPUT.name(), listOf("minecraft:iron_ingot ×3"));
        readings.add(EnderIOReplyFields.SLOTS_OUTPUT.name(), listOf("enderio:conductive_alloy_ingot ×3"));
        readings.add(EnderIOReplyFields.STATES.name(), listOf("error:没有能量"));
        reply.add("readings", readings);
        return reply;
    }

    private static JsonArray listOf(String... entries) {
        JsonArray array = new JsonArray();
        for (String entry : entries) array.add(entry);
        return array;
    }

    @Test
    void 读数齐全时按登记字段逐条读出() {
        JsonObject reply = alloyReply();
        assertEquals(Optional.of("RUNNING"), ServerDeviceReply.text(reply, EnderIOReplyFields.ACTIVITY));
        assertEquals(Optional.of(0.5), ServerDeviceReply.decimal(reply, EnderIOReplyFields.PROGRESS));
        assertEquals(Optional.of(32_000L), ServerDeviceReply.integer(reply, EnderIOReplyFields.ENERGY_STORED));
        assertEquals(Optional.of(64_000L), ServerDeviceReply.integer(reply, EnderIOReplyFields.ENERGY_MAX));
        assertEquals(Optional.of("all"), ServerDeviceReply.text(reply, EnderIOReplyFields.MODE));
        assertEquals(1, ServerDeviceReply.textListOrEmpty(reply, EnderIOReplyFields.SLOTS_CAPACITOR).size());
        assertEquals(1, ServerDeviceReply.textListOrEmpty(reply, EnderIOReplyFields.SLOTS_INPUT).size());
        assertEquals(1, ServerDeviceReply.textListOrEmpty(reply, EnderIOReplyFields.SLOTS_OUTPUT).size());
        assertEquals(1, ServerDeviceReply.textListOrEmpty(reply, EnderIOReplyFields.STATES).size());
    }

    @Test
    void 状态组装把服务端读数折进机器读数_键与登记一致() {
        var state = AlloySmelterMachineType.buildState(new AlloySmelterView(true, Direction.NORTH),
                Optional.of(alloyReply()));
        assertEquals(MachineStateComposer.activity(true, true), state.activity());
        assertEquals(0.5, state.progress());
        assertTrue(state.readings().containsKey("mode"), "mode 键进读数");
        assertTrue(state.readings().containsKey("slots_capacitor"), "slots_* 键进读数");
        assertTrue(state.readings().containsKey("states"), "states 键进读数");
        assertFalse(state.note().contains("读不到"), "读数齐全时不写读不到");
    }

    @Test
    void 不是合金炉答不在_不在的回答不当读数用() {
        JsonObject notFound = DeviceReply.notFound();
        assertFalse(notFound.get("found").getAsBoolean());
        assertEquals(Optional.empty(), ServerDeviceReply.usable(notFound), "found=false 的回答不算读数");
    }

    @Test
    void 没协商到服务端读数时写明原因_不拿开界面搪塞() {
        var state = AlloySmelterMachineType.buildState(new AlloySmelterView(false, Direction.NORTH),
                Optional.empty());
        assertTrue(state.note().contains("读不到"));
        assertTrue(state.note().contains("服务器没装 MaiCraft 的 EnderIO 读数或没协商到"));
        assertFalse(state.note().contains("打开界面"), "不拿'要打开界面看'搪塞");
        assertFalse(state.readings().containsKey("mode"), "读不到就不冒充读数");
        assertEquals("IDLE", state.readings().get("activity"), "客户端 POWERED 兜底在不在干活");
    }
}
