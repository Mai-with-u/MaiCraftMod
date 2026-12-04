// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.interaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.game.menu.MenuActions;
import org.maiwithu.maicraft.game.menu.ServerBotMenuActions;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.game.player.StandingFacing;
import org.maiwithu.maicraft.game.world.KeepInventoryRule;

/**
 * 纯服务端游戏执行端离线单测：
 * 验证 {@link PlayerContext} 客户端默认方法回退、{@link PendingInteraction} 脱离客户端玩家类仍按
 * {@code gameTick()} 与双端玩家引用登记与结算，以及 {@link KeepInventoryRule#forServer} 实时读取规则。
 */
class ServerBotExecutionTest {

    @Test
    void 玩家上下文客户端方法默认安全返回空值与零刻() {
        MinimalServerContext context = new MinimalServerContext(42L);

        assertNull(context.localPlayer());
        assertNull(context.level());
        assertNull(context.connection());
        assertEquals(0L, context.clientTick());
        assertEquals(42L, context.gameTick());
        assertNull(context.player());
        assertNull(context.gameLevel());
        assertNull(context.deathFacts());
    }

    @Test
    void 待确认交互在纯服务端上下文下按逻辑刻记录期限与同玩家校验() {
        AtomicLong tick = new AtomicLong(100L);
        MinimalServerContext context = new MinimalServerContext(tick);
        PendingInteraction pending = new PendingInteraction(
                PendingInteraction.Kind.USE_ITEM,
                context,
                10,
                1,
                ctx -> InteractionConfirmation.Outcome.APPLIED,
                null,
                null);

        assertEquals(100L, pending.submittedTick());
        assertEquals(110L, pending.deadlineTick());
        assertTrue(pending.fromSamePlayer(context));
        assertFalse(pending.terminal());
        assertEquals(PendingInteraction.Status.PENDING, pending.status());

        pending.finish(PendingInteraction.Status.CONFIRMED_APPLIED, "服务端已确认");
        assertTrue(pending.terminal());
        assertEquals(PendingInteraction.Status.CONFIRMED_APPLIED, pending.status());
        assertEquals("服务端已确认", pending.detail());
    }

    @Test
    void 服务端死亡不掉落读取实现实时反映世界规则开关() {
        AtomicBoolean keepInventoryEnabled = new AtomicBoolean(false);
        KeepInventoryRule rule = KeepInventoryRule.forServer(keepInventoryEnabled::get);

        assertEquals(KeepInventoryRule.Reading.OFF, rule.read());

        keepInventoryEnabled.set(true);
        assertEquals(KeepInventoryRule.Reading.ON, rule.read());
    }

    @Test
    void 服务端破坏进度换算裂纹阶段与完成阈值() {
        assertEquals(-1, ServerBotInteractionSender.destroyStage(0.0F));
        assertEquals(-1, ServerBotInteractionSender.destroyStage(-0.1F));
        assertEquals(-1, ServerBotInteractionSender.destroyStage(Float.NaN));
        assertEquals(0, ServerBotInteractionSender.destroyStage(0.05F));
        assertEquals(5, ServerBotInteractionSender.destroyStage(0.55F));
        assertEquals(9, ServerBotInteractionSender.destroyStage(0.99F));
        assertEquals(9, ServerBotInteractionSender.destroyStage(1.5F));

        assertFalse(ServerBotInteractionSender.breakCompleted(0.99F));
        assertFalse(ServerBotInteractionSender.breakCompleted(Float.NaN));
        assertTrue(ServerBotInteractionSender.breakCompleted(1.0F));
        assertTrue(ServerBotInteractionSender.breakCompleted(1.2F));
    }

    @Test
    void 攻击充能与同目标攻击幂等在纯服务端上下文按游戏刻计算() {
        AtomicLong tick = new AtomicLong(200L);
        MinimalServerContext context = new MinimalServerContext(tick);
        // 角色实体为空时攻击充能按够格处理，不触发客户端本地玩家访问。
        assertEquals(0, AttackCharge.ticksToReady(context));
        assertTrue(AttackCharge.ready(context));

        PendingInteraction attack = new PendingInteraction(
                PendingInteraction.Kind.ATTACK_ENTITY,
                context,
                10,
                1,
                ctx -> InteractionConfirmation.Outcome.PENDING,
                null,
                null);
        attack.attachAttackTarget(77);
        assertTrue(ServerBotInteractionSender.sameTargetAttackAwaiting(attack, context, 77));
        assertFalse(ServerBotInteractionSender.sameTargetAttackAwaiting(attack, context, 88));

        tick.set(210L);
        assertFalse(ServerBotInteractionSender.sameTargetAttackAwaiting(attack, context, 77),
                "超过截止游戏刻后不再视为同目标等待中");
    }

