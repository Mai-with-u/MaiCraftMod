// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

import org.maiwithu.maicraft.ability.design.api.DesignStore;
import org.maiwithu.maicraft.ability.machine.api.ArchivedMachines;
import org.maiwithu.maicraft.ability.machine.spi.ItemSettings;
import org.maiwithu.maicraft.ability.machine.spi.MachineType;
import org.maiwithu.maicraft.ability.machine.spi.NetworkReader;
import org.maiwithu.maicraft.behavior.inventory.spi.NetworkStorage;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.approach.BringsPlayerClose;
import org.maiwithu.maicraft.behavior.construction.AnchorResolver;
import org.maiwithu.maicraft.behavior.construction.ConstructionServices;
import org.maiwithu.maicraft.behavior.construction.spi.PlacementRules;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.inventory.drops.ClientDropPickup;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayouts;
import org.maiwithu.maicraft.behavior.permission.ReadsRememberedPlaces;
import org.maiwithu.maicraft.behavior.recipe.RecipeLookup;
import org.maiwithu.maicraft.behavior.travel.planning.ReadsSeenTargets;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.BlockVisibilityTable;
import org.maiwithu.maicraft.game.world.ReadsLocalizedNames;
import org.maiwithu.maicraft.kernel.ability.AbilityModule;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;

/**
 * 机器能力的入口：七个机器能力（看机器、审蓝图、改设置、用机器做东西、从机器槽里取东西、按蓝图施工、接网络）
 * 从这一处建出来登记。机器类型与网络读取器由联动登记表在进世界时建好交来；一个实例没装任何联动时
 * 照样登记，机器能力认不出任何一台机器就如实说不支持，施工放方块不需要认识它。
 */
public final class MachineAbilities {

    private MachineAbilities() {
    }

    /**
     * 已建档的机器，按一格找它属于哪一台：和机器能力存档案用同一个文档库与世界身份编号，读的是同一批档案。
     * 组装载具前补胶要知道整艘船是哪些方块，就从这里拿。
     */
    public static ArchivedMachines archivedMachines(DocumentStore worldDocuments, String worldKey) {
        return new MachineArchives(Objects.requireNonNull(worldDocuments, "worldDocuments"),
                Objects.requireNonNull(worldKey, "worldKey"));
    }

    /**
     * 按清单顺序建七个机器能力：看机器、审蓝图、改设置、用机器做东西、从机器槽里取东西、按蓝图施工、接网络。
     * 机器档案按世界存在给定的文档库里，键是这个世界的身份编号。
     *
     * @param blockLimits 每台机器里某种方块最多几个（实例配置，方块 ID → 上限）
     * @param placementRules 联动的放置规则，审蓝图算材料用，和施工拿的是同一张表
     * @param itemSettings   联动的物品设置（过滤器写规则）
     * @param vehicles       看载具用的读载具办法与 s# 查法
     * @param menuLayouts    认得出哪些界面：用机器做东西时点开机器界面看出口要它
     * @param drops          捡掉落物：机器弹到地上的产物走过去捡
     * @param localizedNames 当前游戏语言的名称读取接口：机器任务回执摘要末尾的物品名对照行按它解析，
     *                       离线测试传 {@link ReadsLocalizedNames#NONE}
     */
    public static List<AbilityModule> all(Supplier<PlayerContext> context, List<MachineType> machineTypes,
            List<NetworkReader> networkReaders, List<NetworkStorage> storage, RecipeLookup recipes, ItemNeeds needs,
            BringsPlayerClose close, Interactions interactions, ReadsSeenTargets seenTargets,
            ReadsRememberedPlaces places, WorldMemory memory, DocumentStore worldDocuments, String worldKey,
            AnchorResolver anchors, Optional<DesignStore> designs,
            Function<Permissions, ConstructionServices> construction, Map<String, Integer> blockLimits,
            List<PlacementRules> placementRules, List<ItemSettings> itemSettings, MachineVehicles vehicles,
            MenuLayouts menuLayouts, ClientDropPickup drops, BlockVisibilityTable blockSight,
            AttemptCollector attempts, ReadsLocalizedNames localizedNames) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(recipes, "recipes");
        Objects.requireNonNull(needs, "needs");
        Objects.requireNonNull(close, "close");
        Objects.requireNonNull(interactions, "interactions");
        Objects.requireNonNull(seenTargets, "seenTargets");
        Objects.requireNonNull(places, "places");
        Objects.requireNonNull(memory, "memory");
        Objects.requireNonNull(worldDocuments, "worldDocuments");
        Objects.requireNonNull(worldKey, "worldKey");
        Objects.requireNonNull(anchors, "anchors");
        Objects.requireNonNull(designs, "designs");
        Objects.requireNonNull(construction, "construction");
        MachineServices services = new MachineServices(context, new LiveMachineWorld(context, storage, blockSight),
                machineTypes,
                networkReaders, new LiveMachineArea(context), recipes, needs, close,
                new LiveMachineInteractions(interactions, close, menuLayouts, drops, context), seenTargets, places,
                blockLimits, placementRules, itemSettings, attempts, localizedNames);
        MachineArchives archives = new MachineArchives(worldDocuments, worldKey);
        return List.of(new MachineInspectModule(services, archives, memory, vehicles), new MachineReviewModule(services, designs),
                new MachineConfigureModule(services, vehicles, archives), new MachineRunModule(services),
                new ProductionModule(services), new MachineTakeModule(services),
                new MachineBuildModule(services, archives, anchors, designs, memory, construction, vehicles),
                new MachineConnectModule(services, archives, memory, construction));
    }
}
