// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.event;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.kernel.goal.Goal;
import org.maiwithu.maicraft.kernel.goal.GoalRun;
import org.maiwithu.maicraft.kernel.goal.InMemoryGoalRunStore;
import org.maiwithu.maicraft.kernel.goal.Question;
import org.maiwithu.maicraft.kernel.param.ParamValues;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.CloseReason;

import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNull;

/** 目标运行的处境变化变成任务事件；sequence 的步骤记在整个 sequence 的编号上。 */
class EventPublishingGoalRunStoreTest {

    private static final Goal GOAL = Goal.of("maicraft:test", null, ParamValues.EMPTY);
    private static final Question QUESTION = new Question(Question.Reason.NEED_APPROVAL, "要拆这面墙吗？",
            List.of(new Question.Option("yes", "拆"), new Question.Option("no", "不拆")));

    private static List<TaskEvent> events(TaskEventLog log) throws InterruptedException {
        return log.read(log.streamId(), 0, OptionalLong.empty(), 100, 0).events();
    }

    @Test
    void stateChangesOfATopLevelGoalBecomeEvents() throws InterruptedException {
        TaskEventLog log = new TaskEventLog();
        EventPublishingGoalRunStore store = new EventPublishingGoalRunStore(new InMemoryGoalRunStore(), log);
        GoalRun run = new GoalRun(store.nextId(), GOAL);

        store.save(run);
        run.ask(QUESTION);
        store.save(run);
        run.answer("yes");
        store.save(run);
        run.pause();
        store.save(run);
        run.resume();
        store.save(run);
        run.finish(TaskResult.done("拆完了"), 300);
        store.save(run);

        List<TaskEvent> events = events(log);
        assertEquals(List.of(TaskEvent.Kind.STARTED, TaskEvent.Kind.ASKED, TaskEvent.Kind.PAUSED,
                TaskEvent.Kind.RESUMED, TaskEvent.Kind.FINISHED), events.stream().map(TaskEvent::kind).toList());
        assertEquals("要拆这面墙吗？", events.get(1).message());
        assertEquals(TaskResult.Status.DONE, events.get(4).status());
        assertNull(events.get(0).status());
        // 每条都带上是哪个能力：宿主按字段认，不解析"开始：maicraft:test"这类消息开头。
        assertTrue(events.stream().allMatch(event -> "maicraft:test".equals(event.ability())), events.toString());
    }

    @Test
    void savingWithoutAChangeDoesNotRepeatTheEvent() throws InterruptedException {
        TaskEventLog log = new TaskEventLog();
        EventPublishingGoalRunStore store = new EventPublishingGoalRunStore(new InMemoryGoalRunStore(), log);
        GoalRun run = new GoalRun(store.nextId(), GOAL);

        store.save(run);
        store.save(run);

        assertEquals(1, events(log).size());
    }

    @Test
    void stepsOfASequenceReportUnderTheSequenceItself() throws InterruptedException {
        TaskEventLog log = new TaskEventLog();
        EventPublishingGoalRunStore store = new EventPublishingGoalRunStore(new InMemoryGoalRunStore(), log);
        GoalRun sequence = new GoalRun(store.nextId(), GOAL);
        store.save(sequence);
        GoalRun step = new GoalRun(store.nextId(), GOAL, sequence.id(), 0);

        store.save(step);
        step.ask(QUESTION);
        store.save(step);
        sequence.ask(QUESTION);
        store.save(sequence);
        sequence.answer("no");
        store.save(sequence);
        step.answer("no");
        step.finish(TaskResult.failed("没拆", Problem.of(Problem.Kind.NEED_APPROVAL, "不许拆")), 400);
        store.save(step);

        List<TaskEvent> events = events(log);
        assertEquals(List.of(TaskEvent.Kind.STARTED, TaskEvent.Kind.STEP_STARTED, TaskEvent.Kind.ASKED, TaskEvent.Kind.STEP_FINISHED),
                events.stream().map(TaskEvent::kind).toList());
        assertEquals(sequence.id(), events.get(1).goalRunId());
        assertEquals(sequence.id(), events.get(2).goalRunId());
        assertEquals(sequence.id(), events.get(3).goalRunId());
        assertEquals(TaskResult.Status.FAILED, events.get(3).status());
        // 带问题的终态摘要末尾拼上下一步建议：异步失败自带出路，不只同步拒绝经 ResultJson 有 suggestion 字段。
        assertEquals("第 1 步（maicraft:test）：没拆；建议：同意的话把对应的许可放开再下达一次同样的目标；不同意就换个做法",
                events.get(3).message());
    }

