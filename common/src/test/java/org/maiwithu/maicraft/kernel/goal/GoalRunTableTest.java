// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.goal;

import org.junit.jupiter.api.Test;
import static org.maiwithu.maicraft.kernel.goal.GoalRunTableTestDoubles.ABILITY;
import static org.maiwithu.maicraft.kernel.goal.GoalRunTableTestDoubles.GOAL;
import org.maiwithu.maicraft.game.player.DeathFacts;
import org.maiwithu.maicraft.kernel.goal.GoalTestAbility.TestInput;
import org.maiwithu.maicraft.kernel.goal.GoalRunTableTestDoubles.HoldingTask;
import org.maiwithu.maicraft.kernel.goal.GoalRunTableTestDoubles.OccupyingNeed;
import org.maiwithu.maicraft.kernel.goal.GoalRunTableTestDoubles.RecordingDeathActions;
import org.maiwithu.maicraft.kernel.goal.GoalRunTableTestDoubles.RecordingHandover;
import org.maiwithu.maicraft.kernel.ability.AbilityRegistry;
import org.maiwithu.maicraft.kernel.ability.ExecutionMode;
import org.maiwithu.maicraft.kernel.event.EventPublishingGoalRunStore;
import org.maiwithu.maicraft.kernel.event.TaskEvent;
import org.maiwithu.maicraft.kernel.event.TaskEventLog;
import java.util.OptionalLong;
import org.maiwithu.maicraft.kernel.interrupt.ControlLoop;
import org.maiwithu.maicraft.kernel.param.ParamValues;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.CloseReason;
import org.maiwithu.maicraft.kernel.task.TaskFactories;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 目标运行表：下达与替换、请求键只下达一次、暂停与解除、取消、回答要选给出的选项、重启后恢复。 */
class GoalRunTableTest {

    private static final Question QUESTION = new Question(Question.Reason.CHOOSE_ONE, "动哪个箱子？",
            List.of(new Question.Option("b5", "门口那个"), new Question.Option("b6", "屋里那个")));

    private final GoalTestAbility ability = new GoalTestAbility(ABILITY);
    private final AbilityRegistry registry = new AbilityRegistry(new TaskFactories());
    private final InMemoryGoalRunStore store = new InMemoryGoalRunStore();
    private final ControlLoop loop = new ControlLoop(List.of());
    private final RecordingHandover handover = new RecordingHandover();
    private final GoalRunTable table;
    private long tick = 100;

    GoalRunTableTest() {
        registry.register(ability);
        // 与启动一侧同样的占位：没接上世界记忆时记地点如实报程序错误。
        table = new GoalRunTable(registry, store, (name, position) -> {
            throw new IllegalStateException("没有当期的世界记忆，记不住地点 " + name);
        }, loop, handover, new DeathRecovery(new TaskEventLog()), new RecordingDeathActions());
    }

    @Test
    void deathQuestionIsVisibleAndAnswerableThroughTheTable() {
        RecordingDeathActions actions = new RecordingDeathActions();
        GoalRunTable deaths = new GoalRunTable(registry, store, (name, position) -> {
            throw new IllegalStateException("用不到");
        }, loop, handover, new DeathRecovery(new TaskEventLog()), actions);
        GoalRunner main = deaths.launch(GOAL, null);

        deaths.characterDied(new DeathFacts(3, "minecraft:overworld", 0, 64, 0, false, null), true);
        GoalRun decision = deaths.recent().get(0);
        assertEquals(DeathRecovery.DECISION_NAME, decision.goal().ability(), "任务列表里看得到死亡恢复");
        assertTrue(deaths.pendingQuestion(decision.id()).isPresent());
        assertSame(main.run(), deaths.mainGoal().orElseThrow(), "主任务还在，死亡决策不顶替它");

        // 选了取消：主任务被取消收尾，死亡屏幕留给人。
        deaths.answer(decision.id(), "cancel_goal");
        assertFalse(main.run().unfinished(), "取消目标把主任务收尾");
        assertTrue(decision.result().summary().contains("取消"));

        // 决策记录只能回答，暂停、恢复、取消对它都不适用。
        assertThrows(GoalRunTable.WrongGoalRunState.class, () -> deaths.pause(decision.id()));
        assertThrows(GoalRunTable.WrongGoalRunState.class, () -> deaths.cancel(decision.id()));
    }

