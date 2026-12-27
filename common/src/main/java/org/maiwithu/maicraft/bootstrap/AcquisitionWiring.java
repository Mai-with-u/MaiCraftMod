// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import org.maiwithu.maicraft.behavior.experience.ActionCosts;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.ability.obtain.ObtainAbility;
import org.maiwithu.maicraft.ability.timer.Timers;
import org.maiwithu.maicraft.behavior.acquire.engine.BackpackWithArmor;
import org.maiwithu.maicraft.behavior.acquire.engine.ItemAcquisition;
import org.maiwithu.maicraft.behavior.acquire.engine.ItemsInUse;
import org.maiwithu.maicraft.behavior.acquire.OffhandContents;
import org.maiwithu.maicraft.behavior.acquire.ReadsCharacterPosition;
import org.maiwithu.maicraft.behavior.acquire.ReadsItemRegistry;
import org.maiwithu.maicraft.behavior.acquire.ReadsItemTags;
import org.maiwithu.maicraft.behavior.acquire.observe.DecisionLog;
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
import org.maiwithu.maicraft.behavior.acquire.mining.DugPits;
import org.maiwithu.maicraft.behavior.acquire.mining.DigsStairsDown;
import org.maiwithu.maicraft.behavior.acquire.mining.LiveStairsSite;
import org.maiwithu.maicraft.behavior.acquire.mining.PitBackfill;
import org.maiwithu.maicraft.behavior.acquire.sources.BlockApplicationSource;
import org.maiwithu.maicraft.behavior.acquire.sources.BrewingSource;
import org.maiwithu.maicraft.behavior.acquire.sources.ContainerSource;
import org.maiwithu.maicraft.behavior.acquire.sources.OpeningHistory;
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
import org.maiwithu.maicraft.behavior.inventory.ReadsReserveShortages;
import org.maiwithu.maicraft.behavior.inventory.ReservedItems;
import org.maiwithu.maicraft.behavior.inventory.containers.ClientSpotsContainers;
import org.maiwithu.maicraft.behavior.inventory.containers.RareLootNotice;
import org.maiwithu.maicraft.behavior.inventory.drops.ClientDropPickup;
import org.maiwithu.maicraft.behavior.inventory.drops.StepsAside;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientMovesToMainhand;
import org.maiwithu.maicraft.behavior.navigation.WalkTo;
import org.maiwithu.maicraft.behavior.perception.FacilityKinds;
import org.maiwithu.maicraft.behavior.permission.OthersThingsNotice;
import org.maiwithu.maicraft.behavior.permission.PermissionCheck;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.permission.ReadsCreatureSituation;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.compat.CompatRegistry;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.game.world.BlockVisibilityTable;
import org.maiwithu.maicraft.game.world.ClientLocalizedNames;
import org.maiwithu.maicraft.game.world.ClientRegisteredIds;
import org.maiwithu.maicraft.game.world.EntityVisibilityTable;
import org.maiwithu.maicraft.game.world.GeneratedTerrain;
import org.maiwithu.maicraft.game.world.WorldTime;
import org.maiwithu.maicraft.kernel.ability.AbilityModule;

/**
 * 拿到物品能力在启动时怎么创建、登记：身外的来源清单（记得的箱子、合成、烧炼、挖矿、收作物、
 * 交易、狩猎、舀水、拆回自己放的设施、联动模组交来的来源）、备料引擎与途径自报都在这里；
 * 附魔用的"只有容器一条来源"的受限引擎也在这。客户端模式与纯服务端模式共用这一份创建代码，
 * 两边只把各自的现场服务按 {@link Deps} 注入进来；纯服务端模式下全部现场实现零客户端依赖。
 */
public final class AcquisitionWiring {

    private AcquisitionWiring() {}

