// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap.serverbot;

import org.maiwithu.maicraft.behavior.navigation.NavigationObstacles;

import com.google.gson.JsonObject;
import java.nio.file.Path;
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
import org.maiwithu.maicraft.ability.chat.ReadsChatEcho;
import org.maiwithu.maicraft.ability.chat.SendsChatMessage;
import org.maiwithu.maicraft.ability.design.api.BuildingArchives;
import org.maiwithu.maicraft.ability.drop.DropModule;
import org.maiwithu.maicraft.ability.eat.EatModule;
import org.maiwithu.maicraft.ability.equip.EquipModule;
import org.maiwithu.maicraft.ability.remember.RememberAbility;
import org.maiwithu.maicraft.ability.reserve.ReserveAbility;
import org.maiwithu.maicraft.ability.sequence.SequenceModule;
import org.maiwithu.maicraft.ability.timer.TimerAbility;
import org.maiwithu.maicraft.ability.timer.Timers;
import org.maiwithu.maicraft.behavior.acquire.engine.ItemAcquisition;
import org.maiwithu.maicraft.behavior.acquire.engine.ItemsInUse;
import org.maiwithu.maicraft.behavior.acquire.engine.LiveCarryReads;
import org.maiwithu.maicraft.behavior.acquire.engine.OffhandContents;
import org.maiwithu.maicraft.behavior.acquire.engine.ReadsCharacterPosition;
import org.maiwithu.maicraft.behavior.acquire.engine.ReadsItemRegistry;
import org.maiwithu.maicraft.behavior.acquire.engine.ReadsItemTags;
import org.maiwithu.maicraft.behavior.acquire.mining.ChainMiningLedger;
import org.maiwithu.maicraft.behavior.acquire.mining.ClientCollectsBlocks;
import org.maiwithu.maicraft.behavior.acquire.mining.DigsBlocks;
import org.maiwithu.maicraft.behavior.acquire.mining.LiveBlockDigging;
import org.maiwithu.maicraft.behavior.acquire.mining.ToolFirstDigging;
import org.maiwithu.maicraft.behavior.acquire.sources.ContainerSource;
import org.maiwithu.maicraft.behavior.approach.LiveApproachWorld;
import org.maiwithu.maicraft.behavior.approach.LiveApproaches;
import org.maiwithu.maicraft.behavior.approach.UnreachableFromHere;
import org.maiwithu.maicraft.behavior.combat.CombatSenses;
import org.maiwithu.maicraft.behavior.combat.ModRangedWeapons;
import org.maiwithu.maicraft.behavior.combat.SparPartner;
import org.maiwithu.maicraft.behavior.construction.ConstructionServices;
import org.maiwithu.maicraft.behavior.interaction.BlockBreaking;
import org.maiwithu.maicraft.behavior.interaction.ClientGameRefusals;
import org.maiwithu.maicraft.behavior.interaction.FirstPersonScene;
import org.maiwithu.maicraft.behavior.interaction.HoldsSneak;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.interaction.UseKeyProjection;
import org.maiwithu.maicraft.behavior.interaction.spi.BreakAccelerator;
import org.maiwithu.maicraft.behavior.inventory.CombinedCarriedBackpacks;
import org.maiwithu.maicraft.behavior.inventory.InventorySpace;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.inventory.ReservedItems;
import org.maiwithu.maicraft.behavior.inventory.containers.RareLootNotice;
import org.maiwithu.maicraft.behavior.inventory.containers.RememberedContainers;
import org.maiwithu.maicraft.behavior.inventory.containers.StandingContainers;
import org.maiwithu.maicraft.behavior.inventory.containers.StoresInContainer;
import org.maiwithu.maicraft.behavior.inventory.drops.ClientDropPickup;
import org.maiwithu.maicraft.behavior.inventory.drops.ClientStepsAside;
import org.maiwithu.maicraft.behavior.inventory.drops.DropAvoidance;
import org.maiwithu.maicraft.behavior.inventory.drops.DropsItems;
import org.maiwithu.maicraft.behavior.inventory.drops.ItemsTossedNotice;
import org.maiwithu.maicraft.behavior.inventory.drops.TossArc;
import org.maiwithu.maicraft.behavior.inventory.drops.TossesOnto;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientGearChanges;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientMovesToMainhand;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientStackMerger;
import org.maiwithu.maicraft.behavior.inventory.hands.LiveDigToolRule;
import org.maiwithu.maicraft.behavior.inventory.spi.CarriedBackpack;
import org.maiwithu.maicraft.behavior.inventory.spi.NetworkStorage;
import org.maiwithu.maicraft.behavior.lighting.FollowLighting;
import org.maiwithu.maicraft.behavior.lighting.LightingWorld;
import org.maiwithu.maicraft.behavior.menu.ClientMenuOpening;
import org.maiwithu.maicraft.behavior.navigation.WalkTo;
import org.maiwithu.maicraft.behavior.perception.ClientCampPitSight;
import org.maiwithu.maicraft.behavior.perception.ClientEntitySight;
import org.maiwithu.maicraft.behavior.perception.FacilityKinds;
import org.maiwithu.maicraft.behavior.perception.Scene;
import org.maiwithu.maicraft.behavior.perception.bodylanguage.NonverbalExchange;
import org.maiwithu.maicraft.behavior.permission.ClientCreatureSituations;
import org.maiwithu.maicraft.behavior.permission.OthersThingsNotice;
import org.maiwithu.maicraft.behavior.permission.PermissionCheck;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.permission.TrustedPlayers;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.behavior.survival.LiveSuicideWayOut;
import org.maiwithu.maicraft.behavior.travel.modes.DimensionTravelServices;
import org.maiwithu.maicraft.behavior.travel.planning.SceneSeenTargets;
import org.maiwithu.maicraft.behavior.travel.settle.ReadsPlacedBlocks;
import org.maiwithu.maicraft.behavior.travel.settle.TravelProgressListener;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.bootstrap.AcquisitionWiring;
import org.maiwithu.maicraft.bootstrap.DeferredInnerNeeds;
import org.maiwithu.maicraft.bootstrap.InstanceConfig;
import org.maiwithu.maicraft.bootstrap.ModFeatures;
import org.maiwithu.maicraft.bootstrap.PlayerViews;
import org.maiwithu.maicraft.bootstrap.SurvivalWiring;
import org.maiwithu.maicraft.compat.CompatRegistry;
import org.maiwithu.maicraft.game.interaction.PendingInteraction;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.InputDriver;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.serverlink.DirectServerReads;
import org.maiwithu.maicraft.game.serverlink.ServerReads;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.game.world.BlockVisibilityTable;
import org.maiwithu.maicraft.game.world.DropConfirmations;
import org.maiwithu.maicraft.game.world.EntityVisibilityTable;
import org.maiwithu.maicraft.game.world.FurnaceFuels;
import org.maiwithu.maicraft.game.world.GeneratedTerrain;
import org.maiwithu.maicraft.game.world.KeepInventoryRule;
import org.maiwithu.maicraft.game.world.ReadsLightLevels;
import org.maiwithu.maicraft.kernel.ability.AbilityRegistry;
import org.maiwithu.maicraft.kernel.event.TaskEventSink;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.network.ServerOperationException;
import org.maiwithu.maicraft.server.ServerOperationRegistry;

