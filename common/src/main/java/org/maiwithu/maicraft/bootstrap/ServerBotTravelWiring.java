// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import org.maiwithu.maicraft.ability.explore.ExploreAbility;
import org.maiwithu.maicraft.ability.fight.FightModule;
import org.maiwithu.maicraft.ability.fight.LiveFightMoves;
import org.maiwithu.maicraft.ability.fight.LiveSeenTargets;
import org.maiwithu.maicraft.ability.fight.LiveSparView;
import org.maiwithu.maicraft.ability.find.FindModule;
import org.maiwithu.maicraft.ability.follow.FollowModule;
import org.maiwithu.maicraft.ability.follow.LiveFollowMoves;
import org.maiwithu.maicraft.ability.follow.LiveFollowView;
import org.maiwithu.maicraft.ability.sleep.SleepModule;
import org.maiwithu.maicraft.ability.travel.TravelAbility;
import org.maiwithu.maicraft.behavior.acquire.mining.Campground;
import org.maiwithu.maicraft.behavior.acquire.mining.ClientCollectsBlocks;
import org.maiwithu.maicraft.behavior.acquire.mining.ClientStairsDown;
import org.maiwithu.maicraft.behavior.acquire.mining.ClientStairsUp;
import org.maiwithu.maicraft.behavior.acquire.mining.DigsBlocks;
import org.maiwithu.maicraft.behavior.acquire.mining.LiveStairsSite;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.approach.LiveApproaches;
import org.maiwithu.maicraft.behavior.combat.CombatSenses;
import org.maiwithu.maicraft.behavior.combat.LiveBattleMoves;
import org.maiwithu.maicraft.behavior.combat.ModRangedWeapons;
import org.maiwithu.maicraft.behavior.combat.SparPartner;
import org.maiwithu.maicraft.behavior.construction.ConstructionSeams;
import org.maiwithu.maicraft.behavior.construction.ConstructionServices;
import org.maiwithu.maicraft.behavior.construction.LiveHolds;
import org.maiwithu.maicraft.behavior.construction.LiveSite;
import org.maiwithu.maicraft.behavior.construction.LiveTravels;
import org.maiwithu.maicraft.behavior.construction.MemoryLedger;
import org.maiwithu.maicraft.behavior.construction.PermissionGuards;
import org.maiwithu.maicraft.behavior.construction.PlacementConfirmation;
import org.maiwithu.maicraft.behavior.construction.PlacementPrediction;
import org.maiwithu.maicraft.behavior.construction.PlannedCell;
import org.maiwithu.maicraft.behavior.explore.cave.RememberedCaveEntrances;
import org.maiwithu.maicraft.behavior.explore.endereye.ClientEnderEyes;
import org.maiwithu.maicraft.behavior.interaction.AimAndInteract;
import org.maiwithu.maicraft.behavior.interaction.HoldsSneak;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.inventory.drops.ClientDropPickup;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientMovesToMainhand;
import org.maiwithu.maicraft.behavior.navigation.WalkTo;
import org.maiwithu.maicraft.behavior.perception.ClientEntitySight;
import org.maiwithu.maicraft.behavior.perception.Scene;
import org.maiwithu.maicraft.behavior.permission.PermissionCheck;
import org.maiwithu.maicraft.behavior.survival.SuicideWayOut;
import org.maiwithu.maicraft.behavior.travel.modes.BoatCrossing;
import org.maiwithu.maicraft.behavior.travel.modes.ClientDimensionWorld;
import org.maiwithu.maicraft.behavior.travel.modes.ClientRailScout;
import org.maiwithu.maicraft.behavior.travel.modes.DimensionTravelServices;
import org.maiwithu.maicraft.behavior.travel.modes.LiveBlockUses;
import org.maiwithu.maicraft.behavior.travel.modes.LiveEntityUses;
import org.maiwithu.maicraft.behavior.travel.modes.MinecartMode;
import org.maiwithu.maicraft.behavior.travel.modes.PearlCrossing;
import org.maiwithu.maicraft.behavior.travel.modes.PortalFinder;
import org.maiwithu.maicraft.behavior.travel.planning.ClientTravelWorldView;
import org.maiwithu.maicraft.behavior.travel.planning.DestinationResolver;
import org.maiwithu.maicraft.behavior.travel.planning.SceneSeenTargets;
import org.maiwithu.maicraft.behavior.travel.settle.ReadsPlacedBlocks;
import org.maiwithu.maicraft.behavior.travel.settle.TravelProgress;
import org.maiwithu.maicraft.behavior.travel.settle.TravelProgressListener;
import org.maiwithu.maicraft.behavior.travel.spi.TravelMode;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.game.interaction.PlaceAgainst;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.game.world.DropConfirmations;
import org.maiwithu.maicraft.game.world.GeneratedTerrain;
import org.maiwithu.maicraft.kernel.ability.GoalEstimate;
import org.maiwithu.maicraft.kernel.event.TaskEventSink;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 纯服务端出行、跟随、探索、寻找、睡觉与战斗六项能力的现场接线：
 * 复用全仓双端玩家行为模型，为尚未接入的自动补货与施工放置预测提供安全兜底，
 * 保证纯服务端全链路零客户端依赖与零空指针异常。
 */
