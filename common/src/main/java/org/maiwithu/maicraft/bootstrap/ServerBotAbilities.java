// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import com.google.gson.JsonObject;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import org.jetbrains.annotations.Nullable;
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
import org.maiwithu.maicraft.behavior.acquire.mining.ChainMiningLedger;
import org.maiwithu.maicraft.behavior.acquire.mining.ClientCollectsBlocks;
import org.maiwithu.maicraft.behavior.acquire.mining.DigsBlocks;
import org.maiwithu.maicraft.behavior.acquire.mining.LiveBlockDigging;
import org.maiwithu.maicraft.behavior.approach.LiveApproachWorld;
import org.maiwithu.maicraft.behavior.approach.LiveApproaches;
import org.maiwithu.maicraft.behavior.approach.UnreachableFromHere;
import org.maiwithu.maicraft.behavior.combat.CombatSenses;
import org.maiwithu.maicraft.behavior.combat.SparPartner;
import org.maiwithu.maicraft.behavior.construction.ConstructionServices;
import org.maiwithu.maicraft.behavior.interaction.BlockBreaking;
import org.maiwithu.maicraft.behavior.interaction.ClientGameRefusals;
import org.maiwithu.maicraft.behavior.interaction.FirstPersonScene;
import org.maiwithu.maicraft.behavior.interaction.HoldsSneak;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.interaction.UseKeyProjection;
import org.maiwithu.maicraft.behavior.inventory.InventorySpace;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.inventory.ReservedItems;
import org.maiwithu.maicraft.behavior.inventory.drops.ClientDropPickup;
import org.maiwithu.maicraft.behavior.inventory.drops.DropAvoidance;
import org.maiwithu.maicraft.behavior.inventory.drops.DropsItems;
import org.maiwithu.maicraft.behavior.inventory.drops.ItemsTossedNotice;
import org.maiwithu.maicraft.behavior.inventory.drops.TossArc;
import org.maiwithu.maicraft.behavior.inventory.drops.TossesOnto;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientGearChanges;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientMovesToMainhand;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientStackMerger;
import org.maiwithu.maicraft.behavior.inventory.hands.LiveDigToolRule;
import org.maiwithu.maicraft.behavior.navigation.WalkTo;
import org.maiwithu.maicraft.behavior.perception.ClientEntitySight;
import org.maiwithu.maicraft.behavior.perception.Scene;
import org.maiwithu.maicraft.behavior.perception.bodylanguage.NonverbalExchange;
import org.maiwithu.maicraft.behavior.permission.ClientCreatureSituations;
import org.maiwithu.maicraft.behavior.permission.OthersThingsNotice;
import org.maiwithu.maicraft.behavior.permission.PermissionCheck;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.permission.TrustedPlayers;
import org.maiwithu.maicraft.behavior.survival.LiveSuicideWayOut;
import org.maiwithu.maicraft.behavior.travel.modes.DimensionTravelServices;
import org.maiwithu.maicraft.behavior.travel.planning.SceneSeenTargets;
import org.maiwithu.maicraft.behavior.travel.settle.ReadsPlacedBlocks;
import org.maiwithu.maicraft.behavior.travel.settle.TravelProgressListener;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.game.interaction.PendingInteraction;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.serverlink.DirectServerReads;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.game.world.DropConfirmations;
import org.maiwithu.maicraft.game.world.KeepInventoryRule;
import org.maiwithu.maicraft.kernel.ability.AbilityRegistry;
import org.maiwithu.maicraft.kernel.event.TaskEventSink;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.network.ServerOperationException;
import org.maiwithu.maicraft.server.ServerOperationRegistry;

/**
 * 纯服务端模式全部 15 项可执行能力登记（搭配 {@code observe} 与 {@code lookup} 共 17 项可用能力）：
 * {@code chat}、{@code body_language}、{@code eat}、{@code equip}、{@code drop}、{@code remember}、
 * {@code reserve}、{@code timer}、{@code sequence}、{@code travel}、{@code follow}、{@code explore}、
 * {@code find}、{@code sleep}、{@code fight}，全链路零客户端类与零 Baritone 依赖。
 */
final class ServerBotAbilities {

    private ServerBotAbilities() {}