    @Test
    void 服务端交互按结果与持用状态决定第三人称挥手广播() {
        // 方块放置、开箱、去皮、钓鱼甩竿在服务端均返回 sidedSuccess(false)=CONSUME 且未进入持续持用，必须挥手。
        assertTrue(ServerBotInteractionSender.shouldSwingOnServer(InteractionResult.SUCCESS, false));
        assertTrue(ServerBotInteractionSender.shouldSwingOnServer(InteractionResult.SUCCESS_NO_ITEM_USED, false));
        assertTrue(ServerBotInteractionSender.shouldSwingOnServer(InteractionResult.CONSUME, false));
        assertTrue(ServerBotInteractionSender.shouldSwingOnServer(InteractionResult.CONSUME_PARTIAL, false));

        // 进食、喝药、举盾、刷子进入持续持用且返回 CONSUME 时不挥手，保留原版抬手持用动画。
        assertFalse(ServerBotInteractionSender.shouldSwingOnServer(InteractionResult.CONSUME, true));
        assertFalse(ServerBotInteractionSender.shouldSwingOnServer(InteractionResult.CONSUME_PARTIAL, true));
        assertTrue(ServerBotInteractionSender.shouldSwingOnServer(InteractionResult.SUCCESS, true));

        // 未消费动作与空结果一律不挥手。
        assertFalse(ServerBotInteractionSender.shouldSwingOnServer(InteractionResult.PASS, false));
        assertFalse(ServerBotInteractionSender.shouldSwingOnServer(InteractionResult.FAIL, false));
        assertFalse(ServerBotInteractionSender.shouldSwingOnServer(null, false));
    }

    @Test
    void 同刻先查询为等待后变为生效时服务端交互立即当刻终结无竞态() {
        AtomicLong tick = new AtomicLong(300L);
        MinimalServerContext context = new MinimalServerContext(tick);
        AtomicReference<InteractionConfirmation.Outcome> outcome =
                new AtomicReference<>(InteractionConfirmation.Outcome.PENDING);
        ServerBotInteractionSender sender = new ServerBotInteractionSender(new ServerBotMenuActions());

        PendingInteraction pending = new PendingInteraction(
                PendingInteraction.Kind.USE_BLOCK,
                context,
                10,
                1,
                ctx -> outcome.get(),
                null,
                null);

        // 第 300 刻首次 poll 观察到 PENDING（会记录当前刻为重置刻号），随后同刻服务端结算完成变为 APPLIED。
        sender.poll(context, pending);
        assertFalse(pending.terminal());

        outcome.set(InteractionConfirmation.Outcome.APPLIED);
        sender.poll(context, pending);
        assertTrue(pending.terminal(), "服务端权威确认成立时必须在当刻直接终结，不受同刻前序 poll 阻塞");
        assertEquals(PendingInteraction.Status.CONFIRMED_APPLIED, pending.status());
    }

    /** 仅实现服务端公共接口的最小玩家上下文替身，不引用任何客户端类。 */
    private static final class MinimalServerContext implements PlayerContext {
        private final AtomicLong tick;
        private final Object token = new Object();

        private MinimalServerContext(long fixedTick) {
            this(new AtomicLong(fixedTick));
        }

        private MinimalServerContext(AtomicLong tick) {
            this.tick = tick;
        }

        @Override public Player player() { return null; }
        @Override public Level gameLevel() { return null; }
        @Override public Object sessionToken() { return token; }
        @Override public long gameTick() { return tick.get(); }
        @Override public PlayerInput input() { return null; }
        @Override public InteractionSender interactionSender() { return null; }
        @Override public MenuActions menuActions() { return null; }
        @Override public boolean isCurrent() { return true; }
        @Override public boolean canInteractThisTick() { return true; }
        @Override public boolean tryClaimInteraction() { return true; }
        @Override public StandingFacing standingFacing() { return new StandingFacing(); }
        @Override public long mainHandHeldSince() { return 0L; }
        @Override public long respawns() { return 0L; }
    }
}
