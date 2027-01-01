// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.DoubleSupplier;
import java.util.function.Supplier;

import org.maiwithu.maicraft.behavior.acquire.ReadsCharacterPosition;
import org.maiwithu.maicraft.behavior.acquire.ReadsItemTags;
import org.maiwithu.maicraft.behavior.acquire.cook.RegistryRecipeReads;
import org.maiwithu.maicraft.behavior.acquire.mining.ChainMiningLedger;
import org.maiwithu.maicraft.behavior.acquire.mining.ClientCollectsBlocks;
import org.maiwithu.maicraft.behavior.acquire.mining.DigsBlocks;
import org.maiwithu.maicraft.behavior.acquire.mining.LiveBlockDigging;
import org.maiwithu.maicraft.behavior.acquire.mining.ToolFirstDigging;
import org.maiwithu.maicraft.behavior.approach.LiveApproachWorld;
import org.maiwithu.maicraft.behavior.approach.LiveApproaches;
import org.maiwithu.maicraft.behavior.approach.UnreachableFromHere;
import org.maiwithu.maicraft.behavior.interaction.BlockBreaking;
import org.maiwithu.maicraft.behavior.interaction.ClientGameRefusals;
import org.maiwithu.maicraft.behavior.interaction.FirstPersonScene;
import org.maiwithu.maicraft.behavior.interaction.HoldsSneak;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.interaction.spi.BreakAccelerator;
import org.maiwithu.maicraft.behavior.inventory.CombinedCarriedBackpacks;
import org.maiwithu.maicraft.behavior.inventory.InventorySpace;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.inventory.containers.RememberedContainers;
import org.maiwithu.maicraft.behavior.inventory.containers.StandingContainers;
import org.maiwithu.maicraft.behavior.inventory.containers.StoresInContainer;
import org.maiwithu.maicraft.behavior.inventory.drops.ClientDropPickup;
import org.maiwithu.maicraft.behavior.inventory.drops.ClientStepsAside;
import org.maiwithu.maicraft.behavior.inventory.drops.DropAvoidance;
import org.maiwithu.maicraft.behavior.inventory.drops.DropsItems;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientGearChanges;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientMovesToMainhand;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientStackMerger;
import org.maiwithu.maicraft.behavior.inventory.hands.LiveDigToolRule;
import org.maiwithu.maicraft.behavior.inventory.spi.CarriedBackpack;
import org.maiwithu.maicraft.behavior.inventory.spi.NetworkStorage;
import org.maiwithu.maicraft.behavior.menu.client.ClientMenuOpening;
import org.maiwithu.maicraft.behavior.navigation.NavigationObstacles;
import org.maiwithu.maicraft.behavior.navigation.WalkTo;
import org.maiwithu.maicraft.behavior.permission.OthersThingsNotice;
import org.maiwithu.maicraft.behavior.permission.PermissionCheck;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.permission.ReadsCreatureSituation;
import org.maiwithu.maicraft.behavior.perception.FacilityKinds;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.behavior.travel.settle.ReadsPlacedBlocks;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.compat.CompatRegistry;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.InputDriver;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.serverlink.ServerReads;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.game.world.BlockVisibilityTable;
import org.maiwithu.maicraft.game.world.DropConfirmations;
import org.maiwithu.maicraft.game.world.FurnaceFuels;

/**
 * 两种执行端（客户端第一人称与纯服务端角色）的能力清单共用的现场部件：靠近与走向站位、许可检查点、
 * 捡掉落物、拿到物品的内需入口、联动能用的那份玩家行为、挖一格、丢东西与存放的现场部件、腾背包，
 * 按同一条构造顺序一次建好。两边的清单各自传自己一侧的读取接口与差异开关（见 {@link Inputs}），
 * 再从这份结果里挑自己的字段；清单里只属于一端的部件（如联动机器类型）留在各清单自己那里搭。
 * 新增一个两边都要用的现场部件时在这里加构造与字段，两边清单不用各改一处。
 */
