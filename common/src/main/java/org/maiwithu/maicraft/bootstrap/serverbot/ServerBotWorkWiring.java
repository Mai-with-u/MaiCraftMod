// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap.serverbot;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import org.jetbrains.annotations.Nullable;
import org.maiwithu.maicraft.ability.build.BuildModule;
import org.maiwithu.maicraft.ability.chat.ChatAbility;
import org.maiwithu.maicraft.ability.chat.LiveListeners;
import org.maiwithu.maicraft.ability.chat.ReadsChatEcho;
import org.maiwithu.maicraft.ability.chat.SendsChatMessage;
import org.maiwithu.maicraft.ability.chat.spi.TalkTo;
import org.maiwithu.maicraft.ability.deposit.DepositModule;
import org.maiwithu.maicraft.ability.design.DesignModule;
import org.maiwithu.maicraft.ability.design.LiveSiteCells;
import org.maiwithu.maicraft.ability.design.api.BuildingArchives;
import org.maiwithu.maicraft.ability.design.api.BuildingRecords;
import org.maiwithu.maicraft.ability.design.api.DesignStore;
import org.maiwithu.maicraft.ability.enchant.EnchantModule;
import org.maiwithu.maicraft.ability.enchant.AnvilModule;
import org.maiwithu.maicraft.ability.fillpit.FillPitModule;
import org.maiwithu.maicraft.ability.fish.FishModule;
import org.maiwithu.maicraft.ability.gather.GatherAbility;
import org.maiwithu.maicraft.ability.gather.LiveSceneTargets;
import org.maiwithu.maicraft.ability.gather.LiveSpotReads;
import org.maiwithu.maicraft.ability.gomoku.GomokuPlayModule;
import org.maiwithu.maicraft.ability.gomoku.LiveBoards;
import org.maiwithu.maicraft.ability.gomoku.spi.GomokuBoards;
import org.maiwithu.maicraft.ability.light.LightModule;
import org.maiwithu.maicraft.ability.loot.LootModule;
import org.maiwithu.maicraft.ability.machine.MachineAbilities;
import org.maiwithu.maicraft.ability.machine.MachineVehicles;
import org.maiwithu.maicraft.ability.maid.LiveMaids;
import org.maiwithu.maicraft.ability.maid.MaidConfigureModule;
import org.maiwithu.maicraft.ability.maid.spi.MaidSettings;
import org.maiwithu.maicraft.ability.quest.QuestModule;
import org.maiwithu.maicraft.ability.suicide.SuicideModule;
import org.maiwithu.maicraft.ability.use.UseModule;
import org.maiwithu.maicraft.ability.vehicle.VehicleArchives;
import org.maiwithu.maicraft.ability.vehicle.VehicleAssembleModule;
import org.maiwithu.maicraft.ability.vehicle.VehicleDriveModule;
import org.maiwithu.maicraft.ability.vehicle.api.VehicleControls;
import org.maiwithu.maicraft.behavior.acquire.cook.RegistryToolRequirements;
import org.maiwithu.maicraft.behavior.acquire.engine.ItemAcquisition;
import org.maiwithu.maicraft.behavior.acquire.engine.ItemsInUse;
import org.maiwithu.maicraft.behavior.acquire.OffhandContents;
import org.maiwithu.maicraft.behavior.acquire.ReadsCharacterPosition;
import org.maiwithu.maicraft.behavior.acquire.ReadsItemRegistry;
import org.maiwithu.maicraft.behavior.acquire.ReadsItemTags;
import org.maiwithu.maicraft.behavior.acquire.field.ClientCropReplanting;
import org.maiwithu.maicraft.behavior.acquire.mining.ChainMiningLedger;
import org.maiwithu.maicraft.behavior.acquire.mining.ClientCollectsBlocks;
import org.maiwithu.maicraft.behavior.acquire.mining.DigsBlocks;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.acquire.trade.ClientTradeMenuReads;
import org.maiwithu.maicraft.behavior.approach.ApproachTarget;
import org.maiwithu.maicraft.behavior.approach.LiveApproaches;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.construction.AnchorResolver;
import org.maiwithu.maicraft.behavior.construction.ConstructionServices;
import org.maiwithu.maicraft.behavior.construction.LiveClicks;
import org.maiwithu.maicraft.behavior.construction.LiveGroundHeights;
import org.maiwithu.maicraft.behavior.construction.LiveHolds;
import org.maiwithu.maicraft.behavior.construction.LivePlacements;
import org.maiwithu.maicraft.behavior.construction.LiveSite;
import org.maiwithu.maicraft.behavior.construction.LiveTravels;
import org.maiwithu.maicraft.behavior.construction.MemoryLedger;
import org.maiwithu.maicraft.behavior.construction.PermissionGuards;
import org.maiwithu.maicraft.behavior.navigation.SealedPocket;
import org.maiwithu.maicraft.behavior.construction.ShowsPreview;
import org.maiwithu.maicraft.behavior.construction.spi.PlacementRules;
import org.maiwithu.maicraft.behavior.interaction.BlockBreaking;
import org.maiwithu.maicraft.behavior.interaction.ClientGameRefusals;
import org.maiwithu.maicraft.behavior.interaction.ClientItemFrameHits;
import org.maiwithu.maicraft.behavior.interaction.HoldsSneak;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.interaction.spi.DismantleTool;
import org.maiwithu.maicraft.behavior.inventory.InventorySpace;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.inventory.ReservedItems;
import org.maiwithu.maicraft.behavior.inventory.containers.RareLootNotice;
import org.maiwithu.maicraft.behavior.inventory.containers.StoresInContainer;
import org.maiwithu.maicraft.behavior.inventory.drops.ClientDropPickup;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientGearChanges;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientMovesToMainhand;
import org.maiwithu.maicraft.behavior.inventory.spi.CarriedBackpack;
import org.maiwithu.maicraft.behavior.inventory.spi.NetworkStorage;
import org.maiwithu.maicraft.behavior.lighting.FollowLighting;
import org.maiwithu.maicraft.behavior.lighting.LightingWorld;
import org.maiwithu.maicraft.behavior.menu.client.ClientMenuOpening;
import org.maiwithu.maicraft.behavior.navigation.WalkTo;
import org.maiwithu.maicraft.behavior.perception.ClientCampPitSight;
import org.maiwithu.maicraft.behavior.perception.FacilityKinds;
import org.maiwithu.maicraft.behavior.perception.Scene;
import org.maiwithu.maicraft.behavior.perception.SeenCreatures;
import org.maiwithu.maicraft.behavior.perception.looking.LooksAfterReading;
import org.maiwithu.maicraft.behavior.perception.looking.LooksForPicture;
import org.maiwithu.maicraft.behavior.permission.ClientCreatureSituations;
import org.maiwithu.maicraft.behavior.permission.OthersThingsNotice;
import org.maiwithu.maicraft.behavior.permission.PermissionCheck;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.recipe.GameRecipeTable;
import org.maiwithu.maicraft.behavior.recipe.GameRecipes;
import org.maiwithu.maicraft.behavior.recipe.RecipeLookup;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.behavior.travel.planning.SceneSeenTargets;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.bootstrap.InstanceConfig;
import org.maiwithu.maicraft.bootstrap.LookupSources;
import org.maiwithu.maicraft.bootstrap.ModFeatures;
import org.maiwithu.maicraft.bootstrap.PlayerViews;
import org.maiwithu.maicraft.compat.CompatRegistry;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.ClientFishingHookFacts;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.game.world.BlockVisibilityTable;
import org.maiwithu.maicraft.game.world.ClientCommandTree;
import org.maiwithu.maicraft.game.world.ClientLocalizedNames;
import org.maiwithu.maicraft.game.world.DropConfirmations;
import org.maiwithu.maicraft.game.world.FurnaceFuels;
import org.maiwithu.maicraft.game.world.GeneratedTerrain;
import org.maiwithu.maicraft.game.world.KeepInventoryRule;
import org.maiwithu.maicraft.game.world.ReadsLightLevels;
import org.maiwithu.maicraft.game.world.ReadsLocalizedNames;
import org.maiwithu.maicraft.game.world.SaveIdentity;
import org.maiwithu.maicraft.kernel.ability.AbilityModule;
import org.maiwithu.maicraft.kernel.ability.AbilityRegistry;
import org.maiwithu.maicraft.kernel.event.ChatEventLog;
import org.maiwithu.maicraft.kernel.event.StoredEventJournal;
import org.maiwithu.maicraft.kernel.event.TaskEventLog;
import org.maiwithu.maicraft.kernel.goal.GoalRunTable;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.mcp.tool.EventsTool;
import org.maiwithu.maicraft.mcp.tool.ExecuteTool;
import org.maiwithu.maicraft.mcp.tool.GameThread;
import org.maiwithu.maicraft.mcp.tool.GoalTool;
import org.maiwithu.maicraft.mcp.tool.LookupTool;
import org.maiwithu.maicraft.mcp.tool.ObserveTool;
import org.maiwithu.maicraft.mcp.tool.ToolDispatcher;
import org.maiwithu.maicraft.mcp.view.MenuView;
import org.maiwithu.maicraft.mcp.view.SelfView;

