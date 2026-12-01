// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.maiwithu.maicraft.ability.obtain.ObtainAbility;
import org.maiwithu.maicraft.ability.timer.Timers;
import org.maiwithu.maicraft.behavior.acquire.cook.ClientBrewingReads;
import org.maiwithu.maicraft.behavior.acquire.cook.ClientWorkstationPlacer;
import org.maiwithu.maicraft.behavior.acquire.cook.FurnacesLeftCooking;
import org.maiwithu.maicraft.behavior.acquire.cook.LiveTransformSites;
import org.maiwithu.maicraft.behavior.acquire.cook.LiveWorkTools;
import org.maiwithu.maicraft.behavior.acquire.cook.MenuRecipeRuns;
import org.maiwithu.maicraft.behavior.acquire.cook.RegistryRecipeReads;
import org.maiwithu.maicraft.behavior.acquire.cook.RegistryToolRequirements;
import org.maiwithu.maicraft.behavior.acquire.cook.StationsLeftCooking;
import org.maiwithu.maicraft.behavior.acquire.cook.TransformSites;
import org.maiwithu.maicraft.behavior.acquire.cook.WorkstationRecipe;
import org.maiwithu.maicraft.behavior.acquire.engine.BackpackWithArmor;
import org.maiwithu.maicraft.behavior.acquire.engine.ItemAcquisition;
import org.maiwithu.maicraft.behavior.acquire.engine.ItemsInUse;
import org.maiwithu.maicraft.behavior.acquire.engine.OffhandContents;
import org.maiwithu.maicraft.behavior.acquire.engine.ReadsCharacterPosition;
import org.maiwithu.maicraft.behavior.acquire.engine.ReadsItemRegistry;
import org.maiwithu.maicraft.behavior.acquire.engine.ReadsItemTags;
import org.maiwithu.maicraft.behavior.acquire.field.ClientCreatureScans;
import org.maiwithu.maicraft.behavior.acquire.field.ClientCreatureSight;
import org.maiwithu.maicraft.behavior.acquire.field.ClientCropReplanting;
import org.maiwithu.maicraft.behavior.acquire.field.LiveHuntMoves;
import org.maiwithu.maicraft.behavior.acquire.field.LiveHunts;
import org.maiwithu.maicraft.behavior.acquire.mining.Campground;
import org.maiwithu.maicraft.behavior.acquire.mining.ChainMiningLedger;
import org.maiwithu.maicraft.behavior.acquire.mining.ClientCollectsBlocks;
import org.maiwithu.maicraft.behavior.acquire.mining.ClientStairsDown;
import org.maiwithu.maicraft.behavior.acquire.mining.ClientYieldScans;
import org.maiwithu.maicraft.behavior.acquire.mining.DigsBlocks;
import org.maiwithu.maicraft.behavior.acquire.mining.DigsStairsDown;
import org.maiwithu.maicraft.behavior.acquire.mining.DugPits;
import org.maiwithu.maicraft.behavior.acquire.mining.LiveStairsSite;
import org.maiwithu.maicraft.behavior.acquire.mining.PitBackfill;
import org.maiwithu.maicraft.behavior.acquire.sources.BlockApplicationSource;
import org.maiwithu.maicraft.behavior.acquire.sources.BrewingSource;
import org.maiwithu.maicraft.behavior.acquire.sources.ContainerSource;
import org.maiwithu.maicraft.behavior.acquire.sources.ContainerStationSource;
import org.maiwithu.maicraft.behavior.acquire.sources.FluidTransformSource;
import org.maiwithu.maicraft.behavior.acquire.sources.GroundDropSource;
import org.maiwithu.maicraft.behavior.acquire.sources.HarvestSource;
import org.maiwithu.maicraft.behavior.acquire.sources.HuntSource;
import org.maiwithu.maicraft.behavior.acquire.sources.InWorldBlockTransform;
import org.maiwithu.maicraft.behavior.acquire.sources.LiveContainerStationOps;
import org.maiwithu.maicraft.behavior.acquire.sources.MenuContainerTakes;
import org.maiwithu.maicraft.behavior.acquire.sources.MiningSource;
import org.maiwithu.maicraft.behavior.acquire.sources.RecipeSource;
import org.maiwithu.maicraft.behavior.acquire.sources.ReclaimSource;
import org.maiwithu.maicraft.behavior.acquire.sources.RememberedWoodSites;
import org.maiwithu.maicraft.behavior.acquire.sources.StrippingSource;
import org.maiwithu.maicraft.behavior.acquire.sources.TakesOffWornGear;
import org.maiwithu.maicraft.behavior.acquire.sources.TradeSource;
import org.maiwithu.maicraft.behavior.acquire.sources.WaterFillSource;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquireVia;
import org.maiwithu.maicraft.behavior.acquire.spi.BlockApplications;
import org.maiwithu.maicraft.behavior.acquire.spi.CookingLeftBehind;
import org.maiwithu.maicraft.behavior.acquire.spi.FluidTransforms;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemSource;
import org.maiwithu.maicraft.behavior.acquire.trade.ClientMerchantScans;
import org.maiwithu.maicraft.behavior.acquire.trade.ClientTradeMenuReads;
import org.maiwithu.maicraft.behavior.acquire.trade.MerchantTradeTakes;
import org.maiwithu.maicraft.behavior.approach.LiveApproaches;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.inventory.InventorySpace;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.inventory.containers.ClientSpotsContainers;
import org.maiwithu.maicraft.behavior.inventory.containers.RareLootNotice;
import org.maiwithu.maicraft.behavior.inventory.drops.ClientDropPickup;
import org.maiwithu.maicraft.behavior.inventory.drops.StepsAside;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientMovesToMainhand;
import org.maiwithu.maicraft.behavior.navigation.WalkTo;
import org.maiwithu.maicraft.behavior.perception.FacilityKinds;
import org.maiwithu.maicraft.behavior.permission.ClientCreatureSituations;
import org.maiwithu.maicraft.behavior.permission.OthersThingsNotice;
import org.maiwithu.maicraft.behavior.permission.PermissionCheck;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.compat.CompatRegistry;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.game.world.ClientRegisteredIds;
import org.maiwithu.maicraft.game.world.FurnaceFuels;
import org.maiwithu.maicraft.game.world.GeneratedTerrain;
import org.maiwithu.maicraft.kernel.ability.AbilityModule;

