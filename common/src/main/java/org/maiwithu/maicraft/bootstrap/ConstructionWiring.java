// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;
import java.util.function.Function;

import org.maiwithu.maicraft.ability.build.BuildModule;
import org.maiwithu.maicraft.ability.design.DesignModule;
import org.maiwithu.maicraft.ability.design.LiveSiteCells;
import org.maiwithu.maicraft.ability.design.api.BuildingArchives;
import org.maiwithu.maicraft.ability.design.api.BuildingRecords;
import org.maiwithu.maicraft.ability.design.api.DesignStore;
import org.maiwithu.maicraft.ability.light.LightModule;
import org.maiwithu.maicraft.ability.machine.MachineAbilities;
import org.maiwithu.maicraft.ability.machine.MachineVehicles;
import org.maiwithu.maicraft.kernel.ability.AbilityModule;
import org.maiwithu.maicraft.behavior.construction.AnchorResolver;
import org.maiwithu.maicraft.behavior.construction.ConstructionServices;
import org.maiwithu.maicraft.behavior.construction.LiveGroundHeights;
import org.maiwithu.maicraft.behavior.recipe.GameRecipeTable;
import org.maiwithu.maicraft.behavior.recipe.GameRecipes;
import org.maiwithu.maicraft.behavior.recipe.RecipeLookup;
import org.maiwithu.maicraft.behavior.travel.planning.SceneSeenTargets;
import org.maiwithu.maicraft.game.world.ClientLocalizedNames;
import org.maiwithu.maicraft.kernel.ability.AbilityRegistry;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/**
 * 建筑与机器这一段的登记：画图纸与施工（design、build）、机器能力（看机器、审蓝图、改设置、
 * 用机器做东西等）、照明（light），从这份清单建出来登记；机器施工与放灯都走施工引擎那一份。
 */
final class ConstructionWiring {

    private ConstructionWiring() {}

    /** 按清单顺序登记：图纸与施工、机器能力、照明。 */
    static void register(AbilityRegistry registry, AbilityCatalog.Deps deps, DesignStore designs,
            AbilityCatalog.Shared shared, Function<Permissions, ConstructionServices> construction) {
        // 建筑设计与施工：画图不控制角色，施工经玩家行为层的施工引擎，见 registerConstruction；复用共享设计库长连接。
        registerConstruction(registry, deps, designs, shared, construction);

        // 照明：区域补光量光选灯位、放灯交给施工引擎；随行补光的开关接会话设置。
        registry.register(lightModule(deps, construction));
    }

    /**
     * 建筑设计与施工：图纸按实例存在 config/maicraft/designs.sqlite，锚点从角色、坐标、记得的地点与观察编号落实；
     * 施工的许可按这次任务的来，缺料回到拿到物品的内需入口，挖与捡共用采集那一套。
     */
    private static void registerConstruction(AbilityRegistry registry, AbilityCatalog.Deps deps, DesignStore designs,
            AbilityCatalog.Shared shared, Function<Permissions, ConstructionServices> construction) {
        AnchorResolver anchors = anchors(deps);
        // design 导出与 build 导入用同一个 schematics 目录：导出的文件名直接当 file 参数喂回去。
        Path schematics = deps.stores().configDirectory().resolveSibling("schematics");
        // 读现场按这一刻的客户端世界读：看不看得见与观察同一套遮挡，自己放的问这个世界的保护判断。
        BuildingRecords buildings = buildingRecords(deps);
        registry.register(new DesignModule(designs, anchors, deps.preview(), schematics, buildings,
                new LiveSiteCells(deps.character().context(), deps.guards().protection(), deps.world().generatedTerrain())));
        registry.register(new BuildModule(designs, anchors, schematics, construction, buildings));
        registerMachineAbilities(registry, deps, designs, shared, construction);
    }

    /**
     * 机器能力：看机器、审蓝图、改设置、用机器做东西。机器类型与网络读取器由登记表按装了的模组建，
     * 没装联动也照常登记，认不出机器时如实说；配方查询与查资料是同一份顺序（EMI、JEI、游戏配方表）。
     */
    private static void registerMachineAbilities(AbilityRegistry registry, AbilityCatalog.Deps deps, DesignStore designs,
            AbilityCatalog.Shared shared, Function<Permissions, ConstructionServices> construction) {
        RecipeLookup recipes = new RecipeLookup(deps.compat().recipeViewers(),
                new GameRecipeTable(GameRecipes.fromPlayer(deps.character().context())));
        for (AbilityModule module : MachineAbilities.all(deps.character().context(),
                shared.machines(),
                deps.compat().networkReaders(shared.playerServices()), shared.networks(),
                recipes, shared.innerNeeds(), shared.bringClose(), deps.hands().interactions(),
                new SceneSeenTargets(deps.world()::scene), deps.world().memory(), deps.world().memory(),
                deps.stores().worldDocuments(), deps.stores().worldKey(),
                anchors(deps), Optional.of(designs), construction, deps.config().machineBlockLimits(),
                deps.compat().placementRules(), deps.compat().itemSettings(shared.playerServices()),
                new MachineVehicles(deps.compat().vehicleReaders(shared.playerServices()), VehicleWiring.vehicleControls(deps),
                        id -> deps.world().scene().seen().structureOf(id),
                        deps.compat().trainSchedulers(shared.playerServices()),
                        id -> deps.world().scene().seen().gameEntityOf(id),
                        deps.compat().flightStabilizers(shared.playerServices()),
                        deps.compat().structureWorksites(shared.playerServices())),
                deps.compat().menuLayouts(), shared.drops(), deps.world().blockSight(),
                deps.stores().experience().collector(), ClientLocalizedNames.builtIn())) {
            registry.register(module);
        }
    }

    /**
     * 建筑档案这一摊：档案按世界存在能力自己的文档里，存好就把"这一栋在哪、叫什么"记进世界记忆；
     * 同名的记过地点问世界记忆；布局里的设施照场景里的认法（容器、工作站）。
     */
    private static BuildingRecords buildingRecords(AbilityCatalog.Deps deps) {
        return new BuildingRecords(
                new BuildingArchives(deps.stores().worldDocuments(), deps.stores().worldKey()),
                deps.world().memory(),
                archive -> deps.world().memory().rememberBuilding(
                        new WorldPosition(archive.anchor().getX(), archive.anchor().getY(),
                                archive.anchor().getZ(), archive.dimension()), archive.name(), Instant.now()),
                id -> deps.world().facilities().isContainer(id) || deps.world().facilities().isWorkstation(id));
    }

    /** 锚点解析：观察编号查场景、地标查世界记忆、脚下与坐标直接用，省 y 取地表；建造与机器施工共用。 */
    static AnchorResolver anchors(AbilityCatalog.Deps deps) {
        return new AnchorResolver(new SceneSeenTargets(deps.world()::scene), deps.world().memory(),
                deps.character().position(), new LiveGroundHeights(deps.character().context()));
    }

    /** 照明能力的一份：区域补光量光选灯位、放灯交给施工引擎；随行补光的开关接会话设置。 */
    private static LightModule lightModule(AbilityCatalog.Deps deps, Function<Permissions, ConstructionServices> construction) {
        return new LightModule(deps.followLighting(), anchors(deps), deps.character().position(),
                construction, deps.world().lightLevels(), deps.world().lightingWorld(),
                deps.character().backpack(), deps.character().offhand());
    }
}
