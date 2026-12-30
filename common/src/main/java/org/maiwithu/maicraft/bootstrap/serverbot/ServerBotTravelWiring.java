// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap.serverbot;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.ToIntFunction;
import java.util.function.Supplier;
import org.maiwithu.maicraft.behavior.experience.ActionCosts;
import org.maiwithu.maicraft.ability.explore.ExploreAbility;
import org.maiwithu.maicraft.ability.fight.FightModule;
import org.maiwithu.maicraft.ability.fight.LiveFightMoves;
import org.maiwithu.maicraft.ability.fight.LiveSeenTargets;
import org.maiwithu.maicraft.ability.fight.LiveSparView;
import org.maiwithu.maicraft.ability.find.FindModule;
import org.maiwithu.maicraft.ability.follow.FollowModule;
import org.maiwithu.maicraft.ability.follow.LiveFollowMoves;
import org.maiwithu.maicraft.ability.follow.LiveFollowView;
import org.maiwithu.maicraft.ability.follow.spi.RideAlong;
import org.maiwithu.maicraft.ability.sleep.SleepModule;
import org.maiwithu.maicraft.ability.travel.TravelAbility;
import org.maiwithu.maicraft.ability.vehicle.VehicleTravelMode;
import org.maiwithu.maicraft.ability.vehicle.api.VehicleControls;
import org.maiwithu.maicraft.ability.vehicle.spi.VehicleDriver;
import org.maiwithu.maicraft.behavior.acquire.mining.Campground;
import org.maiwithu.maicraft.behavior.acquire.mining.ClientCollectsBlocks;
import org.maiwithu.maicraft.behavior.acquire.mining.ClientStairsDown;
import org.maiwithu.maicraft.behavior.acquire.mining.ClientStairsUp;
import org.maiwithu.maicraft.behavior.acquire.mining.DigsBlocks;
import org.maiwithu.maicraft.behavior.acquire.mining.LiveStairsSite;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.approach.LiveApproaches;
import org.maiwithu.maicraft.behavior.combat.CombatSenses;
import org.maiwithu.maicraft.behavior.combat.LiveBattleMoves;
import org.maiwithu.maicraft.behavior.combat.ModRangedWeapons;
import org.maiwithu.maicraft.behavior.construction.ConstructionServices;
import org.maiwithu.maicraft.behavior.explore.cave.RememberedCaveEntrances;
import org.maiwithu.maicraft.behavior.explore.endereye.ClientEnderEyes;
import org.maiwithu.maicraft.behavior.interaction.HoldsSneak;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.inventory.drops.ClientDropPickup;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientMovesToMainhand;
import org.maiwithu.maicraft.behavior.navigation.WalkTo;
import org.maiwithu.maicraft.behavior.perception.ClientEntitySight;
import org.maiwithu.maicraft.behavior.perception.Scene;
import org.maiwithu.maicraft.behavior.permission.PermissionCheck;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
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
import org.maiwithu.maicraft.behavior.travel.settle.TravelProgressListener;
import org.maiwithu.maicraft.behavior.travel.spi.NetherPortalSight;
import org.maiwithu.maicraft.behavior.travel.spi.TravelMode;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.bootstrap.PlayerViews;
import org.maiwithu.maicraft.compat.CompatRegistry;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.game.world.BlockVisibilityTable;
import org.maiwithu.maicraft.game.world.DropConfirmations;
import org.maiwithu.maicraft.game.world.EntityVisibilityTable;
import org.maiwithu.maicraft.game.world.GeneratedTerrain;
import org.maiwithu.maicraft.kernel.event.TaskEventSink;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;

/**
 * 纯服务端出行、跟随、探索、寻找、睡觉与战斗六项能力的现场接线：
 * 复用全仓双端玩家行为模型，接齐真实备料内需、真实施工、联动出行方式（电梯、列车与载具）、
 * 联动同乘与联动远程武器，全链路零客户端依赖与零 Baritone 依赖。
 */
final class ServerBotTravelWiring {

    private ServerBotTravelWiring() {}

