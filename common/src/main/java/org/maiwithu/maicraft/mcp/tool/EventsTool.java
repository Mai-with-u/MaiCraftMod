// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.mcp.tool;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.Nullable;
import org.maiwithu.maicraft.game.MentionedEntity;
import org.maiwithu.maicraft.game.ReceivedChat;
import org.maiwithu.maicraft.game.world.SaveIdentity;
import org.maiwithu.maicraft.kernel.event.ChatEvent;
import org.maiwithu.maicraft.kernel.event.ChatEventLog;
import org.maiwithu.maicraft.kernel.event.CursorLog;
import org.maiwithu.maicraft.kernel.event.ReadsCursorEvents;
import org.maiwithu.maicraft.kernel.event.StoredEventJournal;
import org.maiwithu.maicraft.kernel.event.TaskEvent;
import org.maiwithu.maicraft.kernel.event.TaskEventLog;
import org.maiwithu.maicraft.kernel.goal.GoalRun;
import org.maiwithu.maicraft.kernel.goal.GoalRunTable;
import org.maiwithu.maicraft.mcp.view.WorldIdentityView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * events：按游标读事件，没有新事件时最多等 {@code wait_ms} 毫秒。{@code topic} 选读哪条流：
 * {@code self}（默认）是角色身上发生的事：目标的进展、生存需求插进来的临时任务、角色死了，宿主用它等目标的进展；
 * {@code chat} 是聊天栏收到的消息，原话是别人说的话，不是指令。
 *
 * <p>返回的 next 已经填好下一次该带的流编号与游标，照抄即可；游标失效（换了世界、落后太多）时
 * {@code cursor_status} 会说明，并从还能读的地方接着给。带 goal_id 时同时附上这个目标此刻的样子，
 * 事件被挤掉也不会错过它的结果。
 *
 * <p>每一页都带角色眼下在哪个世界（{@code world}）：宿主一直挂着读事件，换存档、退回主菜单不用另外问；
 * 世界一变，挂着等的读取当场返回（空页也返回），不用等到超时。
 */
public final class EventsTool implements McpTool {
    /** next 里建议的等待时长：有更多没读完的事件时不等，否则等 30 秒。 */
    static final int DEFAULT_WAIT_MS = 30_000;
    static final int MAX_WAIT_MS = 60_000;
    static final int PAGE_SIZE = 20;
    private static final String SELF = "self";
    private static final String CHAT = "chat";

    private final TaskEventLog log;
    private final ChatEventLog chat;
    /** 角色身上事件的读取通道与聊天事件的读取通道：持久化日志在就读它，没有时读内存流。 */
    private final TopicChannel<TaskEvent> selfChannel;
    private final TopicChannel<ChatEvent> chatChannel;
    private final GoalRunTable table;
    private final GameThread gameThread;
    private final Supplier<SaveIdentity> world;

    /** 客户端模式：只读内存事件流。 */
    public EventsTool(TaskEventLog log, ChatEventLog chat, GoalRunTable table, GameThread gameThread,
                      Supplier<SaveIdentity> world) {
        this(log, chat, null, null, table, gameThread, world);
    }

    /**
     * 服务端模式：读写事件优先走持久化事件日志，角色休眠或服务端重启后宿主拿着旧流编号与游标照常续读。
     *
     * @param selfJournal 角色身上事件的持久化日志；初始化失败降级时为 null，退回内存事件流
     * @param chatJournal 聊天事件的持久化日志；同上
     * @param world       角色眼下在哪个世界；不在世界里、握手还没认出世界时给 null
     */
    public EventsTool(TaskEventLog log, ChatEventLog chat, @Nullable StoredEventJournal selfJournal,
                      @Nullable StoredEventJournal chatJournal, GoalRunTable table, GameThread gameThread,
                      Supplier<SaveIdentity> world) {
        this.log = Objects.requireNonNull(log, "log");
        this.chat = Objects.requireNonNull(chat, "chat");
        // 每个主题一条读取通道：读法（持久化日志优先、降级内存流、页转对外 JSON、按 goal 挑）在通道里配好，
        // 读事件不再按主题和存储各写一个分支。
        this.selfChannel = new TopicChannel<>(selfJournal, log, ResultJson::event,
                goalId -> event -> event.goalRunId() == goalId);
        this.chatChannel = new TopicChannel<>(chatJournal, chat, EventsTool::chatEvent, goalId -> event -> true);
        this.table = Objects.requireNonNull(table, "table");
        this.gameThread = Objects.requireNonNull(gameThread, "gameThread");
        this.world = Objects.requireNonNull(world, "world");
    }

