// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.state.BlockState;

import org.maiwithu.maicraft.ability.machine.spi.Installation;
import org.maiwithu.maicraft.ability.machine.spi.ItemSettings;
import org.maiwithu.maicraft.ability.machine.spi.MachineType;
import org.maiwithu.maicraft.ability.machine.spi.NetworkReader;
import org.maiwithu.maicraft.ability.machine.spi.PartCell;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.approach.BringsPlayerClose;
import org.maiwithu.maicraft.behavior.construction.spi.PlacementRules;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.permission.ReadsRememberedPlaces;
import org.maiwithu.maicraft.behavior.recipe.RecipeLookup;
import org.maiwithu.maicraft.behavior.travel.planning.ReadsSeenTargets;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.ReadsLocalizedNames;
import org.maiwithu.maicraft.kernel.result.Problem;

/**
 * 机器能力共用的服务束：登记表建出来的机器类型与网络读取器、分刻读一片格子的读取接口、
 * 配方查询、缺东西去拿、靠近与交互，以及把目标对象落实成格子要问的现场与编号。
 * 启动时建好一份，四个机器能力共用；测试里整束换成替身。
 *
 * @param context        当刻的角色；不在世界里为 null，每刻取一次，不留到下一刻（分刻扫描要用）
 * @param world          角色在哪、一格是什么的最小只读视图
 * @param machineTypes   登记了的机器类型，按联动清单顺序；一格归最先认领它的那种
 * @param networkReaders 登记了的网络读取器
 * @param area           分刻读一片范围内格子的读取接口
 * @param recipes        配方查询：machine_run 选工序、machine_review 查工序都问它
 * @param needs          缺东西时去拿：投料前把料备齐、配置器不在身上时去拿
 * @param close          靠近：拨开关前先走到够得着的位置
 * @param interactions   原生交互：开关是机器自带的拉杆或按钮时右键拨一下
 * @param seenTargets    观察编号查位置；b# 指的机器组成格靠它落实
 * @param places         按名字查记过的地点；档案还没有接入，地标先按记过的地点找
 * @param blockLimits    每台机器里某种方块最多几个（实例配置，方块 ID → 上限），例如链条输送机默认 1 个
 * @param placementRules 联动的放置规则：审蓝图算材料时带漏斗算漏斗、横着的齿轮箱算竖直齿轮箱，和施工拿的一样
 * @param itemSettings   联动的物品设置：machine_configure / machine_inspect 给 item 时用（过滤器写规则）
 * @param attempts       角色动作经验收集入口：机器启动后真实推进的尝试按它留档
 * @param localizedNames 当前游戏语言的名称读取接口：机器任务的回执摘要末尾按它追加物品名对照行，查不到名字的不追加
 */
