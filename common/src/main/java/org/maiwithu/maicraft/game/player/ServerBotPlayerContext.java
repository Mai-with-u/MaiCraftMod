// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.player;

import java.util.Objects;
import java.util.function.LongConsumer;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;

import org.maiwithu.maicraft.game.interaction.InteractionSender;
import org.maiwithu.maicraft.game.menu.MenuActions;

/**
 * 纯服务端角色的每刻 {@link PlayerContext} 实现：封装本刻在线的 {@link ServerPlayer}、{@link ServerLevel}、
 * 会话令牌、移动输入、交互提交端、菜单操作端、站定朝向与每刻单次交互机会认领，不依赖任何仅客户端类。
 */
public final class ServerBotPlayerContext implements PlayerContext {

    private final ServerPlayer player;
    private final ServerLevel level;
    private final Object sessionToken;
    private final PlayerInput input;
    private final InteractionSender interactionSender;
    private final MenuActions menuActions;
    private final BackpackView backpack;
    private final StandingFacing standingFacing;
    private final long mainHandHeldSince;
    private final long gameTick;
    private final long respawns;
    private final LongConsumer onInteractionClaimed;
    private long lastInteractionTick;
    private boolean interactionClaimed;
    private boolean current = true;

    /**
     * 为当前服务端刻构造一份角色上下文。
     *
     * @param player               本刻在线的服务端角色实体
     * @param level                本刻角色所在的服务端世界
     * @param sessionToken         本趟会话的不透明标识，换会话或重新唤醒后变更
     * @param input                服务端移动与平滑视角输入入口
     * @param interactionSender    服务端交互提交入口
     * @param menuActions          服务端容器菜单操作入口
     * @param standingFacing       跨刻保存的站定朝向（为看东西转头时保持原朝向）
     * @param mainHandHeldSince    主手当前物品种类开始持有的服务端刻号
     * @param gameTick             本刻的服务端游戏刻号
     * @param lastInteractionTick  此前最近一次占用交互机会的服务端刻号
     * @param respawns             本趟会话累计死亡重生次数
     * @param onInteractionClaimed 本刻成功占用唯一一次交互机会时的回调，用于更新跨刻最近交互刻号
     */
    public ServerBotPlayerContext(
            ServerPlayer player,
            ServerLevel level,
            Object sessionToken,
            PlayerInput input,
            InteractionSender interactionSender,
            MenuActions menuActions,
            StandingFacing standingFacing,
            long mainHandHeldSince,
            long gameTick,
            long lastInteractionTick,
            long respawns,
            LongConsumer onInteractionClaimed) {
        this.player = Objects.requireNonNull(player, "player");
        this.level = Objects.requireNonNull(level, "level");
        this.sessionToken = Objects.requireNonNull(sessionToken, "sessionToken");
        this.input = Objects.requireNonNull(input, "input");
        this.interactionSender = interactionSender;
        this.menuActions = menuActions;
        this.backpack = new ClientBackpackView(player);
        this.standingFacing = standingFacing;
        this.mainHandHeldSince = mainHandHeldSince;
        this.gameTick = gameTick;
        this.lastInteractionTick = lastInteractionTick;
        this.respawns = Math.max(0L, respawns);
        this.onInteractionClaimed = onInteractionClaimed == null ? ignored -> {} : onInteractionClaimed;
    }

    /** 返回本刻的服务端玩家实体。 */
    public ServerPlayer serverPlayer() {
        return player;
    }

    /** 返回本刻所在的服务端世界。 */
    public ServerLevel serverLevel() {
        return level;
    }

    /** 将本刻上下文标记为过期，防止旧任务跨刻误用过期上下文提交操作。 */
    public void expire() {
        current = false;
    }

    @Override public Player player() { return player; }

    @Override public Level gameLevel() { return level; }

    @Override public Object sessionToken() { return sessionToken; }

    @Override public PlayerInput input() { return input; }

    @Override public InteractionSender interactionSender() { return interactionSender; }

    @Override public MenuActions menuActions() { return menuActions; }

    @Override public BackpackView backpack() { return backpack; }

    @Override public long gameTick() { return gameTick; }

    @Override public boolean isCurrent() { return current && !player.isRemoved(); }

    // 每刻只开放一次交互机会，且要求上下文仍有效、角色未被移除且自动化持有控制权。
    @Override public boolean canInteractThisTick() {
        return isCurrent() && !interactionClaimed && input.automationOwnsControls();
    }

    @Override public boolean tryClaimInteraction() {
        if (!canInteractThisTick()) {
            return false;
        }
        interactionClaimed = true;
        lastInteractionTick = gameTick;
        onInteractionClaimed.accept(gameTick);
        return true;
    }

    @Override public long lastInteractionTick() { return lastInteractionTick; }

    @Override public float facingYaw() {
        return standingFacing == null ? player.getYRot() : standingFacing.facing(player.getYRot());
    }

    @Override public StandingFacing standingFacing() { return standingFacing; }

    @Override public long mainHandHeldSince() { return mainHandHeldSince; }

    @Override public long respawns() { return respawns; }

    // 服务端根据世界规则判断是否弹死亡界面：开启立即重生时不弹出死亡界面。
    @Override public boolean showsDeathScreen() {
        return !level.getGameRules().getBoolean(GameRules.RULE_DO_IMMEDIATE_RESPAWN);
    }

    // 服务端权威读取死亡现场事实：分数、维度、位置、极限模式与战斗追踪器里的死亡原因。
    @Override public DeathFacts deathFacts() {
        String cause = null;
        if (player.isDeadOrDying()) {
            try {
                String text = player.getCombatTracker().getDeathMessage().getString();
                if (text != null && !text.isBlank()) {
                    cause = text;
                }
            } catch (RuntimeException ignored) {
                // 战斗追踪器没有可用死因时保持 null，不编造死因。
            }
        }
        return new DeathFacts(
                player.getScore(),
                level.dimension().location().toString(),
                player.getX(),
                player.getY(),
                player.getZ(),
                level.getLevelData().isHardcore(),
                cause);
    }
}
