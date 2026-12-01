// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.maiwithu.maicraft.ability.obtain.ObtainAbility;
import org.maiwithu.maicraft.ability.timer.Timers;
import org.maiwithu.maicraft.behavior.acquire.mining.Campground;
import org.maiwithu.maicraft.behavior.acquire.mining.ChainMiningLedger;
import org.maiwithu.maicraft.behavior.acquire.mining.ClientCollectsBlocks;
import org.maiwithu.maicraft.behavior.acquire.mining.ClientStairsDown;
import org.maiwithu.maicraft.behavior.acquire.mining.DugPits;
import org.maiwithu.maicraft.behavior.acquire.mining.DigsBlocks;
import org.maiwithu.maicraft.behavior.acquire.mining.LiveStairsSite;
import org.maiwithu.maicraft.behavior.acquire.mining.PitBackfill;
import org.maiwithu.maicraft.behavior.acquire.field.ClientCreatureScans;
import org.maiwithu.maicraft.behavior.acquire.field.ClientCreatureSight;
import org.maiwithu.maicraft.behavior.acquire.field.ClientCropReplanting;
import org.maiwithu.maicraft.behavior.acquire.trade.ClientMerchantScans;
import org.maiwithu.maicraft.behavior.acquire.trade.ClientTradeMenuReads;
import org.maiwithu.maicraft.behavior.acquire.cook.ClientWorkstationPlacer;
import org.maiwithu.maicraft.behavior.acquire.mining.ClientYieldScans;
import org.maiwithu.maicraft.behavior.acquire.sources.ContainerSource;
import org.maiwithu.maicraft.behavior.acquire.mining.DigsStairsDown;
import org.maiwithu.maicraft.behavior.acquire.sources.FluidTransformSource;
import org.maiwithu.maicraft.behavior.acquire.sources.GroundDropSource;
import org.maiwithu.maicraft.behavior.acquire.sources.HarvestSource;
import org.maiwithu.maicraft.behavior.acquire.sources.HuntSource;
import org.maiwithu.maicraft.behavior.acquire.sources.InWorldBlockTransform;
import org.maiwithu.maicraft.behavior.acquire.sources.StrippingSource;
import org.maiwithu.maicraft.behavior.acquire.engine.BackpackWithArmor;
import org.maiwithu.maicraft.behavior.acquire.engine.ItemAcquisition;
import org.maiwithu.maicraft.behavior.acquire.field.LiveHuntMoves;
import org.maiwithu.maicraft.behavior.acquire.field.LiveHunts;
import org.maiwithu.maicraft.behavior.acquire.cook.ClientBrewingReads;
import org.maiwithu.maicraft.behavior.acquire.cook.FurnacesLeftCooking;
import org.maiwithu.maicraft.behavior.acquire.cook.StationsLeftCooking;
import org.maiwithu.maicraft.behavior.acquire.sources.BlockApplicationSource;
import org.maiwithu.maicraft.behavior.acquire.sources.BrewingSource;
import org.maiwithu.maicraft.behavior.acquire.sources.ContainerStationSource;
import org.maiwithu.maicraft.behavior.acquire.sources.LiveContainerStationOps;
import org.maiwithu.maicraft.behavior.acquire.spi.CookingLeftBehind;
import org.maiwithu.maicraft.behavior.acquire.cook.LiveTransformSites;
import org.maiwithu.maicraft.behavior.acquire.cook.LiveWorkTools;
import org.maiwithu.maicraft.behavior.acquire.cook.MenuRecipeRuns;
import org.maiwithu.maicraft.behavior.acquire.trade.MerchantTradeTakes;
import org.maiwithu.maicraft.behavior.acquire.sources.MiningSource;
import org.maiwithu.maicraft.behavior.acquire.sources.RecipeSource;
import org.maiwithu.maicraft.behavior.acquire.sources.TakesOffWornGear;
import org.maiwithu.maicraft.behavior.acquire.sources.ReclaimSource;
import org.maiwithu.maicraft.behavior.acquire.sources.RememberedWoodSites;
import org.maiwithu.maicraft.behavior.acquire.cook.RegistryRecipeReads;
import org.maiwithu.maicraft.behavior.acquire.sources.TradeSource;
import org.maiwithu.maicraft.behavior.acquire.cook.TransformSites;
import org.maiwithu.maicraft.behavior.acquire.sources.WaterFillSource;
import org.maiwithu.maicraft.behavior.acquire.cook.WorkstationRecipe;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquireVia;
import org.maiwithu.maicraft.behavior.acquire.spi.BlockApplications;
import org.maiwithu.maicraft.behavior.acquire.spi.FluidTransforms;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemSource;
import org.maiwithu.maicraft.behavior.approach.LiveApproaches;
import org.maiwithu.maicraft.behavior.inventory.drops.ClientDropPickup;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientMovesToMainhand;
import org.maiwithu.maicraft.behavior.inventory.InventorySpace;
import org.maiwithu.maicraft.behavior.inventory.drops.StepsAside;
import org.maiwithu.maicraft.behavior.permission.PermissionCheck;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.game.world.ClientRegisteredIds;
import org.maiwithu.maicraft.kernel.ability.AbilityModule;