/**
 * 纯服务端模式全能力总装接线：覆盖全部 33 项原版能力与全部 5 项服务端可用联动能力
 * （含 {@code obtain}、{@code gather}、{@code design}/{@code build}、六项机器能力、{@code deposit}/{@code loot}/
 * {@code fill_pit}、{@code enchant}、{@code fish}、{@code use}、{@code light}、{@code suicide}、
 * {@code vehicle_assemble}/{@code vehicle_drive}、{@code maid_configure}/{@code gomoku_play} 与 {@code quest}），
 * 并交回随身背包、挖掘加速、连锁统计与物流网络清单供观察视图直接读取；全链路零客户端类与零 Baritone 依赖。
 */
final class ServerBotAbilities {

    private ServerBotAbilities() {}

    /** 纯服务端登记全部能力所需的完整现场部件。 */
    record Parts(
            Supplier<PlayerContext> now,
            Scene scene,
            WorldMemory memory,
            DocumentStore worldDocuments,
            String worldKey,
            Path configDirectory,
            Path designsFile,
            BuildingArchives buildingArchives,
            FacilityKinds facilities,
            ClientCampPitSight campPitSight,
            BlockScanService blockScans,
            GeneratedTerrain generatedTerrain,
            FurnaceFuels furnaceFuels,
            ReadsLightLevels lightLevels,
            LightingWorld lightingWorld,
            FollowLighting followLighting,
            ReservedItems reserved,
            ItemsInUse itemsInUse,
            ItemsToKeep kept,
            SendsChatMessage chatSender,
            ReadsChatEcho chatEcho,
            Timers timers,
            TaskEventSink taskEvents,
            InstanceConfig instanceConfig,
            DropConfirmations dropConfirmations,
            Interactions interactions,
            ClientMovesToMainhand toMainhand,
            InputDriver inputDriver,
            Supplier<BlockBreaking> diggings,
            LiveDigToolRule digTools,
            WalkTo walks,
            ReadsPlacedBlocks placedBlocks,
            HoldsSneak sneaks,
            /** 这条管线的寻路障碍服务：联动（如电梯）乘坐排除从它登记。 */
            NavigationObstacles obstacles,
            TravelProgressListener travelProgress,
            UnreachableFromHere unreachable,
            Protection protection,
            TrustedPlayers trusted,
            ClientCreatureSituations creatures,
            OthersThingsNotice othersNotice,
            RareLootNotice rareLootNotice,
            ClientGameRefusals refusals,
            CombatSenses combatSenses,
            ModRangedWeapons rangedWeapons,
            SparPartner sparPartner,
            KeepInventoryRule keepInventory,
            SurvivalWiring survivalWiring,
            CompatRegistry compat,
            ServerReads serverReads,
            /** 实体看得见结论表：感知每刻驱动，战斗与扫描读表内结论，这个世界一份。 */
            EntityVisibilityTable entitySight,
            /** 方块看得见结论表：感知每刻驱动，find 与采掘扫描读表内结论。 */
            BlockVisibilityTable blockSight,
            NonverbalExchange nonverbalExchange) {

        Parts(
                Supplier<PlayerContext> now,
                Scene scene,
                WorldMemory memory,
                DocumentStore worldDocuments,
                String worldKey,
                Path configDirectory,
                Path designsFile,
                BuildingArchives buildingArchives,
                FacilityKinds facilities,
                ClientCampPitSight campPitSight,
                BlockScanService blockScans,
                GeneratedTerrain generatedTerrain,
                FurnaceFuels furnaceFuels,
                ReadsLightLevels lightLevels,
                LightingWorld lightingWorld,
                FollowLighting followLighting,
                ReservedItems reserved,
                ItemsInUse itemsInUse,
                ItemsToKeep kept,
                SendsChatMessage chatSender,
                ReadsChatEcho chatEcho,
                Timers timers,
                TaskEventSink taskEvents,
                InstanceConfig instanceConfig,
                DropConfirmations dropConfirmations,
                Interactions interactions,
                ClientMovesToMainhand toMainhand,
                InputDriver inputDriver,
                Supplier<BlockBreaking> diggings,
                LiveDigToolRule digTools,
                WalkTo walks,
                ReadsPlacedBlocks placedBlocks,
                HoldsSneak sneaks,
                NavigationObstacles obstacles,
                TravelProgressListener travelProgress,
                UnreachableFromHere unreachable,
                Protection protection,
                TrustedPlayers trusted,
                ClientCreatureSituations creatures,
                OthersThingsNotice othersNotice,
                RareLootNotice rareLootNotice,
                ClientGameRefusals refusals,
                CombatSenses combatSenses,
                ModRangedWeapons rangedWeapons,
                SparPartner sparPartner,
                KeepInventoryRule keepInventory,
                SurvivalWiring survivalWiring,
                CompatRegistry compat,
                ServerReads serverReads) {
            this(now, scene, memory, worldDocuments, worldKey, configDirectory, designsFile, buildingArchives,
                    facilities, campPitSight, blockScans, generatedTerrain, furnaceFuels, lightLevels, lightingWorld,
                    followLighting, reserved, itemsInUse, kept, chatSender, chatEcho, timers, taskEvents,
                    instanceConfig, dropConfirmations, interactions, toMainhand, inputDriver, diggings, digTools,
                    walks, placedBlocks, sneaks, obstacles, travelProgress, unreachable, protection, trusted,
                    creatures, othersNotice, rareLootNotice, refusals, combatSenses, rangedWeapons, sparPartner,
                    keepInventory, survivalWiring, compat, serverReads,
                    new EntityVisibilityTable(), new BlockVisibilityTable(), NonverbalExchange.NONE);
        }

        Parts {
            Objects.requireNonNull(now, "now");
            Objects.requireNonNull(scene, "scene");
            Objects.requireNonNull(memory, "memory");
            Objects.requireNonNull(worldDocuments, "worldDocuments");
            Objects.requireNonNull(worldKey, "worldKey");
            Objects.requireNonNull(configDirectory, "configDirectory");
            Objects.requireNonNull(designsFile, "designsFile");
            Objects.requireNonNull(buildingArchives, "buildingArchives");
            Objects.requireNonNull(facilities, "facilities");
            Objects.requireNonNull(campPitSight, "campPitSight");
            Objects.requireNonNull(blockScans, "blockScans");
            Objects.requireNonNull(generatedTerrain, "generatedTerrain");
            Objects.requireNonNull(furnaceFuels, "furnaceFuels");
            Objects.requireNonNull(lightLevels, "lightLevels");
            Objects.requireNonNull(lightingWorld, "lightingWorld");
            Objects.requireNonNull(followLighting, "followLighting");
            Objects.requireNonNull(reserved, "reserved");
            Objects.requireNonNull(itemsInUse, "itemsInUse");
            Objects.requireNonNull(kept, "kept");
            Objects.requireNonNull(chatSender, "chatSender");
            Objects.requireNonNull(chatEcho, "chatEcho");
            Objects.requireNonNull(timers, "timers");
            Objects.requireNonNull(taskEvents, "taskEvents");
            Objects.requireNonNull(instanceConfig, "instanceConfig");
            Objects.requireNonNull(dropConfirmations, "dropConfirmations");
            Objects.requireNonNull(interactions, "interactions");
            Objects.requireNonNull(toMainhand, "toMainhand");
            Objects.requireNonNull(inputDriver, "inputDriver");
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
            Objects.requireNonNull(rareLootNotice, "rareLootNotice");
            Objects.requireNonNull(refusals, "refusals");
            Objects.requireNonNull(combatSenses, "combatSenses");
            Objects.requireNonNull(rangedWeapons, "rangedWeapons");
            Objects.requireNonNull(sparPartner, "sparPartner");
            Objects.requireNonNull(keepInventory, "keepInventory");
            Objects.requireNonNull(survivalWiring, "survivalWiring");
            Objects.requireNonNull(compat, "compat");
            Objects.requireNonNull(serverReads, "serverReads");
            Objects.requireNonNull(entitySight, "entitySight");
            Objects.requireNonNull(blockSight, "blockSight");
            Objects.requireNonNull(nonverbalExchange, "nonverbalExchange");
        }

        OffhandContents offhand() {
            return LiveCarryReads.offhand(now);
        }
    }

