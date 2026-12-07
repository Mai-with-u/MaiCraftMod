// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.mcp.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Function;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.maiwithu.maicraft.behavior.inventory.drops.ItemsTossed;
import org.maiwithu.maicraft.game.ReceivedChat;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.ability.AbilityRegistry;
import org.maiwithu.maicraft.kernel.event.ChatEvent;
import org.maiwithu.maicraft.kernel.event.ChatEventLog;
import org.maiwithu.maicraft.kernel.event.EventPublishingGoalRunStore;
import org.maiwithu.maicraft.kernel.event.StoredEventJournal;
import org.maiwithu.maicraft.kernel.event.TaskEvent;
import org.maiwithu.maicraft.kernel.event.TaskEventLog;
import org.maiwithu.maicraft.kernel.goal.Goal;
import org.maiwithu.maicraft.kernel.goal.GoalRun;
import org.maiwithu.maicraft.kernel.goal.GoalRunTable;
import org.maiwithu.maicraft.kernel.goal.InMemoryGoalRunStore;
import org.maiwithu.maicraft.kernel.goal.PlayerControlHandover;
import org.maiwithu.maicraft.kernel.goal.StepDecision;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.interrupt.ControlLoop;
import org.maiwithu.maicraft.kernel.param.ParamValues;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.kernel.task.TaskFactories;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * events 工具回包序列化测试：确认 items_tossed 结构化事实沿 events(topic="self") 原样返回，
 * 以及服务端模式读写事件走持久化日志时跨重启按游标续读、无效游标按文档重新对齐。
 */
class EventsToolTest {

    private static final String PLAYER_A_UUID = "00000000-0000-0000-0000-00000000000a";
    private static final String WORLD_KEY = "a".repeat(64);

    @TempDir
    Path tempDir;

    private static EventsTool newTool(TaskEventLog log) {
        AbilityRegistry registry = new AbilityRegistry(new TaskFactories());
        GoalRunTable table = new GoalRunTable(registry,
                new EventPublishingGoalRunStore(new InMemoryGoalRunStore(), log),
                (name, position) -> { }, new ControlLoop(List.of()), new PlayerControlHandover() {
                    @Override public boolean automationOwnsControls() { return true; }
                    @Override public void requestControl() { }
                });
        GameThread gameThread = new GameThread() {
            @Override public <T> T call(Function<TickContext, T> action) {
                return action.apply(null);
            }
        };
        return new EventsTool(log, new ChatEventLog(), table, gameThread, () -> null);
    }

    @Test
    void 自流事件返回items_tossed结构化事实且字段名完整() {
        TaskEventLog log = new TaskEventLog();
        WorldPosition spot = new WorldPosition(18, 65, -14, "minecraft:overworld");
        ItemsTossed facts = new ItemsTossed("玩家甲", PLAYER_A_UUID, spot,
                List.of(new ItemsTossed.Item("minecraft:diamond", 4)));
        log.appendForGoal(TaskEvent.Kind.ITEMS_TOSSED, 77L, "maicraft:body_language",
                "朝 玩家甲 扔出了 4 个 minecraft:diamond", facts);

        JsonObject args = new JsonObject();
        args.addProperty("topic", "self");
        JsonObject reply = newTool(log).call(args);

        assertTrue(reply.get("ok").getAsBoolean());
        JsonArray events = reply.getAsJsonObject("data").getAsJsonArray("events");
        assertEquals(1, events.size());

        JsonObject event = events.get(0).getAsJsonObject();
        assertEquals("items_tossed", event.get("kind").getAsString());
        assertEquals(77L, event.get("goal_id").getAsLong());
        assertEquals("maicraft:body_language", event.get("ability").getAsString());
        assertEquals("朝 玩家甲 扔出了 4 个 minecraft:diamond", event.get("message").getAsString());

        JsonObject tossed = event.getAsJsonObject("items_tossed");
        assertEquals("玩家甲", tossed.get("to").getAsString());
        assertEquals(PLAYER_A_UUID, tossed.get("to_uuid").getAsString());
        JsonObject at = tossed.getAsJsonObject("at");
        assertEquals(18, at.get("x").getAsInt());
        assertEquals(65, at.get("y").getAsInt());
        assertEquals(-14, at.get("z").getAsInt());
        assertEquals("minecraft:overworld", at.get("dimension").getAsString());

        JsonArray items = tossed.getAsJsonArray("items");
        assertEquals(1, items.size());
        assertEquals("minecraft:diamond", items.get(0).getAsJsonObject().get("id").getAsString());
        assertEquals(4, items.get(0).getAsJsonObject().get("count").getAsInt());
    }

