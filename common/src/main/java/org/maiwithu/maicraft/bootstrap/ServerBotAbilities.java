// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;

import org.maiwithu.maicraft.ability.bodylanguage.LiveNonverbalMoves;
import org.maiwithu.maicraft.ability.bodylanguage.NonverbalKeys;
import org.maiwithu.maicraft.ability.bodylanguage.NonverbalModule;
import org.maiwithu.maicraft.ability.chat.ChatAbility;
import org.maiwithu.maicraft.ability.chat.FindsListener;
import org.maiwithu.maicraft.ability.chat.KnowsAdminCommands;
import org.maiwithu.maicraft.ability.chat.ReadsChatEcho;
import org.maiwithu.maicraft.ability.chat.SendsChatMessage;
import org.maiwithu.maicraft.ability.drop.DropModule;
import org.maiwithu.maicraft.ability.eat.EatModule;
import org.maiwithu.maicraft.ability.equip.EquipModule;
import org.maiwithu.maicraft.ability.remember.RememberAbility;
import org.maiwithu.maicraft.ability.reserve.ReserveAbility;
import org.maiwithu.maicraft.ability.sequence.SequenceModule;
import org.maiwithu.maicraft.ability.timer.TimerAbility;
import org.maiwithu.maicraft.ability.timer.Timers;
import org.maiwithu.maicraft.behavior.acquire.engine.LiveCarryReads;
import org.maiwithu.maicraft.behavior.acquire.engine.OffhandContents;
import org.maiwithu.maicraft.behavior.acquire.engine.ReadsCharacterPosition;
import org.maiwithu.maicraft.behavior.acquire.engine.ReadsItemTags;
import org.maiwithu.maicraft.behavior.interaction.FirstPersonScene;
import org.maiwithu.maicraft.behavior.interaction.UseKeyProjection;
import org.maiwithu.maicraft.behavior.inventory.InventorySpace;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.inventory.ReservedItems;
import org.maiwithu.maicraft.behavior.inventory.drops.ClientDropPickup;
import org.maiwithu.maicraft.behavior.inventory.drops.DropAvoidance;
import org.maiwithu.maicraft.behavior.inventory.drops.DropsItems;
import org.maiwithu.maicraft.behavior.inventory.drops.ItemsTossedNotice;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientGearChanges;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientMovesToMainhand;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientStackMerger;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.WalkReport;
import org.maiwithu.maicraft.behavior.navigation.WalkRun;
import org.maiwithu.maicraft.behavior.navigation.WalkTo;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.behavior.perception.Scene;
import org.maiwithu.maicraft.behavior.perception.bodylanguage.NonverbalExchange;
import org.maiwithu.maicraft.behavior.travel.planning.SceneSeenTargets;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.game.interaction.PendingInteraction;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.DropConfirmations;
import org.maiwithu.maicraft.kernel.ability.AbilityRegistry;
import org.maiwithu.maicraft.kernel.event.TaskEventSink;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 纯服务端模式首批 9 项可执行能力登记：
 * {@code chat}、{@code body_language}、{@code eat}、{@code equip}、{@code drop}、
 * {@code remember}、{@code reserve}、{@code timer}、{@code sequence}，
 * 搭配 {@code observe} 与 {@code lookup} 组成 11 项能力闭环，零客户端类依赖。
 */
final class ServerBotAbilities {

    private ServerBotAbilities() {}

    /** 在服务端能力注册表中登记首批 9 项非寻路能力。 */
    static void registerMvp(AbilityRegistry registry,
                            Supplier<PlayerContext> now,
                            Scene scene,
                            WorldMemory memory,
                            ReservedItems reserved,
                            ItemsToKeep kept,
                            SendsChatMessage chatSender,
                            ReadsChatEcho chatEcho,
                            Timers timers,
                            TaskEventSink taskEvents,
                            boolean allowGameCommands) {
        registerMvp(registry, now, scene, memory, reserved, kept, chatSender, chatEcho, timers,
                taskEvents, allowGameCommands, new DropConfirmations());
    }