    private record Shared(
            BackpackView backpack,
            OffhandContents offhand,
            ReadsItemTags itemTags,
            ReadsItemRegistry itemRegistry,
            ReadsCharacterPosition position,
            ClientGearChanges gearChanges,
            PermissionCheck permission,
            LiveApproaches bringsClose,
            DeferredInnerNeeds innerNeeds,
            PlayerServices playerServices,
            ChainMiningLedger chainMining,
            List<BreakAccelerator> breakAccelerators,
            DigsBlocks digging,
            ClientDropPickup drops,
            ClientCollectsBlocks collects,
            DropsItems.Parts dropping,
            StoresInContainer.Parts storing,
            List<NetworkStorage> networks,
            List<CarriedBackpack> carriedBackpacks,
            InventorySpace space) {}

    /** 在服务端能力注册表中登记全部原版与联动能力，并返回观察视图共用的模组能力实例。 */
    static ModFeatures.WorldAbilities registerAll(AbilityRegistry registry, Parts parts) {
        return registerAll(registry, parts, null);
    }

    /** 在服务端能力注册表中登记全部原版与联动能力，并复用可选的权威设计库长连接。 */
    static ModFeatures.WorldAbilities registerAll(
            AbilityRegistry registry, Parts parts, @Nullable DocumentStore designDocuments) {
        Objects.requireNonNull(registry, "registry");
        Objects.requireNonNull(parts, "parts");
        registry.clearRegistered();

        Shared shared = sharedOf(parts);
        AcquisitionWiring.Deps acquireDeps = acquisitionDeps(parts, shared);
        ContainerSource containerSource = AcquisitionWiring.containerSource(acquireDeps);
        registry.register(AcquisitionWiring.obtainModule(acquireDeps, containerSource));

        ServerBotWorkWiring.Deps workDeps = workDeps(parts, shared, designDocuments);
        Function<Permissions, ConstructionServices> construction = ServerBotWorkWiring.constructionServices(workDeps);
        ItemAcquisition containerOnly = AcquisitionWiring.containerOnlyAcquisition(containerSource, acquireDeps);

        registerCoreAbilities(registry, parts, shared);
        ServerBotWorkWiring.registerConstructionAndMachines(registry, workDeps, construction);
        ServerBotWorkWiring.registerWorkAbilities(registry, workDeps, containerOnly, construction);
        registerMobilityAndCombat(registry, parts, shared, construction);
        ServerBotWorkWiring.registerSocialAndModAbilities(registry, workDeps);
        return new ModFeatures.WorldAbilities(shared.carriedBackpacks(), shared.breakAccelerators(),
                shared.chainMining(), shared.networks());
    }

