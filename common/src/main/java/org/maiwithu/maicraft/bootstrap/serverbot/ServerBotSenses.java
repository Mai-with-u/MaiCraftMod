// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap.serverbot;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundDamageEventPacket;
import net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import org.jetbrains.annotations.Nullable;
import org.maiwithu.maicraft.behavior.combat.CombatMemory;
import org.maiwithu.maicraft.behavior.combat.SparPartner;
import org.maiwithu.maicraft.behavior.perception.DimensionChanges;
import org.maiwithu.maicraft.behavior.perception.FacilityKinds;
import org.maiwithu.maicraft.behavior.perception.HurtEpisodes;
import org.maiwithu.maicraft.behavior.perception.Scene;
import org.maiwithu.maicraft.behavior.perception.SkyChanges;
import org.maiwithu.maicraft.behavior.perception.bodylanguage.LookBackNeed;
import org.maiwithu.maicraft.behavior.perception.bodylanguage.NonverbalExchange;
import org.maiwithu.maicraft.behavior.perception.bodylanguage.NonverbalWatch;
import org.maiwithu.maicraft.behavior.perception.bodylanguage.PokesFelt;
import org.maiwithu.maicraft.behavior.perception.looking.IdleLooking;
import org.maiwithu.maicraft.behavior.perception.looking.PointsAt;
import org.maiwithu.maicraft.behavior.perception.looking.WhatWasRead;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.bootstrap.PlayerViews;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.DropConfirmations;
import org.maiwithu.maicraft.game.world.EntityVisibilityTable;
import org.maiwithu.maicraft.kernel.event.TaskEventSink;
import org.maiwithu.maicraft.kernel.goal.GoalRun;
import org.maiwithu.maicraft.kernel.goal.GoalRunState;
import org.maiwithu.maicraft.kernel.goal.GoalRunTable;
import org.maiwithu.maicraft.kernel.interrupt.ControlLoop;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.server.bot.ServerBotPacketListener;
import org.maiwithu.maicraft.server.bot.ServerBotPlayer;

/**
 * 纯服务端感知与肢体表达组装器：承载挨打片段、玩家肢体动作观察、被拍回头看、
 * 仅转头的闲时看与维度/天色变化感知，全部基于服务端玩家实体与下行网络包推进，
 * 不依赖任何客户端类或寻路黑盒。
 */
final class ServerBotSenses {
    private final CombatMemory combatMemory;
    private final IdleLooking idleLooking;
    private final HurtEpisodes hurtEpisodes;
    private final NonverbalWatch nonverbal;
    private final LookBackNeed lookBack;
    private final NonverbalExchange nonverbalExchange;
    private final DimensionChanges dimensionChanges;
    private final SkyChanges skyChanges;

    ServerBotSenses(
            Supplier<PlayerContext> now,
            Scene scene,
            WorldMemory memory,
            FacilityKinds kinds,
            Protection protection,
            TaskEventSink taskEvents,
            CombatMemory combatMemory,
            SparPartner sparPartner,
            boolean idleLookingEnabled,
            Supplier<EntityVisibilityTable> entities) {
        Objects.requireNonNull(now, "now");
        Objects.requireNonNull(scene, "scene");
        Objects.requireNonNull(memory, "memory");
        Objects.requireNonNull(kinds, "kinds");
        Objects.requireNonNull(protection, "protection");
        Objects.requireNonNull(taskEvents, "taskEvents");
        this.combatMemory = Objects.requireNonNull(combatMemory, "combatMemory");
        Objects.requireNonNull(sparPartner, "sparPartner");
        Objects.requireNonNull(entities, "entities");
        this.idleLooking = IdleLooking.serverHeadOnly(scene, memory, kinds, protection, idleLookingEnabled);
        this.hurtEpisodes = new HurtEpisodes(
                taskEvents,
                entityId -> scene.seen().idOfEntity(entityId),
                PlayerViews.canSeeEntity(now),
                type -> Optional.empty());
        // 别的玩家做出挥手、蹲起或拍打动作时先通知闲时看转头关注，被玩家连打则记为挨打与战斗证据。
        this.nonverbal = new NonverbalWatch(
                taskEvents,
                entityId -> scene.seen().idOfEntity(entityId),
                idleLooking::someoneMotioned,
                sparPartner,
                beating -> {
                    hurtEpisodes.beaten(
                            beating.called(), beating.entityId(), beating.damageType(),
                            beating.lost(), beating.tick());
                    combatMemory.beaten(beating.who(), beating.tick(), beating.damageType());
                },
                entities);
        this.lookBack = new LookBackNeed(PokesFelt.later(() -> nonverbal));
        this.nonverbalExchange = NonverbalExchange.live(() -> nonverbal, lookBack);
        this.dimensionChanges = new DimensionChanges(taskEvents);
        this.skyChanges = new SkyChanges(taskEvents);
    }

    IdleLooking idleLooking() {
        return idleLooking;
    }

    LookBackNeed lookBack() {
        return lookBack;
    }

    NonverbalExchange nonverbalExchange() {
        return nonverbalExchange;
    }