/**
 * 纯服务端建造、采集、整理、附魔、钓鱼、用东西、照明、寻死、机器、载具、对话联动与任务书能力的接线：
 * 使用双端 {@link LivePlacements} 与 {@link LiveClicks} 驱动权威施工，直接读写服务端权威图纸库与建筑/机器档案，
 * 全链路零客户端类与零 Baritone 依赖。
 */
final class ServerBotWorkWiring {

    private ServerBotWorkWiring() {}

    /** 构建施工、作业与联动能力所需的全部双端现场依赖。 */
    record Deps(
            Supplier<PlayerContext> now,
            Scene scene,
            WorldMemory memory,
            DocumentStore worldDocuments,
            String worldKey,
            Path configDirectory,
            Path designsFile,
            @Nullable DocumentStore designDocuments,
            BuildingArchives buildingArchives,
            FacilityKinds facilities,
            ClientCampPitSight campPitSight,
            BlockScanService blockScans,
            GeneratedTerrain generatedTerrain,
            ReadsLightLevels lightLevels,
            LightingWorld lightingWorld,
            FollowLighting followLighting,
            InstanceConfig instanceConfig,
            BackpackView backpack,
            OffhandContents offhand,
            ReadsItemTags itemTags,
            ReadsItemRegistry itemRegistry,
            ReadsCharacterPosition position,
            ItemsInUse itemsInUse,
            ItemsToKeep kept,
            /** 预留：填坑挑垫料只过预留，不过"上一个目标刚拿到的"保护。 */
            ReservedItems reserved,
            SendsChatMessage chatSender,
            ReadsChatEcho chatEcho,
            DropConfirmations dropConfirmations,
            Interactions interactions,
            ClientMovesToMainhand toMainhand,
            ClientGearChanges gearChanges,
            Supplier<BlockBreaking> diggings,
            WalkTo walks,
            HoldsSneak sneaks,
            Protection protection,
            ClientCreatureSituations creatures,
            OthersThingsNotice othersNotice,
            RareLootNotice rareLootNotice,
            ClientGameRefusals refusals,
            KeepInventoryRule keepInventory,
            CompatRegistry compat,
            PlayerServices playerServices,
            LiveApproaches bringsClose,
            PermissionCheck permission,
            ItemNeeds innerNeeds,
            DigsBlocks digging,
            ClientDropPickup drops,
            ClientCollectsBlocks collects,
            ChainMiningLedger chainMining,
            StoresInContainer.Parts storing,
            InventorySpace space,
            List<NetworkStorage> networks,
            /** 方块看得见结论表：机器盲扫去透视读它，感知每刻驱动。 */
            BlockVisibilityTable blockSight,
            AttemptCollector attempts) {

        Deps {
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
            Objects.requireNonNull(lightLevels, "lightLevels");
            Objects.requireNonNull(lightingWorld, "lightingWorld");
            Objects.requireNonNull(followLighting, "followLighting");
            Objects.requireNonNull(instanceConfig, "instanceConfig");
            Objects.requireNonNull(backpack, "backpack");
            Objects.requireNonNull(offhand, "offhand");
            Objects.requireNonNull(itemTags, "itemTags");
            Objects.requireNonNull(itemRegistry, "itemRegistry");
            Objects.requireNonNull(position, "position");
            Objects.requireNonNull(itemsInUse, "itemsInUse");
            Objects.requireNonNull(reserved, "reserved");
            Objects.requireNonNull(kept, "kept");
            Objects.requireNonNull(chatSender, "chatSender");
            Objects.requireNonNull(chatEcho, "chatEcho");
            Objects.requireNonNull(dropConfirmations, "dropConfirmations");
            Objects.requireNonNull(interactions, "interactions");
            Objects.requireNonNull(toMainhand, "toMainhand");
            Objects.requireNonNull(gearChanges, "gearChanges");
            Objects.requireNonNull(diggings, "diggings");
            Objects.requireNonNull(walks, "walks");
            Objects.requireNonNull(sneaks, "sneaks");
            Objects.requireNonNull(protection, "protection");
            Objects.requireNonNull(creatures, "creatures");
            Objects.requireNonNull(othersNotice, "othersNotice");
            Objects.requireNonNull(rareLootNotice, "rareLootNotice");
            Objects.requireNonNull(refusals, "refusals");
            Objects.requireNonNull(keepInventory, "keepInventory");
            Objects.requireNonNull(compat, "compat");
            Objects.requireNonNull(playerServices, "playerServices");
            Objects.requireNonNull(bringsClose, "bringsClose");
            Objects.requireNonNull(permission, "permission");
            Objects.requireNonNull(innerNeeds, "innerNeeds");
            Objects.requireNonNull(digging, "digging");
            Objects.requireNonNull(drops, "drops");
            Objects.requireNonNull(collects, "collects");
            Objects.requireNonNull(chainMining, "chainMining");
            Objects.requireNonNull(storing, "storing");
            Objects.requireNonNull(space, "space");
            Objects.requireNonNull(networks, "networks");
            Objects.requireNonNull(blockSight, "blockSight");
            Objects.requireNonNull(attempts, "attempts");
        }
    }

