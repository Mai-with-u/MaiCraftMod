// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.ae2.advanced;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.Test;

import org.maiwithu.maicraft.compat.ServerDeviceReply;
import org.maiwithu.maicraft.compat.ServerReplyField;
import org.maiwithu.maicraft.compat.ae2.Ae2DeviceReplyFields;

/**
 * 读一份 ae2.device 服务端回答的基线：found 三种情况（答上、说没设备、没 found 键）与
 * readings 里缺键、类型不符都按现行为算读不到；请求体保持 {x,y,z(,side)} 的原样。
 */
class Ae2DeviceReplyReadsTest {

    @Test
    void 答上且有读数的回答_按键取到各类型标量() {
        JsonObject reply = replyWithReadings();
        assertEquals(Optional.of(true), Ae2DeviceReadings.readBoolean(reply, "valid_region"));
        assertEquals(Optional.of(9L), Ae2DeviceReadings.readLong(reply, "loaded_chunks"));
        assertEquals(Optional.of(0.98d), Ae2DeviceReadings.readDouble(reply, "efficiency"));
        assertEquals(Optional.of("unknown"), Ae2DeviceReadings.readString(reply, "overlay_mode"));
    }

    @Test
    void 说这格没有设备或没答上_usable不给读数() {
        JsonObject notFound = new JsonObject();
        notFound.addProperty("found", false);
        assertEquals(Optional.empty(), Ae2DeviceReadings.usable(notFound));
        assertEquals(Optional.empty(), Ae2DeviceReadings.usable(new JsonObject()));
        assertEquals(Optional.empty(), Ae2DeviceReadings.usable(null));
        assertEquals(Optional.of(replyWithReadings()), Ae2DeviceReadings.usable(replyWithReadings()));
    }

    @Test
    void 键缺失或类型不符_读不到而不是错值() {
        JsonObject reply = replyWithReadings();
        // 缺键：各类型读法都交空。
        assertEquals(Optional.empty(), Ae2DeviceReadings.readLong(reply, "missing_key"));
        // 类型不符：布尔键给成数字、数字键给成字符串，都交空，不硬转。
        assertEquals(Optional.empty(), Ae2DeviceReadings.readBoolean(reply, "loaded_chunks"));
        assertEquals(Optional.empty(), Ae2DeviceReadings.readLong(reply, "overlay_mode"));
        assertEquals(Optional.empty(), Ae2DeviceReadings.readString(reply, "loaded_chunks"));
        assertEquals(Optional.empty(), Ae2DeviceReadings.readDouble(reply, "overlay_mode"));
        // readings 子对象整个缺失时同样交空。
        JsonObject noReadings = new JsonObject();
        noReadings.addProperty("found", true);
        assertEquals(Optional.empty(), Ae2DeviceReadings.readLong(noReadings, "loaded_chunks"));
    }

    @Test
    void 请求体带朝向与否都保持原样() {
        BlockPos at = new BlockPos(3, 64, 7);
        assertEquals("{\"x\":3,\"y\":64,\"z\":7,\"side\":\"north\"}",
                Ae2DeviceReadings.requestOf(at, Direction.NORTH).toString());
        // 整格设备不带 side 键，而不是带空值。
        assertEquals("{\"x\":3,\"y\":64,\"z\":7}",
                Ae2DeviceReadings.requestOf(at, null).toString());
    }

    @Test
    void 读取时不会把null回答当读数() {
        assertFalse(Ae2DeviceReadings.readLong(null, "loaded_chunks").isPresent());
        assertTrue(Ae2DeviceReadings.readString(null, "overlay_mode").isEmpty());
    }

    @Test
    void 值类型与旧读法对同一份回答读出同样的答案() {
        JsonObject reply = replyWithReadings();
        JsonObject notFound = new JsonObject();
        notFound.addProperty("found", false);
        BlockPos at = new BlockPos(3, 64, 7);
        // 答上、说这格没设备、键缺失、类型不符四条路径，旧读法与值类型答案一致。
        assertEquals(Ae2DeviceReadings.usable(reply), ServerDeviceReply.usable(reply));
        assertEquals(Ae2DeviceReadings.usable(notFound), ServerDeviceReply.usable(notFound));
        assertEquals(Ae2DeviceReadings.readBoolean(reply, "valid_region"),
                ServerDeviceReply.flag(reply, Ae2DeviceReplyFields.VALID_REGION));
        assertEquals(Ae2DeviceReadings.readLong(reply, "loaded_chunks"),
                ServerDeviceReply.integer(reply, Ae2DeviceReplyFields.LOADED_CHUNKS));
        assertEquals(Ae2DeviceReadings.readDouble(reply, "efficiency"),
                ServerDeviceReply.decimal(reply, Ae2DeviceReplyFields.EFFICIENCY));
        assertEquals(Ae2DeviceReadings.readString(reply, "overlay_mode"),
                ServerDeviceReply.text(reply, Ae2DeviceReplyFields.OVERLAY_MODE));
        assertEquals(Ae2DeviceReadings.readLong(reply, "missing_key"),
                ServerDeviceReply.integer(reply, ServerReplyField.integer("missing_key")));
        assertEquals(Ae2DeviceReadings.readBoolean(reply, "loaded_chunks"),
                ServerDeviceReply.flag(reply, ServerReplyField.flag("loaded_chunks")));
        assertEquals(Ae2DeviceReadings.readLong(null, "loaded_chunks"),
                ServerDeviceReply.integer(null, Ae2DeviceReplyFields.LOADED_CHUNKS));
        // 请求体逐字节一致。
        assertEquals(Ae2DeviceReadings.requestOf(at, Direction.NORTH).toString(),
                ServerDeviceReply.requestOf(at, Direction.NORTH).toString());
        assertEquals(Ae2DeviceReadings.requestOf(at, null).toString(),
                ServerDeviceReply.requestOf(at, null).toString());
    }

    /** 一份答上的回答：readings 里各类型各一个键。 */
    private static JsonObject replyWithReadings() {
        JsonObject reply = new JsonObject();
        reply.addProperty("found", true);
        JsonObject readings = new JsonObject();
        readings.addProperty("valid_region", true);
        readings.addProperty("loaded_chunks", 9L);
        readings.addProperty("efficiency", 0.98d);
        readings.addProperty("overlay_mode", "unknown");
        reply.add("readings", readings);
        return reply;
    }
}