/**
 * 纯服务端模式拿东西（{@code obtain}）与附魔受限补齐引擎的现场接线：
 * 接齐地上掉落、容器、合成与石切、去皮、箱式加工站、烧炼、锻造、酿造、采矿与挖楼梯回填、收割补种、
 * 记得的树林、村民交易、狩猎、舀水、回收设施以及联动模组的物品来源与世界内转化，
 * 同时挂接内需闭环、正要用的物品观察与饥饿自动寻粮；全链路零客户端与零 Baritone 依赖。
 */
final class ServerBotAcquisitionWiring {

    private ServerBotAcquisitionWiring() {}

    /** 构建纯服务端备料来源清单所需的全部双端现场依赖。 */
    record Deps(
            Supplier<PlayerContext> now,
            BackpackView backpack,
            OffhandContents offhand,
            ReadsItemTags itemTags,
            ReadsItemRegistry itemRegistry,
            ReadsCharacterPosition position,
            FurnaceFuels furnaceFuels,
            WorldMemory memory,
            BlockScanService blockScans,
            FacilityKinds facilities,
            GeneratedTerrain generatedTerrain,
            Timers timers,
            Interactions interactions,
            WalkTo walks,
            Protection protection,
            ClientCreatureSituations creatures,
            OthersThingsNotice othersNotice,
            RareLootNotice rareLootNotice,
            ItemsInUse itemsInUse,
            ItemsToKeep kept,
            SurvivalWiring survivalWiring,
            CompatRegistry compat,
            PlayerServices playerServices,
            LiveApproaches bringsClose,
            ClientMovesToMainhand toMainhand,
            PermissionCheck permission,
            DeferredInnerNeeds innerNeeds,
            ClientCollectsBlocks collects,
            DigsBlocks digging,
            ChainMiningLedger chainMining,
            InventorySpace space,
            ClientDropPickup drops,
            Optional<StepsAside> stepsAside) {

        Deps {
            Objects.requireNonNull(now, "now");
            Objects.requireNonNull(backpack, "backpack");
            Objects.requireNonNull(offhand, "offhand");
            Objects.requireNonNull(itemTags, "itemTags");
            Objects.requireNonNull(itemRegistry, "itemRegistry");
            Objects.requireNonNull(position, "position");
            Objects.requireNonNull(furnaceFuels, "furnaceFuels");
            Objects.requireNonNull(memory, "memory");
            Objects.requireNonNull(blockScans, "blockScans");
            Objects.requireNonNull(facilities, "facilities");
            Objects.requireNonNull(generatedTerrain, "generatedTerrain");
            Objects.requireNonNull(timers, "timers");
            Objects.requireNonNull(interactions, "interactions");
            Objects.requireNonNull(walks, "walks");
            Objects.requireNonNull(protection, "protection");
            Objects.requireNonNull(creatures, "creatures");
            Objects.requireNonNull(othersNotice, "othersNotice");
            Objects.requireNonNull(rareLootNotice, "rareLootNotice");
            Objects.requireNonNull(itemsInUse, "itemsInUse");
            Objects.requireNonNull(kept, "kept");
            Objects.requireNonNull(survivalWiring, "survivalWiring");
            Objects.requireNonNull(compat, "compat");
            Objects.requireNonNull(playerServices, "playerServices");
            Objects.requireNonNull(bringsClose, "bringsClose");
            Objects.requireNonNull(toMainhand, "toMainhand");
            Objects.requireNonNull(permission, "permission");
            Objects.requireNonNull(innerNeeds, "innerNeeds");
            Objects.requireNonNull(collects, "collects");
            Objects.requireNonNull(digging, "digging");
            Objects.requireNonNull(chainMining, "chainMining");
            Objects.requireNonNull(space, "space");
            Objects.requireNonNull(drops, "drops");
            Objects.requireNonNull(stepsAside, "stepsAside");
        }
    }