    /** 在服务端能力注册表中登记首批 9 项非寻路能力，并接入共享的服务端掉落物确认读端。 */
    static void registerMvp(AbilityRegistry registry,
                            Supplier<PlayerContext> now,
                            Scene scene,
                            WorldMemory memory,
                            ReservedItems reserved,
                            ItemsToKeep kept,
                            SendsChatMessage chatSender,
                            ReadsChatEcho chatEcho,
                            Timers timers,
                            TaskEventSink taskEvents,
                            boolean allowGameCommands,
                            DropConfirmations dropConfirmations) {
        Objects.requireNonNull(registry, "registry");
        Objects.requireNonNull(dropConfirmations, "dropConfirmations");
        registry.clearRegistered();

        BackpackView backpack = PlayerViews.backpack(now);
        OffhandContents offhand = LiveCarryReads.offhand(now);
        ReadsItemTags itemTags = LiveCarryReads.itemTags();
        ReadsCharacterPosition position = LiveCarryReads.characterPosition(now);
        ClientMovesToMainhand toMainhand = new ClientMovesToMainhand(now);
        ClientGearChanges gearChanges = new ClientGearChanges(now, toMainhand);
        InventorySpace space = new InventorySpace(kept, backpack,
                Optional.of(new ClientStackMerger(now)),
                Optional.empty(), Optional.empty(), Optional.empty(), Optional::empty);
        DropsItems.Parts dropping = new DropsItems.Parts(FirstPersonScene::of, position,
                Optional.of(toMainhand), Optional.empty(), new DropAvoidance());
        WalkTo placeholderWalk = unavailableWalk();
        ClientDropPickup dropPickup = new ClientDropPickup(now, placeholderWalk, dropConfirmations);

        // 聊天：纯服务端直发并确认回显或命令反馈行，关闭客户端逐字草稿动画。
        registry.register(new ChatAbility(chatSender, chatEcho, ServerBotChat.noDraftScreen(),
                allowGameCommands, false, KnowsAdminCommands.NONE, FindsListener.NONE));

        // 肢体动作：原地看着、蹲起、挥手、点头、摇头、跳、拿出等全部走服务端物理与第三人称广播。
        registry.register(NonverbalModule.live(
                new LiveNonverbalMoves(scene.seen(), NonverbalExchange.NONE, toMainhand,
                        placeholderWalk, dropPickup, serverNonverbalKeys(now)),
                new ItemsTossedNotice(taskEvents)));

        // 进食：原版服务端 useItem 启动，ServerBotPlayer.doTick 每刻自然结算到吃完扣数加饱食。
        registry.register(new EatModule(backpack, offhand, PlayerViews.hunger(now), PlayerViews.foods(now),
                PlayerViews.equipment(now), PlayerViews.effects(now), itemTags,
                serverUseKeyProjection(), Optional.of(toMainhand), kept));

        // 装备：穿卸经服务端背包与快捷栏权威操作并广播，第三人称立即可见。
        registry.register(new EquipModule(backpack, offhand, PlayerViews.equipment(now), PlayerViews.gearFit(now),
                Optional.of(space), Optional.of(gearChanges), itemTags));

        // 丢弃：换手后服务端原生 drop 抛出物品实体并扣减背包。
        registry.register(new DropModule(backpack, offhand, itemTags, dropping, null));

        // 记地点：写入服务端世界记忆并同步触发 world_memory_changed 事件。
        registry.register(new RememberAbility(memory, position, new SceneSeenTargets(() -> scene)));

        // 预留：持久化保存到服务端世界文档库，在 observe(self) 实时可见。
        registry.register(new ReserveAbility(reserved, LiveCarryReads.itemRegistry()));

        // 计时：挂入服务端每刻推进的计时表，到点触发 timer_due。
        registry.register(new TimerAbility(timers));

        // 按顺序做事：串联多步目标推进。
        registry.register(new SequenceModule());
    }

    /** 服务端持续使用按键投影：服务端由实体每刻自行推进进食与持用，仅核对上下文有效且仍在持续使用。 */
    static UseKeyProjection serverUseKeyProjection() {
        return new UseKeyProjection() {
            @Override public boolean renew(Object owner, PlayerContext context, PendingInteraction pending,
                                           InteractionHand hand, ItemStack before) {
                return context != null && context.isCurrent() && context.usingItem();
            }

            @Override public void release(Object owner) {
                // 服务端持用收尾由 ServerBotInteractionSender.releaseUsingItem/stopUsingItem 负责。
            }
        };
    }

    /** 服务端肢体动作按键实现：基于 FirstPersonScene 射线与 ServerPlayer 原生挥手/攻击。 */
    static NonverbalKeys serverNonverbalKeys(Supplier<PlayerContext> now) {
        return new NonverbalKeys() {
            @Override public boolean aimsAtNothing() {
                PlayerContext context = now.get();
                if (context == null || context.player() == null) return false;
                HitResult hit = FirstPersonScene.of(context).sightRay();
                return hit == null || hit.getType() == HitResult.Type.MISS;
            }

            @Override public int aimedEntity() {
                PlayerContext context = now.get();
                if (context == null || context.player() == null) return -1;
                HitResult hit = FirstPersonScene.of(context).sightRay();
                return hit instanceof EntityHitResult entityHit ? entityHit.getEntity().getId() : -1;
            }

            @Override public boolean worldInFront() {
                PlayerContext context = now.get();
                return context != null && context.player() != null
                        && context.player().containerMenu == context.player().inventoryMenu;
            }

            @Override public boolean press(PlayerContext player) {
                if (player == null || !(player.player() instanceof ServerPlayer serverPlayer)
                        || !player.tryClaimInteraction()) {
                    return false;
                }
                HitResult hit = FirstPersonScene.of(player).sightRay();
                if (hit instanceof EntityHitResult entityHit) {
                    serverPlayer.attack(entityHit.getEntity());
                }
                serverPlayer.swing(InteractionHand.MAIN_HAND, true);
                return true;
            }
        };
    }

    /** 占位寻路：纯服务端寻路内核尚未接入前，需要走路移动的请求一律如实报不支持。 */
    static WalkTo unavailableWalk() {
        Problem unsupported = Problem.of(Problem.Kind.UNSUPPORTED,
                "纯服务端模式的寻路移动尚未接入，目前仅支持原地能力",
                "待纯服务端寻路接入后再执行需要走动的操作");
        WalkReport failedReport = WalkReport.failed(unsupported, null, false);
        return (GoalCompiler.Compiled target, TerrainPermit permit) -> new WalkRun() {
            @Override public WalkReport report() { return failedReport; }
            @Override public boolean resume() { return false; }
            @Override public boolean stop() { return true; }
            @Override public ActionStatus tick(TickContext context) { return ActionStatus.failed(unsupported); }
            @Override public String describe() { return "纯服务端寻路尚未接入"; }
        };
    }
}
