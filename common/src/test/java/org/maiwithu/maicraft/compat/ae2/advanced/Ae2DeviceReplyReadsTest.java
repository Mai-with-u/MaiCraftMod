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
 * readings 里缺键、类型不符都算读不到；请求体保持 {x,y,z(,side)} 的原样。
 */
class Ae2DeviceReplyReadsTest {

    @Test
    void 答上且有读数的回答_按键取到各类型标量() {
        JsonObject reply = replyWithReadings();
        assertEquals(Optional.of(true), ServerDeviceReply.flag(reply, Ae2DeviceReplyFields.VALID_REGION));
        assertEquals(Optional.of(9L), ServerDeviceReply.integer(reply, Ae2DeviceReplyFields.LOADED_CHUNKS));
        assertEquals(Optional.of(0.98d), ServerDeviceReply.decimal(reply, Ae2DeviceReplyFields.EFFICIENCY));
        assertEquals(Optional.of("unknown"), ServerDeviceReply.text(reply, Ae2DeviceReplyFields.OVERLAY_MODE));
    }

    @Test
    void 说这格没有设备或没答上_usable不给读数() {
        JsonObject notFound = new JsonObject();
        notFound.addProperty("found", false);
        assertEquals(Optional.empty(), ServerDeviceReply.usable(notFound));
        assertEquals(Optional.empty(), ServerDeviceReply.usable(new JsonObject()));
        assertEquals(Optional.empty(), ServerDeviceReply.usable(null));
        assertEquals(Optional.of(replyWithReadings()), ServerDeviceReply.usable(replyWithReadings()));
    }

    @Test
    void 键缺失或类型不符_读不到而不是错值() {
        JsonObject reply = replyWithReadings();
        // 缺键：各类型读法都交空。
        assertEquals(Optional.empty(),
                ServerDeviceReply.integer(reply, ServerReplyField.integer("missing_key")));
        // 类型不符：布尔键给成数字、数字键给成字符串，都交空，不硬转。
        assertEquals(Optional.empty(),
                ServerDeviceReply.flag(reply, ServerReplyField.flag("loaded_chunks")));
        assertEquals(Optional.empty(),
                ServerDeviceReply.integer(reply, ServerReplyField.integer("overlay_mode")));
        assertEquals(Optional.empty(),
                ServerDeviceReply.text(reply, ServerReplyField.text("loaded_chunks")));
        assertEquals(Optional.empty(),
                ServerDeviceReply.decimal(reply, ServerReplyField.decimal("overlay_mode")));
        // readings 子对象整个缺失时同样交空。
        JsonObject noReadings = new JsonObject();
        noReadings.addProperty("found", true);
        assertEquals(Optional.empty(),
                ServerDeviceReply.integer(noReadings, Ae2DeviceReplyFields.LOADED_CHUNKS));
    }

    @Test
    void 请求体带朝向与否都保持原样() {
        BlockPos at = new BlockPos(3, 64, 7);
        assertEquals("{\"x\":3,\"y\":64,\"z\":7,\"side\":\"north\"}",
                ServerDeviceReply.requestOf(at, Direction.NORTH).toString());
        // 整格设备不带 side 键，而不是带空值。
        assertEquals("{\"x\":3,\"y\":64,\"z\":7}",
                ServerDeviceReply.requestOf(at, null).toString());
    }

    @Test
    void 读取时不会把null回答当读数() {
        assertFalse(ServerDeviceReply.integer(null, Ae2DeviceReplyFields.LOADED_CHUNKS).isPresent());
        assertTrue(ServerDeviceReply.text(null, Ae2DeviceReplyFields.OVERLAY_MODE).isEmpty());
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