    /** 构建纯服务端真实施工服务：接上双端放置预测、潜行出手、联动扳手拆机与放置规则。 */
    static Function<Permissions, ConstructionServices> constructionServices(Deps deps) {
        List<DismantleTool> dismantlers = deps.compat().dismantleTools(deps.playerServices());
        List<PlacementRules> placementRules = deps.compat().placementRules();
        return permissions -> {
            LiveSite site = new LiveSite(deps.now(), deps.protection(), deps.generatedTerrain());
            return new ConstructionServices(site, deps.bringsClose(),
                    new LivePlacements(deps.now(), placementRules),
                    new LiveClicks(deps.interactions(), deps.sneaks()),
                    deps.digging(), deps.innerNeeds(),
                    new LiveHolds(deps.toMainhand(), deps.now()),
                    new PermissionGuards(deps::permission, permissions, site::dimension),
                    new MemoryLedger(deps.memory(), site::dimension),
                    new LiveTravels(deps.walks()), SealedPocket.NONE, dismantlers, placementRules, deps.attempts());
        };
    }

    /** 登记建筑设计、建造施工与全部六项机器能力，统一读写服务端权威图纸库与建筑/机器档案。 */
    static void registerConstructionAndMachines(AbilityRegistry registry, Deps deps,
                                                Function<Permissions, ConstructionServices> construction) {
        // 优先复用服务端共享的权威设计库长连接，避免同进程重复打开第二份 designs.sqlite。
        DesignStore designs = deps.designDocuments() != null
                ? new DesignStore(deps.designDocuments())
                : new DesignStore(deps.designsFile());
        AnchorResolver anchors = anchors(deps);
        Path schematics = deps.configDirectory().resolveSibling("schematics");
        // 建筑完工建档时同步写入 WorldMemory，自动触发 world_memory_changed 事件与双端交接同步。
        BuildingRecords buildings = new BuildingRecords(deps.buildingArchives(), deps.memory(),
                archive -> deps.memory().rememberBuilding(
                        new WorldPosition(archive.anchor().getX(), archive.anchor().getY(),
                                archive.anchor().getZ(), archive.dimension()),
                        archive.name(), Instant.now()),
                id -> deps.facilities().isContainer(id) || deps.facilities().isWorkstation(id));
        registry.register(new DesignModule(designs, anchors, ShowsPreview.NONE, schematics, buildings,
                new LiveSiteCells(deps.now(), deps.protection(), deps.generatedTerrain())));
        registry.register(new BuildModule(designs, anchors, schematics, construction, buildings));

        RecipeLookup recipes = new RecipeLookup(deps.compat().recipeViewers(),
                new GameRecipeTable(GameRecipes.fromPlayer(deps.now())));
        VehicleControls controls = new VehicleControls(deps.worldDocuments(), deps.worldKey());
        MachineVehicles vehicles = new MachineVehicles(
                deps.compat().vehicleReaders(deps.playerServices()), controls,
                id -> deps.scene().seen().structureOf(id),
                deps.compat().trainSchedulers(deps.playerServices()),
                id -> deps.scene().seen().gameEntityOf(id),
                deps.compat().flightStabilizers(deps.playerServices()),
                deps.compat().structureWorksites(deps.playerServices()));
        for (AbilityModule module : MachineAbilities.all(deps.now(),
                deps.compat().machineTypes(deps.playerServices()),
                deps.compat().networkReaders(deps.playerServices()), deps.networks(),
                recipes, deps.innerNeeds(), deps.bringsClose(), deps.interactions(),
                new SceneSeenTargets(deps::scene), deps.memory(), deps.memory(),
                deps.worldDocuments(), deps.worldKey(), anchors, Optional.of(designs),
                construction, deps.instanceConfig().machineBlockLimits(),
                deps.compat().placementRules(), deps.compat().itemSettings(deps.playerServices()),
                vehicles, deps.compat().menuLayouts(), deps.drops(), deps.blockSight(), deps.attempts(),
                ClientLocalizedNames.builtIn())) {
            registry.register(module);
        }
    }