/**
 * 拿到物品能力在启动时怎么创建、登记：身外的来源清单（记得的箱子、合成、烧炼、挖矿、收作物、
 * 交易、狩猎、舀水、拆回自己放的设施、联动模组交来的来源）、备料引擎与途径自报都在这里；
 * 附魔用的"只有容器一条来源"的受限引擎也在这。从登记表拆出来单独一类，登记表好按能力读。
 */
final class AcquisitionWiring {

    private AcquisitionWiring() {}

    /**
     * 拿到物品能力的一份：身上的不算来源（引擎开场就清点），登记的是身外的途径——
     * 记得的箱子与现场容器、合成（含石切台）、烧炼、锻造台升级、挖矿、收熟作物、和村民交易。
     * 来源备料缺原料缺工具时回到引擎自己再问一遍，
     * 引擎要等来源清单建好才建得出来，所以内需入口先接住、引擎建好后接上。
     */
    static AbilityModule obtainModule(AbilityCatalog.Deps deps, PlayerServices playerServices, LiveApproaches bringsClose,
            ClientMovesToMainhand toMainhand, PermissionCheck permission, DeferredInnerNeeds innerNeeds,
            ClientCollectsBlocks collects, DigsBlocks digging, ChainMiningLedger chainMining, InventorySpace space,
            ContainerSource containerSource, ClientDropPickup drops, Optional<StepsAside> stepsAside) {
        RegistryRecipeReads recipeReads = new RegistryRecipeReads(deps.character().context(), deps.items().itemTags(), deps.items().furnaceFuels());
        FurnacesLeftCooking.SetsTimers timerHook = timersOf(deps.channels().timers());
        FurnacesLeftCooking leftCooking = new FurnacesLeftCooking(timerHook);
        StationsLeftCooking stationLeft = new StationsLeftCooking(timerHook);
        DugPits dugPits = new DugPits();
        MenuRecipeRuns recipeRuns = new MenuRecipeRuns(bringsClose, deps.hands().interactions(),
                recipeReads, deps.world().memory(), deps.character().context(), leftCooking);
        ClientYieldScans yieldScans = new ClientYieldScans(deps.world().blockScans(), deps.character().context(), deps.world().generatedTerrain());
        ClientWorkstationPlacer placer = new ClientWorkstationPlacer(
                deps.hands().interactions(), toMainhand, deps.world().memory(), deps.character().context(), collects,
                deps.travel().walks(), deps.guards().protection());
        RecipeSource craftSource = new RecipeSource(
                Set.of(WorkstationRecipe.Kind.CRAFTING, WorkstationRecipe.Kind.STONECUTTING),
                recipeReads, deps.world().memory(), recipeReads, recipeRuns,
                deps.character().backpack(), deps.character().offhand(), deps.items().itemTags(), innerNeeds, placer, permission);
        InWorldBlockTransform.Seams blockTransforms = blockTransformSeams(deps, playerServices, placer, collects, drops);
        StrippingSource strippingSource = strippingSource(deps, innerNeeds, permission, blockTransforms);
        // 烧炼来源：先登记通用箱式加工站（免燃料、报价显著优于原版熔炉），命中 exclude 时自然回落原版熔炉/高炉/烟熏炉。
        ContainerStationSource stationSource = containerStationSource(
                deps, playerServices, bringsClose, recipeReads, innerNeeds, stationLeft);
        RecipeSource smeltSource = new RecipeSource(
                Set.of(WorkstationRecipe.Kind.SMELTING, WorkstationRecipe.Kind.BLASTING, WorkstationRecipe.Kind.SMOKING),
                recipeReads, deps.world().memory(), recipeReads, recipeRuns,
                deps.character().backpack(), deps.character().offhand(), deps.items().itemTags(), innerNeeds, placer, permission);
        RecipeSource smithSource = new RecipeSource(Set.of(WorkstationRecipe.Kind.SMITHING),
                recipeReads, deps.world().memory(), recipeReads, recipeRuns,
                deps.character().backpack(), deps.character().offhand(), deps.items().itemTags(), innerNeeds, placer, permission,
                new TakesOffWornGear(deps.character().equipment(), playerServices.gear(), deps.character().backpack(),
                        deps.items().itemTags()));
        BrewingSource brewSource = new BrewingSource(new ClientBrewingReads(deps.character().context()),
                deps.world().memory(), recipeRuns, placer, innerNeeds, deps.character().backpack(),
                deps.character().offhand(), deps.items().itemTags());
        MiningSource miningSource = miningSource(deps, toMainhand, permission, innerNeeds, collects, digging,
                drops, yieldScans, placer, dugPits);
        HarvestSource harvestSource = new HarvestSource(yieldScans, collects, permission,
                new ClientCropReplanting(toMainhand, deps.hands().interactions(), deps.character().context()));
        // 清点身上几件时连穿着的护甲一起数：锻造台上升级好穿回身上的那件照样算拿到了。
        BackpackWithArmor carried = new BackpackWithArmor(deps.character().backpack(), deps.character().equipment());
        // 附近看得见的地面掉落物排在身上之后、容器之前：脚边就有现成掉落物时直接走过去捡，不先翻箱子或现做。
        GroundDropSource groundDropSource = new GroundDropSource(
                GroundDropSource.clientScans(deps.character().context()),
                deps.items().itemTags(), drops, carried);
        // 自带的来源在前，联动模组登记的在后：装了才有，停用后由登记表那一层回答不支持。
        List<ItemSource> sources = new ArrayList<>(List.of(
                groundDropSource, containerSource, craftSource, strippingSource, stationSource, smeltSource, smithSource,
                brewSource, miningSource, harvestSource,
                // 眼前看不见树、但路过记得哪里有树林时，先走去记得的产地再砍：比一头扎进更远的记忆箱子近。
                new RememberedWoodSites(deps.world().memory(), deps.travel().walks(), deps.items().itemTags())));
        sources.addAll(tradeAndHunt(deps, bringsClose, drops, innerNeeds, permission));
        // 缺水桶时拿空桶去池塘、河边舀（只舀舀了会自己补回来的水，不碰机器里的）。
        sources.add(new WaterFillSource(playerServices));
        // 自己放下的床、工作台、熔炉、酿造台按路程算一条来路：野外那张床拆回来，不为一张床去打羊、打鱿鱼。
        sources.add(new ReclaimSource(deps.world().memory(), placer, deps.guards().protection(), permission, collects,
                deps.items().itemTags()));
        // 联动来源进世界时带着这一份玩家行为建：缺东西去拿也回到同一个引擎（内需入口），许可原样传下去。
        sources.addAll(deps.compat().itemSources(playerServices));
        List<BlockApplicationSource> applicationSources = addCompatTransforms(
                sources, deps, playerServices, drops, stepsAside, innerNeeds, permission, blockTransforms);
        // 熔炉装炉就走与箱式加工站投料离开共用引擎的留场收场通道，任意一方留场都立刻干净收场不换路重烧。
        CookingLeftBehind combinedLeft = CookingLeftBehind.combine(leftCooking, stationLeft);
        ItemAcquisition acquisition = new ItemAcquisition(sources,
                carried, deps.character().offhand(), deps.items().itemTags(),
                deps.character().position(), Optional.of(space), ItemAcquisition.DEFAULT_MAX_DEPTH, combinedLeft);
        attachWatches(deps, acquisition, innerNeeds, leftCooking, stationSource, craftSource, strippingSource,
                smeltSource, smithSource, miningSource, applicationSources);
        // via 的可选值就是这些来源自报的途径：来源列表变了，能力说明里的参数表跟着变。
        // 掉落线索里的方块与实体都在游戏内置注册表里，不进世界也分得出、挑得出相近的名字。
        return new ObtainAbility(acquisition, viasOf(sources), deps.items().itemRegistry(), carried, deps.character().offhand(),
                deps.items().itemTags(), ClientRegisteredIds.builtIn(), leftCooking, dugPits, chainMining, stationLeft);
    }

