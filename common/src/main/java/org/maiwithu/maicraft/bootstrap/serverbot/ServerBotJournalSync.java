// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap.serverbot;

import java.util.Objects;
import java.util.OptionalLong;

import com.google.gson.JsonObject;
import org.jetbrains.annotations.Nullable;
import org.maiwithu.maicraft.kernel.event.ChatEvent;
import org.maiwithu.maicraft.kernel.event.ChatEventLog;
import org.maiwithu.maicraft.kernel.event.CursorLog;
import org.maiwithu.maicraft.kernel.event.StoredEventJournal;
import org.maiwithu.maicraft.kernel.event.TaskEvent;
import org.maiwithu.maicraft.kernel.event.TaskEventLog;
import org.maiwithu.maicraft.mcp.tool.EventsTool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 服务端事件日志增量镜像器：按游标将内存 {@link TaskEventLog} 与 {@link ChatEventLog} 的新增条目
 * 增量写入存档 {@link StoredEventJournal}（任务事件与聊天事件分主题独立落盘），
 * 并自动跳过已由 {@link ServerBotHost} 直接落盘的 {@code SESSION_STARTED}/{@code SESSION_HANDOVER}
 * 与 {@code PLAYER_JOINED}/{@code PLAYER_LEFT} 防重。
 */
final class ServerBotJournalSync {
    private static final Logger LOG = LoggerFactory.getLogger(ServerBotJournalSync.class);
    private static final int BATCH_LIMIT = 64;

    private final TaskEventLog taskEvents;
    private final ChatEventLog chatEvents;
    private final @Nullable StoredEventJournal selfJournal;
    private final @Nullable StoredEventJournal chatJournal;

    private String lastTaskStream;
    private long lastTaskCursor;
    private String lastChatStream;
    private long lastChatCursor;

    ServerBotJournalSync(TaskEventLog taskEvents, ChatEventLog chatEvents,
                         @Nullable StoredEventJournal selfJournal, @Nullable StoredEventJournal chatJournal) {
        this.taskEvents = Objects.requireNonNull(taskEvents, "taskEvents");
        this.chatEvents = Objects.requireNonNull(chatEvents, "chatEvents");
        this.selfJournal = selfJournal;
        this.chatJournal = chatJournal;
        this.lastTaskStream = taskEvents.streamId();
        this.lastChatStream = chatEvents.streamId();
    }

    /** 将自上次同步以来新产生的任务事件与聊天事件全部增量落盘。 */
    void syncNow() {
        syncTaskEvents();
        syncChatEvents();
    }

    private void syncTaskEvents() {
        if (selfJournal == null) return;
        try {
            while (true) {
                CursorLog.Page<TaskEvent> page = taskEvents.read(
                        lastTaskStream, lastTaskCursor, OptionalLong.empty(), BATCH_LIMIT, 0);
                lastTaskStream = page.streamId();
                lastTaskCursor = page.cursor();
                for (TaskEvent event : page.events()) {
                    // 会话起止与其他玩家上下线事件由 ServerBotHost 负责原子落盘并防重，这里跳过避免重复记账。
                    if (event.kind() == TaskEvent.Kind.SESSION_STARTED
                            || event.kind() == TaskEvent.Kind.SESSION_HANDOVER
                            || event.kind() == TaskEvent.Kind.PLAYER_JOINED
                            || event.kind() == TaskEvent.Kind.PLAYER_LEFT) {
                        continue;
                    }
                    selfJournal.appendTaskEvent(event);
                }
                if (!page.hasMore()) return;
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException failure) {
            LOG.warn("增量镜像任务事件到持久化日志失败", failure);
        }
    }

    private void syncChatEvents() {
        if (chatJournal == null) return;
        try {
            while (true) {
                CursorLog.Page<ChatEvent> page = chatEvents.read(lastChatStream, lastChatCursor, BATCH_LIMIT, 0);
                lastChatStream = page.streamId();
                lastChatCursor = page.cursor();
                for (ChatEvent event : page.events()) {
                    JsonObject payload = EventsTool.chatEvent(event);
                    // 对外游标以持久化流自己的序号为准，落库前去掉内存流的那一份，读回时再补。
                    payload.remove("cursor");
                    chatJournal.append(payload);
                }
                if (!page.hasMore()) return;
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException failure) {
            LOG.warn("增量镜像聊天事件到持久化日志失败", failure);
        }
    }
}