    /** 构造跨维度行程服务：找门、进门、建门与载具上下车复用服务端真实寻路、真实施工与潜行下车。 */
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
            HoldsSneak sneaks, List<NetherPortalSight> sights) {
        // 角色从当前世界看实体门面，找门、点火验活与进门复核共用同一批读数。
        return new DimensionTravelServices(
                new ClientDimensionWorld(now, new PortalFinder(now, blockScans), blockScans, sights),
                now, walks, innerNeeds, toMainhand,
                new LiveBlockUses(interactions), construction, memory, placedBlocks, travelProgress,
                new LiveEntityUses(interactions), sneaks);
    }

    /** 构造纯服务端出行能力：接上联动出行方式（电梯、火车、驾驶载具）、原版船/矿车/末地折跃门与上下挖楼梯。 */
    static TravelAbility travelAbility(
            ServerBotAbilities.Parts parts,
            PlayerServices services,
            DimensionTravelServices portals,
            DigsBlocks digging,
            ClientDropPickup dropPickup,
            PermissionCheck permission) {
        Supplier<PlayerContext> now = parts.now();
        ClientTravelWorldView travelWorld = new ClientTravelWorldView(now);
        DestinationResolver resolver = new DestinationResolver(
                travelWorld, parts.memory(), new SceneSeenTargets(parts::scene));
        List<TravelMode> modes = travelModes(parts.compat(), services, parts.worldDocuments(), parts.worldKey(),
                parts.scene(), now, parts.blockScans(), portals);
        GeneratedTerrain terrain = parts.generatedTerrain();
        ClientStairsUp stairsUp = new ClientStairsUp(new LiveStairsSite(parts.walks(), terrain), digging, permission);
        // 往下走的垫脚是进度必需，"上一个目标刚拿到的"保护不该把它挡成没法垫：只过主人写下的预留。
        ClientStairsDown stairsDown = new ClientStairsDown(
                new LiveStairsSite(parts.walks(), parts.interactions(), parts.toMainhand(), parts.reserved(), terrain),
                digging, dropPickup, permission, Campground.of(permission, parts.memory()));
        // 手里拴绳牵着动物时出行照它的脚步走：拴绳连接读当刻的生物处境，与客户端模式同一份读法。
        return new TravelAbility(parts.walks(), resolver, parts.placedBlocks(), parts.travelProgress(), portals,
                travelWorld, modes, stairsUp, stairsDown, new RememberedCaveEntrances(parts.memory()),
                parts.creatures(), parts.experience().costs());
    }

    private static List<TravelMode> travelModes(CompatRegistry compat, PlayerServices services,
                                                DocumentStore worldDocuments, String worldKey, Scene scene,
                                                Supplier<PlayerContext> now, BlockScanService blockScans,
                                                DimensionTravelServices portals) {
        List<TravelMode> modes = new ArrayList<>(compat.travelModes(services));
        List<VehicleDriver> drivers = compat.vehicleDrivers(services);
        if (!drivers.isEmpty()) {
            VehicleControls controls = new VehicleControls(worldDocuments, worldKey);
            modes.add(new VehicleTravelMode(drivers, compat.vehicleReaders(services), controls,
                    id -> scene.seen().structureOf(id), compat.flightStabilizers(services)));
        }
        modes.add(new PearlCrossing(portals));
        modes.add(new BoatCrossing(portals));
        modes.add(new MinecartMode(new ClientRailScout(now, blockScans), portals));
        return modes;
    }

    /** 构造纯服务端跟随能力：接上原版船/骆驼同乘、联动同乘、过门、联动远程武器帮打与事件出口。 */
    static FollowModule followModule(
            WalkTo walks,
            Scene scene,
            Interactions interactions,
            List<RideAlong> rideAlongs,
            DimensionTravelServices portals,
            CombatSenses combatSenses,
            ModRangedWeapons rangedWeapons,
            ItemsToKeep kept,
            HoldsSneak sneaks,
            TaskEventSink taskEvents) {
        LiveBattleMoves battleMoves = new LiveBattleMoves(
                walks, interactions.heldProjection(), rangedWeapons, kept);
        LiveFollowMoves moves = new LiveFollowMoves(
                walks, interactions, rideAlongs, portals, combatSenses, battleMoves, sneaks);
        return new FollowModule(walks, new LiveFollowView(scene.seen()), moves, taskEvents);
    }

    /** 构造纯服务端探索能力：复用服务端扫描、洞口观察与看得见结论表，关闭面向直播观众的额外闲时转头。 */
    static ExploreAbility exploreAbility(
            Supplier<PlayerContext> now,
            BlockScanService blockScans,
            WalkTo walks,
            WorldMemory memory,
            TaskEventSink taskEvents,
            Scene scene,
            EntityVisibilityTable entitySight,
            BlockVisibilityTable blockSight,
            ToIntFunction<String> shortBy, ActionCosts costs) {
        return ExploreAbility.live(now, blockScans, walks, memory, taskEvents, scene::caveOpenings, () -> null,
                entitySight, blockSight, shortBy, costs);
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
                () -> null, parts.blockSight());
    }

    /** 构造纯服务端睡觉能力并挂接夜晚生存需求的床可用读取接口与夜间休息入口。 */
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
                innerNeeds, parts.refusals()::shownMessage, parts.survivalWiring().autoSleep(),
                parts.blockSight(), parts.respawnReadings(), parts.experience().trips(),
                parts.experience().collector());
        // 睡觉模块登记后立即接上夜晚自动休息的床位判断、躺床与备床入口。
        parts.survivalWiring().attach(sleep.bedAvailability(), sleep, sleep, sleep::tonightsBed);
        return sleep;
    }

    /** 构造纯服务端战斗能力：与自卫共享战斗感观、联动远程武器与切磋记录，接入真实寻路拾荒与寻死出路。 */
    static FightModule fightModule(
            ServerBotAbilities.Parts parts,
            ClientDropPickup dropPickup,
            PermissionCheck permission,
            SuicideWayOut suicideWayOut) {
        DropConfirmations confirmations = parts.dropConfirmations();
        LiveFightMoves moves = new LiveFightMoves(
                parts.walks(), confirmations, parts.interactions().heldProjection(),
                parts.rangedWeapons(), dropPickup, parts.kept());
        return new FightModule(
                parts.combatSenses(), new LiveSeenTargets(parts.scene().seen(), parts.entitySight()),
                moves, permission, suicideWayOut,
                new LiveSparView(parts.scene().seen()), parts.sparPartner(),
                parts.experience().collector());
    }

    /** 服务端侧暂不消费出行进展：给一个空收件口，出行任务照常上报，这里收下即丢。 */
    static TravelProgressListener ignoringTravelProgress() {
        return progress -> { };
    }
}