    /** 创建拿东西与附魔受限补齐两台引擎都需要的全部现场服务，按执行端各注入一份。 */
    public record Deps(
            Supplier<PlayerContext> now,
            BackpackView backpack,
            OffhandContents offhand,
            ReadsItemTags itemTags,
            ReadsItemRegistry itemRegistry,
            ReadsCharacterPosition position,
            RegistryRecipeReads recipeReads,
            WorldMemory memory,
            BlockScanService blockScans,
            FacilityKinds facilities,
            GeneratedTerrain generatedTerrain,
            /** 实体看得见结论表：狩猎扫描与掉落物逐只读它，感知每刻驱动。 */
            EntityVisibilityTable entitySight,
            /** 方块看得见结论表：采掘扫描逐格读它，第一次问一格当刻现算。 */
            BlockVisibilityTable blockSight,
            Timers timers,
            Interactions interactions,
            WalkTo walks,
            Protection protection,
            // 生物处境读取接口：客户端模式接感知组装的实例，纯服务端模式接 ClientCreatureSituations。
            ReadsCreatureSituation creatures,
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
            Optional<StepsAside> stepsAside,
            DecisionLog decisionLog,
            /** 预留：为主需求启动一步采掘时，预留还差的几样算进顺路采集的缺口；往下挖楼梯垫脚的挑料也只过它。 */
            ReservedItems reserved) {

        public Deps {
            Objects.requireNonNull(now, "now");
            Objects.requireNonNull(backpack, "backpack");
            Objects.requireNonNull(offhand, "offhand");
            Objects.requireNonNull(itemTags, "itemTags");
            Objects.requireNonNull(itemRegistry, "itemRegistry");
            Objects.requireNonNull(position, "position");
            Objects.requireNonNull(recipeReads, "recipeReads");
            Objects.requireNonNull(memory, "memory");
            Objects.requireNonNull(blockScans, "blockScans");
            Objects.requireNonNull(facilities, "facilities");
            Objects.requireNonNull(generatedTerrain, "generatedTerrain");
            Objects.requireNonNull(entitySight, "entitySight");
            Objects.requireNonNull(blockSight, "blockSight");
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
            Objects.requireNonNull(decisionLog, "decisionLog");
            Objects.requireNonNull(reserved, "reserved");
        }
    }

    /**
     * 从记得的箱子与现场容器拿东西的来源：候选由找容器的读取接口给出（现场扫描与世界记忆并成一份）。
     * 谁放的箱子都能翻，只有地标旁与记住的区域里的跳过。供拿东西全量引擎与附魔受限补齐引擎共用。
     */
    public static ContainerSource containerSource(Deps deps, OpeningHistory openings) {
        return new ContainerSource(
                new ClientSpotsContainers(deps.blockScans(), deps.now(), deps.memory(),
                        deps.protection(), deps.facilities(), deps.blockSight()),
                deps.itemTags(), deps.protection(),
                new MenuContainerTakes(deps.bringsClose(), deps.interactions(), deps.itemTags(),
                        deps.memory(), deps.now(), deps.compat().menuLayouts(),
                        deps.othersNotice(), deps.rareLootNotice()),
                deps.facilities()::isNaturalLootContainer,
                () -> WorldTime.runningTicks(deps.now().get(), -1), openings);
    }

    /**
     * 拿到物品能力的一份：身上的不算来源（引擎开场就清点），登记的是身外的途径——
     * 记得的箱子与现场容器、合成（含石切台）、烧炼、锻造台升级、挖矿、收熟作物、和村民交易。
     * 来源备料缺原料缺工具时回到引擎自己再问一遍，
     * 引擎要等来源清单建好才建得出来，所以内需入口先接住、引擎建好后接上。
     */
    public static AbilityModule obtainModule(Deps deps, ContainerSource containerSource, ActionCosts costs) {
        return obtainModule(deps, containerSource, costs, AttemptCollector.disabled());
    }

