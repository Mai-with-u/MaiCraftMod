// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import org.maiwithu.maicraft.ability.machine.spi.MachineType;
import org.maiwithu.maicraft.behavior.navigation.NavigationObstacles;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import org.maiwithu.maicraft.behavior.acquire.mining.ChainMiningLedger;
import org.maiwithu.maicraft.behavior.acquire.mining.DigsBlocks;
import org.maiwithu.maicraft.behavior.acquire.cook.RegistryRecipeReads;
import org.maiwithu.maicraft.behavior.interaction.spi.BreakAccelerator;
import org.maiwithu.maicraft.ability.design.api.DesignStore;
import org.maiwithu.maicraft.behavior.interaction.spi.DismantleTool;
import org.maiwithu.maicraft.behavior.construction.spi.PlacementRules;
import org.maiwithu.maicraft.kernel.ability.AbilityRegistry;
import org.maiwithu.maicraft.behavior.combat.SparPartner;
import org.maiwithu.maicraft.behavior.combat.CombatSenses;
import org.maiwithu.maicraft.behavior.acquire.mining.ClientCollectsBlocks;
import org.maiwithu.maicraft.behavior.acquire.engine.ItemsInUse;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.inventory.ReservedItems;
import org.maiwithu.maicraft.game.world.DropConfirmations;
import org.maiwithu.maicraft.behavior.approach.LiveApproaches;
import org.maiwithu.maicraft.behavior.navigation.baritone.LiveSealedPocket;
import org.maiwithu.maicraft.behavior.construction.ConstructionServices;
import org.maiwithu.maicraft.behavior.construction.LiveClicks;
import org.maiwithu.maicraft.behavior.construction.LiveHolds;
import org.maiwithu.maicraft.behavior.construction.LivePlacements;
import org.maiwithu.maicraft.behavior.construction.LiveSite;
import org.maiwithu.maicraft.behavior.construction.LiveTravels;
import org.maiwithu.maicraft.behavior.construction.MemoryLedger;
import org.maiwithu.maicraft.behavior.construction.PermissionGuards;
import org.maiwithu.maicraft.behavior.construction.ShowsPreview;
import org.maiwithu.maicraft.behavior.lighting.FollowLighting;
import org.maiwithu.maicraft.behavior.interaction.ClientGameRefusals;
import org.maiwithu.maicraft.behavior.interaction.LiveHoldsSneak;
import org.maiwithu.maicraft.behavior.inventory.drops.ClientDropPickup;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientMovesToMainhand;
import org.maiwithu.maicraft.behavior.inventory.drops.DropsItems;
import org.maiwithu.maicraft.behavior.inventory.InventorySpace;
import org.maiwithu.maicraft.behavior.inventory.spi.CarriedBackpack;
import org.maiwithu.maicraft.behavior.inventory.spi.NetworkStorage;
import org.maiwithu.maicraft.behavior.inventory.containers.StoresInContainer;
import org.maiwithu.maicraft.behavior.permission.PermissionCheck;
import org.maiwithu.maicraft.game.interaction.OverlayMessages;
import org.maiwithu.maicraft.game.serverlink.SessionServerReads;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.compat.CompatRegistry;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.task.TaskFactories;

/**
 * 能力清单：启动时按这份明确的清单创建并登记能力，新增能力在清单里加一行，不做类路径扫描。
 *
 * <p>各模块的构造依赖都从这份清单的入参里来；还没有实现方的接口先留空
 * （传 null 或 Optional.empty()），能力自己按接口缺失如实失败，接上后在清单里补一行。
 */
public final class AbilityCatalog {

    private AbilityCatalog() {}