    @Test
    void respawnAnswerSendsTheNativeRequestAndFailureHangsTheQuestionAgain() {
        RecordingDeathActions actions = new RecordingDeathActions();
        GoalRunTable deaths = new GoalRunTable(registry, store, (name, position) -> {
            throw new IllegalStateException("用不到");
        }, loop, handover, new DeathRecovery(new TaskEventLog()), actions);
        deaths.launch(GOAL, null);

        deaths.characterDied(null, true);
        GoalRun decision = deaths.recent().get(0);

        // 请求发不出去：问题重新挂上，答复不吞。
        actions.sends = false;
        deaths.answer(decision.id(), "respawn");
        assertEquals(1, actions.respawnRequests);
        assertTrue(deaths.pendingQuestion(decision.id()).isPresent(), "失败要重新挂问题");

        // 这次发出去了：问题消费掉，迟到的重复答复不再被收。
        actions.sends = true;
        deaths.answer(decision.id(), "respawn");
        assertEquals(2, actions.respawnRequests);
        assertFalse(deaths.pendingQuestion(decision.id()).isPresent());
        assertThrows(GoalRunTable.WrongGoalRunState.class, () -> deaths.answer(decision.id(), "respawn"));

        // 回到活体：本轮决策丢掉，下次死亡再挂新的。
        deaths.characterAliveAgain();
        deaths.characterDied(null, false);
        assertTrue(deaths.pendingQuestion(deaths.recent().get(0).id()).isPresent());
        assertFalse(deaths.recent().get(0).id() == decision.id(), "下次死亡是一条新的决策记录");
    }

    @Test
    void answeredDeathDecisionIsDescribedNotReportedAsUnknown() {
        // answer 成功后同一次工具调用还会按同一编号查视图：doing 必须认得死亡决策的负数编号，
        // 说清已经答复并发出重生请求，不能把成功的回答污染成"编号不存在"。
        RecordingDeathActions actions = new RecordingDeathActions();
        GoalRunTable deaths = new GoalRunTable(registry, store, (name, position) -> {
            throw new IllegalStateException("用不到");
        }, loop, handover, new DeathRecovery(new TaskEventLog()), actions);
        deaths.characterDied(new DeathFacts(3, "minecraft:overworld", 0, 64, 0, false, null), true);
        GoalRun decision = deaths.recent().get(0);

        deaths.answer(decision.id(), "respawn");
        assertEquals(1, actions.respawnRequests, "回答已经执行：重生请求发出去了");

        assertTrue(deaths.doing(decision.id()).orElseThrow().contains("已答复"),
                "视图查询说清已答复：" + deaths.doing(decision.id()));
        assertTrue(deaths.find(decision.id()).isPresent(), "决策记录还查得到");

        // 迟到的重复答复给明确回话：本轮已了结，不再收回答，不冒充编号不存在。
        var duplicate = assertThrows(GoalRunTable.WrongGoalRunState.class,
                () -> deaths.answer(decision.id(), "respawn"));
        assertTrue(duplicate.getMessage().contains("已经答复过了"), duplicate.getMessage());

        // 回到活体后决策丢掉，迟到的答复同样得到"本轮已了结"的明确回话。
        deaths.characterAliveAgain();
        var late = assertThrows(GoalRunTable.WrongGoalRunState.class,
                () -> deaths.answer(decision.id(), "respawn"));
        assertTrue(late.getMessage().contains("已了结"), late.getMessage());
    }

    private void runTicks(int count) {
        for (int i = 0; i < count; i++) {
            loop.tick(new GoalTestTick(tick++));
        }
    }

    // 换活必须以调用方最后一次看见的主目标为准。
    private MainGoalReplacement current() {
        GoalRun run = table.mainGoal().orElseThrow();
        return new MainGoalReplacement(run.id(), run.revision());
    }

    @Test
    void explicitReplacementStopsTheObservedTask() {
        GoalRunner first = table.launch(GOAL, null);
        assertThrows(GoalRunTable.MainGoalConflict.class, () -> table.launch(GOAL, null));
        assertSame(first, loop.currentTask());
        GoalRunner second = table.launch(GOAL, current());

        assertSame(second, loop.currentTask());
        assertFalse(first.run().unfinished());
        assertEquals(TaskResult.Status.CANCELLED, first.run().result().status());
    }

    /** 再登记一个插一下的替身能力，和主目标共用一条任务时间线。 */
    private GoalTestAbility cutInAbility() {
        GoalTestAbility cutting = new GoalTestAbility("maicraft:test_cut_in", ability.shared());
        cutting.mode = ExecutionMode.CUTS_IN;
        registry.register(cutting);
        return cutting;
    }