    /** 生产路径接上扩展动作经验收集入口：每次真实开始的来源动作会记一笔联合尝试。 */
    public static AbilityModule obtainModule(Deps deps, ContainerSource containerSource, ActionCosts costs,
                                             AttemptCollector attempts) {
        RegistryRecipeReads recipeReads = deps.recipeReads();
        FurnacesLeftCooking.SetsTimers timerHook = timersOf(deps.timers());
        FurnacesLeftCooking leftCooking = new FurnacesLeftCooking(timerHook);
        StationsLeftCooking stationLeft = new StationsLeftCooking(timerHook);
        DugPits dugPits = new DugPits();
        MenuRecipeRuns recipeRuns = new MenuRecipeRuns(deps.bringsClose(), deps.interactions(),
                recipeReads, deps.memory(), deps.now(), leftCooking);
        ClientYieldScans yieldScans = new ClientYieldScans(deps.blockScans(), deps.now(), deps.generatedTerrain(),
                deps.blockSight());
        ClientWorkstationPlacer placer = new ClientWorkstationPlacer(deps.interactions(), deps.toMainhand(),
                deps.memory(), deps.now(), deps.collects(), deps.walks(), deps.protection());
        RecipeSource craftSource = recipeSource(Set.of(WorkstationRecipe.Kind.CRAFTING, WorkstationRecipe.Kind.STONECUTTING),
                recipeReads, recipeRuns, placer, deps);
        InWorldBlockTransform.Api blockTransforms = blockTransformApis(deps, placer);
        StrippingSource strippingSource = new StrippingSource(deps.backpack(), deps.offhand(), deps.itemTags(),
                deps.innerNeeds(), deps.permission(), blockTransforms, StrippingSource.liveAxeUses(deps.now()));
        // 烧炼来源：先登记通用箱式加工站（免燃料、报价显著优于原版熔炉），命中 exclude 时自然回落原版熔炉/高炉/烟熏炉。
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
        MiningSource miningSource = miningSource(deps, yieldScans, placer, dugPits, attempts);
        HarvestSource harvestSource = new HarvestSource(yieldScans, deps.collects(), deps.permission(),
                new ClientCropReplanting(deps.toMainhand(), deps.interactions(), deps.now()));
        // 清点身上几件时连穿着的护甲一起数：锻造台上升级好穿回身上的那件照样算拿到了。
        BackpackWithArmor carried = new BackpackWithArmor(deps.backpack(), PlayerViews.equipment(deps.now()));
        // 附近看得见的地面掉落物排在身上之后、容器之前：脚边就有现成掉落物时直接走过去捡，不先翻箱子或现做。
        GroundDropSource groundDropSource = new GroundDropSource(
                GroundDropSource.clientScans(deps.now(), deps.entitySight()), deps.itemTags(), deps.drops(), carried);
        // 自带的来源在前，联动模组登记的在后：装了才有，停用后由登记表那一层回答不支持。
        List<ItemSource> sources = new ArrayList<>(List.of(
                groundDropSource, containerSource, craftSource, strippingSource, stationSource, smeltSource,
                smithSource, brewSource, miningSource, harvestSource,
                // 眼前看不见树、但路过记得哪里有树林时，先走去记得的产地再砍：比一头扎进更远的记忆箱子近。
                new RememberedWoodSites(deps.memory(), deps.walks(), deps.itemTags())));
        sources.addAll(tradeAndHunt(deps));
        // 缺水桶时拿空桶去池塘、河边舀（只舀舀了会自己补回来的水，不碰机器里的）。
        sources.add(new WaterFillSource(deps.playerServices()));
        // 自己放下的床、工作台、熔炉、酿造台按路程算一条来路：野外那张床拆回来，不为一张床去打羊、打鱿鱼。
        sources.add(new ReclaimSource(deps.memory(), placer, deps.protection(), deps.permission(),
                deps.collects(), deps.itemTags()));
        // 联动来源进世界时带着这一份玩家行为建：缺东西去拿也回到同一个引擎（内需入口），许可原样传下去。
        sources.addAll(deps.compat().itemSources(deps.playerServices()));
        List<BlockApplicationSource> applicationSources = addCompatTransforms(sources, deps, blockTransforms);
        // 熔炉装炉就走与箱式加工站投料离开共用引擎的留场收场通道，任意一方留场都立刻干净收场不换路重烧。
        CookingLeftBehind combinedLeft = CookingLeftBehind.combine(leftCooking, stationLeft);
        ItemAcquisition acquisition = new ItemAcquisition(sources, carried, deps.offhand(), deps.itemTags(),
                deps.position(), Optional.of(deps.space()), ItemAcquisition.DEFAULT_MAX_DEPTH, combinedLeft,
                deps.decisionLog(), deps.reserved(), costs, attempts);
        attachWatches(deps, acquisition, leftCooking, stationSource, craftSource, strippingSource,
                smeltSource, smithSource, miningSource, applicationSources);
        // via 的可选值就是这些来源自报的途径：来源列表变了，能力说明里的参数表跟着变。
        // 掉落线索里的方块与实体都在游戏内置注册表里，不进世界也分得出、挑得出相近的名字。
        // 拿东西回执摘要末尾的物品名对照行走当前游戏语言的名称读取接口（同 observe 词表那一份成法）。
        return new ObtainAbility(acquisition, viasOf(sources), deps.itemRegistry(), carried, deps.offhand(),
                deps.itemTags(), ClientRegisteredIds.builtIn(), leftCooking, dugPits, deps.chainMining(), stationLeft,
                ClientLocalizedNames.builtIn());
    }