record MachineServices(Supplier<PlayerContext> context, MachineWorldView world, List<MachineType> machineTypes,
                       List<NetworkReader> networkReaders, ReadsMachineArea area, RecipeLookup recipes,
                       ItemNeeds needs, BringsPlayerClose close, MachineInteractions interactions,
                       ReadsSeenTargets seenTargets, ReadsRememberedPlaces places, Map<String, Integer> blockLimits,
                       List<PlacementRules> placementRules, List<ItemSettings> itemSettings,
                       AttemptCollector attempts, ReadsLocalizedNames localizedNames) {

    MachineServices {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(world, "world");
        machineTypes = List.copyOf(machineTypes);
        networkReaders = List.copyOf(networkReaders);
        Objects.requireNonNull(area, "area");
        Objects.requireNonNull(recipes, "recipes");
        Objects.requireNonNull(seenTargets, "seenTargets");
        Objects.requireNonNull(places, "places");
        blockLimits = Map.copyOf(blockLimits);
        placementRules = placementRules == null ? List.of() : List.copyOf(placementRules);
        itemSettings = itemSettings == null ? List.of() : List.copyOf(itemSettings);
        Objects.requireNonNull(attempts, "attempts");
        localizedNames = localizedNames == null ? ReadsLocalizedNames.NONE : localizedNames;
    }

    /** 离线测试没有扩展尝试收集入口时的构造：保留原机器行为。 */
    MachineServices(Supplier<PlayerContext> context, MachineWorldView world, List<MachineType> machineTypes,
                    List<NetworkReader> networkReaders, ReadsMachineArea area, RecipeLookup recipes, ItemNeeds needs,
                    BringsPlayerClose close, MachineInteractions interactions, ReadsSeenTargets seenTargets,
                    ReadsRememberedPlaces places, Map<String, Integer> blockLimits,
                    List<PlacementRules> placementRules, List<ItemSettings> itemSettings) {
        this(context, world, machineTypes, networkReaders, area, recipes, needs, close, interactions, seenTargets,
                places, blockLimits, placementRules, itemSettings, AttemptCollector.disabled(),
                ReadsLocalizedNames.NONE);
    }

    /** 离线测试接扩展尝试收集入口但不管名称对照时的构造：摘要保持原样。 */
    MachineServices(Supplier<PlayerContext> context, MachineWorldView world, List<MachineType> machineTypes,
                    List<NetworkReader> networkReaders, ReadsMachineArea area, RecipeLookup recipes, ItemNeeds needs,
                    BringsPlayerClose close, MachineInteractions interactions, ReadsSeenTargets seenTargets,
                    ReadsRememberedPlaces places, Map<String, Integer> blockLimits,
                    List<PlacementRules> placementRules, List<ItemSettings> itemSettings,
                    AttemptCollector attempts) {
        this(context, world, machineTypes, networkReaders, area, recipes, needs, close, interactions, seenTargets,
                places, blockLimits, placementRules, itemSettings, attempts, ReadsLocalizedNames.NONE);
    }

    /** 不限任何方块个数的一份：离线测试与没有实例配置时用。 */
    MachineServices(Supplier<PlayerContext> context, MachineWorldView world, List<MachineType> machineTypes,
            List<NetworkReader> networkReaders, ReadsMachineArea area, RecipeLookup recipes, ItemNeeds needs,
            BringsPlayerClose close, MachineInteractions interactions, ReadsSeenTargets seenTargets,
            ReadsRememberedPlaces places) {
        this(context, world, machineTypes, networkReaders, area, recipes, needs, close, interactions, seenTargets,
                places, Map.of(), List.of(), List.of(), AttemptCollector.disabled(), ReadsLocalizedNames.NONE);
    }

    /** 认领一格的机器类型：按登记顺序问，最先认领的算数；都没有为 null。 */
    MachineType claiming(BlockState state) {
        for (MachineType type : machineTypes) {
            if (type.covers(state)) {
                return type;
            }
        }
        return null;
    }

    /** 这段安装段现在是不是按要求装成了（按最终结构核对）：认它装好了的那一家；都不认为空。施工与整机比对共用。 */
    Optional<MachineType> installedBy(Installation installation) {
        for (MachineType type : machineTypes) {
            if (type.installations().isPresent() && type.installations().get().installed(installation)) {
                return Optional.of(type);
            }
        }
        return Optional.empty();
    }

    /** 这个部件现在装在宿主那一面上了没有：有一家机器类型认就算。施工与整机比对共用。 */
    boolean mounted(PartCell part) {
        for (MachineType type : machineTypes) {
            if (type.parts().isPresent() && type.parts().get().mounted(part)) {
                return true;
            }
        }
        return false;
    }

    /** 读回一格机器的一项设置现值；那格没加载、没有机器类型认领或没有这一项都给空串，按"读不到"继续。 */
    String readBack(BlockPos at, String key) {
        BlockState state = world.stateAt(at).orElse(null);
        MachineType type = state == null ? null : claiming(state);
        if (type == null || type.settings().isEmpty()) {
            return "";
        }
        return type.settings().get().settings(at).stream()
                .filter(setting -> setting.key().equals(key))
                .map(setting -> setting.value() == null ? "" : setting.value())
                .findFirst()
                .orElse("");
    }

    /** 认不出这格是什么机器时的问题：写明方块 ID 与"缺哪个联动"的说法。 */
    Problem unclaimedHere(BlockState state, String what) {
        String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        return Problem.of(Problem.Kind.UNSUPPORTED,
                "这格是 " + blockId + "，没有机器类型认领它"
                        + (machineTypes.isEmpty() ? "（这个实例没有登记任何机器联动）" : "，" + what + "做不了"),
                "装了对应模组的联动后才能对它" + what);
    }
}