    /** 生成挂接到协议监听端的下行反馈分发器，统一串联聊天、掉落确认、肢体动作与伤害包观察。 */
    ServerBotPacketListener.FeedbackSink feedbackSink(
            ServerBotChat chat, DropConfirmations dropConfirmations, Supplier<@Nullable ServerBotPlayer> botSupplier) {
        return new ServerBotPacketListener.FeedbackSink() {
            @Override public void onSystemChat(Component content, boolean overlay) {
                chat.onSystemChat(content, overlay);
            }

            @Override public void onPlayerChat(UUID sender, Component content, ChatType.Bound chatType) {
                chat.onPlayerChat(sender, content, chatType);
                ServerBotSenses.this.onPlayerChat(botSupplier.get(), sender);
            }

            @Override public void onActionBar(Component text) {
                chat.onActionBar(text);
            }

            @Override public void onEntityAdded(int entityId) {
                ServerBotPlayer bot = botSupplier.get();
                if (bot != null) dropConfirmations.entityAdded(bot, bot.serverLevel(), entityId);
            }

            @Override public void onEntitySynced(int entityId) {
                ServerBotPlayer bot = botSupplier.get();
                if (bot != null) dropConfirmations.rememberDropItem(bot, bot.serverLevel(), entityId);
            }

            @Override public void onTakeItemEntity(ClientboundTakeItemEntityPacket packet) {
                ServerBotPlayer bot = botSupplier.get();
                if (bot != null) dropConfirmations.taking(bot, bot.serverLevel(), packet);
            }

            @Override public void onEntitySwing(int entityId, boolean mainHand) {
                ServerBotSenses.this.onEntitySwing(botSupplier.get(), entityId, mainHand);
            }

            @Override public void onBlockDestruction(int entityId, BlockPos pos, int progress) {
                ServerBotSenses.this.onBlockDestruction(botSupplier.get(), entityId, pos, progress);
            }

            @Override public void onEntityDamageEvent(ClientboundDamageEventPacket packet) {
                ServerBotSenses.this.onEntityDamageEvent(botSupplier.get(), packet);
            }
        };
    }

    /** 收到别人说话时通知闲时看：在十秒与二十四格内时优先回头看发言玩家，自己的消息不触发。 */
    void onPlayerChat(@Nullable ServerBotPlayer bot, @Nullable UUID sender) {
        if (bot != null && sender != null && !sender.equals(bot.getUUID())) {
            idleLooking.someoneSpoke(sender);
        }
    }

    /** 收到下行挥手包后转交肢体动作观察，分辨对空挥手、对着角色挥手与日常交互动作。 */
    void onEntitySwing(@Nullable ServerBotPlayer bot, int entityId, boolean mainHand) {
        if (bot == null) {
            return;
        }
        ServerLevel level = bot.serverLevel();
        Entity entity = level.getEntity(entityId);
        if (entity != null) {
            nonverbal.swung(entity, mainHand, level.getGameTime());
        }
    }

    /** 收到方块破坏进度包后转交肢体动作观察，排除玩家正常挖方块时连带的挥手动作。 */
    void onBlockDestruction(@Nullable ServerBotPlayer bot, int entityId, @Nullable BlockPos pos, int progress) {
        if (bot == null || pos == null) {
            return;
        }
        nonverbal.digging(entityId, pos, progress, bot.serverLevel().getGameTime());
    }

    /** 收到伤害事件包时按目标归属分流：自己挨打同步写入战斗记忆与挨打片段，别人挨打交给他伤观察。 */
    void onEntityDamageEvent(@Nullable ServerBotPlayer bot, @Nullable ClientboundDamageEventPacket packet) {
        if (bot == null || packet == null) {
            return;
        }
        ServerLevel level = bot.serverLevel();
        DamageSource source = packet.getSource(level);
        long gameTick = level.getGameTime();
        if (packet.entityId() != bot.getId()) {
            Entity target = level.getEntity(packet.entityId());
            if (target != null) {
                nonverbal.hurt(target, source, gameTick);
            }
            return;
        }
        combatMemory.hurt(bot, source, gameTick);
        hurtEpisodes.hurt(bot, source, gameTick);
        nonverbal.hurt(bot, source, gameTick);
    }

    /** 每服务端刻在控制循环推进前先更新挨打、肢体动作、维度天色观察，并推进仅转头闲时看。 */
    void tick(TickContext tickContext, ControlLoop controlLoop, @Nullable GoalRunTable goals) {
        PlayerContext playerContext = tickContext.player();
        hurtEpisodes.tick(playerContext);
        nonverbal.tick(playerContext);
        dimensionChanges.tick(playerContext);
        skyChanges.tick(playerContext);
        idleLooking.tick(tickContext, lookingAvailability(controlLoop, goals));
    }

    /** 判断本刻闲时看允许级别：纯服务端不开界面，只在不被任务占手时放行仅转头。 */
    static IdleLooking.Availability lookingAvailability(ControlLoop controlLoop, @Nullable GoalRunTable goals) {
        if (controlLoop.occupyingTemporaryTask() != null) {
            return IdleLooking.Availability.TAKEN;
        }
        if (controlLoop.currentTask() == null) {
            return IdleLooking.Availability.HEAD_ONLY;
        }
        GoalRunState state = goals == null ? null : goals.mainGoal().map(GoalRun::state).orElse(null);
        return state == GoalRunState.AWAITING_ANSWER || state == GoalRunState.PAUSED
                ? IdleLooking.Availability.HEAD_ONLY
                : IdleLooking.Availability.TAKEN;
    }

    /** 主目标正常做完并指着某个位置时，通知闲时看顺着方向扫一眼。 */
    void pointAtFinished(@Nullable ControlLoop.Decision decision) {
        if (decision instanceof ControlLoop.Decision.Advanced advanced
                && advanced.interrupting() == null
                && advanced.finished() != null
                && advanced.finished().details() instanceof PointsAt points) {
            WhatWasRead pointed = WhatWasRead.pointedAt(points);
            if (pointed != null) {
                idleLooking.justRead(pointed);
            }
        }
    }

    /** 会话结束或切换实体时清理各感知模块的瞬时记忆，避免旧现场串到下一次上线。 */
    void forget() {
        hurtEpisodes.forget();
        nonverbal.forget();
        dimensionChanges.forget();
        skyChanges.forget();
    }
}