    /** 纯服务端登记全部 15 项可执行能力所需的全部现场部件。 */
    record Parts(
            Supplier<PlayerContext> now,
            Scene scene,
            WorldMemory memory,
            BlockScanService blockScans,
            ReservedItems reserved,
            ItemsToKeep kept,
            SendsChatMessage chatSender,
            ReadsChatEcho chatEcho,
            Timers timers,
            TaskEventSink taskEvents,
            boolean allowGameCommands,
            DropConfirmations dropConfirmations,
            Interactions interactions,
            ClientMovesToMainhand toMainhand,
            Supplier<BlockBreaking> diggings,
            LiveDigToolRule digTools,
            WalkTo walks,
            ReadsPlacedBlocks placedBlocks,
            HoldsSneak sneaks,
            TravelProgressListener travelProgress,
            UnreachableFromHere unreachable,
            Protection protection,
            TrustedPlayers trusted,
            ClientCreatureSituations creatures,
            OthersThingsNotice othersNotice,
            ClientGameRefusals refusals,
            CombatSenses combatSenses,
            SparPartner sparPartner,
            KeepInventoryRule keepInventory,
            SurvivalWiring survivalWiring) {

        Parts {
            Objects.requireNonNull(now, "now");
            Objects.requireNonNull(scene, "scene");
            Objects.requireNonNull(memory, "memory");
            Objects.requireNonNull(blockScans, "blockScans");
            Objects.requireNonNull(reserved, "reserved");
            Objects.requireNonNull(kept, "kept");
            Objects.requireNonNull(chatSender, "chatSender");
            Objects.requireNonNull(chatEcho, "chatEcho");
            Objects.requireNonNull(timers, "timers");
            Objects.requireNonNull(taskEvents, "taskEvents");
            Objects.requireNonNull(dropConfirmations, "dropConfirmations");
            Objects.requireNonNull(interactions, "interactions");
            Objects.requireNonNull(toMainhand, "toMainhand");
            Objects.requireNonNull(diggings, "diggings");
            Objects.requireNonNull(digTools, "digTools");
            Objects.requireNonNull(walks, "walks");
            Objects.requireNonNull(placedBlocks, "placedBlocks");
            Objects.requireNonNull(sneaks, "sneaks");
            Objects.requireNonNull(travelProgress, "travelProgress");
            Objects.requireNonNull(unreachable, "unreachable");
            Objects.requireNonNull(protection, "protection");
            Objects.requireNonNull(trusted, "trusted");
            Objects.requireNonNull(creatures, "creatures");
            Objects.requireNonNull(othersNotice, "othersNotice");
            Objects.requireNonNull(refusals, "refusals");
            Objects.requireNonNull(combatSenses, "combatSenses");
            Objects.requireNonNull(sparPartner, "sparPartner");
            Objects.requireNonNull(keepInventory, "keepInventory");
            Objects.requireNonNull(survivalWiring, "survivalWiring");
        }

        OffhandContents offhand() {
            return LiveCarryReads.offhand(now);
        }
    }

    /** 在服务端能力注册表中登记全部 15 项可执行能力（配合 observe/lookup 组成 17 项可用能力）。 */
    static void registerAll(AbilityRegistry registry, Parts parts) {
        Objects.requireNonNull(registry, "registry");
        Objects.requireNonNull(parts, "parts");
        registry.clearRegistered();

        Supplier<PlayerContext> now = parts.now();
        BackpackView backpack = PlayerViews.backpack(now);
        OffhandContents offhand = parts.offhand();
        ReadsItemTags itemTags = LiveCarryReads.itemTags();
        ReadsCharacterPosition position = LiveCarryReads.characterPosition(now);
        ClientMovesToMainhand toMainhand = parts.toMainhand();
        ClientGearChanges gearChanges = new ClientGearChanges(now, toMainhand);
        PermissionCheck permission = new PermissionCheck(parts.protection(), parts.creatures());
        LiveApproaches bringsClose = new LiveApproaches(now, new LiveApproachWorld(now), parts.walks(),
                permission, parts.digTools(), parts.unreachable(), parts.othersNotice());
        ClientDropPickup dropPickup = new ClientDropPickup(now, parts.walks(), parts.dropConfirmations());
        DigsBlocks digging = new LiveBlockDigging(parts.diggings(), List.of(),
                parts.othersNotice(), new ChainMiningLedger());
        ClientCollectsBlocks collects = new ClientCollectsBlocks(bringsClose, digging, dropPickup);

        // 暂未接入自动获取物品引擎前，将 DeferredInnerNeeds 挂到 NEED_ITEM 安全兜底上避免抛异常。
        DeferredInnerNeeds innerNeeds = new DeferredInnerNeeds();
        innerNeeds.attach(ServerBotTravelWiring.deferredNeedItemFallback());

        registerCoreNine(registry, parts, backpack, offhand, itemTags, position,
                toMainhand, gearChanges, bringsClose, dropPickup);
        registerMobilityAndCombat(registry, parts, permission, bringsClose, digging,
                collects, dropPickup, innerNeeds);
    }

