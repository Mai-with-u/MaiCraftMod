// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.goal;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.game.player.DeathFacts;
import org.maiwithu.maicraft.kernel.event.TaskEvent;
import org.maiwithu.maicraft.kernel.event.TaskEventLog;

import java.util.List;
import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 死亡恢复决策：死亡挂一次问题、选项按连接增减、回答消费问题、执行失败重新挂、
 * 迟到的重复答复不再落在消费掉的问题上、回到活体后下次死亡再挂新的。
 */
class DeathRecoveryTest {

    private static final DeathFacts FACTS = new DeathFacts(12, "minecraft:overworld", 10.5, -3.0, 20.25, false, null);
    private static final DeathFacts HARDCORE = new DeathFacts(12, "minecraft:overworld", 10.5, -3.0, 20.25, true, null);

    private final TaskEventLog events = new TaskEventLog();
    private final DeathRecovery recovery = new DeathRecovery(events);

    @Test
    void deathHangsTheQuestionOnceWithFacts() {
        recovery.onDeath(FACTS, true);

        Question question = recovery.pendingQuestion();
        assertNotNull(question, "死亡要挂出问题");
        assertEquals(Question.Reason.CHOOSE_ONE, question.reason());
        assertTrue(question.text().contains("分数 12"), "问题带死亡事实：" + question.text());
        assertTrue(question.text().contains("minecraft:overworld"), "问题带维度：" + question.text());
        assertFalse(question.text().contains("死因"), "没读到死因不编：" + question.text());
        assertEquals(List.of("respawn", "cancel_goal"), optionIds(question));

        // 继续死着：同一个死亡过程不重复挂。
        recovery.onDeath(FACTS, true);
        assertSameQuestion(question);
    }

    @Test
    void ordinaryWorldRespawnsByItselfAfterAGlance() {
        // 实机（全量测试 10-12）：等 LLM 想一轮再点重生，回去捡尸体时掉落物已经消失。
        recovery.onDeath(FACTS, true);
        assertFalse(recovery.autoRespawnDue(100), "刚死：先等一眼");
        assertFalse(recovery.autoRespawnDue(100 + DeathRecovery.AUTO_RESPAWN_TICKS - 1));
        assertTrue(recovery.autoRespawnDue(100 + DeathRecovery.AUTO_RESPAWN_TICKS), "到点没人选：直接点重生");
        long id = recovery.decisionRun().orElseThrow().id();
        recovery.applied(recovery.answer(id, "respawn"), true, true);
        assertTrue(recovery.decisionRun().orElseThrow().result().summary().contains("直接点了重生"));
        assertFalse(recovery.autoRespawnDue(500), "已经点过：不再重复");
    }

    @Test
    void hardcoreNeverRespawnsByItself() {
        recovery.onDeath(HARDCORE, true);
        recovery.autoRespawnDue(0);
        assertFalse(recovery.autoRespawnDue(10_000), "极限模式只能旁观：留给 LLM 选");
    }

    @Test
    void comingBackIsOnlyOfferedWhileConnected() {
        recovery.onDeath(FACTS, false);

        assertEquals(List.of("cancel_goal"), optionIds(recovery.pendingQuestion()),
                "连接不在时回不去，只能取消目标");
    }

    @Test
    void hardcoreOffersSpectateInsteadOfRespawn() {
        // 极限模式死了不能重生：死亡界面上的按钮是旁观世界，发的是同一个请求，服务器切成旁观。
        recovery.onDeath(HARDCORE, true);

        assertEquals(List.of("spectate", "cancel_goal"), optionIds(recovery.pendingQuestion()));
    }

    @Test
    void answeringConsumesTheQuestionAndExecutes() throws InterruptedException {
        recovery.onDeath(FACTS, true);
        long id = recovery.decisionRun().orElseThrow().id();

        assertEquals(DeathRecovery.Choice.RESPAWN, recovery.answer(id, "respawn"));
        assertNull(recovery.pendingQuestion(), "答复后问题已消费");

        // 请求发出去了：本轮了结，决策记录定下结果，事件流里有执行结果。
        recovery.applied(DeathRecovery.Choice.RESPAWN, true);
        GoalRun decision = recovery.decisionRun().orElseThrow();
        assertTrue(decision.result().summary().contains("重生"), decision.result().summary());
        assertEquals(TaskEvent.Kind.DEATH_RECOVERY_APPLIED, latestEvent().kind());
        assertEquals(id, latestEvent().goalRunId());
    }

    @Test
    void failedExecutionHangsTheSameQuestionAgain() {
        recovery.onDeath(FACTS, true);
        long id = recovery.decisionRun().orElseThrow().id();
        String text = recovery.pendingQuestion().text();
        recovery.answer(id, "respawn");

        // 请求没发出去：同一个问题按原文重新挂上，不吞答复。
        recovery.applied(DeathRecovery.Choice.RESPAWN, false);
        assertNotNull(recovery.pendingQuestion(), "失败要重新挂问题");
        assertEquals(text, recovery.pendingQuestion().text(), "重新挂的是同一个问题");
        assertEquals(id, recovery.decisionRun().orElseThrow().id(), "还是同一条决策记录");

        // 重挂之后再答一次，这次成了，本轮了结。
        assertEquals(DeathRecovery.Choice.RESPAWN, recovery.answer(id, "respawn"));
        recovery.applied(DeathRecovery.Choice.RESPAWN, true);
        assertNull(recovery.pendingQuestion());
    }