    /** 合成、烧炼与锻造来源共用的创建：同一条配方读取与备料执行通道，只差认哪几类工作台配方。 */
    private static RecipeSource recipeSource(Set<WorkstationRecipe.Kind> kinds, RegistryRecipeReads recipeReads,
                                             MenuRecipeRuns recipeRuns, ClientWorkstationPlacer placer, Deps deps) {
        return new RecipeSource(kinds, recipeReads, deps.memory(), recipeReads, recipeRuns,
                deps.backpack(), deps.offhand(), deps.itemTags(), deps.innerNeeds(), placer, deps.permission());
    }

    /** 引擎建好后挂回内需入口、防外层目标被当料吃掉的链条观察，以及饥饿找食和垫脚避让。 */
    private static void attachWatches(Deps deps, ItemAcquisition acquisition, FurnacesLeftCooking leftCooking,
                                      ContainerStationSource stationSource, RecipeSource craftSource,
                                      StrippingSource strippingSource, RecipeSource smeltSource,
                                      RecipeSource smithSource, MiningSource miningSource,
                                      List<BlockApplicationSource> applicationSources) {
        deps.innerNeeds().attach(acquisition);
        smeltSource.watchLeftCooking(leftCooking);
        stationSource.watchChain(acquisition::outerWanted);
        // 备料不把外层正要的当原料用掉（不把做好的合金压成块），外层只看到最近一次备工具为止（为斧头可用身上的原木）。
        craftSource.watchChain(acquisition::inProgress, acquisition::outerWanted);
        strippingSource.watchChain(acquisition::inProgress, acquisition::outerWanted);
        applicationSources.forEach(source -> source.watchChain(acquisition::inProgress, acquisition::outerWanted));
        // 成批砍树挖石头前先备一把石制工具；正在为做这把工具挖料时不再先要它。
        miningSource.prepareWorkTools(new LiveWorkTools(deps.now(), deps.recipeReads()), acquisition::inProgress);
        smeltSource.watchChain(acquisition::inProgress, acquisition::outerWanted);
        smithSource.watchChain(acquisition::inProgress, acquisition::outerWanted);
        // 饿了身上没吃的：吃饭的临时任务经同一个引擎去弄口粮。
        deps.survivalWiring().attachFood(acquisition);
        // 拿东西途中走路垫脚，不把正在拿的东西垫掉：引擎此刻在推进的那一串就是正要用的。
        deps.itemsInUse().watch(acquisition::inProgress);
    }

    /** 创建通用箱式加工站来源：复用容器原生开箱、存放与取货通道，并接入世界保护判断与在跑账本。 */
    private static ContainerStationSource containerStationSource(Deps deps, RegistryRecipeReads recipeReads,
                                                                 StationsLeftCooking stationLeft) {
        LiveContainerStationOps ops = new LiveContainerStationOps(deps.bringsClose(), deps.interactions(),
                deps.itemTags(), deps.memory(), deps.now(), deps.playerServices().menuLayouts(),
                deps.othersNotice());
        return new ContainerStationSource(recipeReads, deps.memory(), deps.backpack(), deps.offhand(),
                deps.itemTags(), deps.innerNeeds(), deps.protection(), ops, stationLeft);
    }