    private static void registerCoreNine(AbilityRegistry registry,
                                         Parts parts,
                                         BackpackView backpack,
                                         OffhandContents offhand,
                                         ReadsItemTags itemTags,
                                         ReadsCharacterPosition position,
                                         ClientMovesToMainhand toMainhand,
                                         ClientGearChanges gearChanges,
                                         LiveApproaches bringsClose,
                                         ClientDropPickup dropPickup) {
        Supplier<PlayerContext> now = parts.now();
        InventorySpace space = new InventorySpace(parts.kept(), backpack,
                Optional.of(new ClientStackMerger(now)),
                Optional.empty(), Optional.empty(), Optional.empty(), Optional::empty);
        DropsItems.Parts dropping = new DropsItems.Parts(FirstPersonScene::of, position,
                Optional.of(toMainhand), Optional.empty(), new DropAvoidance());

        // 聊天：纯服务端直发并确认回显或命令反馈行，关闭客户端逐字草稿动画。
        registry.register(new ChatAbility(parts.chatSender(), parts.chatEcho(), ServerBotChat.noDraftScreen(),
                parts.allowGameCommands(), false, KnowsAdminCommands.NONE, FindsListener.NONE));

        // 肢体动作：走近、投掷与拾取均已接入真实纯服务端寻路与掉落物确认。
        registry.register(NonverbalModule.live(
                new LiveNonverbalMoves(parts.scene().seen(), NonverbalExchange.NONE, toMainhand,
                        parts.walks(), dropPickup, serverNonverbalKeys(now)),
                new ItemsTossedNotice(parts.taskEvents())));

        // 进食：原版服务端 useItem 启动，由服务端角色每刻物理自然结算到吃完扣数加饱食。
        registry.register(new EatModule(backpack, offhand, PlayerViews.hunger(now), PlayerViews.foods(now),
                PlayerViews.equipment(now), PlayerViews.effects(now), itemTags,
                parts.interactions().heldProjection(), Optional.of(toMainhand), parts.kept()));

        // 装备：穿卸经服务端背包与快捷栏权威操作并广播，第三人称立即可见。
        registry.register(new EquipModule(backpack, offhand, PlayerViews.equipment(now), PlayerViews.gearFit(now),
                Optional.of(space), Optional.of(gearChanges), itemTags));

        // 丢弃：原地丢出或走近朝指定格抛投均走真实靠近、换手与原生丢弃。
        registry.register(new DropModule(backpack, offhand, itemTags, dropping,
                (itemId, count, cell, permissions) -> new TossesOnto(itemId, count, cell,
                        TossArc.catchHeightOf(now.get(), cell), permissions, bringsClose,
                        toMainhand, FirstPersonScene::of)));

        // 记地点、预留、计时与按顺序做事。
        registry.register(new RememberAbility(parts.memory(), position, new SceneSeenTargets(parts::scene)));
        registry.register(new ReserveAbility(parts.reserved(), LiveCarryReads.itemRegistry()));
        registry.register(new TimerAbility(parts.timers()));
        registry.register(new SequenceModule());
    }

