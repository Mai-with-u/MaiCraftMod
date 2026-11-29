// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.mcp.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@link ToolDispatcher} 与 {@link GameThread.NotInWorld} 在线态门控单测：
 * 验证无参构造沿用客户端默认提示，带参构造原样透传纯服务端在线态提示且统一归为 {@code not_in_world}。
 */
class ToolDispatcherOnlineStateTest {

    @Test
    void 无参不在世界异常沿用客户端默认提示() {
        ToolDispatcher dispatcher = new ToolDispatcher(List.of(new FailingTool(() -> {
            throw new GameThread.NotInWorld();
        })));

        JsonObject reply = dispatcher.call("probe", new JsonObject());
        assertFalse(reply.get("ok").getAsBoolean());
        JsonObject error = reply.getAsJsonObject("error");
        assertEquals(ErrorCode.NOT_IN_WORLD.wireName(), error.get("code").getAsString());
        assertEquals("角色不在世界里：进入世界后再试", error.get("message").getAsString());
    }

    @Test
    void 带参不在世界异常原样透传服务端在线态提示() {
        String offlineNotice = "服务端角色当前不在线（offline）：请先通过 /control/wake 唤醒后再试";
        ToolDispatcher offlineDispatcher = new ToolDispatcher(List.of(new FailingTool(() -> {
            throw new GameThread.NotInWorld(offlineNotice);
        })));

        JsonObject offlineReply = offlineDispatcher.call("probe", new JsonObject());
        assertFalse(offlineReply.get("ok").getAsBoolean());
        JsonObject offlineError = offlineReply.getAsJsonObject("error");
        assertEquals(ErrorCode.NOT_IN_WORLD.wireName(), offlineError.get("code").getAsString());
        assertEquals(offlineNotice, offlineError.get("message").getAsString());
        assertTrue(offlineError.get("message").getAsString().contains("offline"));

        String clientOnlineNotice = "真人客户端正使用该角色在线（client_online）：当前不可操作服务端角色";
        ToolDispatcher clientOnlineDispatcher = new ToolDispatcher(List.of(new FailingTool(() -> {
            throw new GameThread.NotInWorld(clientOnlineNotice);
        })));
        JsonObject clientOnlineError = clientOnlineDispatcher.call("probe", new JsonObject()).getAsJsonObject("error");
        assertEquals(ErrorCode.NOT_IN_WORLD.wireName(), clientOnlineError.get("code").getAsString());
        assertEquals(clientOnlineNotice, clientOnlineError.get("message").getAsString());

        String handoverNotice = "服务端角色正在交接状态（handing_over）：请稍后再试";
        ToolDispatcher handoverDispatcher = new ToolDispatcher(List.of(new FailingTool(() -> {
            throw new GameThread.NotInWorld(handoverNotice);
        })));
        JsonObject handoverError = handoverDispatcher.call("probe", new JsonObject()).getAsJsonObject("error");
        assertEquals(ErrorCode.NOT_IN_WORLD.wireName(), handoverError.get("code").getAsString());
        assertEquals(handoverNotice, handoverError.get("message").getAsString());
    }

    @Test
    void 空白自定义不在世界消息自动回退客户端默认提示() {
        ToolDispatcher dispatcher = new ToolDispatcher(List.of(new FailingTool(() -> {
            throw new GameThread.NotInWorld("   ");
        })));

        JsonObject error = dispatcher.call("probe", new JsonObject()).getAsJsonObject("error");
        assertEquals(ErrorCode.NOT_IN_WORLD.wireName(), error.get("code").getAsString());
        assertEquals("角色不在世界里：进入世界后再试", error.get("message").getAsString());
    }

    /** 最小占位工具：直接触发预设异常，检验分发器对 NotInWorld 的口径。 */
    private record FailingTool(Runnable action) implements McpTool {
        @Override public String name() { return "probe"; }
        @Override public JsonObject call(JsonObject arguments) {
            action.run();
            return ToolReply.ok(new JsonObject());
        }
    }
}