    /** 登记用东西、采集、整理（存箱/搜刮/填坑）、附魔、钓鱼、照明与寻死能力。 */
    static void registerWorkAbilities(AbilityRegistry registry, Deps deps,
                                      ItemAcquisition containerOnlyAcquisition,
                                      Function<Permissions, ConstructionServices> construction) {
        // 倒桶读数与点名投料使用同一份机器登记。
        var machines = deps.compat().machineTypes(deps.playerServices());
        registry.register(UseModule.live(deps.now(), deps.interactions(), deps.bringsClose(),
                deps.toMainhand(), deps.innerNeeds(), deps::scene, deps.blockScans(), deps.refusals(),
                deps.walks(), deps.dropConfirmations(), deps.memory(), deps::protection, deps.creatures(),
                deps.space(), deps.facilities(), deps.sneaks(), deps.compat().menuLayouts(), deps.diggings(),
                deps.othersNotice(), deps.rareLootNotice(), () -> deps.networks().stream().findFirst(),
                deps.compat().subWorldBlockAccesses(deps.playerServices()), null, null,
                machines));

        ClientItemFrameHits frames = new ClientItemFrameHits(deps.now(), deps.bringsClose());
        registry.register(new GatherAbility(
                new LiveSceneTargets(deps::scene, frames, deps.now()),
                new LiveSpotReads(deps.now()),
                (target, permissions, records) -> deps.bringsClose().toward(
                        ApproachTarget.ofBlockToDig(target), permissions, records),
                deps.digging(), new RegistryToolRequirements(),
                new ClientCropReplanting(deps.toMainhand(), deps.interactions(), deps.now()),
                deps.drops(), deps.permission(), deps.backpack(), deps.offhand(), frames, deps.chainMining(),
                deps.attempts(), ClientLocalizedNames.builtIn()));

        registry.register(DepositModule.live(deps.now(), deps.storing(), deps.collects(), deps.itemTags(),
                deps.memory(), deps.backpack(), deps.blockScans(), deps.protection(), deps::scene,
                deps.facilities(), () -> deps.networks().stream().findFirst(), deps.kept(),
                deps.compat().menuLayouts(), deps.bringsClose(), deps.interactions(), deps.toMainhand(),
                deps.sneaks(), deps.itemRegistry(), deps.blockSight(), deps.attempts(), machines));
        registry.register(LootModule.live(deps.now(), deps::scene, deps.memory(), deps.blockScans(),
                deps.protection(), deps.facilities(), deps.collects(), deps.compat().menuLayouts(),
                deps.bringsClose(), deps.interactions(), deps.toMainhand(), deps.sneaks(), deps.kept(),
                deps.rareLootNotice(), deps.blockSight(), deps.attempts()));
        // 填坑的目的就是消耗废料，"上一个目标刚拿到的"保护不该把它挡成身上没料：只过主人写下的预留。
        registry.register(FillPitModule.live(deps::scene, deps.memory(), deps.protection(), deps.campPitSight(),
                deps.walks(), deps.interactions(), deps.toMainhand(), deps.reserved(), deps.attempts()));

        // 纯服务端角色同样按原版界面报价操作，不能绕过等级上限。
        registry.register(new AnvilModule(deps.now(),
                (at, permissions) -> new ClientMenuOpening(at, permissions, deps.compat().menuLayouts(),
                        deps.bringsClose(), deps.interactions(), deps.now()), new SceneSeenTargets(deps::scene)));
        registry.register(new EnchantModule(deps.now(), containerOnlyAcquisition, deps.space(),
                (at, permissions) -> new ClientMenuOpening(at, permissions, deps.compat().menuLayouts(),
                        deps.bringsClose(), deps.interactions(), deps.now()),
                new SceneSeenTargets(deps::scene), deps.memory(), deps.blockScans(),
                deps.itemTags(), deps.itemRegistry(), deps.attempts()));

        registry.register(new FishModule(deps.now(), deps.innerNeeds(), deps.toMainhand(), deps.walks(),
                deps.drops(), deps.space(), new ClientFishingHookFacts(deps.now()), deps.itemsInUse()::noteGained,
                deps.attempts()));

        registry.register(new LightModule(deps.followLighting(), anchors(deps), deps.position(), construction,
                deps.lightLevels(), deps.lightingWorld(), deps.backpack(), deps.offhand()));

        registry.register(SuicideModule.live(deps.now(), deps.walks(), deps.interactions(), deps.toMainhand(),
                deps.gearChanges(), PlayerViews.effects(deps.now()), deps.protection(), deps.permission(),
                deps.chatSender()::send, deps.chatEcho()::mark, deps.chatEcho()::shownSince, deps.keepInventory()));
    }

