// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.player;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

import org.maiwithu.maicraft.game.ClientHooks;
import org.maiwithu.maicraft.game.interaction.InteractionSender;
import org.maiwithu.maicraft.game.menu.MenuActions;

/**
 * {@link PlayerContext} 的每刻实现：保存这一刻的具体玩家、世界与连接，
 * 是否仍然有效、本刻还能不能动手，都回到创建它的 {@link PlayerControlBoundary} 核对。
 */
final class DefaultPlayerContext implements PlayerContext {
    private final PlayerControlBoundary owner;
    private final LocalPlayer player;
    private final ClientLevel level;
    private final ClientPacketListener connection;
    private final InteractionSender interactionSender;
    private final MenuActions menuActions;
    // 背包视图只包住当刻玩家对象，随上下文一起过期；读它没有副作用，不用等控制权。
    private final BackpackView backpack;
    private final long playerEpoch;
    private final long controlRevision;
    private final long tickRevision;
    private final boolean permitsNativeActions;

    DefaultPlayerContext(
            PlayerControlBoundary owner,
            LocalPlayer player,
            ClientLevel level,
            ClientPacketListener connection,
            InteractionSender interactionSender,
            MenuActions menuActions,
            long playerEpoch,
            long controlRevision,
            long tickRevision,
            boolean permitsNativeActions) {
        this.owner = owner;
        this.player = player;
        this.level = level;
        this.connection = connection;
        this.interactionSender = interactionSender;
        this.menuActions = menuActions;
        this.backpack = new ClientBackpackView(player);
        this.playerEpoch = playerEpoch;
        this.controlRevision = controlRevision;
        this.tickRevision = tickRevision;
        this.permitsNativeActions = permitsNativeActions;
    }

    @Override public LocalPlayer localPlayer() { return player; }
    // 双端通用入口在客户端实现中直接交出当刻本地玩家、客户端世界、网络连接与刻号。
    @Override public Player player() { return player; }
    @Override public ClientLevel level() { return level; }
    @Override public Level gameLevel() { return level; }
    @Override public ClientPacketListener connection() { return connection; }
    @Override public Object sessionToken() { return connection; }
    @Override public PlayerInput input() { return owner.input(); }
    @Override public long respawns() { return owner.respawns(); }
    // 服务器开启立即重生时客户端不弹死亡界面，由这里如实转告控制循环。
    @Override public boolean showsDeathScreen() { return player.shouldShowDeathScreen(); }
    // 背包发来没有由控制边界按身体记账：这具身体自己的那一包到了才算，旧身体收到过不算。
    @Override public boolean backpackReceived() { return owner.backpackReceived(player); }
    // 两个动手入口在启动时接进控制边界；没有接上之前上下文如实交出 null，由调用方等待接入。
    @Override public InteractionSender interactionSender() { return interactionSender; }
    @Override public MenuActions menuActions() { return menuActions; }
    @Override public BackpackView backpack() { return backpack; }
    @Override public long clientTick() { return tickRevision; }
    @Override public long gameTick() { return tickRevision; }
    @Override public boolean isCurrent() { return owner.isCurrent(this); }

    /** 这一刻开始时自动化是否拥有控制权、且上下文仍属于本刻；按住使用键的投影续期只看这个，不占用交互机会。 */
    boolean permitsNativeActions() { return permitsNativeActions && isCurrent(); }

    // 能不能动手要同时满足三条：上下文属于本刻、这一刻开始时自动化就拥有控制权且现在仍拥有（F8 已归还就不行）、
    // 本刻还没出过手。控制权在本刻刚换过手时，控制边界已把本刻的机会标成用过。
    @Override public boolean canInteractThisTick() {
        return permitsNativeActions() && owner.input().automationOwnsControls() && owner.mutationAvailable(this);
    }

    // 最近一次真的出手的刻号由控制边界记账：每刻新建的上下文只是转问它。
    @Override public long lastInteractionTick() { return owner.lastClaimedTick(); }

    // 主手拿上的时刻由控制边界跨刻记账：这一刻里刚换的，边界按此刻的主手与这一刻开头记的那件比出来。
    @Override public long mainHandHeldSince() { return owner.mainHandHeldSince(player); }

    // 站定朝向由控制边界跨刻保管：闲着转头看东西时，观察与方向目标仍按站定时朝的方向算。
    @Override public float facingYaw() { return owner.standingFacing().facing(player.getYRot()); }
    @Override public StandingFacing standingFacing() { return owner.standingFacing(); }

    @Override public boolean tryClaimInteraction() {
        if (!canInteractThisTick()) return false;
        owner.claimMutation(this);
        return true;
    }

    /** 本刻的玩家与控制权版本；交互轨的端口用它核对确认仍然属于同一次操作。 */
    long playerEpoch() { return playerEpoch; }
    long controlRevision() { return controlRevision; }

    // 死亡现场的可见事实：分数与位置此刻读得到就直接给；死因读死亡包里记下的那句，只认五秒内收到的，
    // 不把上一回的死因安到这一回头上。
    @Override public DeathFacts deathFacts() {
        ClientHooks.DeathMessage message = ClientHooks.lastDeathMessage();
        String cause = message != null && Math.abs(level.getGameTime() - message.gameTime()) <= DEATH_MESSAGE_FRESH_TICKS
                ? message.text() : null;
        return new DeathFacts(player.getScore(), level.dimension().location().toString(),
                player.getX(), player.getY(), player.getZ(), level.getLevelData().isHardcore(), cause);
    }

    /** 死亡包里的死因多久内算这一回的（刻）。 */
    private static final long DEATH_MESSAGE_FRESH_TICKS = 100;

}