    @Test
    void aCutInDoesNotReplaceTheMainGoalAndTheMainGoalResumes() {
        // 角色在挖矿时 LLM 让它点个头：点头插在上面做完，挖矿不被替换，查询说清主目标在等几秒。
        GoalTestAbility cutting = cutInAbility();
        GoalRunner main = table.launch(GOAL, null);
        runTicks(1);

        GoalRunner nod = table.launch(Goal.of("maicraft:test_cut_in", null, ParamValues.EMPTY), null);
        assertTrue(main.run().unfinished(), "主目标没被替换");
        assertSame(main.run(), table.mainGoal().orElseThrow());
        assertEquals(2, handover.requests, "插一下也要把控制权要回来");

        runTicks(1);
        assertSame(nod, loop.currentTask(), "两步之间插进来");
        String doing = table.doing(main.run().id()).orElseThrow();
        assertTrue(doing.contains("插一下"), doing);
        assertThrows(GoalRunTable.WrongGoalRunState.class, () -> table.pause(nod.run().id()),
                "插一下做完就结束，不能暂停");

        cutting.next(new StepDecision.Finish(TaskResult.done("点过头了")));
        runTicks(2);
        assertEquals(TaskResult.Status.DONE, nod.run().result().status());
        assertSame(main, loop.currentTask(), "点完头回到主目标");
        assertTrue(main.run().unfinished());
    }

    @Test
    void theAbilityAnswersTheModeForEachGoal() {
        // 同一个能力按参数分：没点名对象的（公屏说一句话）插一下，主目标不动；点名了的（对一只生物说话）换主目标。
        GoalTestAbility talking = new GoalTestAbility("maicraft:test_talk", ability.shared());
        talking.modeForGoal = goal -> goal.target() == null ? ExecutionMode.CUTS_IN : ExecutionMode.CONTROLS_PLAYER;
        registry.register(talking);
        GoalRunner main = table.launch(GOAL, null);
        runTicks(1);

        GoalRunner say = table.launch(Goal.of("maicraft:test_talk", null, ParamValues.EMPTY), null);
        assertTrue(main.run().unfinished(), "公屏说一句话不替换主目标");
        assertSame(main.run(), table.mainGoal().orElseThrow());

        GoalRunner talk = table.launch(Goal.of("maicraft:test_talk", new Target.Seen("e3"), ParamValues.EMPTY), current());
        assertSame(talk.run(), table.mainGoal().orElseThrow(), "对一只生物说话换成主目标");
        assertEquals(TaskResult.Status.CANCELLED, main.run().result().status());
        assertTrue(say.run().unfinished(), "排着的插一下不跟着被替换");
    }

    @Test
    void aCutInIsRefusedWhileAHumanHoldsTheControls() {
        // 人按 F8 在操作角色：插一下不抢控制权，如实以"这会儿不做"收场。
        cutInAbility();
        handover.humanTookOver = true;
        GoalRunner nod = table.launch(Goal.of("maicraft:test_cut_in", null, ParamValues.EMPTY), null);

        assertFalse(nod.run().unfinished());
        assertEquals(TaskResult.Status.FAILED, nod.run().result().status());
        assertEquals(Problem.Kind.WRONG_TIME, nod.run().result().problem().kind());
        assertEquals(0, handover.requests);
    }

    @Test
    void aCutInBeyondTheQueueIsRefused() {
        cutInAbility();
        Goal nod = Goal.of("maicraft:test_cut_in", null, ParamValues.EMPTY);
        for (int i = 0; i < ControlLoop.CUT_IN_QUEUE; i++) {
            assertTrue(table.launch(nod, null).run().unfinished());
        }
        GoalRunner fifth = table.launch(nod, null);
        assertEquals(Problem.Kind.WRONG_TIME, fifth.run().result().problem().kind());
    }

    @Test
    void leavingTheWorldCancelsACutInInsteadOfPausingIt() {
        // 插一下几秒的事不跨世界：离开世界时取消，不存成暂停等下次恢复。
        cutInAbility();
        GoalRunner nod = table.launch(Goal.of("maicraft:test_cut_in", null, ParamValues.EMPTY), null);
        runTicks(1);

        table.leaveWorld();
        assertEquals(TaskResult.Status.CANCELLED, nod.run().result().status());
    }

    private GoalRequests.Acceptance submit(String key, MainGoalReplacement replace) {
        return table.requests().apply(key, "相同参数摘要",
                () -> table.launch(GOAL, replace).run().id(), true, replace);
    }