    /**
     * 一份清单需要的全部依赖：进世界时创建，原样递进各模块。按领域用途分成几组——
     * 当刻角色读取接口、物品事实读取接口、世界与观察读取接口、战斗感观、动手部件、走到与出行、
     * 许可与保护、对外通道、存放位置，外加几样只属于一件事的接口；
     * 加一个读取接口就是往所在组加一个字段，再在进世界的那一处传进那个组。
     */
    public record Deps(
            CharacterReads character,
            ItemReads items,
            WorldReads world,
            /** 战斗感观：角色周围的敌对威胁、伤害证据与自己的战斗资质，一次取齐的只读接口。 */
            CombatSenses senses,
            Hands hands,
            Travel travel,
            Guards guards,
            Channels channels,
            Stores stores,
            CompatRegistry compat,
            /** 夜晚生存需求与睡觉能力之间的晚接桥；进世界登记睡觉能力后接上真实现。 */
            SurvivalWiring survivalWiring,
            /** 随行补光的会话设置：太暗需求与 light 能力共用一份，进世界重置为默认。 */
            FollowLighting followLighting,
            /** 施工预览：design 投影的蓝图交给它画；没有画面的清单传 {@link ShowsPreview#NONE}。 */
            ShowsPreview preview,
            /** 正要用的东西：拿东西的引擎建好后接上。 */
            ItemsInUse itemsInUse,
            /** 预留：调用方用 reserve 写下的"身上这几样各留够几件"，进世界已换成这个世界存着的。 */
            ReservedItems reserved,
            /** 掉落物的事实确认：捡掉落物、战斗拾荒按服务器的拾取包认东西进没进包。 */
            DropConfirmations dropConfirmations,
            /** 启动游戏的所有者放在配置文件里的开关与上限。 */
            InstanceConfig config,
            /** 正在和谁切磋：fight(spar=true) 开打时登记，挨打片段、拍一下的账与自卫读同一份。 */
            SparPartner sparPartner,
            /** 寻路障碍服务：联动的代步方式（电梯）坐上去时向它登记"这一段不挡自己"。 */
            NavigationObstacles obstacles) {

        public Deps {
            Objects.requireNonNull(character, "character");
            Objects.requireNonNull(items, "items");
            Objects.requireNonNull(world, "world");
            Objects.requireNonNull(senses, "senses");
            Objects.requireNonNull(hands, "hands");
            Objects.requireNonNull(travel, "travel");
            Objects.requireNonNull(guards, "guards");
            Objects.requireNonNull(channels, "channels");
            Objects.requireNonNull(stores, "stores");
            Objects.requireNonNull(compat, "compat");
            Objects.requireNonNull(survivalWiring, "survivalWiring");
            Objects.requireNonNull(followLighting, "followLighting");
            Objects.requireNonNull(preview, "preview");
            Objects.requireNonNull(itemsInUse, "itemsInUse");
            Objects.requireNonNull(reserved, "reserved");
            Objects.requireNonNull(dropConfirmations, "dropConfirmations");
            Objects.requireNonNull(config, "config");
            Objects.requireNonNull(sparPartner, "sparPartner");
        }

        /** 要留的东西：预留加上正要用的，角色自己做主花东西时全仓只过这一道。 */
        public ItemsToKeep kept() {
            return reserved.plus(itemsInUse);
        }
    }

    /** 按清单创建并登记全部能力；登记顺序即能力列表的展示顺序。 */
    public static AbilityRegistry create(Deps deps) {
        return create(deps, new AbilityRegistry(new TaskFactories()));
    }

    /**
     * 按清单把能力登记进给定的注册表，返回它。先清掉旧登记：能力模块带着某一个世界的现场，
     * 退世界后现场整体丢弃，进下一个世界时按清单重新登记，不把上一个世界的模块带过来。
     */
    public static AbilityRegistry create(Deps deps, AbilityRegistry into) {
        registerInWorld(deps, into);
        return into;
    }
    /** 进世界登记全部能力并返回同一套随身背包、挖掘加速与连锁统计账本，供自身观察直接读取。 */
    static ModFeatures.WorldAbilities registerInWorld(Deps deps, AbilityRegistry registry) {
        registry.clearRegistered();
        Shared shared = sharedOf(deps);

        // 用东西、进食、装备、丢弃、寻死：对角色自己与身上东西做一下的能力，见 UseWiring。
        UseWiring.register(registry, deps, shared);
        // 拿到物品、存东西、搜刮战利品容器、填平地面坑与附魔，见 SuppliesWiring。
        SuppliesWiring.registerObtaining(registry, deps, shared);
        // 睡觉：登记睡觉能力，把夜晚这项生存需求的判断与任务接上晚接桥。
        SleepWiring.register(registry, deps, shared);
        // 采集：挖、收、捡、打展示框。
        SuppliesWiring.registerGathering(registry, deps, shared);

        // 建筑设计与施工：画图不控制角色，施工经玩家行为层的施工引擎，见 registerConstruction；复用共享设计库长连接。
        DesignStore designs = new DesignStore(deps.stores().designDocuments());
        // 施工引擎与现场部件共用一套：谁放的方块都能按图建、按图改。
        Function<Permissions, ConstructionServices> construction = constructionServices(deps, shared);
        ConstructionWiring.register(registry, deps, designs, shared, construction);

        // 战斗、跟随、出行等不和别的能力共用现场部件的能力，见 StandaloneWiring。
        StandaloneWiring.register(registry, deps, shared, construction);
        return new ModFeatures.WorldAbilities(shared.carriedBackpacks(), shared.breakAccelerators(),
                shared.chainMining(), shared.networks());
    }