    private static Shared sharedOf(Parts parts) {
        Supplier<PlayerContext> now = parts.now();
        BackpackView backpack = PlayerViews.backpack(now);
        OffhandContents offhand = parts.offhand();
        ReadsItemTags itemTags = LiveCarryReads.itemTags();
        ReadsItemRegistry itemRegistry = LiveCarryReads.itemRegistry();
        ReadsCharacterPosition position = LiveCarryReads.characterPosition(now);
        ClientMovesToMainhand toMainhand = parts.toMainhand();
        ClientGearChanges gearChanges = new ClientGearChanges(now, toMainhand);
        PermissionCheck permission = new PermissionCheck(parts.protection(), parts.creatures());
        LiveApproaches bringsClose = new LiveApproaches(now, new LiveApproachWorld(now), parts.walks(),
                permission, parts.digTools(), parts.unreachable(), parts.othersNotice());
        DeferredInnerNeeds innerNeeds = new DeferredInnerNeeds();
        ClientDropPickup drops = new ClientDropPickup(now, parts.walks(), parts.dropConfirmations());
        PlayerServices playerServices = new PlayerServices(now, bringsClose, parts.interactions(), toMainhand,
                gearChanges, parts.sneaks(), innerNeeds, parts.protection(), itemTags,
                parts.compat().menuLayouts(), parts.blockScans(), parts.serverReads(),
                backpack, parts.digTools(), parts.refusals(), parts.obstacles(), drops);
        ChainMiningLedger chainMining = new ChainMiningLedger();
        List<BreakAccelerator> breakAccelerators = parts.compat().breakAccelerators(playerServices);
        DigsBlocks digging = new ToolFirstDigging(new LiveBlockDigging(parts.diggings(),
                breakAccelerators, parts.othersNotice(), chainMining), parts.digTools(),
                innerNeeds, parts.kept(), itemTags);
        ClientCollectsBlocks collects = new ClientCollectsBlocks(bringsClose, digging, drops);
        DropAvoidance dropAvoidance = new DropAvoidance();
        ClientStepsAside stepsAside = new ClientStepsAside(parts.inputDriver(), dropAvoidance);
        DropsItems.Parts dropping = new DropsItems.Parts(FirstPersonScene::of, position,
                Optional.of(toMainhand), Optional.of(stepsAside), dropAvoidance);
        StoresInContainer.Parts storing = new StoresInContainer.Parts(
                (at, permissions) -> new ClientMenuOpening(at, permissions, parts.compat().menuLayouts(),
                        bringsClose, parts.interactions(), now),
                parts.memory(), parts.othersNotice());
        List<NetworkStorage> networks = parts.compat().networkStorages(playerServices);
        List<CarriedBackpack> carriedBackpacks = parts.compat().carriedBackpacks(playerServices);
        StandingContainers standingContainers = new StandingContainers(parts.memory(),
                StandingContainers.ReadsCells.fromPlayer(now), parts.facilities()::isContainer);
        InventorySpace space = new InventorySpace(parts.kept(), backpack,
                Optional.of(new ClientStackMerger(now)), CombinedCarriedBackpacks.of(carriedBackpacks),
                Optional.of(new RememberedContainers(standingContainers, position, parts.protection())),
                Optional.of(storing), () -> networks.stream().findFirst());
        return new Shared(backpack, offhand, itemTags, itemRegistry, position, gearChanges, permission,
                bringsClose, innerNeeds, playerServices, chainMining, breakAccelerators, digging, drops,
                collects, dropping, storing, networks, carriedBackpacks, space);
    }