    @Test
    void 坐标为空时items_tossed省略at并保留其余字段() {
        TaskEventLog log = new TaskEventLog();
        ItemsTossed facts = new ItemsTossed("玩家甲", PLAYER_A_UUID, null,
                List.of(new ItemsTossed.Item("minecraft:bread", 2)));
        log.publish(TaskEvent.Kind.ITEMS_TOSSED, "朝 玩家甲 扔出了 2 个 minecraft:bread", facts);

        JsonObject reply = newTool(log).call(new JsonObject());

        assertTrue(reply.get("ok").getAsBoolean());
        JsonObject event = reply.getAsJsonObject("data").getAsJsonArray("events").get(0).getAsJsonObject();
        assertFalse(event.has("goal_id"));
        JsonObject tossed = event.getAsJsonObject("items_tossed");
        assertFalse(tossed.has("at"));
        assertEquals("玩家甲", tossed.get("to").getAsString());
        assertEquals(PLAYER_A_UUID, tossed.get("to_uuid").getAsString());
        assertEquals("minecraft:bread", tossed.getAsJsonArray("items").get(0).getAsJsonObject().get("id").getAsString());
        assertEquals(2, tossed.getAsJsonArray("items").get(0).getAsJsonObject().get("count").getAsInt());
    }

    @Test
    void 聊天事件仅在detail非空时序列化detail字段() {
        ReceivedChat withDetail = ReceivedChat.fromServer("Alex 获得了进度 [石头时代]", false)
                .orElseThrow()
                .with(List.of(), "chat.type.advancement.task", "用你的新镐挖掘圆石");
        JsonObject withDetailJson = EventsTool.chatEvent(new ChatEvent(1L, withDetail));
        assertEquals("用你的新镐挖掘圆石", withDetailJson.get("detail").getAsString());
        assertEquals("chat.type.advancement.task", withDetailJson.get("translation_key").getAsString());

        ReceivedChat withoutDetail = ReceivedChat.fromServer("服务器将在 5 分钟后保存", false).orElseThrow();
        JsonObject withoutDetailJson = EventsTool.chatEvent(new ChatEvent(2L, withoutDetail));
        assertFalse(withoutDetailJson.has("detail"));
    }