    /** 登记聊天（含点名女仆/实体说话）、女仆设置、五子棋、任务书与载具组装/驾驶能力。 */
    static void registerSocialAndModAbilities(AbilityRegistry registry, Deps deps) {
        List<TalkTo> talkTos = deps.compat().talkTos(deps.playerServices());
        List<MaidSettings> maidSettings = deps.compat().maidSettings(deps.playerServices());
        SeenCreatures seenCreatures = new SeenCreatures(deps::scene, deps.now(), deps.compat()::whyNotWorking);
        ClientCommandTree commandTree = new ClientCommandTree();
        registry.register(new ChatAbility(deps.chatSender(), deps.chatEcho(), ServerBotChat.noDraftScreen(),
                deps.instanceConfig().allowGameCommands(), false,
                command -> commandTree.adminOnly(deps.now().get(), command),
                new LiveListeners(seenCreatures, () -> talkTos)));
        registry.register(new MaidConfigureModule(new LiveMaids(seenCreatures, () -> maidSettings)));
        List<GomokuBoards> gomokuBoards = deps.compat().gomokuBoards(deps.playerServices());
        registry.register(new GomokuPlayModule(new LiveBoards(deps::scene, deps.now(),
                () -> gomokuBoards, deps.compat()::whyNotWorking)));
        registry.register(new QuestModule(deps.compat().questBooks(deps.playerServices())));
        registerVehicles(registry, deps);
    }