    @Test
    void theSameRequestKeyLaunchesOnlyOnce() {
        GoalRequests.Acceptance first = submit("first", null);
        GoalRequests.Acceptance again = submit("first", null);
        assertTrue(again.repeated());
        assertEquals(first.id(), again.id());
        assertEquals(1, table.recent().size());
    }

    @Test
    void becomingTheMainTaskAsksForControlOncePerNewGoal() {
        submit("key-1", null);
        assertEquals(1, handover.requests);

        // 同一请求键的重复下达不是新目标：人类抢回控制权后，它不会把控制权立刻抢回来。
        submit("key-1", null);
        assertEquals(1, handover.requests);

        submit("key-2", current());
        assertEquals(2, handover.requests);
    }

    @Test
    void resumingAPausedGoalAsksForControl() {
        GoalRunner runner = table.launch(GOAL, null);
        table.pause(runner.run().id());
        table.resume(runner.run().id());

        // 下达请求了一次，恢复时再请求一次：恢复也是一次明确的下达；
        // 人按 F8 收回了角色时请求不生效，由输入层把关。
        assertEquals(2, handover.requests);
    }

    @Test
    void waitingForControlIsReportedAsItIs() {
        handover.automationOwns = false;
        GoalRunner runner = table.launch(GOAL, null);
        long id = runner.run().id();

        // 还没拿到控制权时不呈现成"正在推进"，如实说在等交接。
        assertTrue(table.doing(id).orElseThrow().contains("等待控制权交接"));

        handover.automationOwns = true;
        assertFalse(table.doing(id).orElseThrow().contains("等待控制权交接"));

        // 暂停的目标在等恢复，不是在等控制权。
        table.pause(id);
        assertFalse(table.doing(id).orElseThrow().contains("等待控制权交接"));
    }

    @Test
    void goalWhosePermissionsTurnRoutineNeedsOffSaysSo() {
        // survival_needs=off 的目标对控制循环声明关掉起居类生存需求，但不声明全关（眼前危险的反应照插）；默认许可两样都不关。
        Permissions off = Permissions.DEFAULT.mergedWith(null, null, null, null,
                Permissions.SurvivalNeeds.OFF, null);
        Goal withOff = new Goal(ABILITY, null, null, ParamValues.EMPTY, off, List.of(), Goal.OnFailure.STOP);

        GoalRunner quiet = table.launch(withOff, null);
        assertTrue(quiet.routineNeedsOff());
        assertFalse(quiet.survivalNeedsOff(), "许可 off 只关起居类，不是寻死那种全关");
        assertFalse(table.launch(GOAL, current()).routineNeedsOff());

        // 许可写了 off 的目标暂停后不关：停着等恢复时被打了照样还手，饿了也照常找吃的。
        GoalRunner paused = table.launch(withOff, current());
        table.pause(paused.run().id());
        assertFalse(paused.routineNeedsOff());
    }

    @Test
    void runningTaskThatTurnsSurvivalNeedsOffIsHeardUntilTheGoalPauses() {
        // 寻死这类：能力任务尝试期间自己声明关掉，许可不用写；任务说开就开，目标暂停后也开。
        ability.shared().keepRunning("寻死");
        ability.next(new StepDecision.Run(new GoalTestAbility.TestInput("寻死")));
        GoalRunner runner = table.launch(GOAL, null);
        runTicks(2);
        GoalTestAbility.ScriptedGoalTask task = ability.shared().created.get("寻死");
        assertFalse(runner.survivalNeedsOff(), "任务没说要关就不关");

        task.needsOff = true;
        assertTrue(runner.survivalNeedsOff(), "任务说要关就关");

        table.pause(runner.run().id());
        assertFalse(runner.survivalNeedsOff(), "暂停的目标不关");
    }