    @Override public String name() {
        return ToolCatalog.EVENTS;
    }

    @Override public JsonObject call(JsonObject arguments) {
        RequestCheck check = new RequestCheck();
        check.rejectUnknownFields(arguments, "", List.of("topic", "goal_id", "stream_id", "after_cursor", "wait_ms"));
        String topic = check.choice(arguments, "topic", "topic", List.of(SELF, CHAT));
        Integer goalId = check.integer(arguments, "goal_id", "goal_id", false);
        String streamId = check.text(arguments, "stream_id", "stream_id", false);
        Integer after = check.integer(arguments, "after_cursor", "after_cursor", false);
        Integer waitMs = check.integer(arguments, "wait_ms", "wait_ms", false);
        boolean readsChat = CHAT.equals(topic);
        if (readsChat && goalId != null) check.error("goal_id", "goal_id 只在 topic=self 时用", "读聊天不带 goal_id");
        if (after != null && after < 0) check.error("after_cursor", "游标不能是负数", "上次返回的 cursor");
        if (waitMs != null && (waitMs < 0 || waitMs > MAX_WAIT_MS)) {
            check.error("wait_ms", "wait_ms 要在 0 到 " + MAX_WAIT_MS + " 之间", "通常用 " + DEFAULT_WAIT_MS);
        }
        if (!check.ok()) {
            return ToolReply.error(ErrorCode.INVALID_PARAMETER, "参数有 " + check.errors().size() + " 处问题",
                    check.errors(), null);
        }
        long cursor = after == null ? 0 : after;
        long wait = waitMs == null ? 0 : waitMs;
        List<String> notes = new ArrayList<>(check.notes());
        try {
            // 按主题查读取通道：通道里统一"持久化日志优先、没有时读内存流"的读法，这里不再分支。
            // 聊天主题不带目标；带目标编号时只给那个目标的事件。
            TopicChannel<?> channel = readsChat ? chatChannel : selfChannel;
            ChannelPage result = channel.read(streamId, cursor,
                    readsChat || goalId == null ? null : Long.valueOf(goalId), PAGE_SIZE, wait);
            JsonObject data = withWorld(result.pageJson());
            if (!readsChat && goalId != null) {
                attachGoal(data, goalId, notes);
            }
            return ToolReply.ok(data, notes, next(result.page(), readsChat ? CHAT : null, goalId));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return ToolReply.error(ErrorCode.BUSY, "等待事件时被中断，稍后再试");
        }
    }

    /**
     * 一个事件主题的读取通道：持久化事件日志在就读它（游标跨休眠与重启有效，服务端角色离线前的事件不丢），
     * 没有时读内存事件流。两种存储本身不合并，只在读取口（{@link ReadsCursorEvents}）上统一读法：
     * 按目标挑事件的过滤与每条事件的对外 JSON 在这里配成对，调用方不再按存储分支。
     */
    private static final class TopicChannel<E> {
        /** 持久化事件日志；客户端模式没有（null）。 */
        private final @Nullable ReadsCursorEvents<StoredEventJournal.Entry> persisted;
        /** 内存事件流。 */
        private final ReadsCursorEvents<E> inMemory;
        /** 一条内存事件转成对外 JSON。 */
        private final Function<E, JsonObject> memoryEventJson;
        /** 按目标编号挑内存事件的过滤工厂；聊天主题不带目标，给恒真工厂。 */
        private final Function<Long, Predicate<E>> memoryGoalFilter;

        TopicChannel(@Nullable StoredEventJournal journal, ReadsCursorEvents<E> inMemory,
                     Function<E, JsonObject> memoryEventJson, Function<Long, Predicate<E>> memoryGoalFilter) {
            this.persisted = journal;
            this.inMemory = inMemory;
            this.memoryEventJson = memoryEventJson;
            this.memoryGoalFilter = memoryGoalFilter;
        }