    @Test
    void 同一次回包里失败建议只出现一次() throws InterruptedException {
        // 结束事件的消息末尾拼着下一步建议，带 goal_id 附上的 goal 快照 problem.suggestion 又是同一句：
        // 带 goal 的回包里事件消息去掉尾巴，建议只在 problem.suggestion 出现一次；
        // 不带 goal_id 读事件时消息照旧自带建议，异步失败只读事件流也仍有出路。
        TaskEventLog log = new TaskEventLog();
        AbilityRegistry registry = new AbilityRegistry(new TaskFactories());
        ToolTestAbility remember = ToolTestAbility.remember();
        registry.register(remember);
        remember.decision = new StepDecision.Finish(TaskResult.failed("没有能靠近目标的站位",
                Problem.of(Problem.Kind.UNREACHABLE, "没有能靠近目标的站位", null)));
        EventPublishingGoalRunStore store = new EventPublishingGoalRunStore(new InMemoryGoalRunStore(), log);
        GoalRunTable table = new GoalRunTable(registry, store,
                (name, position) -> { }, new ControlLoop(List.of()), new PlayerControlHandover() {
                    @Override public boolean automationOwnsControls() { return true; }
                    @Override public void requestControl() { }
                });
        EventsTool tool = new EventsTool(log, new ChatEventLog(), table, new GameThread() {
            @Override public <T> T call(Function<TickContext, T> action) {
                return action.apply(null);
            }
        }, () -> null);
        // 只改记忆的目标当场跑完收场：目标运行留在表里，events 带 goal_id 才附得上它此刻的样子。
        GoalRun run = table.runAside(Goal.of("maicraft:remember", null, ParamValues.EMPTY),
                new TickContext() {
                    @Override public PlayerContext player() { return null; }
                    @Override public long gameTick() { return 0; }
                });

        JsonObject withGoalArguments = new JsonObject();
        withGoalArguments.addProperty("goal_id", run.id());
        JsonObject withGoal = tool.call(withGoalArguments);
        assertTrue(withGoal.get("ok").getAsBoolean());
        JsonObject data = withGoal.getAsJsonObject("data");
        String message = data.getAsJsonArray("events").get(1).getAsJsonObject().get("message").getAsString();
        assertEquals("没有能靠近目标的站位", message, "事件消息不再带建议尾巴");
        String suggestion = data.getAsJsonObject("goal").getAsJsonObject("result")
                .getAsJsonObject("problem").get("suggestion").getAsString();
        assertEquals(1, countOf(withGoal.toString(), suggestion), "建议只在快照里出现一次");

        JsonObject withoutGoal = tool.call(new JsonObject());
        String plainMessage = withoutGoal.getAsJsonObject("data").getAsJsonArray("events")
                .get(1).getAsJsonObject().get("message").getAsString();
        assertTrue(plainMessage.endsWith("；建议：" + suggestion), "不带 goal_id 读事件时消息照旧自带建议");
    }

    /** 一段文字在整份回包里出现的次数。 */
    private static int countOf(String text, String piece) {
        int count = 0;
        for (int at = text.indexOf(piece); at >= 0; at = text.indexOf(piece, at + 1)) {
            count++;
        }
        return count;
    }

    /** 服务端模式的事件工具：读写事件走给定的持久化日志，内存事件流照旧作为内部快路径。 */
    private static EventsTool newServerTool(TaskEventLog log, ChatEventLog chat,
                                            StoredEventJournal selfJournal, StoredEventJournal chatJournal) {
        AbilityRegistry registry = new AbilityRegistry(new TaskFactories());
        GoalRunTable table = new GoalRunTable(registry,
                new EventPublishingGoalRunStore(new InMemoryGoalRunStore(), log),
                (name, position) -> { }, new ControlLoop(List.of()), new PlayerControlHandover() {
                    @Override public boolean automationOwnsControls() { return true; }
                    @Override public void requestControl() { }
                });
        GameThread gameThread = new GameThread() {
            @Override public <T> T call(Function<TickContext, T> action) {
                return action.apply(null);
            }
        };
        return new EventsTool(log, chat, selfJournal, chatJournal, table, gameThread, () -> null);
    }

    /** 往持久化日志写一条最小的事件载荷。 */
    private static void appendTaskEvent(StoredEventJournal journal, String kind, String message) {
        JsonObject payload = new JsonObject();
        payload.addProperty("kind", kind);
        payload.addProperty("message", message);
        journal.append(payload);
    }