    @Test
    void sequenceStepEventsCarryTheStepsOwnAbility() throws InterruptedException {
        // sequence 的一步：事件记在整件 sequence 的编号上，ability 写那一步的能力；整件开始时写 sequence 自己的。
        TaskEventLog log = new TaskEventLog();
        EventPublishingGoalRunStore store = new EventPublishingGoalRunStore(new InMemoryGoalRunStore(), log);
        GoalRun sequence = new GoalRun(store.nextId(), Goal.of("maicraft:sequence", null, ParamValues.EMPTY));
        store.save(sequence);
        GoalRun step = new GoalRun(store.nextId(), Goal.of("maicraft:suicide", null, ParamValues.EMPTY), sequence.id(), 0);
        store.save(step);
        step.pause();
        store.save(step);
        sequence.pause();
        store.save(sequence);
        sequence.resume();
        store.save(sequence);
        step.resume();
        store.save(step);
        step.finish(TaskResult.done("死了，在 0, 64, 0 重生"), 100);
        store.save(step);

        List<TaskEvent> events = events(log);
        assertEquals(List.of(TaskEvent.Kind.STARTED, TaskEvent.Kind.STEP_STARTED, TaskEvent.Kind.PAUSED, TaskEvent.Kind.RESUMED,
                TaskEvent.Kind.STEP_FINISHED), events.stream().map(TaskEvent::kind).toList());
        assertEquals("maicraft:sequence", events.get(0).ability());
        assertEquals(List.of("maicraft:suicide", "maicraft:sequence", "maicraft:sequence", "maicraft:suicide"),
                events.subList(1, 5).stream().map(TaskEvent::ability).toList());
        assertTrue(events.stream().allMatch(event -> event.goalRunId() == sequence.id()));
    }

    @Test
    void stepsWithTheSameConclusionStillTellWhichStepFinished() throws InterruptedException {
        // 一格一格施工时每一步的结论都是同一句：事件里带上第几步与目的，读的人分得清做完了哪一步。
        TaskEventLog log = new TaskEventLog();
        EventPublishingGoalRunStore store = new EventPublishingGoalRunStore(new InMemoryGoalRunStore(), log);
        GoalRun sequence = new GoalRun(store.nextId(), GOAL);
        store.save(sequence);
        Goal wall = new Goal("maicraft:build", "砌东墙", null, ParamValues.EMPTY, null, null, null);
        for (int index = 0; index < 2; index++) {
            GoalRun step = new GoalRun(store.nextId(), wall, sequence.id(), index);
            store.save(step);
            step.finish(TaskResult.done("按图建好了"), 500 + index);
            store.save(step);
        }

        List<String> finished = events(log).stream()
                .filter(event -> event.kind() == TaskEvent.Kind.STEP_FINISHED).map(TaskEvent::message).toList();
        assertEquals(List.of("第 1 步（maicraft:build，砌东墙）：按图建好了", "第 2 步（maicraft:build，砌东墙）：按图建好了"),
                finished);
    }

    private static final Goal OPENING = new Goal("maicraft:sequence", "开局", null, ParamValues.EMPTY, null, List.of(
            new Goal("maicraft:obtain", "砍木", null, ParamValues.EMPTY, null, null, null),
            new Goal("maicraft:obtain", "猎羊毛", null, ParamValues.EMPTY, null, null, null),
            new Goal("maicraft:obtain", "做木剑", null, ParamValues.EMPTY, null, null, null)), null);

    /** 替身：后面第 3 步此刻不用走路就能做；记下被问了几次。 */
    private static final class ReadySword implements ReadsReadySteps {
        int asked;

        @Override public List<TaskEvent.ReadyStep> readyAfter(Goal sequence, int finished) {
            asked++;
            return List.of(new TaskEvent.ReadyStep(3, "maicraft:obtain", "做木剑", "自己做：身上的原木就够"));
        }
    }

    private static List<TaskEvent> finishStep(ReadsReadySteps ready, int index, TaskResult result)
            throws InterruptedException {
        TaskEventLog log = new TaskEventLog();
        EventPublishingGoalRunStore store = new EventPublishingGoalRunStore(new InMemoryGoalRunStore(), log,
                () -> Optional.empty(), ready);
        GoalRun sequence = new GoalRun(store.nextId(), OPENING);
        store.save(sequence);
        GoalRun step = new GoalRun(store.nextId(), OPENING.steps().get(index), sequence.id(), index);
        store.save(step);
        step.finish(result, 300);
        store.save(step);
        return events(log).stream().filter(event -> event.kind() == TaskEvent.Kind.STEP_FINISHED).toList();
    }