    /** 创建采掘来源：挂上营地地面避让、往下挖台阶入口与平地竖坑收工回填及坑位记账。 */
    private static MiningSource miningSource(Deps deps, ClientYieldScans yieldScans,
                                             ClientWorkstationPlacer placer, DugPits dugPits,
                                             AttemptCollector attempts) {
        Campground campground = Campground.of(deps.permission(), deps.memory());
        // 采掘挖楼梯的垫脚是进度必需，"上一个目标刚拿到的"保护不该把它挡成没法垫：只过主人写下的预留。
        LiveStairsSite stairsSite = new LiveStairsSite(deps.walks(), deps.interactions(),
                deps.toMainhand(), deps.reserved(), deps.generatedTerrain());
        DigsStairsDown stairs = PitBackfill.wrapStairs(
                new ClientStairsDown(stairsSite, deps.digging(), deps.drops(), deps.permission(), campground),
                stairsSite, dugPits);
        MiningSource source = new MiningSource(yieldScans, deps.collects(), stairs, new RegistryToolRequirements(),
                deps.permission(), deps.backpack(), deps.offhand(), deps.itemTags(), deps.innerNeeds(), placer,
                System::currentTimeMillis, attempts);
        source.guardCampgroundAndPits(campground, stairsSite, dugPits);
        return source;
    }

    /** 附魔专用的受限补齐引擎：仅查身上与已知容器，不擅自下矿或合成。 */
    public static ItemAcquisition containerOnlyAcquisition(ContainerSource containerSource, Deps deps) {
        return containerOnlyAcquisition(containerSource, deps, new ActionCosts(), AttemptCollector.disabled());
    }

    /** 生产路径的受限补齐引擎同样共用实测代价与扩展动作经验。 */
    public static ItemAcquisition containerOnlyAcquisition(ContainerSource containerSource, Deps deps,
                                                           ActionCosts costs, AttemptCollector attempts) {
        return new ItemAcquisition(List.of(containerSource),
                deps.backpack(), deps.offhand(), deps.itemTags(),
                deps.position(), Optional.of(deps.space()), ItemAcquisition.DEFAULT_MAX_DEPTH,
                CookingLeftBehind.NONE, DecisionLog.NONE, ReadsReserveShortages.NONE, costs, attempts);
    }

    /** 和村民买、打掉会掉出它的生物两条来路：交易开村民的交易界面一笔一笔买，狩猎只管选目标与收掉落。 */
    private static List<ItemSource> tradeAndHunt(Deps deps) {
        MerchantTradeTakes tradeTakes = new MerchantTradeTakes(deps.now(), deps.bringsClose(), deps.interactions(),
                deps.itemTags(), new ClientTradeMenuReads(deps.now()), deps.backpack(), deps.offhand(),
                deps.innerNeeds());
        // 狩猎的出手与走位走战斗同一条攻击事实（游戏接口层的攻击交互），狩猎只管选目标与收掉落。
        LiveHunts hunts = new LiveHunts(new LiveHuntMoves(deps.walks()), deps.drops(),
                new ClientCreatureSight(deps.now(), deps.entitySight()), deps.creatures(), deps.backpack(),
                deps.offhand(), deps.itemTags());
        return List.of(
                new TradeSource(new ClientMerchantScans(deps.now()), deps.creatures(), deps.memory(),
                        deps.protection(), tradeTakes),
                new HuntSource(new ClientCreatureScans(deps.now(), deps.entitySight()), deps.creatures(),
                        deps.permission(), deps.itemTags(), hunts));
    }

    /** 原地摆块、持物右键改造并当场挖回的通用现场接口，供斧头去皮与手工涂抹来源共用。 */
    private static InWorldBlockTransform.Api blockTransformApis(Deps deps, ClientWorkstationPlacer placer) {
        return new InWorldBlockTransform.Api(
                placer, placer, InWorldBlockTransform.liveApplier(deps.now(), deps.playerServices().toMainhand(),
                        deps.interactions(), deps.playerServices().sneak(), deps.itemTags()),
                deps.collects(), deps.drops(), deps.protection());
    }

    /** 登记联动模组交来的流体转化（AE2）与手工涂抹（机械动力）配方来源，并返回手工涂抹来源以便挂接防环。 */
    private static List<BlockApplicationSource> addCompatTransforms(List<ItemSource> sources, Deps deps,
                                                                    InWorldBlockTransform.Api blockTransforms) {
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

    /**
     * 留着烧的那几台挂计时、摘计时走 LLM 用的同一张计时表：到点一样在事件里发 timer_due，
     * LLM 用 timer 列得出、也能按编号取消。
     */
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

    /** 来源自报的途径，按来源顺序去重；合成与烧炼各是一条，同一条途径有几个来源也只列一次。 */
    private static List<AcquireVia> viasOf(List<ItemSource> sources) {
        return sources.stream().map(ItemSource::via).distinct().toList();
    }
}