final class ServerBotTravelWiring {

    private ServerBotTravelWiring() {}

    /**
     * 纯服务端尚未接入自动补货引擎时的安全内需入口：
     * 请求缺料时立刻以 {@link Problem.Kind#NEED_ITEM} 失败，不抛出未接入异常。
     */
    static ItemNeeds deferredNeedItemFallback() {
        return new ItemNeeds() {
            @Override
            public Action actionFor(ItemRequest request, Permissions permissions) {
                String wanted = request.wanted().specifier() + " ×" + request.count();
                Problem missing = Problem.of(
                        Problem.Kind.NEED_ITEM,
                        "身上缺少 " + wanted + "，纯服务端当前尚未接入自动补货与合成途径",
                        "请先在身上准备对应物品，或在附近直接摆放现成设施后再试");
                return new Action() {
                    @Override public ActionStatus tick(TickContext context) { return ActionStatus.failed(missing); }
                    @Override public String describe() { return "缺少物品：" + wanted; }
                };
            }

            @Override
            public GoalEstimate estimate(ItemRequest request, Permissions permissions) {
                String wanted = request.wanted().specifier() + " ×" + request.count();
                return new GoalEstimate(GoalEstimate.Effort.BLOCKED, wanted,
                        "纯服务端尚未接入自动补货，需要身上或附近已有", null, null, List.of(), false);
            }
        };
    }

    /** 构造零客户端依赖的施工服务安全视图，供跨维度建门等接缝在无客户端放置预测时防空指针。 */
    static Function<Permissions, ConstructionServices> safeConstruction(
            Supplier<PlayerContext> now,
            LiveApproaches bringsClose,
            Interactions interactions,
            HoldsSneak sneaks,
            DigsBlocks digging,
            ItemNeeds innerNeeds,
            ClientMovesToMainhand toMainhand,
            PermissionCheck permission,
            WorldMemory memory,
            WalkTo walks) {
        ConstructionSeams.PlansPlacement safePlacements = new ConstructionSeams.PlansPlacement() {
            @Override
            public Optional<PlacementPrediction.Placement> predict(PlannedCell cell, BlockPos clicked, Direction face) {
                // 纯服务端当前不加载客户端放置预测，交由调用方按现场无法预判处理。
                return Optional.empty();
            }

            @Override
            public boolean requiresSneak(BlockPos clicked) {
                PlayerContext current = now.get();
                if (current == null || current.gameLevel() == null || !current.gameLevel().isLoaded(clicked)) {
                    return false;
                }
                return PlaceAgainst.needsSneak(current.gameLevel(), clicked, current.gameLevel().getBlockState(clicked));
            }
        };
        ConstructionSeams.Clicks serverClicks = serverClicks(interactions, sneaks);
        return permissions -> {
            LiveSite site = new LiveSite(now);
            return new ConstructionServices(
                    site, bringsClose, safePlacements, serverClicks, digging, innerNeeds,
                    new LiveHolds(toMainhand, now),
                    new PermissionGuards(() -> permission, permissions, site::dimension),
                    new MemoryLedger(memory, site::dimension),
                    new LiveTravels(walks));
        };
    }

