// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap.serverbot;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.world.item.Item;
import org.jetbrains.annotations.Nullable;
import org.maiwithu.maicraft.game.interaction.ServerBotInteractionSender;
import org.maiwithu.maicraft.game.menu.ServerBotMenuActions;
import org.maiwithu.maicraft.game.player.StandingFacing;
import org.maiwithu.maicraft.game.player.ServerBotPlayerContext;
import org.maiwithu.maicraft.server.bot.ServerBotPlayer;

/**
 * 服务端角色的会话进出：同一角色的重新上线复位、唤醒前的权威库刷入、交接与休眠时的离场收尾、
 * 以及当刻角色上下文的建立与失效。会话侧各步用方法引用传入，落盘顺序在
 * {@link ServerBotWorldStoreSequence}；替身实现用于锁定离场收尾顺序的测试。
 */
final class ServerBotWorldSession {

    private final Supplier<Optional<UUID>> configuredBot;
    private final ServerBotPlayerInput input;
    private final ServerBotInteractionSender interactionSender;
    private final ServerBotMenuActions menuActions;
    private final Runnable othersNoticeFlush;
    private final Runnable goalsLeaveWorld;
    private final Runnable goalsEnterWorld;
    private final Runnable reloadFromAuthority;
    private final Runnable handoverFlush;
    private final Runnable journalsSync;
    private final Runnable combatClear;
    private final Runnable sparEnd;
    private final Runnable sensesForget;
    private final Runnable timersClear;
    private final Runnable inputRelease;
    private final Consumer<String> interactionsRevoke;
    private final Consumer<String> menuRevoke;

    // 主线程的 MCP 直行与每刻推进在不同线程读写这两个字段，保持原来的可见性约定。
    private volatile @Nullable ServerBotPlayer currentBot;
    private volatile @Nullable ServerBotPlayerContext activeContext;
    private Object sessionToken = new Object();
    private StandingFacing standingFacing = new StandingFacing();
    private @Nullable Item lastMainHandItem;
    private long mainHandHeldSince;
    private long lastInteractionTick = Long.MIN_VALUE;
    private long respawns;
    private boolean enteredWorld;

    ServerBotWorldSession(
            Supplier<Optional<UUID>> configuredBot, ServerBotPlayerInput input,
            ServerBotInteractionSender interactionSender, ServerBotMenuActions menuActions,
            Runnable othersNoticeFlush, Runnable goalsLeaveWorld, Runnable goalsEnterWorld,
            Runnable reloadFromAuthority, Runnable handoverFlush, Runnable journalsSync,
            Runnable combatClear, Runnable sparEnd, Runnable sensesForget, Runnable timersClear,
            Runnable inputRelease, Consumer<String> interactionsRevoke, Consumer<String> menuRevoke) {
        this.configuredBot = configuredBot;
        this.input = input;
        this.interactionSender = interactionSender;
        this.menuActions = menuActions;
        this.othersNoticeFlush = othersNoticeFlush;
        this.goalsLeaveWorld = goalsLeaveWorld;
        this.goalsEnterWorld = goalsEnterWorld;
        this.reloadFromAuthority = reloadFromAuthority;
        this.handoverFlush = handoverFlush;
        this.journalsSync = journalsSync;
        this.combatClear = combatClear;
        this.sparEnd = sparEnd;
        this.sensesForget = sensesForget;
        this.timersClear = timersClear;
        this.inputRelease = inputRelease;
        this.interactionsRevoke = interactionsRevoke;
        this.menuRevoke = menuRevoke;
    }

    /** 本刻在线的服务端角色与上次不同（或首次上线）时复位会话状态；首次上线先刷入权威库再进世界。 */
    void ensureReady(ServerBotPlayer bot, long tick) {
        if (bot != currentBot) {
            currentBot = bot;
            sessionToken = new Object();
            standingFacing = new StandingFacing();
            lastMainHandItem = null;
            mainHandHeldSince = tick;
            lastInteractionTick = Long.MIN_VALUE;
            combatClear.run();
            sparEnd.run();
            sensesForget.run();
            interactionsRevoke.accept("服务端角色重新上线");
            menuRevoke.accept("服务端角色重新上线");
            if (!enteredWorld) {
                // 服务端角色唤醒上线前先重载权威库到内存缓存，使真人在线期间写入的新地标、档案、预留与吃亏方块立刻生效。
                reloadFromAuthority.run();
                goalsEnterWorld.run();
                enteredWorld = true;
            }
        }
        Item held = bot.getMainHandItem().isEmpty() ? null : bot.getMainHandItem().getItem();
        if (held != lastMainHandItem) {
            lastMainHandItem = held;
            mainHandHeldSince = tick;
        }
    }

    /** 交接与休眠离场的会话侧收尾：先冲掉待通知，再退出世界并复位战斗、感知、计时与输入，最后按序落盘。 */
    void detach(String reason) {
        othersNoticeFlush.run();
        if (enteredWorld) {
            goalsLeaveWorld.run();
            enteredWorld = false;
        }
        combatClear.run();
        sparEnd.run();
        sensesForget.run();
        timersClear.run();
        inputRelease.run();
        interactionsRevoke.accept(reason);
        menuRevoke.accept(reason);
        expireActiveContext();
        currentBot = null;
        handoverFlush.run();
    }

    /** 交接与休眠钩子的入口：只对本服配置的那个角色生效，别的角色上下线不触发离场收尾。 */
    void onBotDetaching(UUID uuid, String reason) {
        Optional<UUID> configured = configuredBot.get();
        if (configured.isEmpty() || !configured.get().equals(uuid)) return;
        detach(reason);
    }

    /** 角色已离线时走完整的会话离场收尾；从未进过世界则只同步事件镜像。 */
    void detachIfEntered(String reason) {
        if (enteredWorld) {
            detach(reason);
        } else {
            journalsSync.run();
        }
    }

    /** 建立本刻的角色上下文：会话令牌、站位朝向与主手起始刻沿用会话内状态。 */
    ServerBotPlayerContext createTickContext(ServerBotPlayer bot, long tick) {
        return new ServerBotPlayerContext(bot, bot.serverLevel(), sessionToken, input, interactionSender,
                menuActions, standingFacing, mainHandHeldSince, tick, lastInteractionTick, respawns,
                claimedTick -> lastInteractionTick = claimedTick);
    }

    /** 记下本刻的活跃上下文，供本刻内的判断与执行读现场。 */
    void activate(ServerBotPlayerContext ctx) {
        activeContext = ctx;
    }

    /** 还在有效期内的活跃上下文；本刻已结束或已被离场收尾冲掉时返回 null。 */
    @Nullable ServerBotPlayerContext liveContext() {
        ServerBotPlayerContext ctx = activeContext;
        return ctx != null && ctx.isCurrent() ? ctx : null;
    }

    /** 冲掉已过期的活跃上下文；离场收尾与每刻推进收尾都走这里。 */
    void expireActiveContext() {
        ServerBotPlayerContext current = activeContext;
        if (current != null) {
            current.expire();
            activeContext = null;
        }
    }

    /** 结束指定的临时上下文；只在它仍是活跃上下文时清位，避免冲掉主刻刚建立的上下文。 */
    void expire(ServerBotPlayerContext ctx) {
        ctx.expire();
        if (activeContext == ctx) {
            activeContext = null;
        }
    }

    /** 角色是否进过世界：决定离线每刻走完整离场还是只同步镜像。 */
    boolean enteredWorld() {
        return enteredWorld;
    }
}