    /** 创建容器取货来源：供拿东西全量引擎与附魔受限补齐引擎共用同一份容器搜索与开箱通道。 */
    static ContainerSource containerSource(Deps deps) {
        return new ContainerSource(
                new ClientSpotsContainers(deps.blockScans(), deps.now(), deps.memory(),
                        deps.protection(), deps.facilities()),
                deps.itemTags(), deps.protection(),
                new MenuContainerTakes(deps.bringsClose(), deps.interactions(), deps.itemTags(),
                        deps.memory(), deps.now(), deps.compat().menuLayouts(),
                        deps.othersNotice(), deps.rareLootNotice()),
                deps.facilities()::isNaturalLootContainer);
    }

    /** 创建附魔专用的受限补齐引擎：仅查身上与已知容器，不擅自下矿或合成。 */
    static ItemAcquisition containerOnlyAcquisition(ContainerSource containerSource, Deps deps) {
        return new ItemAcquisition(List.of(containerSource),
                deps.backpack(), deps.offhand(), deps.itemTags(),
                deps.position(), Optional.of(deps.space()), ItemAcquisition.DEFAULT_MAX_DEPTH);
    }

    /** 组装纯服务端拿东西能力并挂接内需引擎、防环观察、正要用的物品记录与饥饿自动寻粮。 */
    static AbilityModule obtainModule(Deps deps, ContainerSource containerSource) {
        RegistryRecipeReads recipeReads = new RegistryRecipeReads(deps.now(), deps.itemTags(), deps.furnaceFuels());
        FurnacesLeftCooking.SetsTimers timerHook = timersOf(deps.timers());
        FurnacesLeftCooking leftCooking = new FurnacesLeftCooking(timerHook);
        StationsLeftCooking stationLeft = new StationsLeftCooking(timerHook);
        DugPits dugPits = new DugPits();
        MenuRecipeRuns recipeRuns = new MenuRecipeRuns(deps.bringsClose(), deps.interactions(),
                recipeReads, deps.memory(), deps.now(), leftCooking);
        ClientYieldScans yieldScans = new ClientYieldScans(deps.blockScans(), deps.now(), deps.generatedTerrain());
        ClientWorkstationPlacer placer = new ClientWorkstationPlacer(deps.interactions(), deps.toMainhand(),
                deps.memory(), deps.now(), deps.collects(), deps.walks(), deps.protection());
        InWorldBlockTransform.Seams blockTransforms = blockTransformSeams(deps, placer);

        RecipeSource craftSource = recipeSource(Set.of(WorkstationRecipe.Kind.CRAFTING, WorkstationRecipe.Kind.STONECUTTING),
                recipeReads, recipeRuns, placer, deps);
        StrippingSource strippingSource = new StrippingSource(deps.backpack(), deps.offhand(), deps.itemTags(),
                deps.innerNeeds(), deps.permission(), blockTransforms, StrippingSource.liveAxeUses(deps.now()));
        ContainerStationSource stationSource = containerStationSource(deps, recipeReads, stationLeft);
        RecipeSource smeltSource = recipeSource(Set.of(WorkstationRecipe.Kind.SMELTING, WorkstationRecipe.Kind.BLASTING,
                WorkstationRecipe.Kind.SMOKING), recipeReads, recipeRuns, placer, deps);
        RecipeSource smithSource = new RecipeSource(Set.of(WorkstationRecipe.Kind.SMITHING),
                recipeReads, deps.memory(), recipeReads, recipeRuns, deps.backpack(), deps.offhand(),
                deps.itemTags(), deps.innerNeeds(), placer, deps.permission(),
                new TakesOffWornGear(PlayerViews.equipment(deps.now()), deps.playerServices().gear(),
                        deps.backpack(), deps.itemTags()));
        BrewingSource brewSource = new BrewingSource(new ClientBrewingReads(deps.now()), deps.memory(),
                recipeRuns, placer, deps.innerNeeds(), deps.backpack(), deps.offhand(), deps.itemTags());
        MiningSource miningSource = miningSource(deps, yieldScans, placer, dugPits);
        HarvestSource harvestSource = new HarvestSource(yieldScans, deps.collects(), deps.permission(),
                new ClientCropReplanting(deps.toMainhand(), deps.interactions(), deps.now()));

        BackpackWithArmor carried = new BackpackWithArmor(deps.backpack(), PlayerViews.equipment(deps.now()));
        GroundDropSource groundDropSource = new GroundDropSource(
                GroundDropSource.clientScans(deps.now()), deps.itemTags(), deps.drops(), carried);
        List<ItemSource> sources = new ArrayList<>(List.of(
                groundDropSource, containerSource, craftSource, strippingSource, stationSource, smeltSource,
                smithSource, brewSource, miningSource, harvestSource,
                new RememberedWoodSites(deps.memory(), deps.walks(), deps.itemTags())));
        sources.addAll(tradeAndHunt(deps));
        sources.add(new WaterFillSource(deps.playerServices()));
        sources.add(new ReclaimSource(deps.memory(), placer, deps.protection(), deps.permission(),
                deps.collects(), deps.itemTags()));
        sources.addAll(deps.compat().itemSources(deps.playerServices()));
        List<BlockApplicationSource> applicationSources = addCompatTransforms(sources, deps, blockTransforms);

        CookingLeftBehind combinedLeft = CookingLeftBehind.combine(leftCooking, stationLeft);
        ItemAcquisition acquisition = new ItemAcquisition(sources, carried, deps.offhand(), deps.itemTags(),
                deps.position(), Optional.of(deps.space()), ItemAcquisition.DEFAULT_MAX_DEPTH, combinedLeft);
        attachWatches(deps, acquisition, leftCooking, stationSource, craftSource, strippingSource,
                smeltSource, smithSource, miningSource, applicationSources);
        return new ObtainAbility(acquisition, viasOf(sources), deps.itemRegistry(), carried, deps.offhand(),
                deps.itemTags(), ClientRegisteredIds.builtIn(), leftCooking, dugPits, deps.chainMining(), stationLeft);
    }

