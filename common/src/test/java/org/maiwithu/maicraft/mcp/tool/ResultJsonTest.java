// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.mcp.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.kernel.event.CloseReasonFacts;
import org.maiwithu.maicraft.kernel.event.RuntimeMode;
import org.maiwithu.maicraft.kernel.event.SessionHandoverFacts;
import org.maiwithu.maicraft.kernel.event.SessionStartedFacts;
import org.maiwithu.maicraft.kernel.event.TaskEvent;
import org.maiwithu.maicraft.kernel.event.TaskEventLog;
import org.maiwithu.maicraft.kernel.event.WorldMemoryChangedFacts;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.CloseReason;

import java.util.List;

/** 结果交给 LLM 的样子：动了预留的那条变化写 from_reserved，没动的不写。 */
class ResultJsonTest {

    @Test
    void 动了预留的变化写上几件是预留的() {
        TaskResult result = TaskResult.builder(TaskResult.Status.DONE, "盖好了")
                .change(new Change(Change.Kind.BLOCK_PLACED, "minecraft:oak_planks", 30, null, 25))
                .change(Change.of(Change.Kind.ITEM_CONSUMED, "minecraft:torch", 2))
                .build();

        JsonObject json = ResultJson.result(result);

        JsonObject placed = json.getAsJsonArray("changes").get(0).getAsJsonObject();
        assertEquals(25, placed.get("from_reserved").getAsInt());
        assertFalse(json.getAsJsonArray("changes").get(1).getAsJsonObject().has("from_reserved"));
    }

    @Test
    void 收场原因直接铺在结束事件上() {
        // 没有字段名的事实各字段直接铺在事件上：close_reason 用小写下划线与枚举小写，宿主按字段认。
        TaskEvent event = new TaskEvent(7, TaskEvent.Kind.FINISHED, 3, "被新目标替换",
                TaskResult.Status.CANCELLED, null, List.of(), new CloseReasonFacts(CloseReason.REPLACED), "maicraft:test");

        JsonObject json = ResultJson.event(event);

        assertEquals("replaced", json.get("close_reason").getAsString());
        assertEquals("cancelled", json.get("status").getAsString());
    }

    @Test
    void 会话上线交接与世界记忆变化事件带完整归档锚点字段() {
        String worldId = "ab".repeat(32);
        String playerUuid = "0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0";

        JsonObject started = ResultJson.event(new TaskEvent(1, TaskEvent.Kind.SESSION_STARTED, TaskEventLog.NO_GOAL,
                "服务端角色上线", null, null, List.of(),
                new SessionStartedFacts(worldId, "minecraft:overworld", RuntimeMode.SERVER_BOT,
                        playerUuid, "agent_wake", "开始日常整理")));
        assertEquals("session_started", started.get("kind").getAsString());
        JsonObject startedFacts = started.getAsJsonObject("session_started");
        assertEquals(worldId, startedFacts.get("world_id").getAsString());
        assertEquals("minecraft:overworld", startedFacts.get("dimension").getAsString());
        assertEquals("server_bot", startedFacts.get("runtime_mode").getAsString());
        assertEquals(playerUuid, startedFacts.get("player_uuid").getAsString());
        assertEquals("开始日常整理", startedFacts.get("summary").getAsString());

        JsonObject handover = ResultJson.event(new TaskEvent(2, TaskEvent.Kind.SESSION_HANDOVER, TaskEventLog.NO_GOAL,
                "真人客户端登录接管", null, null, List.of(),
                new SessionHandoverFacts(worldId, "minecraft:overworld", RuntimeMode.SERVER_BOT,
                        playerUuid, "client_login", "已完成仓库补货并保存存档",
                        List.of("补充火把"), List.of("主仓库"), List.of("温室"), 5)));
        assertEquals("session_handover", handover.get("kind").getAsString());
        JsonObject handoverFacts = handover.getAsJsonObject("session_handover");
        assertEquals(worldId, handoverFacts.get("world_id").getAsString());
        assertEquals("server_bot", handoverFacts.get("runtime_mode").getAsString());
        assertEquals(playerUuid, handoverFacts.get("player_uuid").getAsString());
        assertEquals(5, handoverFacts.get("recent_chat_count").getAsInt());

        JsonObject memoryChanged = ResultJson.event(new TaskEvent(3, TaskEvent.Kind.WORLD_MEMORY_CHANGED,
                TaskEventLog.NO_GOAL, "新增地标 温室", null, null, List.of(),
                new WorldMemoryChangedFacts(worldId, "minecraft:overworld", RuntimeMode.CLIENT,
                        playerUuid, "building", "温室", "温室建设完成并建档")));
        assertEquals("world_memory_changed", memoryChanged.get("kind").getAsString());
        JsonObject memoryFacts = memoryChanged.getAsJsonObject("world_memory_changed");
        assertEquals("client", memoryFacts.get("runtime_mode").getAsString());
        assertEquals("温室", memoryFacts.get("target_name").getAsString());
    }
}