    private static void registerVehicles(AbilityRegistry registry, Deps deps) {
        Supplier<BlockPos> feet = () -> deps.now().get() == null || deps.now().get().player() == null
                ? BlockPos.ZERO : deps.now().get().player().blockPosition();
        Supplier<String> dimension = () -> deps.now().get() == null || deps.now().get().gameLevel() == null
                ? "" : deps.now().get().gameLevel().dimension().location().toString();
        VehicleControls controls = new VehicleControls(deps.worldDocuments(), deps.worldKey());
        registry.register(new VehicleAssembleModule(
                deps.compat().vehicleAssemblers(deps.playerServices()),
                new SceneSeenTargets(deps::scene), id -> deps.scene().seen().structureOf(id),
                deps.memory(), feet,
                new VehicleArchives(controls, deps.worldDocuments(), deps.worldKey(),
                        deps.compat().vehicleReaders(deps.playerServices()), dimension,
                        identity -> deps.scene().seen().idOfStructure(identity)),
                MachineAbilities.archivedMachines(deps.worldDocuments(), deps.worldKey()),
                deps.compat().machineTypes(deps.playerServices()), dimension));
        registry.register(new VehicleDriveModule(
                deps.compat().vehicleDrivers(deps.playerServices()),
                deps.compat().vehicleReaders(deps.playerServices()), controls,
                new SceneSeenTargets(deps::scene), id -> deps.scene().seen().structureOf(id),
                deps.memory(), feet, deps.compat().flightStabilizers(deps.playerServices())));
    }

