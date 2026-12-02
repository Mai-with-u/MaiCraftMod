// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.interaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assertions;

/**
 * 组合确认的结算顺序：任一匹配即通过，还有等待项就继续等，全部结束才综合未生效或不一致；
 * 已拥有服务器发来的新实体证据时不再多等稳定刻。
 * 挖掉含水方块留下原液体的替换判定表依赖注册的原版方块，放到带离线引导的实机验收里核。
 */
class InteractionConfirmationTest {

    @BeforeAll
    static void bootMinecraft() {
        // 刷完判定表要比较真实方块状态，先把原版注册表备好。
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void brushedRevealWaitsForTheSuspiciousLookAndPassesOnThePlainBlock() {
        // 还是可疑的沙子：接着刷，不算做成。
        var suspicious = Blocks.SUSPICIOUS_SAND.defaultBlockState();
        assertEquals(InteractionConfirmation.Verdict.PENDING,
                InteractionConfirmation.brushedRevealVerdict(suspicious, suspicious));
        // 刷完：整格换成普通沙子，算做成。
        assertEquals(InteractionConfirmation.Verdict.APPLIED,
                InteractionConfirmation.brushedRevealVerdict(suspicious, Blocks.SAND.defaultBlockState()));
        // 被人挖掉变成空气：不算刷完，等不到的结局由按住动作按目标消失收场。
        assertEquals(InteractionConfirmation.Verdict.PENDING,
                InteractionConfirmation.brushedRevealVerdict(suspicious, Blocks.AIR.defaultBlockState()));
    }

    @Test
    void anyOfPassesOnTheFirstAppliedAndWaitsWhileAnythingIsPending() {
        InteractionConfirmation applied = c -> InteractionConfirmation.Verdict.APPLIED;
        InteractionConfirmation notApplied = c -> InteractionConfirmation.Verdict.NOT_APPLIED;
        InteractionConfirmation diverged = c -> InteractionConfirmation.Verdict.DIVERGED;
        assertEquals(InteractionConfirmation.Verdict.APPLIED,
                InteractionConfirmation.anyOf(notApplied, applied).observe(null));
        assertEquals(InteractionConfirmation.Verdict.PENDING,
                InteractionConfirmation.anyOf(notApplied, c -> InteractionConfirmation.Verdict.PENDING).observe(null));
        assertEquals(InteractionConfirmation.Verdict.NOT_APPLIED,
                InteractionConfirmation.anyOf(notApplied, notApplied).observe(null));
        assertEquals(InteractionConfirmation.Verdict.DIVERGED,
                InteractionConfirmation.anyOf(diverged, diverged).observe(null));
    }

    @Test
    void anyOfRejectsAnEmptyConditionList() {
        Assertions.assertThrows(IllegalArgumentException.class,
                InteractionConfirmation::anyOf);
    }

    @Test
    void expiresAsNotAppliedFlagsTheExpiryAndForwardsTheChecks() {
        // 挂上「过期即没生效」后观察结论原样转达，稳定刻数等其余核对也不变。
        InteractionConfirmation evidence = InteractionConfirmation.serverObservedEntity(
                c -> InteractionConfirmation.Verdict.APPLIED);
        InteractionConfirmation wrapped = InteractionConfirmation.expiresAsNotApplied(evidence);
        assertEquals(InteractionConfirmation.Verdict.APPLIED, wrapped.observe(null));
        assertEquals(1, wrapped.stableTicksRequired(), "转达被包条件自己的稳定刻数");
        assertTrue(wrapped.expiryMeansNotApplied(), "确认窗等到过期而证据一样都没出现时按没生效收场");
    }

    @Test
    void serverObservedEntitySkipsTheDwell() {
        InteractionConfirmation evidence = c -> InteractionConfirmation.Verdict.APPLIED;
        assertEquals(2, evidence.stableTicksRequired(), "普通观察默认要连续两刻稳定");
        assertEquals(1, InteractionConfirmation.serverObservedEntity(evidence).stableTicksRequired(),
                "已拥有服务器发来的新实体证据时，不再多等一次稳定刻");
        assertTrue(InteractionConfirmation.pending().observe(null) == InteractionConfirmation.Verdict.PENDING);
    }

    @Test
    void strikeVerdictConfirmsOnAnyHitEvidence() {
        var verdict = InteractionConfirmation.Verdict.APPLIED;
        assertEquals(verdict, InteractionConfirmation.strikeVerdict(false, 20.0f, 20.0f, 0, 0, 1.0f),
                "目标死了算命中");
        assertEquals(verdict, InteractionConfirmation.strikeVerdict(true, 12.0f, 20.0f, 0, 0, 1.0f),
                "血量比出手前低算命中");
        assertEquals(verdict, InteractionConfirmation.strikeVerdict(true, 20.0f, 20.0f, 5, 0, 1.0f),
                "受击红闪算命中");
    }

    @Test
    void strikeVerdictConfirmsOnSwingWhenHitEvidenceIsMissing() {
        // 挥击已发生（攻击充能被这次出手清零，出手门槛是 0.95，恢复又远慢于确认窗）也算出手成立；
        // 充能还在出手线以上说明这一刀还没挥出去，继续等。
        assertEquals(InteractionConfirmation.Verdict.APPLIED,
                InteractionConfirmation.strikeVerdict(true, 20.0f, 20.0f, 0, 0, 0.8f));
        assertEquals(InteractionConfirmation.Verdict.PENDING,
                InteractionConfirmation.strikeVerdict(true, 20.0f, 20.0f, 0, 0, 1.0f));
    }

    @Test
    void strikeVerdictIgnoresAFlashThatWasAlreadyFading() {
        // 出手前目标就在红闪（刚被别人打过），之后还在倒数：不是这一刀的证据，充能也还满着，继续等。
        assertEquals(InteractionConfirmation.Verdict.PENDING,
                InteractionConfirmation.strikeVerdict(true, 20.0f, 20.0f, 5, 8, 1.0f));
        // 重新闪起来（比出手前长）才算这一刀打中。
        assertEquals(InteractionConfirmation.Verdict.APPLIED,
                InteractionConfirmation.strikeVerdict(true, 20.0f, 20.0f, 10, 8, 1.0f));
    }

    @Test
    void menuChangedVerdictIgnoresFallbackToPlayerInventory() {
        // 旧窗编号 18 异步关回玩家默认背包（编号 0）只是在退场，绝不算新容器已点开。
        assertEquals(InteractionConfirmation.Verdict.PENDING,
                InteractionConfirmation.menuChangedVerdict(18, 0, true),
                "旧界面关闭退回玩家默认背包时不得误判为 APPLIED");
        assertEquals(InteractionConfirmation.Verdict.PENDING,
                InteractionConfirmation.menuChangedVerdict(18, 18, false),
                "还停在旧界面编号时继续等");
        assertEquals(InteractionConfirmation.Verdict.APPLIED,
                InteractionConfirmation.menuChangedVerdict(18, 19, false),
                "切到非玩家背包的新界面编号才算点开生效");
        assertEquals(InteractionConfirmation.Verdict.PENDING,
                InteractionConfirmation.menuChangedVerdict(0, 0, true),
                "从玩家默认背包出发仍停在背包时继续等");
        assertEquals(InteractionConfirmation.Verdict.APPLIED,
                InteractionConfirmation.menuChangedVerdict(0, 19, false),
                "从玩家默认背包成功打开新容器界面算生效");
    }
}