    @Test
    void lateDuplicateAnswerDoesNotLandOnTheConsumedQuestion() {
        recovery.onDeath(FACTS, true);
        long id = recovery.decisionRun().orElseThrow().id();
        recovery.answer(id, "cancel_goal");
        recovery.applied(DeathRecovery.Choice.CANCEL_GOAL, true);

        // 本轮还没回到活体（死亡屏幕留给人），决策记录还在，但问题已经消费掉：
        // 迟到的重复答复如实报错，不悄悄当没听见，也不落到别的问题上。
        assertThrows(GoalRunTable.WrongGoalRunState.class, () -> recovery.answer(id, "respawn"));

        // 别的编号照常按"不在表里"报，不与目标运行混淆。
        assertThrows(GoalRunTable.UnknownGoalRun.class, () -> recovery.answer(id - 1, "respawn"));
    }

    @Test
    void backAliveClearsThisRoundSoTheNextDeathHangsAFreshQuestion() {
        recovery.onDeath(FACTS, true);
        long firstId = recovery.decisionRun().orElseThrow().id();
        recovery.answer(firstId, "respawn");
        recovery.applied(DeathRecovery.Choice.RESPAWN, true);
        recovery.backAlive();

        assertFalse(recovery.owns(firstId), "本轮决策已经丢掉");
        recovery.onDeath(FACTS, true);
        long secondId = recovery.decisionRun().orElseThrow().id();
        assertTrue(secondId != firstId, "下次死亡是一条新的决策记录");
        assertNotNull(recovery.pendingQuestion());
    }

    @Test
    void cancelTaskChoiceReportsItself() {
        recovery.onDeath(FACTS, true);
        long id = recovery.decisionRun().orElseThrow().id();

        assertEquals(DeathRecovery.Choice.CANCEL_GOAL, recovery.answer(id, "cancel_goal"));
        recovery.applied(DeathRecovery.Choice.CANCEL_GOAL, true);
        assertTrue(recovery.decisionRun().orElseThrow().result().summary().contains("取消"),
                "结果说清取消了任务");
    }

    @Test
    void questionIsVisibleOnTheEventStream() throws InterruptedException {
        recovery.onDeath(FACTS, true);

        TaskEvent event = latestEvent();
        assertEquals(TaskEvent.Kind.ASKED, event.kind());
        assertEquals(recovery.decisionRun().orElseThrow().id(), event.goalRunId());
        assertTrue(event.message().contains("角色死了"), event.message());
    }

    @Test
    void describeFollowsTheQuestionLifecycle() {
        // 挂着问题在等回答；答复并执行后，说明要说清已答复以及执行了什么——
        // 这是按编号查"此刻在做什么"时给 LLM 看的话。
        recovery.onDeath(FACTS, true);
        long id = recovery.decisionRun().orElseThrow().id();
        assertTrue(recovery.describe().contains("等回答"), recovery.describe());

        recovery.answer(id, "respawn");
        recovery.applied(DeathRecovery.Choice.RESPAWN, true);
        String described = recovery.describe();
        assertTrue(described.contains("已答复"), described);
        assertTrue(described.contains("重生"), described);
    }

    @Test
    void decisionIdNeverCollidesWithEventsThatBelongToNoGoal() {
        // 与目标无关的事件记在 NO_GOAL 上；决策编号要和它分开，宿主按决策编号读事件时才只拿到这条决策的。
        recovery.onDeath(FACTS, true);

        long id = recovery.decisionRun().orElseThrow().id();
        assertTrue(id < 0, "决策编号是负数，和目标运行的正数编号分开");
        assertNotEquals(TaskEventLog.NO_GOAL, id);
    }

    @Test
    void revivalWithoutAnswerEndsOnlyThePendingQuestion() throws InterruptedException {
        recovery.onDeath(FACTS, true);
        long id = recovery.decisionRun().orElseThrow().id();
        recovery.backAlive();
        assertEquals(TaskEvent.Kind.FINISHED, latestEvent().kind());
        assertEquals(id, latestEvent().goalRunId());

        // 自动重生已发出选择结果，回到活体时不再补一次结束。
        recovery.onDeath(FACTS, true);
        recovery.applied(recovery.answer(recovery.decisionRun().orElseThrow().id(), "respawn"), true, true);
        recovery.backAlive();
        assertEquals(TaskEvent.Kind.DEATH_RECOVERY_APPLIED, latestEvent().kind());
    }

    private List<String> optionIds(Question question) {
        return question.options().stream().map(Question.Option::id).toList();
    }

    private void assertSameQuestion(Question expected) {
        assertEquals(expected, recovery.pendingQuestion());
    }

    private TaskEvent latestEvent() throws InterruptedException {
        var page = events.read(null, 0, OptionalLong.empty(), 256, 0);
        return page.events().get(page.events().size() - 1);
    }
}