    @Test
    void 服务端模式跨重启按游标续读持久化事件流() {
        DocumentStore store = new DocumentStore(tempDir.resolve(DocumentStore.FILE_NAME));
        TaskEventLog log = new TaskEventLog();
        ChatEventLog chat = new ChatEventLog();
        StoredEventJournal selfJournal = new StoredEventJournal(store, WORLD_KEY, "self");
        appendTaskEvent(selfJournal, "session_started", "服务端角色上线");
        appendTaskEvent(selfJournal, "finished", "整理完仓库");

        EventsTool beforeRestart = newServerTool(log, chat, selfJournal,
                new StoredEventJournal(store, WORLD_KEY, "chat"));
        JsonObject firstPage = beforeRestart.call(new JsonObject()).getAsJsonObject("data");
        assertEquals(2, firstPage.getAsJsonArray("events").size());
        String streamId = firstPage.get("stream_id").getAsString();
        long cursor = firstPage.get("cursor").getAsLong();

        // 角色带着最后一条事件下线：停机前的最后一批事件已经落盘，重开同一个存档库模拟重启。
        appendTaskEvent(selfJournal, "session_handover", "服务端角色下线");
        StoredEventJournal reopened = new StoredEventJournal(store, WORLD_KEY, "self");
        EventsTool afterRestart = newServerTool(log, chat, reopened,
                new StoredEventJournal(store, WORLD_KEY, "chat"));

        JsonObject arguments = new JsonObject();
        arguments.addProperty("stream_id", streamId);
        arguments.addProperty("after_cursor", cursor);
        JsonObject resumed = afterRestart.call(arguments).getAsJsonObject("data");

        assertEquals("valid", resumed.get("cursor_status").getAsString(), "重启前拿到的流编号与游标照常可用");
        assertEquals(streamId, resumed.get("stream_id").getAsString(), "同一世界的持久化流编号跨重启不变");
        JsonArray events = resumed.getAsJsonArray("events");
        assertEquals(1, events.size());
        assertEquals("session_handover", events.get(0).getAsJsonObject().get("kind").getAsString());
        assertEquals(cursor + 1, events.get(0).getAsJsonObject().get("cursor").getAsLong(),
                "回包游标用持久化流自己的序号");
    }

    @Test
    void 服务端模式聊天事件走持久化流且游标不落内存流编号() {
        DocumentStore store = new DocumentStore(tempDir.resolve(DocumentStore.FILE_NAME));
        StoredEventJournal chatJournal = new StoredEventJournal(store, WORLD_KEY, "chat");
        // 落库的聊天载荷不带游标（游标以持久化流为准），读回时补上。
        JsonObject payload = new JsonObject();
        payload.addProperty("kind", "system");
        payload.addProperty("text", "服务器保存完毕");
        chatJournal.append(payload);

        EventsTool tool = newServerTool(new TaskEventLog(), new ChatEventLog(),
                new StoredEventJournal(store, WORLD_KEY, "self"), chatJournal);
        JsonObject arguments = new JsonObject();
        arguments.addProperty("topic", "chat");
        JsonObject data = tool.call(arguments).getAsJsonObject("data");

        JsonArray events = data.getAsJsonArray("events");
        assertEquals(1, events.size());
        JsonObject event = events.get(0).getAsJsonObject();
        assertEquals("服务器保存完毕", event.get("text").getAsString());
        assertEquals(1L, event.get("cursor").getAsLong());
    }

    @Test
    void 服务端模式无效游标按文档重新对齐() {
        DocumentStore store = new DocumentStore(tempDir.resolve(DocumentStore.FILE_NAME));
        StoredEventJournal selfJournal = new StoredEventJournal(store, WORLD_KEY, "self");
        appendTaskEvent(selfJournal, "started", "整理仓库");
        EventsTool tool = newServerTool(new TaskEventLog(), new ChatEventLog(),
                selfJournal, new StoredEventJournal(store, WORLD_KEY, "chat"));

        JsonObject arguments = new JsonObject();
        arguments.addProperty("stream_id", selfJournal.streamId());
        arguments.addProperty("after_cursor", 99);
        JsonObject data = tool.call(arguments).getAsJsonObject("data");

        // 游标比最新还大说明拿着另一轮的进度：按 stream_changed 从这一轮开头重读，不丢事件。
        assertEquals("stream_changed", data.get("cursor_status").getAsString());
        assertEquals(1, data.getAsJsonArray("events").size());
        assertEquals(1L, data.get("cursor").getAsLong());
    }
}