    @Test
    void doingSaysWhoHoldsTheBodyWhileATemporaryTaskOccupiesIt() {
        // 夜里自保、睡觉这类生存需求的临时任务压在主任务上时，主目标一连几分钟不被推进；
        // 查询要如实说目标在等谁，不能把"身体被占着"呈现成"看现场决定下一件做什么"，
        // 否则对面把等天亮当成卡死，反复取消重下还是一样（夜里下的命令目标就这样耗到会话结束）。
        HoldingTask holding = new HoldingTask("守夜：等天亮");
        ControlLoop occupiedLoop = new ControlLoop(List.of(new OccupyingNeed(holding)));
        GoalRunTable occupied = new GoalRunTable(registry, store, (name, position) -> {
            throw new IllegalStateException("用不到");
        }, occupiedLoop, handover, new DeathRecovery(new TaskEventLog()), new RecordingDeathActions());
        long id = occupied.launch(GOAL, null).run().id();

        // 生存需求插进来，压在刚下达、还没被推进过的主目标上。
        occupiedLoop.tick(new GoalTestTick(tick++));

        String doing = occupied.doing(id).orElseThrow();
        assertTrue(doing.contains("占着角色"), doing);
        assertTrue(doing.contains("守夜：等天亮"), doing);
        assertTrue(doing.contains("第 0 步"), "目标自己的处境照样带上：" + doing);

        // 临时任务做完弹出：身体还给了主目标，查询不再说被占着。
        holding.finishNow();
        occupiedLoop.tick(new GoalTestTick(tick++));
        assertFalse(occupied.doing(id).orElseThrow().contains("占着角色"));
    }

    @Test
    void withoutMainGoalDoingSaysWhichTemporaryTaskHoldsTheBody() {
        // 没有主目标时角色闲着被打了，自卫的临时任务照样占着身体：角色在跑动、战斗，
        // 没有主目标的查询要如实说被哪件临时任务占着，不说空闲；它做完弹出后才回到空闲。
        HoldingTask holding = new HoldingTask("自卫：正在打僵尸");
        ControlLoop occupiedLoop = new ControlLoop(List.of(new OccupyingNeed(holding)));
        GoalRunTable occupied = new GoalRunTable(registry, store, (name, position) -> {
            throw new IllegalStateException("用不到");
        }, occupiedLoop, handover, new DeathRecovery(new TaskEventLog()), new RecordingDeathActions());
        assertTrue(occupied.occupiedByTemporaryTask().isEmpty(), "没人占着身体就是空");

        // 手上没有主目标，生存需求直接插进来占住身体。
        occupiedLoop.tick(new GoalTestTick(tick++));
        String doing = occupied.occupiedByTemporaryTask().orElseThrow();
        assertTrue(doing.contains("占着身体"), doing);
        assertTrue(doing.contains("自卫：正在打僵尸"), doing);
        assertTrue(doing.contains("没有在做的目标"), "照样说清没有主目标：" + doing);

        // 临时任务做完弹出：身体空出来，查询回到空。
        holding.finishNow();
        occupiedLoop.tick(new GoalTestTick(tick++));
        assertTrue(occupied.occupiedByTemporaryTask().isEmpty(), "临时任务做完，身体空出来");
    }

    @Test
    void playerWhoPressedF8IsReportedAsHoldingTheCharacter() {
        // 人按 F8 收回了角色：如实说等人交回，不提示重新下达去抢。
        handover.automationOwns = false;
        handover.humanTookOver = true;
        long id = table.launch(GOAL, null).run().id();

        String doing = table.doing(id).orElseThrow();
        assertTrue(doing.contains("F8"), doing);
        assertFalse(doing.contains("重新下达"), doing);
    }

    @Test
    void pausedGoalsStandStillUntilResumed() {
        GoalRunner runner = table.launch(GOAL, null);
        long id = runner.run().id();
        table.pause(id);
        ability.next(new StepDecision.Finish(TaskResult.done("做完了")));

        runTicks(3);
        assertEquals(GoalRunState.PAUSED, runner.run().state());

        table.resume(id);
        runTicks(3);
        assertEquals(GoalRunState.FINISHED, runner.run().state());
    }

    @Test
    void cancellingEndsTheGoalAndTheLoopLetsGoOfIt() {
        long id = table.launch(GOAL, null).run().id();

        table.cancel(id);
        runTicks(1);

        assertEquals(TaskResult.Status.CANCELLED, table.find(id).orElseThrow().result().status());
        assertNull(loop.currentTask());
        assertThrows(GoalRunTable.WrongGoalRunState.class, () -> table.cancel(id));
    }

    @Test
    void answersMustBeOneOfTheOfferedOptions() {
        GoalRunner runner = table.launch(GOAL, null);
        long id = runner.run().id();
        ability.next(new StepDecision.Ask(QUESTION));
        runTicks(2);

        assertSame(QUESTION, table.pendingQuestion(id).orElseThrow());
        assertThrows(GoalRunTable.WrongGoalRunState.class, () -> table.answer(id, "b9"));
        table.answer(id, "b6");
        assertEquals(GoalRunState.RUNNING, runner.run().state());
        assertEquals(List.of("b6"), runner.run().answers());
    }