    private static RecipeSource recipeSource(Set<WorkstationRecipe.Kind> kinds, RegistryRecipeReads recipeReads,
                                             MenuRecipeRuns recipeRuns, ClientWorkstationPlacer placer, Deps deps) {
        return new RecipeSource(kinds, recipeReads, deps.memory(), recipeReads, recipeRuns,
                deps.backpack(), deps.offhand(), deps.itemTags(), deps.innerNeeds(), placer, deps.permission());
    }

    // 引擎建好后挂回内需入口、防环链条观察、工具预备、饥饿寻粮与垫脚避让。
    private static void attachWatches(Deps deps, ItemAcquisition acquisition, FurnacesLeftCooking leftCooking,
                                      ContainerStationSource stationSource, RecipeSource craftSource,
                                      StrippingSource strippingSource, RecipeSource smeltSource,
                                      RecipeSource smithSource, MiningSource miningSource,
                                      List<BlockApplicationSource> applicationSources) {
        deps.innerNeeds().attach(acquisition);
        smeltSource.watchLeftCooking(leftCooking);
        stationSource.watchChain(acquisition::outerWanted);
        craftSource.watchChain(acquisition::inProgress, acquisition::outerWanted);
        strippingSource.watchChain(acquisition::inProgress, acquisition::outerWanted);
        applicationSources.forEach(source -> source.watchChain(acquisition::inProgress, acquisition::outerWanted));
        miningSource.prepareWorkTools(new LiveWorkTools(deps.now()), acquisition::inProgress);
        smeltSource.watchChain(acquisition::inProgress, acquisition::outerWanted);
        smithSource.watchChain(acquisition::inProgress, acquisition::outerWanted);
        // 饿了身上没吃的时，通过同一份备料引擎自动寻粮。
        deps.survivalWiring().attachFood(acquisition);
        // 正在筹备中的物品受保护，防止走路垫脚或腾背包误消耗。
        deps.itemsInUse().watch(acquisition::inProgress);
    }