    private static void registerMobilityAndCombat(AbilityRegistry registry,
                                                  Parts parts,
                                                  PermissionCheck permission,
                                                  LiveApproaches bringsClose,
                                                  DigsBlocks digging,
                                                  ClientCollectsBlocks collects,
                                                  ClientDropPickup dropPickup,
                                                  DeferredInnerNeeds innerNeeds) {
        Function<Permissions, ConstructionServices> construction = ServerBotTravelWiring.safeConstruction(
                parts.now(), bringsClose, parts.interactions(), parts.sneaks(), digging, innerNeeds,
                parts.toMainhand(), permission, parts.memory(), parts.walks());
        DimensionTravelServices portals = ServerBotTravelWiring.dimensionServices(
                parts.now(), parts.blockScans(), parts.walks(), innerNeeds, parts.toMainhand(),
                parts.interactions(), construction, parts.memory(), parts.placedBlocks(),
                parts.travelProgress(), parts.sneaks());

        // 出行、跟随、探索、寻找、睡觉与战斗六项核心移动与感知战斗能力。
        registry.register(ServerBotTravelWiring.travelAbility(
                parts.now(), parts.scene(), parts.memory(), parts.blockScans(), parts.walks(),
                parts.placedBlocks(), parts.travelProgress(), portals, parts.interactions(),
                parts.toMainhand(), parts.kept(), digging, dropPickup, permission));
        registry.register(ServerBotTravelWiring.followModule(
                parts.walks(), parts.scene(), parts.interactions(), portals,
                parts.combatSenses(), parts.kept(), parts.sneaks(), parts.taskEvents()));
        registry.register(ServerBotTravelWiring.exploreAbility(
                parts.now(), parts.blockScans(), parts.walks(), parts.memory(),
                parts.taskEvents(), parts.scene()));
        registry.register(ServerBotTravelWiring.findModule(
                parts.now(), parts.blockScans(), new ClientEntitySight(parts.now(), parts.trusted()),
                parts, parts.toMainhand(), dropPickup));
        registry.register(ServerBotTravelWiring.sleepModule(parts, bringsClose, collects, innerNeeds));
        registry.register(ServerBotTravelWiring.fightModule(
                parts, dropPickup, permission, new LiveSuicideWayOut(parts.now(), parts.keepInventory())));
    }

    /**
     * 构造纯服务端进程内直通的只读服务端查询入口：只放行当前在线服务端角色被允许且非修改型的只读操作，
     * 并在服务端主线程同步调用本服 {@link ServerOperationRegistry}。
     */
    static DirectServerReads directServerReads(Supplier<ServerPlayer> onlineBot,
                                               @Nullable ServerOperationRegistry operations,
                                               LongSupplier tickClock) {
        Objects.requireNonNull(onlineBot, "onlineBot");
        Objects.requireNonNull(tickClock, "tickClock");
        if (operations == null) {
            return new DirectServerReads(op -> false, (op, body) -> new JsonObject(), tickClock);
        }
        return new DirectServerReads(
                operationId -> {
                    ServerPlayer bot = onlineBot.get();
                    return bot != null && operations.readOnlyAllowed(bot, operationId);
                },
                (operationId, body) -> {
                    ServerPlayer bot = onlineBot.get();
                    if (bot == null) {
                        throw ServerOperationException.notApplied("not_in_world", "服务端角色当前不在线");
                    }
                    if (!operations.readOnlyAllowed(bot, operationId)) {
                        throw ServerOperationException.notApplied("authorization_denied",
                                "该服务端只读操作未开放或为修改型操作");
                    }
                    return operations.execute(bot, operationId, body);
                },
                tickClock);
    }

    /** 服务端持续使用按键投影：服务端由实体每刻自行推进进食与持用，仅核对上下文有效且仍在持续使用。 */
    static UseKeyProjection serverUseKeyProjection() {
        return new UseKeyProjection() {
            @Override
            public boolean renew(Object owner, PlayerContext context, PendingInteraction pending,
                                 InteractionHand hand, ItemStack before) {
                return context != null && context.isCurrent() && context.usingItem();
            }

            @Override
            public void release(Object owner) {
                // 服务端持用收尾由服务端交互提交端负责。
            }
        };
    }

    /** 服务端肢体动作按键实现：基于第一人称射线与服务端玩家原生挥手或攻击。 */
    static NonverbalKeys serverNonverbalKeys(Supplier<PlayerContext> now) {
        return new NonverbalKeys() {
            @Override
            public boolean aimsAtNothing() {
                PlayerContext context = now.get();
                if (context == null || context.player() == null) return false;
                HitResult hit = FirstPersonScene.of(context).sightRay();
                return hit == null || hit.getType() == HitResult.Type.MISS;
            }

            @Override
            public int aimedEntity() {
                PlayerContext context = now.get();
                if (context == null || context.player() == null) return -1;
                HitResult hit = FirstPersonScene.of(context).sightRay();
                return hit instanceof EntityHitResult entityHit ? entityHit.getEntity().getId() : -1;
            }

            @Override
            public boolean worldInFront() {
                PlayerContext context = now.get();
                return context != null && context.player() != null
                        && context.player().containerMenu == context.player().inventoryMenu;
            }

            @Override
            public boolean press(PlayerContext player) {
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
}