    private static AcquisitionWiring.Deps acquisitionDeps(Parts parts, Shared shared) {
        return new AcquisitionWiring.Deps(
                parts.now(), shared.backpack(), shared.offhand(), shared.itemTags(), shared.itemRegistry(),
                shared.position(), parts.furnaceFuels(), parts.memory(), parts.blockScans(), parts.facilities(),
                parts.generatedTerrain(), parts.entitySight(), parts.blockSight(),
                parts.timers(), parts.interactions(), parts.walks(), parts.protection(),
                parts.creatures(), parts.othersNotice(), parts.rareLootNotice(), parts.itemsInUse(), parts.kept(),
                parts.survivalWiring(), parts.compat(), shared.playerServices(), shared.bringsClose(),
                parts.toMainhand(), shared.permission(), shared.innerNeeds(), shared.collects(), shared.digging(),
                shared.chainMining(), shared.space(), shared.drops(), shared.dropping().stepsAside());
    }

    private static ServerBotWorkWiring.Deps workDeps(
            Parts parts, Shared shared, @Nullable DocumentStore designDocuments) {
        return new ServerBotWorkWiring.Deps(
                parts.now(), parts.scene(), parts.memory(), parts.worldDocuments(), parts.worldKey(),
                parts.configDirectory(), parts.designsFile(), designDocuments, parts.buildingArchives(), parts.facilities(),
                parts.campPitSight(), parts.blockScans(), parts.generatedTerrain(), parts.lightLevels(),
                parts.lightingWorld(), parts.followLighting(), parts.instanceConfig(), shared.backpack(),
                shared.offhand(), shared.itemTags(), shared.itemRegistry(), shared.position(), parts.itemsInUse(),
                parts.kept(), parts.chatSender(), parts.chatEcho(), parts.dropConfirmations(), parts.interactions(),
                parts.toMainhand(), shared.gearChanges(), parts.diggings(), parts.walks(), parts.sneaks(),
                parts.protection(), parts.creatures(), parts.othersNotice(), parts.rareLootNotice(),
                parts.refusals(), parts.keepInventory(), parts.compat(), shared.playerServices(),
                shared.bringsClose(), shared.permission(), shared.innerNeeds(), shared.digging(), shared.drops(),
                shared.collects(), shared.chainMining(), shared.storing(), shared.space(), shared.networks(),
                parts.blockSight());
    }