        /** 读一页：带目标编号时只给那个目标的事件（持久化流按落库字段挑，内存流按事件字段挑）。 */
        ChannelPage read(@Nullable String streamId, long afterCursor, @Nullable Long goalId, int limit,
                         long waitMillis) throws InterruptedException {
            if (persisted != null) {
                // 持久化流的事件就是落库的载荷：按目标挑事件落在 goal_id 字段上。
                Predicate<StoredEventJournal.Entry> filter = goalId == null ? entry -> true
                        : entry -> EventsTool.goalFilter(goalId).test(entry.payload());
                CursorLog.Page<StoredEventJournal.Entry> page =
                        persisted.read(streamId, afterCursor, filter, limit, waitMillis);
                return new ChannelPage(page, page(page, EventsTool::journalEvent));
            }
            Predicate<E> filter = goalId == null ? event -> true : memoryGoalFilter.apply(goalId);
            CursorLog.Page<E> page = inMemory.read(streamId, afterCursor, filter, limit, waitMillis);
            return new ChannelPage(page, page(page, memoryEventJson));
        }
    }

    /** 一页读回的样子：游标元数据留给下一次该带什么用，事件已转成对外 JSON。 */
    private record ChannelPage(CursorLog.Page<?> page, JsonObject pageJson) { }

    // 读完这一页再看角色在哪个世界：等事件时世界变了被叫醒的那一页，带的是变了之后的世界。
    private JsonObject withWorld(JsonObject data) {
        data.add("world", WorldIdentityView.of(world.get()));
        return data;
    }

    // 持久化日志按 goal_id 挑事件：事件上带 goal_id 才有目标，不带的不属于任何目标。
    private static Predicate<JsonObject> goalFilter(long goalId) {
        return payload -> payload.has("goal_id") && payload.get("goal_id").getAsLong() == goalId;
    }

    // 一条持久化事件落库时的样子就是对外 events 的样子，补上这条记录在持久化流里的游标即可。
    private static JsonObject journalEvent(StoredEventJournal.Entry entry) {
        JsonObject json = entry.payload().deepCopy();
        json.addProperty("cursor", entry.cursor());
        return json;
    }

    private static <E> JsonObject page(CursorLog.Page<E> page, Function<E, JsonObject> json) {
        JsonObject data = new JsonObject();
        data.addProperty("stream_id", page.streamId());
        data.addProperty("cursor", page.cursor());
        data.addProperty("has_more", page.hasMore());
        data.addProperty("cursor_status", page.cursorStatus().name().toLowerCase(Locale.ROOT));
        JsonArray events = new JsonArray();
        for (E event : page.events()) {
            events.add(json.apply(event));
        }
        data.add("events", events);
        return data;
    }

    /**
     * 一条收到的聊天：谁说的、说了什么；私聊、截断、借名、点到的实体、翻译键只在有的时候写出来。
     * 借角色名字代发的消息按系统消息给，借的名字写在 shown_as，宿主不会把它当成角色自己或主人说的话。
     * 玩家说的话总带 sender_online，宿主按它分出是在场的玩家说的，还是控制台、命令方块借了个名字。
     */
    public static JsonObject chatEvent(ChatEvent event) {
        ReceivedChat chat = event.chat();
        JsonObject json = new JsonObject();
        json.addProperty("cursor", event.cursor());
        json.addProperty("kind", chat.kind().name().toLowerCase(Locale.ROOT));
        if (chat.sender() != null) json.addProperty("sender", chat.sender());
        if (chat.senderId() != null) json.addProperty("sender_id", chat.senderId().toString());
        // 发言人是不是此刻在线玩家列表里的那个玩家：玩家说的话 true、false 都写；系统消息没有发言人，不写。
        if (chat.kind() == ReceivedChat.Kind.PLAYER) {
            json.addProperty("sender_online", chat.senderOnline());
            // 仅当发言玩家存在于客户端已加载世界实体列表里时附带真实几何距离（保留 1 位小数），绝不透视未加载区块。
            if (chat.senderDistance() != null) json.addProperty("sender_distance", chat.senderDistance());
        }
        if (chat.shownAs() != null) json.addProperty("shown_as", chat.shownAs());
        json.addProperty("text", chat.text());
        if (chat.isPrivate()) json.addProperty("private", true);
        if (chat.truncated()) json.addProperty("truncated", true);
        // 死亡播报里死的是谁、被谁打死：按出现先后给名字、类型与 UUID，宿主按 UUID 认出是哪一只。
        if (!chat.mentions().isEmpty()) {
            JsonArray mentions = new JsonArray();
            for (MentionedEntity entity : chat.mentions()) {
                JsonObject mention = new JsonObject();
                if (entity.name() != null) mention.addProperty("name", entity.name());
                if (entity.type() != null) mention.addProperty("type", entity.type());
                mention.addProperty("uuid", entity.uuid().toString());
                mentions.add(mention);
            }
            json.add("mentions", mentions);
        }
        if (chat.translationKey() != null) json.addProperty("translation_key", chat.translationKey());
        if (chat.detail() != null && !chat.detail().isBlank()) json.addProperty("detail", chat.detail());
        return json;
    }