    @Test
    void aFailedFinishCarriesTheNextStepAdvice() throws InterruptedException {
        // 异步终态只有这条摘要文本：带问题的结束把下一步建议拼进消息，LLM 收到的失败自带出路，
        // 不用再查 problem 字段才知道该干什么（同步拒绝经 ResultJson 另有 suggestion 字段）。
        TaskEvent finished = finishStep(new ReadySword(), 0,
                TaskResult.failed("没有能靠近目标的站位", Problem.of(Problem.Kind.UNREACHABLE, "没有能靠近目标的站位"))).getFirst();
        assertTrue(finished.message().contains("；建议：先 travel"), finished.message());
    }

    @Test
    void aDoneFinishStaysWithoutAdvice() throws InterruptedException {
        // 圆满收场没有问题可给建议：摘要保持原句，不追加"；建议："尾巴。
        TaskEvent finished = finishStep(new ReadySword(), 0, TaskResult.done("拿到 8 根原木")).getFirst();
        assertEquals("第 1 步（maicraft:obtain，砍木）：拿到 8 根原木；后面第 3 步（maicraft:obtain，做木剑）现在就能做，不用走路",
                finished.message());
    }

    @Test
    void aStepDoneWhileTheSequenceGoesOnTellsWhichLaterStepsAreReadyNow() throws InterruptedException {
        // 砍完木头，后面第 3 步木剑的料就够了：事件里列出来，消息末尾说一句。
        TaskEvent finished = finishStep(new ReadySword(), 0, TaskResult.done("拿到 8 根原木")).getFirst();

        assertEquals(1, finished.readyNow().size());
        assertEquals("自己做：身上的原木就够", finished.readyNow().getFirst().how());
        assertEquals("第 1 步（maicraft:obtain，砍木）：拿到 8 根原木；后面第 3 步（maicraft:obtain，做木剑）现在就能做，不用走路",
                finished.message());
    }

    @Test
    void noReadyStepsWhenTheSequenceStopsOrNothingIsLeft() throws InterruptedException {
        // 这一步没做成、按默认停下：整件事不往下做，不看后面；做完最后一步也不看。
        ReadySword ready = new ReadySword();
        TaskEvent stopped = finishStep(ready, 0, TaskResult.builder(TaskResult.Status.FAILED, "没砍着")
                .problem(Problem.of(Problem.Kind.NOT_FOUND, "附近没有树", null)).build()).getFirst();
        TaskEvent last = finishStep(ready, 2, TaskResult.done("做好了木剑")).getFirst();

        assertTrue(stopped.readyNow().isEmpty());
        assertTrue(last.readyNow().isEmpty());
        assertEquals("第 3 步（maicraft:obtain，做木剑）：做好了木剑", last.message());
        assertEquals(0, ready.asked, "不往下做时不去估后面");
    }

    @Test
    void finishingAttachesOneLineAboutTheCharacterAndNothingElseDoes() throws InterruptedException {
        // 目标与 sequence 的一步结束时附上结束那一刻的一行自身摘要；开始、提问这些不附，读不到时照样发事件。
        TaskEventLog log = new TaskEventLog();
        String[] brief = {"在 minecraft:overworld 12, 64, -8；血 18，饱食 15；两手空着"};
        EventPublishingGoalRunStore store = new EventPublishingGoalRunStore(new InMemoryGoalRunStore(), log,
                () -> Optional.ofNullable(brief[0]));
        GoalRun sequence = new GoalRun(store.nextId(), GOAL);
        store.save(sequence);
        GoalRun step = new GoalRun(store.nextId(), GOAL, sequence.id(), 0);
        store.save(step);
        step.finish(TaskResult.done("拆完了"), 300);
        store.save(step);
        brief[0] = null;
        sequence.finish(TaskResult.done("都做完了"), 301);
        store.save(sequence);

        List<TaskEvent> events = events(log);
        assertEquals(List.of(TaskEvent.Kind.STARTED, TaskEvent.Kind.STEP_STARTED, TaskEvent.Kind.STEP_FINISHED, TaskEvent.Kind.FINISHED),
                events.stream().map(TaskEvent::kind).toList());
        assertNull(events.get(0).selfBrief());
        assertEquals("在 minecraft:overworld 12, 64, -8；血 18，饱食 15；两手空着", events.get(2).selfBrief());
        assertNull(events.get(3).selfBrief(), "读不到角色时不附，事件照发");
        assertEquals("都做完了", events.get(3).message(), "结论句不变，摘要另放一处");
    }