    private static void registerCoreAbilities(AbilityRegistry registry, Parts parts, Shared shared) {
        Supplier<PlayerContext> now = parts.now();
        registry.register(NonverbalModule.live(
                new LiveNonverbalMoves(parts.scene().seen(), parts.nonverbalExchange(), parts.toMainhand(),
                        parts.walks(), shared.drops(), serverNonverbalKeys(now)),
                new ItemsTossedNotice(parts.taskEvents())));
        registry.register(new EatModule(shared.backpack(), shared.offhand(), PlayerViews.hunger(now),
                PlayerViews.foods(now), PlayerViews.equipment(now), PlayerViews.effects(now), shared.itemTags(),
                parts.interactions().heldProjection(), Optional.of(parts.toMainhand()), parts.kept()));
        registry.register(new EquipModule(shared.backpack(), shared.offhand(), PlayerViews.equipment(now),
                PlayerViews.gearFit(now), Optional.of(shared.space()), Optional.of(shared.gearChanges()),
                shared.itemTags()));
        registry.register(new DropModule(shared.backpack(), shared.offhand(), shared.itemTags(), shared.dropping(),
                (itemId, count, cell, permissions) -> new TossesOnto(itemId, count, cell,
                        TossArc.catchHeightOf(now.get(), cell), permissions, shared.bringsClose(),
                        parts.toMainhand(), FirstPersonScene::of)));
        registry.register(new RememberAbility(parts.memory(), shared.position(), new SceneSeenTargets(parts::scene)));
        registry.register(new ReserveAbility(parts.reserved(), shared.itemRegistry()));
        registry.register(new TimerAbility(parts.timers()));
        registry.register(new SequenceModule());
    }