public record SharedParts(
        PermissionCheck permission,
        LiveApproaches bringsClose,
        DeferredInnerNeeds innerNeeds,
        ClientDropPickup drops,
        PlayerServices playerServices,
        ClientGearChanges gearChanges,
        ChainMiningLedger chainMining,
        List<BreakAccelerator> breakAccelerators,
        RegistryRecipeReads recipeReads,
        DigsBlocks digging,
        ClientCollectsBlocks collects,
        DropsItems.Parts dropping,
        StoresInContainer.Parts storing,
        List<NetworkStorage> networks,
        List<CarriedBackpack> carriedBackpacks,
        InventorySpace space) {

    /**
     * 搭起共用现场部件需要的全部依赖：两边的读取接口各来自自己的来源（客户端来自进世界创建的那组，
     * 服务端角色来自登记前备好的那组），差一处就传不一样的实现，构造顺序两边完全一致。
     */
    public record Inputs(
            /** 当刻的角色上下文：靠近、拾取、玩家行为、打开容器与合并散堆都从它拿这一刻的角色。 */
            Supplier<PlayerContext> now,
            /** 走到：靠近换站位与拾取的走路都交给它。 */
            WalkTo walks,
            /** 走路垫块账：走近途中垫下的方块经靠近的读口报给施工，记进它的目标结算。 */
            ReadsPlacedBlocks placedBlocks,
            /** 保护判断：许可检查点用它判这格能不能碰，记过的容器也按它避开受保护的容器。 */
            Protection protection,
            /** 生物处境读取：许可检查点用它判这只生物能不能碰。 */
            ReadsCreatureSituation creatures,
            /** 挑工具规则：靠近时的站位补救、玩家行为与现做工具都照它换手。 */
            LiveDigToolRule digTools,
            /** 走不通的结论：靠近时按它换下一个站位。 */
            UnreachableFromHere unreachable,
            /** 动别人东西的通报器：站位补救、连锁挖与存放往别人容器存东西时往它记。 */
            OthersThingsNotice othersNotice,
            /** 本次连接服务端实际放行的交互距离余量：站位判断按它放宽贴脸距离。 */
            DoubleSupplier serverPadding,
            /** 动作经验：走近的现场记进收集入口，现做工具的耗时记进成本账。 */
            DecisionExperience experience,
            /** 原生交互：玩家行为与打开容器共用同一条提交入口。 */
            Interactions interactions,
            /** 按住潜行：玩家行为的潜行右键手势靠它按住与松开。 */
            HoldsSneak sneaks,
            /** 物品标签读取：玩家行为、配方索引与现做工具读同一份。 */
            ReadsItemTags itemTags,
            /** 熔炉燃料表：配方索引按它认烧炼配方。 */
            FurnaceFuels furnaceFuels,
            /** 联动登记表：界面布局、挖掘加速、网络存储与随身背包都从它出。 */
            CompatRegistry compat,
            /** 方块扫描：玩家行为按它问远处格子的方块。 */
            BlockScanService blockScans,
            /** 服务端查询：玩家行为经它向服务端问只读的事实。 */
            ServerReads serverReads,
            /** 背包视图：玩家行为与腾背包读同一份。 */
            BackpackView backpack,
            /** 换手搬运：玩家行为、穿卸装备的编排与丢弃落点共用同一套界面搬运。 */
            ClientMovesToMainhand toMainhand,
            /** 游戏拒绝读取接口：玩家行为按它读动作栏与聊天栏的拒绝语。 */
            ClientGameRefusals refusals,
            /** 寻路障碍服务：联动的代步方式坐上去时向它登记"这一段不挡自己"。 */
            NavigationObstacles obstacles,
            /** 角色此刻站在哪一格：丢弃落点与记过的容器（按角色位置挑近的容器）从这里读。 */
            ReadsCharacterPosition position,
            /** 挖一格的入口：现做工具包在外面，里面的实挖交给它。 */
            Supplier<BlockBreaking> diggings,
            /** 要留的东西：现做工具与腾背包都在留够件数之外才动身上的东西。 */
            ItemsToKeep kept,
            /** 移动输入：丢东西后的走开动作按它实际挪一步。 */
            InputDriver inputDriver,
            /** 世界记忆：存放现场部件存完记进世界记忆，腾背包按记过的容器挑存放处。 */
            WorldMemory memory,
            /** 方块看得见结论表：记过的容器只认亲眼看清的格子。 */
            BlockVisibilityTable blockSight,
            /** 设施分类：腾背包按它认哪格是容器。 */
            FacilityKinds facilities,
            /** 掉落物的事实确认：捡掉落物按服务器的拾取包认东西进没进包。 */
            DropConfirmations dropConfirmations) {

        public Inputs {
            Objects.requireNonNull(now, "now");
            Objects.requireNonNull(walks, "walks");
            Objects.requireNonNull(protection, "protection");
            Objects.requireNonNull(creatures, "creatures");
            Objects.requireNonNull(digTools, "digTools");
            Objects.requireNonNull(unreachable, "unreachable");
            Objects.requireNonNull(othersNotice, "othersNotice");
            Objects.requireNonNull(serverPadding, "serverPadding");
            Objects.requireNonNull(experience, "experience");
            Objects.requireNonNull(interactions, "interactions");
            Objects.requireNonNull(sneaks, "sneaks");
            Objects.requireNonNull(itemTags, "itemTags");
            Objects.requireNonNull(furnaceFuels, "furnaceFuels");
            Objects.requireNonNull(compat, "compat");
            Objects.requireNonNull(blockScans, "blockScans");
            Objects.requireNonNull(serverReads, "serverReads");
            Objects.requireNonNull(backpack, "backpack");
            Objects.requireNonNull(toMainhand, "toMainhand");
            Objects.requireNonNull(refusals, "refusals");
            Objects.requireNonNull(obstacles, "obstacles");
            Objects.requireNonNull(position, "position");
            Objects.requireNonNull(diggings, "diggings");
            Objects.requireNonNull(kept, "kept");
            Objects.requireNonNull(inputDriver, "inputDriver");
            Objects.requireNonNull(memory, "memory");
            Objects.requireNonNull(blockSight, "blockSight");
            Objects.requireNonNull(facilities, "facilities");
            Objects.requireNonNull(dropConfirmations, "dropConfirmations");
        }
    }

    /**
     * 把共用的现场部件一次建好，构造顺序与依赖取舍两种执行端完全一致：
     * 许可检查点与靠近先建（玩家行为要用），玩家行为建好后联动的加速与存储才认得到它，
     * 挖一格经现做工具包住实挖，腾背包最后把存放与容器几条路都接上。
     */
    public static SharedParts create(Inputs in) {
        // 许可检查点：保护判断是这个世界的那一份（生存需求要挖开的也用它），来源、采集、站位补救都用这一份。
        PermissionCheck permission = new PermissionCheck(in.protection(), in.creatures());
        // 靠近与走向站位：站位判断问当刻的世界，走路交给走到；贴脸余量与站位经验收集由两边各传自己的来源。
        LiveApproaches bringsClose = new LiveApproaches(in.now(), new LiveApproachWorld(in.now()), in.walks(),
                permission, in.digTools(), in.unreachable(), in.othersNotice(), in.serverPadding(),
                in.experience().collector(), in.placedBlocks());
        // 拿到物品引擎的内需入口先建好：用东西缺了要用的东西去拿一件、来源备料缺原料缺工具，都回到同一个引擎，
        // 引擎在登记拿到物品时建好再接上。
        DeferredInnerNeeds innerNeeds = new DeferredInnerNeeds();
        // 拾取掉落物提前建好，同时交给自带采掘收集与联动机器（如充能器正面弹物拾取）复用同一套拾取引擎。
        ClientDropPickup drops = new ClientDropPickup(in.now(), in.walks(), in.dropConfirmations());
        // 穿卸装备的编排实现：护甲先换到主手再对自己使用、副手原生交换、主手选中，
        // 装备能力与联动的玩家行为共用这一份。
        ClientGearChanges gearChanges = new ClientGearChanges(in.now(), in.toMainhand());
        // 联动能用的玩家行为：联动来源、机器类型、网络读取器进世界时都带着这一份建，
        // 走过去、点开、换手、缺东西去拿与自带能力是同一套。
        PlayerServices playerServices = new PlayerServices(in.now(), bringsClose, in.interactions(), in.toMainhand(),
                gearChanges, in.sneaks(), innerNeeds, in.protection(), in.itemTags(), in.compat().menuLayouts(),
                in.blockScans(), in.serverReads(), in.backpack(), in.digTools(), in.refusals(), in.obstacles(),
                drops);
        // 联动的连锁挖进世界时建一次：采掘整脉、清障一片、开路一行都经这一份按住连锁键挖，没装就是空表、逐格挖。
        ChainMiningLedger chainMining = new ChainMiningLedger();
        List<BreakAccelerator> breakAccelerators = in.compat().breakAccelerators(playerServices);
        // 成批备料、临时做工具与合成询价共用当前世界的配方索引，重载后也按同一张表查。
        RegistryRecipeReads recipeReads = new RegistryRecipeReads(in.now(), in.itemTags(), in.furnaceFuels());
        // 挖一格与捡掉落物共用一套：采集、拿东西时挖矿收庄稼、存东西挖开盖子，都是"走过去、挖掉、捡起这一下掉出来的"。
        // 现做工具包在外面：挖楼梯、清障、采掘带着这一趟的规模挖时，身上没有对路的工具、划算又有料就先做一把。
        DigsBlocks digging = new ToolFirstDigging(new LiveBlockDigging(in.diggings(), breakAccelerators,
                in.othersNotice(), chainMining), in.digTools(), innerNeeds, in.kept(), in.itemTags(),
                recipeReads::toolHeadCount, in.experience().costs());
        ClientCollectsBlocks collects = new ClientCollectsBlocks(bringsClose, digging, drops);
        // 丢弃落点避让与走开读取接口：丢弃能力用这一份，谁丢的都登记进同一本账，
        // 走路时一并绕开，不把刚丢出去的又吸回来。
        DropAvoidance dropAvoidance = new DropAvoidance();
        ClientStepsAside stepsAside = new ClientStepsAside(in.inputDriver(), dropAvoidance);
        DropsItems.Parts dropping = new DropsItems.Parts(FirstPersonScene::of, in.position(),
                Optional.of(in.toMainhand()), Optional.of(stepsAside), dropAvoidance);
        // 存放的现场部件：存东西能力与腾地方共用，走过去点开用共用的打开容器动作，存完记进世界记忆。
        StoresInContainer.Parts storing = new StoresInContainer.Parts(
                (at, permissions) -> new ClientMenuOpening(at, permissions, in.compat().menuLayouts(),
                        bringsClose, in.interactions(), in.now()),
                in.memory(), in.othersNotice());
        // 身上带着连着网络的无线终端（AE2）时先存进网络：联动模组登记的第一个网络存储；
        // 随身背包的接口留给随身背包的联动模组。
        List<NetworkStorage> networks = in.compat().networkStorages(playerServices);
        List<CarriedBackpack> carriedBackpacks = in.compat().carriedBackpacks(playerServices);
        StandingContainers standingContainers = new StandingContainers(in.memory(),
                StandingContainers.ReadsCells.seenBy(in.now(), in.blockSight()::visible),
                in.facilities()::isContainer);
        // 腾地方：合并散堆、存进容器、存网络三条路都接上了，存进容器用的是存东西能力同一份现场部件；
        // 腾背包不替玩家往地上扔东西，丢弃只有丢弃能力（drop）走。装备与拿东西在背包要满时先按它腾。
        // 要留的东西（预留的、正要用的）留够件数不挪；随身背包合并全部已登记的随身容器，按顺序尝试存放。
        InventorySpace space = new InventorySpace(in.kept(), in.backpack(),
                Optional.of(new ClientStackMerger(in.now())), CombinedCarriedBackpacks.of(carriedBackpacks),
                Optional.of(new RememberedContainers(standingContainers, in.position(), in.protection())),
                Optional.of(storing), () -> networks.stream().findFirst());
        return new SharedParts(permission, bringsClose, innerNeeds, drops, playerServices, gearChanges,
                chainMining, breakAccelerators, recipeReads, digging, collects, dropping, storing, networks,
                carriedBackpacks, space);
    }
}