    private static ContainerStationSource containerStationSource(Deps deps, RegistryRecipeReads recipeReads,
                                                                 StationsLeftCooking stationLeft) {
        LiveContainerStationOps ops = new LiveContainerStationOps(deps.bringsClose(), deps.interactions(),
                deps.itemTags(), deps.memory(), deps.now(), deps.playerServices().menuLayouts(), deps.othersNotice());
        return new ContainerStationSource(recipeReads, deps.memory(), deps.backpack(), deps.offhand(),
                deps.itemTags(), deps.innerNeeds(), deps.protection(), ops, stationLeft);
    }

    private static MiningSource miningSource(Deps deps, ClientYieldScans yieldScans,
                                             ClientWorkstationPlacer placer, DugPits dugPits) {
        Campground campground = Campground.of(deps.permission(), deps.memory());
        LiveStairsSite stairsSite = new LiveStairsSite(deps.walks(), deps.interactions(),
                deps.toMainhand(), deps.kept(), deps.generatedTerrain());
        DigsStairsDown stairs = PitBackfill.wrapStairs(
                new ClientStairsDown(stairsSite, deps.digging(), deps.drops(), deps.permission(), campground),
                stairsSite, dugPits);
        MiningSource source = new MiningSource(yieldScans, deps.collects(), stairs, new RegistryToolRequirements(),
                deps.permission(), deps.backpack(), deps.offhand(), deps.itemTags(), deps.innerNeeds(), placer);
        source.guardCampgroundAndPits(campground, stairsSite, dugPits);
        return source;
    }

    private static List<ItemSource> tradeAndHunt(Deps deps) {
        MerchantTradeTakes tradeTakes = new MerchantTradeTakes(deps.now(), deps.bringsClose(), deps.interactions(),
                deps.itemTags(), new ClientTradeMenuReads(deps.now()), deps.backpack(), deps.offhand(),
                deps.innerNeeds());
        LiveHunts hunts = new LiveHunts(new LiveHuntMoves(deps.walks()), deps.drops(),
                new ClientCreatureSight(deps.now()), deps.creatures(), deps.backpack(), deps.offhand(),
                deps.itemTags());
        return List.of(
                new TradeSource(new ClientMerchantScans(deps.now()), deps.creatures(), deps.memory(),
                        deps.protection(), tradeTakes),
                new HuntSource(new ClientCreatureScans(deps.now()), deps.creatures(), deps.permission(),
                        deps.itemTags(), hunts));
    }

    private static InWorldBlockTransform.Seams blockTransformSeams(Deps deps, ClientWorkstationPlacer placer) {
        return new InWorldBlockTransform.Seams(
                placer, placer, InWorldBlockTransform.liveApplier(deps.now(), deps.playerServices().toMainhand(),
                        deps.interactions(), deps.playerServices().sneak(), deps.itemTags()),
                deps.collects(), deps.drops(), deps.protection());
    }

    private static List<BlockApplicationSource> addCompatTransforms(List<ItemSource> sources, Deps deps,
                                                                    InWorldBlockTransform.Seams blockTransforms) {
        TransformSites sites = new LiveTransformSites(deps.playerServices());
        for (FluidTransforms transforms : deps.compat().fluidTransforms()) {
            sources.add(new FluidTransformSource(transforms, sites, deps.playerServices(),
                    deps.drops(), deps.stepsAside()));
        }
        List<BlockApplicationSource> built = new ArrayList<>();
        for (BlockApplications applications : deps.compat().blockApplications()) {
            built.add(new BlockApplicationSource(applications, () -> {
                PlayerContext current = deps.now().get();
                return current == null ? null : current.gameLevel();
            }, deps.backpack(), deps.offhand(), deps.itemTags(), deps.innerNeeds(),
                    deps.permission(), blockTransforms));
        }
        sources.addAll(built);
        return built;
    }

    private static FurnacesLeftCooking.SetsTimers timersOf(Timers timers) {
        return new FurnacesLeftCooking.SetsTimers() {
            @Override public Optional<Integer> set(int afterSeconds, String note, long gameTick) {
                return timers.set(afterSeconds, note, gameTick).map(Timers.Timer::id);
            }

            @Override public void cancel(int timerId) {
                timers.cancel(timerId);
            }
        };
    }

    private static List<AcquireVia> viasOf(List<ItemSource> sources) {
        return sources.stream().map(ItemSource::via).distinct().toList();
    }
}