    @Test
    void aGoalWithoutAnyEventForTenMinutesGetsOneStallNotice() throws InterruptedException {
        // 实机 10-16：目标挂在进行中直到进程关闭，对面的任务台账每半小时报一次"无进展"共 25 条，
        // 都是它自己计时的。现在目标十分钟没有任何事件就发一条停滞提醒；同一个停滞不重复，来了新事件重新计时。
        long[] now = {0};
        TaskEventLog log = new TaskEventLog();
        EventPublishingGoalRunStore store = new EventPublishingGoalRunStore(new InMemoryGoalRunStore(), log,
                ReadsSelfBrief.NONE, () -> now[0]);
        GoalRun run = new GoalRun(store.nextId(), GOAL);
        run.start(0);
        store.save(run);
        now[0] = 10L * 60 * 1_000_000_000L + 1;
        store.tick();
        store.tick();
        store.tick();

        List<TaskEvent> events = events(log);
        assertEquals(2, events.size(), "同一个停滞只提醒一次");
        assertEquals(TaskEvent.Kind.STALLED, events.get(1).kind());
        assertEquals(run.id(), events.get(1).goalRunId());
        assertTrue(events.get(1).message().contains("10 分钟"), events.get(1).message());

        // 目标动了（又有事件）→ 重新计时，此后十分钟内不再提醒。
        now[0] += 60_000_000_000L;
        store.save(run);
        now[0] += 60_000_000_000L;
        store.tick();
        assertEquals(2, events(log).size());
        now[0] += 10L * 60 * 1_000_000_000L;
        store.tick();
        assertEquals(3, events(log).size());

        // 结束了：不再有停滞提醒。
        run.finish(TaskResult.done("做完了"), 100);
        store.save(run);
        now[0] += 20L * 60 * 1_000_000_000L;
        store.tick();
        List<TaskEvent> after = events(log);
        assertEquals(4, after.size());
        assertEquals(TaskEvent.Kind.FINISHED, after.get(3).kind());
    }

    @Test
    void aPausedGoalIsNotStalled() throws InterruptedException {
        // 暂停有自己的事件（谁停的、停在哪）；恢复是 LLM 的决定，不按停滞反复催。
        long[] now = {0};
        TaskEventLog log = new TaskEventLog();
        EventPublishingGoalRunStore store = new EventPublishingGoalRunStore(new InMemoryGoalRunStore(), log,
                ReadsSelfBrief.NONE, () -> now[0]);
        GoalRun run = new GoalRun(store.nextId(), GOAL);
        run.start(0);
        store.save(run);
        run.pause();
        store.save(run);
        now[0] += 30L * 60 * 1_000_000_000L;
        store.tick();
        assertEquals(List.of(TaskEvent.Kind.STARTED, TaskEvent.Kind.PAUSED),
                events(log).stream().map(TaskEvent::kind).toList());
    }

    @Test
    void aCancelledGoalCarriesItsCloseReasonOnTheFinishedEvent() throws InterruptedException {
        // 被收掉的目标：结束事件按字段带上收场原因，压扁成 CANCELLED 的几种收场在下游分得清；
        // 结果自己走到结局的不带。
        TaskEventLog log = new TaskEventLog();
        EventPublishingGoalRunStore store = new EventPublishingGoalRunStore(new InMemoryGoalRunStore(), log);
        GoalRun replaced = new GoalRun(store.nextId(), GOAL);
        store.save(replaced);
        replaced.closedBecause(CloseReason.REPLACED);
        replaced.finish(TaskResult.cancelled("被新目标替换"), 10);
        store.save(replaced);
        GoalRun done = new GoalRun(store.nextId(), GOAL);
        store.save(done);
        done.finish(TaskResult.done("拆完了"), 20);
        store.save(done);

        List<TaskEvent> events = events(log);
        TaskEvent replacedFinished = events.get(1);
        assertEquals(TaskEvent.Kind.FINISHED, replacedFinished.kind());
        assertEquals(TaskResult.Status.CANCELLED, replacedFinished.status());
        assertTrue(replacedFinished.facts() instanceof CloseReasonFacts, replacedFinished.toString());
        assertEquals(CloseReason.REPLACED, ((CloseReasonFacts) replacedFinished.facts()).closeReason());
        assertNull(events.get(3).facts());
    }

    @Test
    void aGoalThatFinishedItselfCarriesNoCloseReason() throws InterruptedException {
        // 收场原因只给被收掉的目标；自己走到结局（含失败）的事件上没有事实。
        TaskEventLog log = new TaskEventLog();
        EventPublishingGoalRunStore store = new EventPublishingGoalRunStore(new InMemoryGoalRunStore(), log);
        GoalRun run = new GoalRun(store.nextId(), GOAL);
        store.save(run);
        run.finish(TaskResult.failed("没拆成", Problem.of(Problem.Kind.NEED_APPROVAL, "不许拆")), 10);
        store.save(run);

        assertNull(events(log).get(1).facts());
    }
}