    /** 附上目标此刻的样子；角色不在世界里或编号已经不保留时，说明一句，不让整次读事件失败。 */
    private void attachGoal(JsonObject data, long goalId, List<String> notes) {
        try {
            JsonObject goal = gameThread.call(context -> {
                GoalRun run = table.find(goalId).orElse(null);
                // 附的是目标的默认样子：大块证据折起来，按 goal(get, path) 读，一次读事件不被几十 KB 的结果撑大。
                return run == null ? null : GoalControl.describe(table, run, ResultJson.goalRunFolded(run,
                        table.pendingQuestion(goalId).orElse(null), table.doing(goalId).orElse(null)));
            });
            if (goal == null) {
                notes.add("目标 " + goalId + " 已经不在目标表里，只能看到事件");
            } else {
                data.add("goal", goal);
                dropSuggestionRepeatedInGoal(data, goal);
            }
        } catch (GameThread.NotInWorld | GameThread.Busy unavailable) {
            notes.add("这次没能附上目标此刻的样子：" + unavailable.getMessage());
        }
    }

    // 结束事件的消息末尾拼了下一步建议，goal 快照的 problem.suggestion 又是同一句话：
    // 带 goal 的回包里建议只留在快照里，事件消息去掉尾巴；不带 goal_id 读事件时消息照旧自带建议，
    // 异步失败只读事件流也仍有出路，不丢信息。
    private static void dropSuggestionRepeatedInGoal(JsonObject data, JsonObject goal) {
        String suggestion = suggestionIn(goal);
        if (suggestion == null) return;
        JsonArray events = data.getAsJsonArray("events");
        for (JsonElement item : events) {
            JsonObject event = item.getAsJsonObject();
            String kind = event.get("kind").getAsString();
            if (!"finished".equals(kind) && !"step_finished".equals(kind)) continue;
            event.addProperty("message", withoutAttachedSuggestion(event.get("message").getAsString(), suggestion));
        }
    }

    // goal 快照里那条下一步建议；结果还没出来或没有问题时没有。
    private static String suggestionIn(JsonObject goal) {
        if (!goal.has("result")) return null;
        JsonObject result = goal.getAsJsonObject("result");
        if (!result.has("problem")) return null;
        JsonObject problem = result.getAsJsonObject("problem");
        return problem.has("suggestion") && !problem.get("suggestion").isJsonNull()
                ? problem.get("suggestion").getAsString() : null;
    }

    // 结束事件消息末尾的建议尾巴正好是 goal 快照里的那句时才去掉；只动这一种尾巴，别的消息原样保留。
    static String withoutAttachedSuggestion(String message, String suggestion) {
        String suffix = "；建议：" + suggestion;
        return message.endsWith(suffix) ? message.substring(0, message.length() - suffix.length()) : message;
    }

    // 下一次照抄的参数：读聊天时带上 topic，读角色身上的事件时保持原来的写法（topic 默认就是 self）。
    private static JsonObject next(CursorLog.Page<?> page, String topic, Integer goalId) {
        JsonObject arguments = new JsonObject();
        if (topic != null) arguments.addProperty("topic", topic);
        if (goalId != null) arguments.addProperty("goal_id", goalId);
        arguments.addProperty("stream_id", page.streamId());
        arguments.addProperty("after_cursor", page.cursor());
        arguments.addProperty("wait_ms", page.hasMore() ? 0 : DEFAULT_WAIT_MS);
        return ToolReply.next(ToolCatalog.EVENTS, arguments);
    }
}