    /** 引擎建好后挂回内需入口、防外层目标被当料吃掉的链条观察，以及饥饿找食和垫脚避让。 */
    private static void attachWatches(AbilityCatalog.Deps deps, ItemAcquisition acquisition,
            DeferredInnerNeeds innerNeeds, FurnacesLeftCooking leftCooking, ContainerStationSource stationSource,
            RecipeSource craftSource, StrippingSource strippingSource, RecipeSource smeltSource,
            RecipeSource smithSource, MiningSource miningSource, List<BlockApplicationSource> applicationSources) {
        innerNeeds.attach(acquisition);
        smeltSource.watchLeftCooking(leftCooking);
        stationSource.watchChain(acquisition::outerWanted);
        // 备料不把外层正要的当原料用掉（不把做好的合金压成块），外层只看到最近一次备工具为止（为斧头可用身上的原木）。
        craftSource.watchChain(acquisition::inProgress, acquisition::outerWanted);
        strippingSource.watchChain(acquisition::inProgress, acquisition::outerWanted);
        applicationSources.forEach(source -> source.watchChain(acquisition::inProgress, acquisition::outerWanted));
        // 成批砍树挖石头前先备一把石制工具；正在为做这把工具挖料时不再先要它。
        miningSource.prepareWorkTools(new LiveWorkTools(deps.character().context()), acquisition::inProgress);
        smeltSource.watchChain(acquisition::inProgress, acquisition::outerWanted);
        smithSource.watchChain(acquisition::inProgress, acquisition::outerWanted);
        // 饿了身上没吃的：吃饭的临时任务经同一个引擎去弄口粮。
        deps.survivalWiring().attachFood(acquisition);
        // 拿东西途中走路垫脚，不把正在拿的东西垫掉：引擎此刻在推进的那一串就是正要用的。
        deps.itemsInUse().watch(acquisition::inProgress);
    }