    @Test
    void unknownIdsAreReportedAsSuch() {
        assertThrows(GoalRunTable.UnknownGoalRun.class, () -> table.pause(42));
        assertTrue(table.find(42).isEmpty());
    }

    @Test
    void restoringBringsBackUnfinishedGoalsPausedAndSkipsSequenceSteps() {
        GoalRun interrupted = new GoalRun(store.nextId(), GOAL);
        store.save(interrupted);
        store.save(new GoalRun(store.nextId(), GOAL, interrupted.id(), 0));

        table.restore();

        assertEquals(1, table.recent().size());
        assertEquals(GoalRunState.PAUSED, table.find(interrupted.id()).orElseThrow().state());
        assertNull(loop.currentTask());
        table.resume(interrupted.id());
        assertEquals(interrupted.id(), ((GoalRunner) loop.currentTask()).run().id());
    }

    @Test
    void insertingAnActionCannotCancelTheMainGoal() {
        // 插一下与换活不能混用。误带替换时，既不取消原目标，也不排入新动作。
        cutInAbility();
        table.launch(GOAL, null);
        var seen = current();
        var nod = Goal.of("maicraft:test_cut_in", null, ParamValues.EMPTY);
        assertThrows(GoalRunTable.WrongGoalRunState.class, () -> table.launch(nod, seen));
        assertEquals(seen, current());
        assertEquals(1, table.recent().size());
    }

    @Test
    void leavingInvalidatesThePreviousVisit() {
        // 重进同一个世界，原目标仍在，但刚才发出的替换已过期。
        String visit = table.playId();
        table.launch(GOAL, null);
        table.leaveWorld();
        table.restore();
        assertThrows(GoalRunTable.MainGoalConflict.class, () -> table.checkPlay(visit));
        assertTrue(table.mainGoal().isEmpty());
    }

    @Test
    void resumingAnotherGoalAlsoRequiresConsent() {
        // 旧存盘上的暂停目标不能悄悄夺走手上正在做的事。
        GoalRun saved = new GoalRun(store.nextId(), GOAL);
        store.save(saved);
        table.restore();
        GoalRunner main = table.launch(GOAL, null);
        assertThrows(GoalRunTable.MainGoalConflict.class, () -> table.resume(saved.id()));
        assertSame(main, loop.currentTask());
        assertEquals(GoalRunState.PAUSED, table.find(saved.id()).orElseThrow().state());
        table.resume(saved.id(), current());
        assertEquals(saved.id(), table.mainGoal().orElseThrow().id());
    }

    @Test
    void replacingDuringFlightWaitsForLandingWithoutQueuing() {
        // 明确换活也要先落地。停稳后不自行执行先前要求的新动作。
        ability.shared().keepRunning("飞过去");
        ability.next(new StepDecision.Run(new TestInput("飞过去")));
        GoalRunner first = table.launch(GOAL, null);
        runTicks(1);
        var flight = ability.shared().created.get("飞过去");
        flight.needsSafeStop = true;
        var seen = current();
        assertThrows(GoalRunTable.MainGoalConflict.class, () -> table.launch(GOAL, seen));
        assertTrue(first.cancelPending());
        assertTrue(current().revision() > seen.revision());
        assertThrows(GoalRunTable.MainGoalConflict.class, () -> table.launch(GOAL, current()));
        flight.landed = true;
        runTicks(2);
        assertEquals(TaskResult.Status.CANCELLED, first.run().result().status());
        assertTrue(table.mainGoal().isEmpty());
        assertEquals(1, table.recent().size());
    }

    @Test
    void onlyTheMostRecentFinishedGoalsAreKept() {
        long firstId = table.launch(GOAL, null).run().id();
        for (int i = 0; i < GoalRunTable.KEPT_FINISHED + 5; i++) {
            table.launch(GOAL, current());
        }

        assertTrue(table.find(firstId).isEmpty());
        assertEquals(GoalRunTable.KEPT_FINISHED + 1, table.recent().size());
    }

    @Test
    void aParkedGoalIsStillAnsweredAfterLeavingBeforeComingBack() {
        // 实机 10-16：角色死亡退出后，对面的任务台账还在按 goal_id 查这条目标，
        // 表已清空，查询落成"没有编号为 N 的目标"，它永远等不到这条目标的下文。
        // 现在表里没有时到存盘里找，如实回答它停在暂停。
        table.enterWorld(new GoalRunnerTestDoubles.TestMemory(), store);
        ability.shared().keepRunning("挖矿");
        ability.next(new StepDecision.Run(new GoalTestAbility.TestInput("挖矿")));
        long id = table.launch(GOAL, null).run().id();
        runTicks(2);
        table.leaveWorld();

        assertEquals(GoalRunState.PAUSED, table.find(id).orElseThrow().state());
        assertTrue(table.doing(id).orElseThrow().contains("停在暂停"), table.doing(id).orElse(""));
        assertTrue(table.pendingQuestion(id).isEmpty());
    }