    private static void registerMobilityAndCombat(AbilityRegistry registry, Parts parts, Shared shared,
                                                  Function<Permissions, ConstructionServices> construction) {
        DimensionTravelServices portals = ServerBotTravelWiring.dimensionServices(
                parts.now(), parts.blockScans(), parts.walks(), shared.innerNeeds(), parts.toMainhand(),
                parts.interactions(), construction, parts.memory(), parts.placedBlocks(),
                parts.travelProgress(), parts.sneaks());
        registry.register(ServerBotTravelWiring.travelAbility(
                parts, shared.playerServices(), portals, shared.digging(), shared.drops(), shared.permission()));
        registry.register(ServerBotTravelWiring.followModule(
                parts.walks(), parts.scene(), parts.interactions(),
                parts.compat().rideAlongs(shared.playerServices()), portals,
                parts.combatSenses(), parts.rangedWeapons(), parts.kept(), parts.sneaks(), parts.taskEvents()));
        registry.register(ServerBotTravelWiring.exploreAbility(
                parts.now(), parts.blockScans(), parts.walks(), parts.memory(), parts.taskEvents(), parts.scene(),
                parts.entitySight(), parts.blockSight()));
        registry.register(ServerBotTravelWiring.findModule(
                parts.now(), parts.blockScans(), new ClientEntitySight(parts.now(), parts.trusted(), parts.entitySight()),
                parts, parts.toMainhand(), shared.drops()));
        registry.register(ServerBotTravelWiring.sleepModule(
                parts, shared.bringsClose(), shared.collects(), shared.innerNeeds()));
        registry.register(ServerBotTravelWiring.fightModule(
                parts, shared.drops(), shared.permission(), new LiveSuicideWayOut(parts.now(), parts.keepInventory())));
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