    /** 创建通用箱式加工站来源：复用容器原生开箱、存放与取货通道，并接入世界保护判断与在跑账本。 */
    private static ContainerStationSource containerStationSource(AbilityCatalog.Deps deps, PlayerServices playerServices,
            LiveApproaches bringsClose, RegistryRecipeReads recipeReads, DeferredInnerNeeds innerNeeds,
            StationsLeftCooking stationLeft) {
        LiveContainerStationOps ops = new LiveContainerStationOps(bringsClose, deps.hands().interactions(),
                deps.items().itemTags(), deps.world().memory(), deps.character().context(),
                playerServices.menuLayouts(), deps.guards().othersNotice());
        return new ContainerStationSource(recipeReads, deps.world().memory(), deps.character().backpack(),
                deps.character().offhand(), deps.items().itemTags(), innerNeeds, deps.guards().protection(),
                ops, stationLeft);
    }

    /** 创建采掘来源：挂上营地地面避让、往下挖台阶入口与平地竖坑收工回填及坑位记账。 */
    private static MiningSource miningSource(AbilityCatalog.Deps deps, ClientMovesToMainhand toMainhand,
            PermissionCheck permission, DeferredInnerNeeds innerNeeds, ClientCollectsBlocks collects,
            DigsBlocks digging, ClientDropPickup drops, ClientYieldScans yieldScans,
            ClientWorkstationPlacer placer, DugPits dugPits) {
        Campground campground = Campground.of(permission, deps.world().memory());
        LiveStairsSite stairsSite = new LiveStairsSite(deps.travel().walks(), deps.hands().interactions(),
                toMainhand, deps.kept(), deps.world().generatedTerrain());
        DigsStairsDown stairs = PitBackfill.wrapStairs(
                new ClientStairsDown(stairsSite, digging, drops, permission, campground), stairsSite, dugPits);
        MiningSource source = new MiningSource(yieldScans, collects, stairs, deps.items().toolRequirements(),
                permission, deps.character().backpack(), deps.character().offhand(), deps.items().itemTags(), innerNeeds, placer);
        source.guardCampgroundAndPits(campground, stairsSite, dugPits);
        return source;
    }

    /**
     * 附魔用的受限补齐引擎：只有容器一条来源（加上引擎自带的身上清点）——
     * 缺青金石或缺可附魔物品先算身上与记得的容器，要下矿才够就 NEED_ITEM 交回 LLM 决定。
     */
    static ItemAcquisition containerOnlyAcquisition(ContainerSource containerSource, AbilityCatalog.Deps deps,
            InventorySpace space) {
        return new ItemAcquisition(List.of(containerSource),
                deps.character().backpack(), deps.character().offhand(), deps.items().itemTags(),
                deps.character().position(), Optional.of(space), ItemAcquisition.DEFAULT_MAX_DEPTH);
    }