    @Test
    void rememberingFollowsTheWorldItIsInAndStopsAfterLeaving() {
        // 进了世界，记地点落到这个世界的记忆；离开之后同一种决定按程序错误收场，不悄悄丢掉。
        GoalRunnerTestDoubles.TestMemory attached = new GoalRunnerTestDoubles.TestMemory();
        table.enterWorld(attached, store);
        ability.next(new StepDecision.Remember("家门口", WorldPosition.here(12, 64, -8)));
        ability.next(new StepDecision.Finish(TaskResult.done("记好了")));
        table.runAside(GOAL, new GoalTestTick(tick++));
        assertEquals(List.of("家门口@12,64,-8"), attached.remembered);

        table.leaveWorld();
        ability.next(new StepDecision.Remember("家门口", WorldPosition.here(12, 64, -8)));
        ability.next(new StepDecision.Finish(TaskResult.done("记好了")));
        // 推进器把程序出错按如实失败收场：这次没记上，也不连累控制循环。
        GoalRun run = table.runAside(GOAL, new GoalTestTick(tick++));
        assertEquals(GoalRunState.FINISHED, run.state());
        assertEquals(TaskResult.Status.FAILED, run.result().status());
    }

    @Test
    void leavingTheWorldParksTheMainGoalAndComingBackRestoresItPaused() {
        // 角色正在干活时退出到标题：任务停手，目标不结束、存成暂停，控制循环空下来，不跟进下一个世界。
        table.enterWorld(new GoalRunnerTestDoubles.TestMemory(), store);
        ability.shared().keepRunning("挖矿");
        ability.next(new StepDecision.Run(new GoalTestAbility.TestInput("挖矿")));
        long id = table.launch(GOAL, null).run().id();
        runTicks(2);

        table.leaveWorld();

        assertEquals(CloseReason.PLAYER_GONE, ability.shared().created.get("挖矿").closedWith, "手上的任务停手松键");
        assertNull(loop.currentTask());
        assertTrue(table.recent().isEmpty());
        GoalRun parked = store.unfinished().get(0);
        assertEquals(id, parked.id());
        assertEquals(GoalRunState.PAUSED, parked.state());

        // 再进同一个世界：目标恢复为暂停，等 LLM 解除暂停才重新成为主任务。
        table.enterWorld(new GoalRunnerTestDoubles.TestMemory(), store);
        assertEquals(GoalRunState.PAUSED, table.find(id).orElseThrow().state());
        assertNull(loop.currentTask());
        table.resume(id);
        assertEquals(id, ((GoalRunner) loop.currentTask()).run().id());
    }

    @Test
    void leaveCarriesPartialProgressWithoutFinishingTheStep() {
        ability.shared().keepRunning("取货");
        ability.next(new StepDecision.Run(new GoalTestAbility.TestInput("取货")));
        GoalRun run = table.launch(GOAL, null).run();
        for (int i = 0; i < 3; i++) loop.tick(new GoalTestTick(tick++));
        Change iron = new Change(Change.Kind.ITEM_GAINED, "test:iron", 2, null, 0);
        ability.shared().created.get("取货").closesWith(TaskResult.cancelled("拿到两件")
                .toBuilder().changes(List.of(iron)).remaining("还差一件").build());
        table.leaveWorld();
        GoalRunCodec codec = new GoalRunCodec(registry);
        GoalRun saved = codec.decode(codec.encode(run));
        assertEquals(GoalRunState.PAUSED, saved.state());
        assertEquals(List.of("还差一件"), saved.interrupted().getFirst().remaining());
        assertTrue(saved.stepResults().isEmpty());
        GoalRunner restored = GoalRunner.restore(saved, registry, store, new GoalRunnerTestDoubles.TestMemory());
        assertEquals(List.of(iron), restored.close(CloseReason.CANCELLED).changes());
    }