    /**
     * 清单里好几处共用的现场部件：靠近与换手、挖一格与捡掉落物、拿到物品的内需入口、
     * 游戏拒绝读取接口、许可检查点、联动能用的那份玩家行为、丢东西与存放的现场部件，以及腾地方。
     */
    record Shared(LiveApproaches bringClose, ClientMovesToMainhand toMainhand, DigsBlocks digging,
            RegistryRecipeReads recipeReads, ClientDropPickup drops, ClientCollectsBlocks collects, DeferredInnerNeeds innerNeeds,
            ClientGameRefusals refusals, PermissionCheck permission, PlayerServices playerServices, List<MachineType> machines,
            DropsItems.Parts dropping, StoresInContainer.Parts storing, InventorySpace space,
            List<NetworkStorage> networks, List<CarriedBackpack> carriedBackpacks,
            List<BreakAccelerator> breakAccelerators, ChainMiningLedger chainMining) {
    }

    /**
     * 把共用的现场部件交给 {@link SharedParts} 一次建好：世界记忆之外的每刻现场都从这里出；
     * 客户端自己补上换手搬运、游戏拒绝读取接口与联动机器类型清单。
     */
    private static Shared sharedOf(Deps deps) {
        // 换手读取接口提前建好：用东西的备手、进食的换手、装备的穿卸共用同一套界面搬运。
        ClientMovesToMainhand toMainhand = new ClientMovesToMainhand(deps.character().context());
        // 游戏拒绝读取接口：用东西与睡觉共一份（动作栏提示语同出一个来源）。
        ClientGameRefusals refusals = new ClientGameRefusals(new OverlayMessages(),
                () -> deps.channels().session().confirmations().recent(), deps.channels().clientTicks(),
                deps.channels().chatEvents());
        // 贴脸余量问本次连接的服务端（握手确认过的新服务端放宽到 2.0 格）；潜行按住与服务端查询用客户端自己的实现。
        SharedParts shared = SharedParts.create(new SharedParts.Inputs(
                deps.character().context(), deps.travel().walks(), deps.travel().placedBlocks(),
                deps.guards().protection(),
                deps.guards().creatures(), deps.hands().digTools(), deps.travel().unreachable(),
                deps.guards().othersNotice(), deps.channels().session()::serverReachPadding,
                deps.stores().experience(), deps.hands().interactions(),
                new LiveHoldsSneak(deps.hands().inputs(), deps.character().context()),
                deps.items().itemTags(), deps.items().furnaceFuels(), deps.compat(),
                deps.world().blockScans(), new SessionServerReads(deps.channels().session()),
                deps.character().backpack(), toMainhand, refusals, deps.obstacles(),
                deps.character().position(), deps.hands().digging(), deps.kept(), deps.hands().inputs(),
                deps.world().memory(), deps.world().blockSight(), deps.world().facilities(),
                deps.dropConfirmations()));
        // 联动机器类型清单只归这份客户端清单：用东西、机器施工与收尾整理按它认要操作的机器。
        return new Shared(shared.bringsClose(), toMainhand, shared.digging(), shared.recipeReads(), shared.drops(),
                shared.collects(), shared.innerNeeds(), refusals, shared.permission(), shared.playerServices(),
                deps.compat().machineTypes(shared.playerServices()), shared.dropping(), shared.storing(),
                shared.space(), shared.networks(), shared.carriedBackpacks(), shared.breakAccelerators(),
                shared.chainMining());
    }

    /**
     * 施工服务按每次任务的许可拼一份：现场、靠近、放置、点击、挖掘、内需、备手、许可、记账、走到，
     * 扳手拆机器件与放置规则也在内；建造与机器施工都用这一个。连锁挖在共用的挖掘里（清障按命中面 3×3 连锁），
     * 扳手进世界时建一次，每次施工共用，没装就是空表、照原来的挖。
     */
    private static Function<Permissions, ConstructionServices> constructionServices(Deps deps, Shared shared) {
        List<DismantleTool> dismantlers = deps.compat().dismantleTools(shared.playerServices());
        // 放置规则不用玩家行为：登记表里的整张表原样交给施工（换物品、对着哪格放、等哪几格）与放置预测（放下后自改）。
        List<PlacementRules> placementRules = deps.compat().placementRules();
        return permissions -> {
            LiveSite site = new LiveSite(deps.character().context(), deps.guards().protection(), deps.world().generatedTerrain());
            return new ConstructionServices(site, shared.bringClose(),
                    new LivePlacements(deps.character().context(), placementRules),
                    new LiveClicks(deps.hands().interactions(), deps.hands().inputs(), deps.character().context()),
                    shared.digging(), shared.innerNeeds(),
                    new LiveHolds(shared.toMainhand(), deps.character().context()),
                    new PermissionGuards(() -> shared.permission(), permissions, site::dimension),
                    new MemoryLedger(deps.world().memory(), site::dimension), new LiveTravels(deps.travel().walks()),
                    new LiveSealedPocket(deps.character().context()),
                    dismantlers, placementRules, deps.stores().experience().collector());
        };
    }
}