// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap.serverbot;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import net.minecraft.server.MinecraftServer;
import org.jetbrains.annotations.Nullable;
import org.maiwithu.maicraft.behavior.permission.OthersThingsNotice;
import org.maiwithu.maicraft.behavior.permission.RegionsSnapshot;
import org.maiwithu.maicraft.behavior.perception.SceneRefresher;
import org.maiwithu.maicraft.bootstrap.GameTickWork;
import org.maiwithu.maicraft.bootstrap.OwnHomeSnapshot;
import org.maiwithu.maicraft.bootstrap.StructureProtectionSnapshot;
import org.maiwithu.maicraft.bootstrap.SurvivalWiring;
import org.maiwithu.maicraft.game.interaction.ServerBotInteractionSender;
import org.maiwithu.maicraft.game.menu.ServerBotMenuActions;
import org.maiwithu.maicraft.game.player.ServerBotPlayerContext;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.ability.timer.Timers;
import org.maiwithu.maicraft.kernel.event.EventPublishingGoalRunStore;
import org.maiwithu.maicraft.kernel.event.TaskEventLog;
import org.maiwithu.maicraft.kernel.goal.GoalRunTable;
import org.maiwithu.maicraft.kernel.interrupt.ControlLoop;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.mcp.tool.GameThread;
import org.maiwithu.maicraft.server.bot.ServerBotPlayer;

/**
 * 服务端世界作用域的每刻推进：角色在线时按固定分段刷新交互、扫描、保护快照、感知并推进任务循环，
 * 角色离线时排空挂起的 MCP 请求并按是否进过世界做会话离场或只同步事件镜像。每段故障隔离与慢刻诊断
 * 由 {@link ServerBotTickWatch} 记账。
 */
final class ServerBotWorldTickEnd {

    private final MinecraftServer server;
    private final BooleanSupplier closed;
    private final Supplier<@Nullable ServerBotPlayer> onlineBot;
    private final Supplier<GameThread.NotInWorld> notOnlineException;
    private final ServerBotWorldSession session;
    private final ServerBotWorldStoreSequence storeSequence;
    private final ServerBotChat chat;
    private final GameTickWork tickWork;
    private final ServerBotTickWatch tickWatch;
    private final BlockScanService blockScans;
    private final OwnHomeSnapshot ownHome;
    private final StructureProtectionSnapshot structureProtection;
    private final RegionsSnapshot regions;
    private final SceneRefresher sceneRefresh;
    private final GoalRunTable goals;
    private final SurvivalWiring survivalWiring;
    private final ServerBotSenses senses;
    private final ControlLoop controlLoop;
    private final OthersThingsNotice othersNotice;
    private final Timers timers;
    private final TaskEventLog taskEvents;
    private final EventPublishingGoalRunStore publishingGoalRuns;
    private final ServerBotInteractionSender interactionSender;
    private final ServerBotMenuActions menuActions;

    ServerBotWorldTickEnd(
            MinecraftServer server, BooleanSupplier closed, Supplier<@Nullable ServerBotPlayer> onlineBot,
            Supplier<GameThread.NotInWorld> notOnlineException, ServerBotWorldSession session,
            ServerBotWorldStoreSequence storeSequence, ServerBotChat chat, GameTickWork tickWork,
            ServerBotTickWatch tickWatch, BlockScanService blockScans, OwnHomeSnapshot ownHome,
            StructureProtectionSnapshot structureProtection, RegionsSnapshot regions,
            SceneRefresher sceneRefresh, GoalRunTable goals, SurvivalWiring survivalWiring,
            ServerBotSenses senses, ControlLoop controlLoop, OthersThingsNotice othersNotice,
            Timers timers, TaskEventLog taskEvents, EventPublishingGoalRunStore publishingGoalRuns,
            ServerBotInteractionSender interactionSender, ServerBotMenuActions menuActions) {
        this.server = server;
        this.closed = closed;
        this.onlineBot = onlineBot;
        this.notOnlineException = notOnlineException;
        this.session = session;
        this.storeSequence = storeSequence;
        this.chat = chat;
        this.tickWork = tickWork;
        this.tickWatch = tickWatch;
        this.blockScans = blockScans;
        this.ownHome = ownHome;
        this.structureProtection = structureProtection;
        this.regions = regions;
        this.sceneRefresh = sceneRefresh;
        this.goals = goals;
        this.survivalWiring = survivalWiring;
        this.senses = senses;
        this.controlLoop = controlLoop;
        this.othersNotice = othersNotice;
        this.timers = timers;
        this.taskEvents = taskEvents;
        this.publishingGoalRuns = publishingGoalRuns;
        this.interactionSender = interactionSender;
        this.menuActions = menuActions;
    }

    /** 每服务端刻结束调用：维护当刻角色上下文、刷新感知、排空 MCP 主线程请求、推进任务与镜像事件日志。 */
    void tickEnd(MinecraftServer currentServer) {
        if (closed.getAsBoolean() || currentServer != server) return;
        ServerBotPlayer bot = onlineBot.get();
        if (bot == null) {
            advanceOfflineTick();
            return;
        }
        long tick = currentServer.getTickCount();
        chat.tick(tick);
        session.ensureReady(bot, tick);
        ServerBotPlayerContext ctx = session.createTickContext(bot, tick);
        session.activate(ctx);
        TickContext tickContext = new ServerBotTickContext(tick, ctx);
        try {
            tickWatch.runTick(
                    () -> {
                        interactionSender.advance(ctx);
                        menuActions.advance(ctx);
                    },
                    () -> blockScans.tick(bot.serverLevel()),
                    () -> {
                        long nowMillis = System.currentTimeMillis() + storeSequence.snapshotClockBoostMillis();
                        ownHome.refresh(nowMillis);
                        structureProtection.refresh(nowMillis);
                        regions.refresh();
                    },
                    () -> sceneRefresh.refresh(ctx, tick, goals.mainGoal().isPresent()),
                    sceneRefresh::lastRefreshBreakdown,
                    // 先排空挂起的 MCP 请求，使 execute/observe/goal 在本刻立即生效并进入控制循环推进。
                    () -> tickWork.drain(tickContext),
                    () -> {
                        goals.tickAside(tickContext);
                        survivalWiring.tick(tick, taskEvents);
                        senses.tick(tickContext, controlLoop, goals);
                        senses.pointAtFinished(controlLoop.tick(tickContext));
                        othersNotice.flushDue(tick);
                        timers.tick(ctx);
                        publishingGoalRuns.tick();
                    },
                    storeSequence::syncJournals);
        } finally {
            session.expire(ctx);
        }
    }

    /** 角色离线的每刻：排空挂起的 MCP 请求并给出不在线的拒绝；进过世界做完整离场，否则只同步镜像。 */
    private void advanceOfflineTick() {
        session.expireActiveContext();
        tickWork.drain(null, notOnlineException);
        session.detachIfEntered("服务端角色已离线");
    }
}
