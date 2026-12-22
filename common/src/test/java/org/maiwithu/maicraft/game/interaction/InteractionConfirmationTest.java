// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.interaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assertions;

/**
 * 组合确认的结算顺序：任一匹配即通过，还有等待项就继续等，全部结束才综合未生效或不一致；
 * 已拥有服务器发来的新实体证据时不再多等稳定刻。
 * 挖掉含水方块留下原液体的替换判断表依赖注册的原版方块，放到带离线引导的实机验收里核。
 */
class InteractionConfirmationTest {

    @BeforeAll
    static void bootMinecraft() {
        // 刷完判断表要比较真实方块状态，先把原版注册表备好。
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void brushedRevealWaitsForTheSuspiciousLookAndPassesOnThePlainBlock() {
        // 还是可疑的沙子：接着刷，不算做成。
        var suspicious = Blocks.SUSPICIOUS_SAND.defaultBlockState();
        assertEquals(InteractionConfirmation.Outcome.PENDING,
                InteractionConfirmation.brushedRevealOutcome(suspicious, suspicious));
        // 刷完：整格换成普通沙子，算做成。
        assertEquals(InteractionConfirmation.Outcome.APPLIED,
                InteractionConfirmation.brushedRevealOutcome(suspicious, Blocks.SAND.defaultBlockState()));
        // 被人挖掉变成空气：不算刷完，等不到的结局由按住动作按目标消失收场。
        assertEquals(InteractionConfirmation.Outcome.PENDING,
                InteractionConfirmation.brushedRevealOutcome(suspicious, Blocks.AIR.defaultBlockState()));
    }

    @Test
    void anyOfPassesOnTheFirstAppliedAndWaitsWhileAnythingIsPending() {
        InteractionConfirmation applied = c -> InteractionConfirmation.Outcome.APPLIED;
        InteractionConfirmation notApplied = c -> InteractionConfirmation.Outcome.NOT_APPLIED;
        InteractionConfirmation diverged = c -> InteractionConfirmation.Outcome.DIVERGED;
        assertEquals(InteractionConfirmation.Outcome.APPLIED,
                InteractionConfirmation.anyOf(notApplied, applied).observe(null));
        assertEquals(InteractionConfirmation.Outcome.PENDING,
                InteractionConfirmation.anyOf(notApplied, c -> InteractionConfirmation.Outcome.PENDING).observe(null));
        assertEquals(InteractionConfirmation.Outcome.NOT_APPLIED,
                InteractionConfirmation.anyOf(notApplied, notApplied).observe(null));
        assertEquals(InteractionConfirmation.Outcome.DIVERGED,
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
                c -> InteractionConfirmation.Outcome.APPLIED);
        InteractionConfirmation wrapped = InteractionConfirmation.expiresAsNotApplied(evidence);
        assertEquals(InteractionConfirmation.Outcome.APPLIED, wrapped.observe(null));
        assertEquals(1, wrapped.stableTicksRequired(), "转达被包条件自己的稳定刻数");
        assertTrue(wrapped.expiryMeansNotApplied(), "确认窗等到过期而证据一样都没出现时按没生效收场");
    }

    @Test
    void serverObservedEntitySkipsTheDwell() {
        InteractionConfirmation evidence = c -> InteractionConfirmation.Outcome.APPLIED;
        assertEquals(2, evidence.stableTicksRequired(), "普通观察默认要连续两刻稳定");
        assertEquals(1, InteractionConfirmation.serverObservedEntity(evidence).stableTicksRequired(),
                "已拥有服务器发来的新实体证据时，不再多等一次稳定刻");
        assertTrue(InteractionConfirmation.pending().observe(null) == InteractionConfirmation.Outcome.PENDING);
    }

    @Test
    void strikeOutcomeConfirmsOnAnyHitEvidence() {
        var outcome = InteractionConfirmation.Outcome.APPLIED;
        assertEquals(outcome, InteractionConfirmation.strikeOutcome(false, 20.0f, 20.0f, 0, 0, 1.0f),
                "目标死了算命中");
        assertEquals(outcome, InteractionConfirmation.strikeOutcome(true, 12.0f, 20.0f, 0, 0, 1.0f),
                "血量比出手前低算命中");
        assertEquals(outcome, InteractionConfirmation.strikeOutcome(true, 20.0f, 20.0f, 5, 0, 1.0f),
                "受击红闪算命中");
    }

    @Test
    void strikeOutcomeConfirmsOnSwingWhenHitEvidenceIsMissing() {
        // 挥击已发生（攻击充能被这次出手清零，出手门槛是 0.95，恢复又远慢于确认窗）也算出手成立；
        // 充能还在出手线以上说明这一刀还没挥出去，继续等。
        assertEquals(InteractionConfirmation.Outcome.APPLIED,
                InteractionConfirmation.strikeOutcome(true, 20.0f, 20.0f, 0, 0, 0.8f));
        assertEquals(InteractionConfirmation.Outcome.PENDING,
                InteractionConfirmation.strikeOutcome(true, 20.0f, 20.0f, 0, 0, 1.0f));
    }

    @Test
    void strikeOutcomeIgnoresAFlashThatWasAlreadyFading() {
        // 出手前目标就在红闪（刚被别人打过），之后还在倒数：不是这一刀的证据，充能也还满着，继续等。
        assertEquals(InteractionConfirmation.Outcome.PENDING,
                InteractionConfirmation.strikeOutcome(true, 20.0f, 20.0f, 5, 8, 1.0f));
        // 重新闪起来（比出手前长）才算这一刀打中。
        assertEquals(InteractionConfirmation.Outcome.APPLIED,
                InteractionConfirmation.strikeOutcome(true, 20.0f, 20.0f, 10, 8, 1.0f));
    }

    @Test
    void menuChangedOutcomeIgnoresFallbackToPlayerInventory() {
        // 旧窗编号 18 异步关回玩家默认背包（编号 0）只是在退场，绝不算新容器已点开。
        assertEquals(InteractionConfirmation.Outcome.PENDING,
                InteractionConfirmation.menuChangedOutcome(18, 0, true),
                "旧界面关闭退回玩家默认背包时不得误判为 APPLIED");
        assertEquals(InteractionConfirmation.Outcome.PENDING,
                InteractionConfirmation.menuChangedOutcome(18, 18, false),
                "还停在旧界面编号时继续等");
        assertEquals(InteractionConfirmation.Outcome.APPLIED,
                InteractionConfirmation.menuChangedOutcome(18, 19, false),
                "切到非玩家背包的新界面编号才算点开生效");
        assertEquals(InteractionConfirmation.Outcome.PENDING,
                InteractionConfirmation.menuChangedOutcome(0, 0, true),
                "从玩家默认背包出发仍停在背包时继续等");
        assertEquals(InteractionConfirmation.Outcome.APPLIED,
                InteractionConfirmation.menuChangedOutcome(0, 19, false),
                "从玩家默认背包成功打开新容器界面算生效");
    }

    @Test
    void blockEntityDataChangedPassesOnlyWhenTheServerSyncedDifferentData() {
        // 手摇曲柄、置物台这类右键效果只落在方块实体里：服务器把变化整包同步下来才算生效。
        var before = new CompoundTag();
        before.putInt("Speed", 0);
        // 方块实体读不到（还没加载出 BE，或服务器还没同步过）：继续等，不下结论。
        assertEquals(InteractionConfirmation.Outcome.PENDING,
                InteractionConfirmation.blockEntitySyncChangedOutcome(before, null));
        // 数据与出手前一致：这一下还没生效，继续等。
        assertEquals(InteractionConfirmation.Outcome.PENDING,
                InteractionConfirmation.blockEntitySyncChangedOutcome(before, before.copy()));
        // 服务器同步下来的数据变了（曲柄转起来、置物台存货变了）：确认生效。
        var after = before.copy();
        after.putInt("Speed", 32);
        assertEquals(InteractionConfirmation.Outcome.APPLIED,
                InteractionConfirmation.blockEntitySyncChangedOutcome(before, after));
    }
}