    /** 组装纯服务端五工具 MCP 分发器：对齐观察视图（随身背包、网络快照、菜单布局、交易报价与建筑档案）与查资料；闲时转头看接口传 null 即自然不动视线。 */
    static ToolDispatcher buildDispatcher(
            Supplier<PlayerContext> now, AbilityRegistry abilities, CompatRegistry compat,
            Scene scene, WorldMemory memory, BuildingArchives buildingArchives, FacilityKinds kinds,
            Protection protection, ReservedItems reserved, ModFeatures.WorldAbilities worldAbilities,
            GoalRunTable goals, GameThread gameThread, TaskEventLog taskEvents, ChatEventLog chatEvents,
            @Nullable StoredEventJournal selfJournal, @Nullable StoredEventJournal chatJournal,
            SaveIdentity saveIdentity, String serverVersion,
            Supplier<SelfView.Identity> selfIdentity, Supplier<SelfView.AfterDeath> afterDeath,
            LooksAfterReading looks, LooksForPicture pictureLook, FurnaceFuels furnaceFuels) {
        ReadsLocalizedNames localizedNames = ClientLocalizedNames.builtIn();
        LooksAfterReading resolvedLooks = looks == null ? LooksAfterReading.NONE : looks;
        LooksForPicture resolvedPictureLook = pictureLook == null ? LooksForPicture.NONE : pictureLook;
        LookupTool lookup = LookupSources.lookupTool(abilities, compat, now,
                gameThread, false, serverVersion, resolvedLooks,
                LookupSources.craftableCandidates(now, furnaceFuels));
        MenuView.Reads menuReads = new MenuView.Reads(
                new ServerBotOpenScreenReads(now, compat.menuLayouts()), new ClientTradeMenuReads(now),
                worldAbilities.networks());
        ObserveTool.Pictures pictures = new ObserveTool.Pictures(
                null, () -> resolvedPictureLook, () -> buildingArchives);
        ObserveTool observe = new ObserveTool(() -> scene, () -> memory, goals, gameThread, List::of, () -> menuReads,
                () -> reserved.list().stream()
                        .map(entry -> new SelfView.Reserved(entry.item(), entry.atLeast(), reserved.carriedFor(entry)))
                        .toList(),
                resolvedLooks, selfIdentity, afterDeath, pictures, () -> protection,
                () -> carriedBackpacksOf(worldAbilities),
                () -> ModFeatures.activeInWorld(compat, worldAbilities.breakAccelerators(), kinds.hasLootrContainers()),
                () -> worldAbilities.chainMining().lastSummary().orElse(null),
                () -> rememberedNetworksOf(worldAbilities),
                localizedNames);
        ExecuteTool execute = new ExecuteTool(abilities, goals, gameThread, resolvedLooks, localizedNames);
        GoalTool goal = new GoalTool(goals, gameThread, selfIdentity);
        EventsTool events = new EventsTool(taskEvents, chatEvents, selfJournal, chatJournal, goals, gameThread,
                () -> saveIdentity);
        return new ToolDispatcher(List.of(observe, lookup, execute, goal, events));
    }

    private static List<CarriedBackpack.CarriedPack> carriedBackpacksOf(ModFeatures.WorldAbilities worldAbilities) {
        List<CarriedBackpack.CarriedPack> packs = new ArrayList<>();
        for (CarriedBackpack backpack : worldAbilities.carriedBackpacks()) {
            packs.addAll(backpack.carried());
        }
        return List.copyOf(packs);
    }

    private static List<NetworkStorage.RememberedNetwork> rememberedNetworksOf(ModFeatures.WorldAbilities worldAbilities) {
        List<NetworkStorage.RememberedNetwork> remembered = new ArrayList<>();
        for (NetworkStorage network : worldAbilities.networks()) {
            remembered.addAll(network.rememberedNetworks());
        }
        return List.copyOf(remembered);
    }

    private static AnchorResolver anchors(Deps deps) {
        return new AnchorResolver(new SceneSeenTargets(deps::scene), deps.memory(),
                deps.position(), new LiveGroundHeights(deps.now()));
    }
}