    /** 和村民买、打掉会掉出它的生物两条来路：交易开村民的交易界面一笔一笔买，狩猎只管选目标与收掉落。 */
    private static List<ItemSource> tradeAndHunt(AbilityCatalog.Deps deps, LiveApproaches bringsClose,
            ClientDropPickup drops, DeferredInnerNeeds innerNeeds, PermissionCheck permission) {
        MerchantTradeTakes tradeTakes = new MerchantTradeTakes(deps.character().context(), bringsClose, deps.hands().interactions(),
                deps.items().itemTags(), new ClientTradeMenuReads(deps.character().context()), deps.character().backpack(), deps.character().offhand(), innerNeeds);
        // 狩猎的出手与走位走战斗同一条攻击事实（游戏接口层的攻击交互），狩猎只管选目标与收掉落。
        LiveHunts hunts = new LiveHunts(new LiveHuntMoves(deps.travel().walks()), drops,
                new ClientCreatureSight(deps.character().context()), deps.guards().creatures(),
                deps.character().backpack(), deps.character().offhand(), deps.items().itemTags());
        return List.of(
                new TradeSource(new ClientMerchantScans(deps.character().context()), deps.guards().creatures(), deps.world().memory(),
                        deps.guards().protection(), tradeTakes),
                new HuntSource(new ClientCreatureScans(deps.character().context()), deps.guards().creatures(), permission,
                        deps.items().itemTags(), hunts));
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

    /** 原地摆块、持物右键改造并当场挖回的通用现场接缝，供斧头去皮与手工涂抹来源共用。 */
    private static InWorldBlockTransform.Seams blockTransformSeams(AbilityCatalog.Deps deps,
            PlayerServices playerServices, ClientWorkstationPlacer placer, ClientCollectsBlocks collects,
            ClientDropPickup drops) {
        return new InWorldBlockTransform.Seams(
                placer, placer, InWorldBlockTransform.liveApplier(deps.character().context(),
                        playerServices.toMainhand(), deps.hands().interactions(), playerServices.sneak(),
                        deps.items().itemTags()), collects, drops, deps.guards().protection());
    }

    /** 原版斧头去皮来源：在身边放下一格未去皮木料，拿斧头削皮再当场挖回，归入合成途径。 */
    private static StrippingSource strippingSource(AbilityCatalog.Deps deps, DeferredInnerNeeds innerNeeds,
            PermissionCheck permission, InWorldBlockTransform.Seams blockTransforms) {
        return new StrippingSource(deps.character().backpack(), deps.character().offhand(),
                deps.items().itemTags(), innerNeeds, permission, blockTransforms,
                StrippingSource.liveAxeUses(deps.character().context()));
    }

    /** 登记联动模组交来的流体转化（AE2）与手工涂抹（机械动力）配方来源，并返回手工涂抹来源以便挂接防环。 */
    private static List<BlockApplicationSource> addCompatTransforms(List<ItemSource> sources,
            AbilityCatalog.Deps deps, PlayerServices playerServices, ClientDropPickup drops,
            Optional<StepsAside> stepsAside, DeferredInnerNeeds innerNeeds, PermissionCheck permission,
            InWorldBlockTransform.Seams blockTransforms) {
        TransformSites sites = new LiveTransformSites(playerServices);
        for (FluidTransforms transforms : deps.compat().fluidTransforms()) {
            sources.add(new FluidTransformSource(transforms, sites, playerServices, drops, stepsAside));
        }
        List<BlockApplicationSource> built = new ArrayList<>();
        for (BlockApplications applications : deps.compat().blockApplications()) {
            built.add(new BlockApplicationSource(applications, () -> {
                var current = deps.character().context().get();
                return current == null ? null : current.gameLevel();
            }, deps.character().backpack(), deps.character().offhand(), deps.items().itemTags(), innerNeeds,
                    permission, blockTransforms));
        }
        sources.addAll(built);
        return built;
    }

    /** 来源自报的途径，按来源顺序去重；合成与烧炼各是一条，同一条途径有几个来源也只列一次。 */
    private static List<AcquireVia> viasOf(List<ItemSource> sources) {
        return sources.stream().map(ItemSource::via).distinct().toList();
    }
}
