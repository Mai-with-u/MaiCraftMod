// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.event;

import java.util.List;
import java.util.function.LongFunction;
import java.util.function.Supplier;
import java.util.function.LongToIntFunction;
import java.util.OptionalLong;
import java.util.function.Predicate;

import org.maiwithu.maicraft.kernel.result.TaskResult;

/**
 * 任务事件流：目标处境的变化与生存需求的动静，按游标往后读，没有新事件时可以等一会儿。
 *
 * <p>换世界或重启时换一条新流；只保留最近 {@value #CAPACITY} 条，读的一方落后太多时会被告知。
 * 游标、等待与重新同步的规则都在 {@link CursorLog}。目标的完整情况始终可以按编号查目标运行，不靠事件。
 *
 * <p>它同时是任务事件的出口：生存需求与临时任务不认识目标编号，从这里发的事件
 * 都记在"与目标无关"（编号 -1）上，宿主在 events 里照样看得到。
 */
public final class TaskEventLog implements TaskEventSink, ReadsCursorEvents<TaskEvent> {
    static final int CAPACITY = 256;
    /** 与目标无关的事件（生存需求、临时任务、角色死了）在记录上写的编号。 */
    public static final long NO_GOAL = -1;

    private final CursorLog<TaskEvent> log = new CursorLog<>(CAPACITY, TaskEvent::cursor);

    private Supplier<String> play = () -> null;
    private LongToIntFunction revision = id -> 0;

    /** 两种运行端在角色就绪后接入同一份现场标识与目标修订。 */
    public void track(Supplier<String> current, LongToIntFunction version) {
        play = current;
        revision = version;
    }

    private TaskEvent appendHere(LongFunction<TaskEvent> make) {
        return log.append(cursor -> {
            TaskEvent event = make.apply(cursor);
            return event.at(play.get(), event.goalRunId() == NO_GOAL ? 0 : revision.applyAsInt(event.goalRunId()));
        });
    }

    /** 读事件，不等：没有可读的事件时立即返回，其余语义与带等待的读一致。 */
    @Override public CursorLog.Page<TaskEvent> read(String expectedStream, long afterCursor,
                                                    Predicate<TaskEvent> filter, int limit) {
        return log.read(expectedStream, afterCursor, filter, limit);
    }

    /** 读事件；没有可读的事件时最多等 {@code waitMillis} 毫秒，期间来了事件、流换了或被叫醒就立即返回。 */
    @Override public CursorLog.Page<TaskEvent> read(String expectedStream, long afterCursor,
                                                    Predicate<TaskEvent> filter, int limit, long waitMillis)
            throws InterruptedException {
        return log.read(expectedStream, afterCursor, filter, limit, waitMillis);
    }

    /** 生存需求与临时任务发的任务事件：不挂在任何目标上，只把发生了什么告诉宿主。 */
    @Override public void publish(TaskEvent.Kind kind, String message) {
        append(kind, NO_GOAL, message, null);
    }

    /** 生存需求带结构化事实的事件（饿急了从别人的箱子拿了吃的）：同样不挂在任何目标上，事实跟着事件走。 */
    @Override public void publish(TaskEvent.Kind kind, String message, EventFacts facts) {
        appendHere(cursor -> new TaskEvent(cursor, kind, NO_GOAL, message, null, null, List.of(), facts));
    }

    /** 记一条事件并叫醒正在等的读者；返回带上序号的事件。 */
    public TaskEvent append(TaskEvent.Kind kind, long goalRunId, String message, TaskResult.Status status) {
        return append(kind, goalRunId, message, status, null);
    }

    /** 记一条带自身摘要的事件（目标或某一步结束时）；摘要读不到时给 null，照样记。 */
    public TaskEvent append(TaskEvent.Kind kind, long goalRunId, String message, TaskResult.Status status,
                            String selfBrief) {
        return append(kind, goalRunId, message, status, selfBrief, List.of());
    }

    /** 记一条 sequence 一步做完的事件：再带上后面此刻不用走路就能做的那几步。 */
    public TaskEvent append(TaskEvent.Kind kind, long goalRunId, String message, TaskResult.Status status,
                            String selfBrief, List<TaskEvent.ReadyStep> readyNow) {
        return appendHere(cursor -> new TaskEvent(cursor, kind, goalRunId, message, status, selfBrief, readyNow));
    }

    /**
     * 记一条目标的事件（开始、提问、暂停、恢复、停滞、结束、sequence 的一步做完）：带上这条事件说的那个能力，
     * 宿主按字段认是哪个能力，不用解析消息开头。
     *
     * @param ability 能力 ID，和 execute 时传的一样；sequence 的一步的事件是那一步的能力
     */
    public TaskEvent appendForGoal(TaskEvent.Kind kind, long goalRunId, String ability, String message,
                                   TaskResult.Status status, String selfBrief, List<TaskEvent.ReadyStep> readyNow) {
        return appendForGoal(kind, goalRunId, ability, message, status, selfBrief, readyNow, null);
    }

    /**
     * 记一条目标结束、还带结构化事实的事件（例如收场原因）：宿主同时看得到结论与按字段整理的事实。
     * 没有事实时给 null，同不带事实的记法。
     */
    public TaskEvent appendForGoal(TaskEvent.Kind kind, long goalRunId, String ability, String message,
                                   TaskResult.Status status, String selfBrief, List<TaskEvent.ReadyStep> readyNow,
                                   EventFacts facts) {
        return appendHere(cursor -> new TaskEvent(cursor, kind, goalRunId, message, status, selfBrief, readyNow,
                facts, ability));
    }

    /**
     * 记一条在某个目标与步骤能力推进途中发生、且带结构化事实的事件（例如动了别人放的东西、开出稀罕战利品）：
     * 宿主同时看得到是哪个目标、哪个能力触发的，以及按字段整理的事实。
     */
    public TaskEvent appendForGoal(TaskEvent.Kind kind, long goalRunId, String ability, String message,
                                   EventFacts facts) {
        return appendHere(cursor -> new TaskEvent(cursor, kind, goalRunId, message, null, null, List.of(),
                facts, ability));
    }

    /** 换世界或重启：清空事件、换一个新的流编号，叫醒正在等的读者让它们重新对齐。 */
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

    /**
     * 读事件；没有可读的事件时最多等 {@code waitMillis} 毫秒，期间来了事件、流换了或被叫醒就立即返回。
     *
     * @param expectedStream 读的一方上次拿到的流编号；第一次读时为 null
     * @param afterCursor    上次读到的游标；第一次读时为 0
     * @param goalRunId      只看这条记录（目标运行或死亡恢复决策）的事件；空表示全部
     * @param limit          这次最多返回几条，至少 1
     * @param waitMillis     没有新事件时最多等多久；0 表示不等
     */
    public CursorLog.Page<TaskEvent> read(String expectedStream, long afterCursor, OptionalLong goalRunId, int limit,
                                          long waitMillis) throws InterruptedException {
        // 只看某条记录时按编号精确匹配；"全部"单独表示，不借用任何编号，死亡恢复决策的负数编号也筛得出来。
        return log.read(expectedStream, afterCursor,
                event -> goalRunId.isEmpty() || event.goalRunId() == goalRunId.getAsLong(), limit, waitMillis);
    }
}