    @Test
    void replacementAndQuestionPublishInDecisionOrder() throws InterruptedException {
        TaskEventLog log = new TaskEventLog();
        GoalRunTable tracked = new GoalRunTable(registry, new EventPublishingGoalRunStore(store, log),
                (name, position) -> {}, loop, handover);
        log.track(tracked::playId, tracked::revision);
        GoalRun old = tracked.launch(GOAL, null).run();
        Goal goal = new Goal(ABILITY, null, null, ParamValues.EMPTY, null, List.of(GOAL), Goal.OnFailure.STOP);
        ability.next(new StepDecision.Ask(QUESTION));
        GoalRun run = tracked.launch(goal, new MainGoalReplacement(old.id(), old.revision())).run();
        for (int i = 0; i < 4; i++) loop.tick(new GoalTestTick(tick++));
        List<TaskEvent> events = log.read(log.streamId(), 0, OptionalLong.empty(), 100, 0).events();
        assertEquals(List.of(TaskEvent.Kind.STARTED, TaskEvent.Kind.FINISHED, TaskEvent.Kind.STARTED,
                TaskEvent.Kind.STEP_STARTED, TaskEvent.Kind.ASKED), events.stream().map(TaskEvent::kind).toList());
        assertEquals(run.revision(), events.getLast().revision());
        assertSame(QUESTION, run.question());
        tracked.pause(run.id());
        tracked.answer(run.id(), "b5");
        assertEquals(GoalRunState.PAUSED, run.state());
        assertNull(run.question());
    }

    @Test
    void rejectedSwitchStillIdentifiesTheLandingGoal() {
        ability.shared().keepRunning("飞过去");
        ability.next(new StepDecision.Run(new GoalTestAbility.TestInput("飞过去")));
        GoalRun run = table.launch(GOAL, null).run();
        for (int i = 0; i < 3; i++) loop.tick(new GoalTestTick(tick++));
        ability.shared().created.get("飞过去").needsSafeStop = true;
        MainGoalReplacement seen = current();
        for (int i = 0; i < 2; i++) {
            assertThrows(GoalRunTable.MainGoalConflict.class, () -> submit("换活", seen));
            assertEquals(run.id(), table.requests().affected("换活"));
            assertTrue(table.requests().reason("换活").contains("已开始安全收尾"));
            assertEquals(GoalRequests.Disposition.REJECTED, table.requests().disposition("换活"));
        }
    }

    @Test
    void crossTickReadCannotBecomeMain() {
        table.enterWorld(new GoalRunnerTestDoubles.TestMemory(), store);
        GoalRunner main = table.launch(GOAL, null);
        ability.shared().keepRunning("查看");
        ability.next(new StepDecision.Run(new GoalTestAbility.TestInput("查看")));
        GoalRun read = table.runAside(GOAL, new GoalTestTick(tick++));
        assertThrows(GoalRunTable.WrongGoalRunState.class, () -> table.pause(read.id()));
        assertThrows(GoalRunTable.WrongGoalRunState.class, () -> table.resume(read.id(), current()));
        assertSame(main, loop.currentTask());
        table.cancel(read.id());
        assertTrue(main.run().unfinished());
    }

    @Test
    void asideGoalWaitingAcrossRealTicksCompletesViaTickAsideInsteadOfCancelling() {
        // 模拟机器查看等待 ME 整网汇总回包：需要跨越多个真实游戏刻才能拿到回包，runAside 不得在第 1 刻强杀取消。
        table.enterWorld(new GoalRunnerTestDoubles.TestMemory(), store);
        ability.shared().keepRunning("等网汇总");
        ability.next(new StepDecision.Run(new GoalTestAbility.TestInput("等网汇总")));

        GoalRun run = table.runAside(GOAL, new GoalTestTick(tick++));
        assertEquals(GoalRunState.RUNNING, run.state(), "需要跨真实游戏刻等网回包的旁路目标不能在单刻内强行取消");

        // 前两刻网络回包尚未到达，继续保持运行态。
        table.tickAside(new GoalTestTick(tick++));
        table.tickAside(new GoalTestTick(tick++));
        assertEquals(GoalRunState.RUNNING, run.state());

        // 第 3 真实游戏刻回包落盘，任务给出完成结果。
        ability.shared().created.get("等网汇总").finishNext(TaskResult.done("读到 ME 整网汇总"));
        ability.next(new StepDecision.Finish(TaskResult.done("读到 ME 整网汇总")));
        table.tickAside(new GoalTestTick(tick++));
        table.tickAside(new GoalTestTick(tick++));

        assertEquals(GoalRunState.FINISHED, run.state());
        assertEquals(TaskResult.Status.DONE, run.result().status());
        assertEquals("读到 ME 整网汇总", run.result().summary());
    }
}