    /** 构造跨维度行程服务：找门、进门、建门与载具上下车复用服务端真实寻路与潜行下车。 */
    static DimensionTravelServices dimensionServices(
            Supplier<PlayerContext> now,
            BlockScanService blockScans,
            WalkTo walks,
            ItemNeeds innerNeeds,
            ClientMovesToMainhand toMainhand,
            Interactions interactions,
            Function<Permissions, ConstructionServices> construction,
            WorldMemory memory,
            ReadsPlacedBlocks placedBlocks,
            TravelProgressListener travelProgress,
            HoldsSneak sneaks) {
        return new DimensionTravelServices(
                new ClientDimensionWorld(now, new PortalFinder(now, blockScans), blockScans),
                now, walks, innerNeeds, toMainhand,
                new LiveBlockUses(interactions), construction, memory, placedBlocks, travelProgress,
                new LiveEntityUses(interactions), sneaks);
    }

    /** 构造纯服务端出行能力：接上真实寻路、跨维度服务、原版船/矿车/末地折跃门与上下挖楼梯。 */
    static TravelAbility travelAbility(
            Supplier<PlayerContext> now,
            Scene scene,
            WorldMemory memory,
            BlockScanService blockScans,
            WalkTo walks,
            ReadsPlacedBlocks placedBlocks,
            TravelProgressListener travelProgress,
            DimensionTravelServices portals,
            Interactions interactions,
            ClientMovesToMainhand toMainhand,
            ItemsToKeep kept,
            DigsBlocks digging,
            ClientDropPickup dropPickup,
            PermissionCheck permission) {
        ClientTravelWorldView travelWorld = new ClientTravelWorldView(now);
        DestinationResolver resolver = new DestinationResolver(travelWorld, memory, new SceneSeenTargets(() -> scene));
        List<TravelMode> vanillaModes = List.of(
                new PearlCrossing(portals),
                new BoatCrossing(portals),
                new MinecartMode(new ClientRailScout(now, blockScans), portals));
        ClientStairsUp stairsUp = new ClientStairsUp(
                new LiveStairsSite(walks, GeneratedTerrain.NONE), digging, permission);
        ClientStairsDown stairsDown = new ClientStairsDown(
                new LiveStairsSite(walks, interactions, toMainhand, kept, GeneratedTerrain.NONE),
                digging, dropPickup, permission, Campground.of(permission, memory));
        return new TravelAbility(walks, resolver, placedBlocks, travelProgress, portals,
                travelWorld, vanillaModes, stairsUp, stairsDown, new RememberedCaveEntrances(memory));
    }

    /** 构造纯服务端跟随能力：接上原版船/骆驼同乘、过门、帮打与事件出口。 */
    static FollowModule followModule(
            WalkTo walks,
            Scene scene,
            Interactions interactions,
            DimensionTravelServices portals,
            CombatSenses combatSenses,
            ItemsToKeep kept,
            HoldsSneak sneaks,
            TaskEventSink taskEvents) {
        LiveBattleMoves battleMoves = new LiveBattleMoves(
                walks, interactions.heldProjection(), ModRangedWeapons.none(), kept);
        LiveFollowMoves moves = new LiveFollowMoves(
                walks, interactions, List.of(), portals, combatSenses, battleMoves, sneaks);
        return new FollowModule(walks, new LiveFollowView(scene.seen()), moves, taskEvents);
    }

    /** 构造纯服务端探索能力：复用服务端扫描与洞口观察，关闭面向直播观众的额外闲时转头。 */
    static ExploreAbility exploreAbility(
            Supplier<PlayerContext> now,
            BlockScanService blockScans,
            WalkTo walks,
            WorldMemory memory,
            TaskEventSink taskEvents,
            Scene scene) {
        return ExploreAbility.live(now, blockScans, walks, memory, taskEvents, scene::caveOpenings, () -> null);
    }

