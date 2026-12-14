// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.event;

import java.util.List;
import java.util.function.Predicate;

import org.maiwithu.maicraft.game.ReceivedChat;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 聊天事件流：聊天栏收到的消息按游标往后读，没有新消息时可以等一会儿。宿主用 events(topic=chat) 读。
 *
 * <p>和任务事件流分开、各留最近 {@value #CAPACITY} 条：服务器上有人刷屏时，不能把目标的事件挤掉。
 * 游标、等待与重新对齐的规则在 {@link ReadsCursorEvents}，与任务事件流、持久化事件日志共用同一份。
 * Mod 不限流、不去重，收到什么记什么。
 */
public final class ChatEventLog implements ReadsCursorEvents<ChatEvent> {
    static final int CAPACITY = 256;

    private static final Logger LOG = LoggerFactory.getLogger(ChatEventLog.class);

    private final CursorLog<ChatEvent> log = new CursorLog<>(CAPACITY, ChatEvent::cursor);

    /** 记一条收到的聊天并叫醒正在等的读者；返回带上序号的事件。 */
    public ChatEvent append(ReceivedChat chat) {
        // 收到的聊天也记一行：对方说了什么，只有这一处事后能对证。
        LOG.info("收到聊天[{}] {}：{}", chat.kind(), chat.sender(), chat.text());
        return log.append(cursor -> new ChatEvent(cursor, chat));
    }

    /** 离开世界：清空、换一个新的流编号，下一个世界的聊天从新流开始。 */
    public void restart() {
        log.restart();
    }

    /** 角色换了世界：叫醒正在等的读者，让它们当场带着新的世界返回；已记的事件与游标都不动。 */
    public void wakeReaders() {
        log.wakeReaders();
    }

    /** 当前的流编号。 */
    public String streamId() {
        return log.streamId();
    }

    /** 此刻最新一条聊天的序号：出手前记下它，之后收到的才算"这一下前后"收到的。 */
    public long latestCursor() {
        return log.latest();
    }

    /**
     * 某个序号之后收到的服务端系统消息完整记录（含原话与翻译键），按收到先后，不等。
     * 玩家说的话不算；换了世界（流换了）时序号作废，给空。
     */
    public List<ReceivedChat> systemChatsAfter(long cursor) {
        if (cursor > log.latest()) return List.of();
        try {
            CursorLog.Page<ChatEvent> page = log.read(log.streamId(), cursor,
                    event -> event.chat().kind() == ReceivedChat.Kind.SYSTEM, CAPACITY, 0);
            if (page.cursorStatus() == CursorLog.CursorStatus.STREAM_CHANGED) return List.of();
            return page.events().stream().map(ChatEvent::chat).toList();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return List.of();
        }
    }

    /**
     * 某个序号之后收到的服务端系统消息原话，按收到先后，不等。玩家说的话不算（别人聊天和这一下无关）。
     * 换了世界（流换了）时序号作废，给空。
     */
    public List<String> systemTextsAfter(long cursor) {
        return systemChatsAfter(cursor).stream().map(ReceivedChat::text).toList();
    }

    /** 读聊天，不等：没有可读的消息时立即返回，其余语义与带等待的读一致。 */
    @Override public CursorLog.Page<ChatEvent> read(String expectedStream, long afterCursor,
                                                    Predicate<ChatEvent> filter, int limit) {
        return log.read(expectedStream, afterCursor, filter, limit);
    }

    /** 只要全部聊天的一页等待读：其余语义与带过滤的读一致。 */
    public CursorLog.Page<ChatEvent> read(String expectedStream, long afterCursor, int limit, long waitMillis)
            throws InterruptedException {
        return read(expectedStream, afterCursor, event -> true, limit, waitMillis);
    }

    /**
     * 读聊天；没有新消息时最多等 {@code waitMillis} 毫秒，期间来了消息、流换了或被叫醒就立即返回。
     *
     * @param expectedStream 读的一方上次拿到的流编号；第一次读时为 null
     * @param afterCursor    上次读到的游标；第一次读时为 0
     * @param limit          这次最多返回几条，至少 1
     * @param waitMillis     没有新消息时最多等多久；0 表示不等
     */
    @Override public CursorLog.Page<ChatEvent> read(String expectedStream, long afterCursor,
                                                    Predicate<ChatEvent> filter, int limit, long waitMillis)
            throws InterruptedException {
        return log.read(expectedStream, afterCursor, filter, limit, waitMillis);
    }
}
