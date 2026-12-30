// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import org.maiwithu.maicraft.ability.enchant.EnchantModule;
import org.maiwithu.maicraft.ability.enchant.AnvilModule;
import org.maiwithu.maicraft.ability.gather.ApproachesTargets;
import org.maiwithu.maicraft.ability.gather.GatherAbility;
import org.maiwithu.maicraft.ability.gather.LiveSceneTargets;
import org.maiwithu.maicraft.ability.gather.LiveSpotReads;
import org.maiwithu.maicraft.behavior.acquire.observe.DecisionLogs;
import org.maiwithu.maicraft.behavior.acquire.sources.ContainerSource;
import org.maiwithu.maicraft.behavior.approach.ApproachTarget;
import org.maiwithu.maicraft.behavior.approach.LiveApproaches;
import org.maiwithu.maicraft.behavior.acquire.field.ClientCropReplanting;
import org.maiwithu.maicraft.behavior.interaction.ClientItemFrameHits;
import org.maiwithu.maicraft.behavior.menu.client.ClientMenuOpening;
import org.maiwithu.maicraft.behavior.travel.planning.SceneSeenTargets;
import org.maiwithu.maicraft.game.world.ClientLocalizedNames;
import org.maiwithu.maicraft.kernel.ability.AbilityRegistry;

/**
 * 物资的进与出这一段的登记：拿到物品、存东西、搜刮战利品容器、填平地面坑、附魔与采集，
 * 从这份清单建出来登记。
 */
final class SuppliesWiring {

    private SuppliesWiring() {}

    /** 按清单顺序登记：拿到物品、存东西、搜刮战利品容器、填平地面坑、附魔。 */
    static void registerObtaining(AbilityRegistry registry, AbilityCatalog.Deps deps, AbilityCatalog.Shared shared) {
        // 拿到物品：身上的不算来源（引擎开场就清点），已实现的途径都登记，见 obtainModule。
        // 从记得的箱子与现场容器拿东西的来源：候选由找容器的读取接口给出（现场扫描与世界记忆并成一份），
        // 刚摆下、记忆里还没有的箱子也接得住；拿到物品的引擎与附魔的受限补齐共用同一份。
        AcquisitionWiring.Deps acquireDeps = acquisitionDeps(deps, shared);
        ContainerSource containerSource = AcquisitionWiring.containerSource(acquireDeps, deps.stores().experience().openings());
        registry.register(AcquisitionWiring.obtainModule(acquireDeps, containerSource,
                deps.stores().experience().costs(), deps.stores().experience().collector()));

        // 存东西、搜刮战利品容器与用现成多余废料填平地面坑。
        registry.register(SiteTidyWiring.depositModule(deps, shared));
        registry.register(SiteTidyWiring.lootModule(deps, shared));
        registry.register(SiteTidyWiring.fillPitModule(deps, shared));

        // 附魔：缺料走受限补齐（身上与记得的容器，要下矿才够就 NEED_ITEM），界面里装料与报价
        // 走容器界面的既有规矩；观察编号查场景、记过的地点查世界记忆、台子分刻扫描找。
        registry.register(enchantModule(deps, shared, containerSource));
        // 铁砧和附魔台都用已认领的原版界面，只有结算方式不同。
        registry.register(new AnvilModule(deps.character().context(),
                (at, permissions) -> new ClientMenuOpening(at, permissions, deps.compat().menuLayouts(),
                        shared.bringClose(), deps.hands().interactions(), deps.character().context()),
                new SceneSeenTargets(deps.world()::scene)));
    }

    /** 按清单顺序登记：采集。 */
    static void registerGathering(AbilityRegistry registry, AbilityCatalog.Deps deps, AbilityCatalog.Shared shared) {
        // 采集：挖、收、捡、打展示框，接线见 gatherModule。
        registry.register(gatherModule(deps, shared));
    }

    /**
     * 把客户端模式的依赖收拢成拿东西共用的创建输入：现场服务两边同名同义，
     * 角色的读取都取当刻供给者（进世界为空时各来源如实回答做不了）。
     */
    private static AcquisitionWiring.Deps acquisitionDeps(AbilityCatalog.Deps deps, AbilityCatalog.Shared shared) {
        return new AcquisitionWiring.Deps(
                deps.character().context(), deps.character().backpack(), deps.character().offhand(),
                deps.items().itemTags(), deps.items().itemRegistry(), deps.character().position(),
                shared.recipeReads(), deps.world().memory(), deps.world().blockScans(),
                deps.world().facilities(), deps.world().generatedTerrain(),
                deps.world().entitySight(), deps.world().blockSight(), deps.channels().timers(),
                deps.hands().interactions(), deps.travel().walks(), deps.guards().protection(),
                deps.guards().creatures(), deps.guards().othersNotice(), deps.guards().rareLootNotice(),
                deps.itemsInUse(), deps.kept(), deps.survivalWiring(), deps.compat(),
                shared.playerServices(), shared.bringClose(), shared.toMainhand(), shared.permission(),
                shared.innerNeeds(), shared.collects(), shared.digging(), shared.chainMining(),
                shared.space(), shared.drops(), shared.dropping().stepsAside(),
                DecisionLogs.optIn(deps.stores().worldKey(), deps.character().context()),
                deps.reserved());
    }

    /** 附魔能力的一份：缺料只走身上与记得的容器那一条受限补齐，点开附魔台走容器界面，台子按观察编号、记过的地点或分刻扫描找。 */
    private static EnchantModule enchantModule(AbilityCatalog.Deps deps, AbilityCatalog.Shared shared, ContainerSource containerSource) {
        return new EnchantModule(deps.character().context(),
                AcquisitionWiring.containerOnlyAcquisition(containerSource, acquisitionDeps(deps, shared),
                        deps.stores().experience().costs(), deps.stores().experience().collector()), shared.space(),
                (at, permissions) -> new ClientMenuOpening(at, permissions, deps.compat().menuLayouts(),
                        shared.bringClose(), deps.hands().interactions(), deps.character().context()),
                new SceneSeenTargets(deps.world()::scene), deps.world().memory(), deps.world().blockScans(),
                deps.items().itemTags(), deps.items().itemRegistry(), deps.stores().experience().collector());
    }

    /**
     * 采集：观察编号从场景查，现场从世界读，靠近用站位与走到，挖用原生挖掘；收完把身上的种子补种回原格，
     * 没有种子就不补，不额外去找。点名展示框时走近按实体的够得着规则，左键打一下再捡弹出来的东西。
     */
    private static GatherAbility gatherModule(AbilityCatalog.Deps deps, AbilityCatalog.Shared shared) {
        ClientItemFrameHits frames = new ClientItemFrameHits(deps.character().context(), shared.bringClose());
        return new GatherAbility(new LiveSceneTargets(deps.world()::scene, frames, deps.character().context()),
                new LiveSpotReads(deps.character().context()),
                approaches(shared.bringClose()), shared.digging(), deps.items().toolRequirements(),
                new ClientCropReplanting(shared.toMainhand(), deps.hands().interactions(),
                        deps.character().context()),
                shared.drops(), shared.permission(), deps.character().backpack(), deps.character().offhand(),
                frames, shared.chainMining(), deps.stores().experience().collector(),
                ClientLocalizedNames.builtIn());
    }

    /** 采集的靠近：目标落实成一格要挖掉的方块后交给靠近模型，走过去能动多少地形按这次任务的许可来。 */
    private static ApproachesTargets approaches(LiveApproaches bringsClose) {
        return (target, permissions, records) ->
                bringsClose.toward(ApproachTarget.ofBlockToDig(target), permissions, records);
    }
}