    /** 构造纯服务端寻找能力：复用方块扫描、实体视线、世界记忆与末影之眼指路。 */
    static FindModule findModule(
            Supplier<PlayerContext> now,
            BlockScanService blockScans,
            ClientEntitySight entitySight,
            ServerBotAbilities.Parts parts,
            ClientMovesToMainhand toMainhand,
            ClientDropPickup dropPickup) {
        return FindModule.live(
                now, blockScans, entitySight, parts.creatures(), parts.memory(), parts.scene(),
                new ClientEnderEyes(now, parts.walks(), toMainhand, dropPickup),
                () -> null);
    }

    /** 构造纯服务端睡觉能力并挂接夜晚生存需求的床可用读端与夜间休息入口。 */
    static SleepModule sleepModule(
            ServerBotAbilities.Parts parts,
            LiveApproaches bringsClose,
            ClientCollectsBlocks collects,
            ItemNeeds innerNeeds) {
        DestinationResolver destinations = new DestinationResolver(
                new ClientTravelWorldView(parts.now()), parts.memory(), new SceneSeenTargets(parts::scene));
        SleepModule sleep = new SleepModule(
                parts.now(), parts.blockScans(), parts.protection(),
                PlayerViews.backpack(parts.now()), parts.offhand(),
                parts.interactions(), bringsClose, collects, parts.memory(), destinations,
                innerNeeds, parts.refusals()::shownMessage, parts.survivalWiring().autoSleep());
        // 睡觉模块登记后立即接上夜晚自动休息的床位判断、躺床与备床入口。
        parts.survivalWiring().attach(sleep.bedAvailability(), sleep, sleep, sleep::tonightsBed);
        return sleep;
    }

    /** 构造纯服务端战斗能力：与自卫共享战斗感观与切磋记录，接入真实寻路拾荒与寻死出路。 */
    static FightModule fightModule(
            ServerBotAbilities.Parts parts,
            ClientDropPickup dropPickup,
            PermissionCheck permission,
            SuicideWayOut suicideWayOut) {
        DropConfirmations confirmations = parts.dropConfirmations();
        LiveFightMoves moves = new LiveFightMoves(
                parts.walks(), confirmations, parts.interactions().heldProjection(),
                ModRangedWeapons.none(), dropPickup, parts.kept());
        return new FightModule(
                parts.combatSenses(), new LiveSeenTargets(parts.scene().seen()),
                moves, permission, suicideWayOut,
                new LiveSparView(parts.scene().seen()), parts.sparPartner());
    }

    /** 保留最近一刻出行进展的收件口。 */
    static TravelProgressListener latestTravelProgress() {
        return new TravelProgressListener() {
            @SuppressWarnings("unused")
            private TravelProgress latest;

            @Override
            public void onTravelProgress(TravelProgress progress) {
                this.latest = progress;
            }
        };
    }

    private static ConstructionSeams.Clicks serverClicks(Interactions interactions, HoldsSneak sneaks) {
        return new ConstructionSeams.Clicks() {
            @Override
            public Click place(PlannedCell cell, PlacementPrediction.Placement placement,
                               boolean sneak, PlacementConfirmation confirmation) {
                AimAndInteract use = interactions.useBlockFace(placement.clicked(), placement.face(), confirmation);
                Action action = sneak && sneaks != null ? sneaks.sneakingInARow(use) : use;
                return new Click(action, use::result);
            }

            @Override
            public Click pour(PlannedCell cell, InteractionConfirmation confirmation) {
                AimAndInteract use = interactions.useHeldItemToward(cell.pos(), InteractionHand.MAIN_HAND, confirmation);
                return new Click(use, use::result);
            }

            @Override
            public Click scoop(BlockPos source, InteractionConfirmation confirmation) {
                AimAndInteract use = interactions.useHeldItemToward(source, InteractionHand.MAIN_HAND, confirmation);
                return new Click(use, use::result);
            }

            @Override
            public Click turn(BlockPos block, Direction face, InteractionConfirmation confirmation) {
                AimAndInteract use = interactions.useBlockFace(block, face, confirmation);
                return new Click(use, use::result);
            }

            @Override
            public Click use(BlockPos block, InteractionConfirmation confirmation) {
                AimAndInteract use = interactions.useBlock(block, confirmation);
                return new Click(use, use::result);
            }
        };
    }
}
