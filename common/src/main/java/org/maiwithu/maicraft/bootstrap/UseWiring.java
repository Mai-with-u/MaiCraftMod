// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import java.util.Optional;

import org.maiwithu.maicraft.ability.drop.DropModule;
import org.maiwithu.maicraft.ability.eat.EatModule;
import org.maiwithu.maicraft.ability.equip.EquipModule;
import org.maiwithu.maicraft.ability.suicide.SuicideModule;
import org.maiwithu.maicraft.ability.use.UseModule;
import org.maiwithu.maicraft.behavior.interaction.FirstPersonScene;
import org.maiwithu.maicraft.behavior.interaction.LiveHoldsSneak;
import org.maiwithu.maicraft.behavior.inventory.drops.TossArc;
import org.maiwithu.maicraft.behavior.inventory.drops.TossesOnto;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientGearChanges;
import org.maiwithu.maicraft.game.picture.ClientCameraBooth;
import org.maiwithu.maicraft.kernel.ability.AbilityRegistry;

/**
 * 用东西、进食、装备、丢弃、寻死这一段的登记：都是对角色自己与身上东西做一下的能力，
 * 从这份清单建出来登记。
 */
final class UseWiring {

    private UseWiring() {}

    /** 按清单顺序登记：用东西、进食、装备、丢弃、寻死。 */
    static void register(AbilityRegistry registry, AbilityCatalog.Deps deps, AbilityCatalog.Shared shared) {
        // 用东西：读世界、组装交互、靠近、备手、去拿缺的东西、观察编号、附近搜索、动作栏提示语、
        // 走到没加载的坐标、捡掉出的东西、看点开的界面与网络终端都接上了。
        registry.register(useModule(deps, shared));

        // 进食：把食物换到主手走背包界面的原生搬运；手上不是食物时能换手了。
        registry.register(eatModule(deps, shared));

        // 装备：穿卸走背包界面的原生操作；卸下时背包满了先按腾地方腾一格，腾不动才如实说装不下。
        registry.register(equipModule(deps, shared));

        // 丢弃：换手接上了；丢完朝旁边走两步，别让丢出的东西落回自己头上。
        // 丢东西的现场部件与腾地方共用一份：落点登记写进同一本避让账，走开的每一步绕开它。
        // 给了坐标就朝那一格扔（传送带、工作盆上）：接住东西的高度按那一格方块顶面算，空着的格按落到底。
        registry.register(dropModule(deps, shared));

        // 寻死：脱甲收图腾、挑死法走过去、重生后按原件穿回，见 registerSuicide。
        registerSuicide(registry, deps, shared);
    }

    /** 用东西能力的一份：游戏拒绝读取接口看动作栏与服务端确认流，与睡觉能力共用一份；线缆终端面板对准与终端存货查看接联动网络存储。 */
    private static UseModule useModule(AbilityCatalog.Deps deps, AbilityCatalog.Shared shared) {
        // 要空手却腾不出格子时，用和拿东西同一份背包空间先腾一格。
        // 认不出布局的界面关窗前抓截图：走拍照能力同一个取帧通道与落盘目录；离线清单没有取帧口，快照只出清单。
        return UseModule.live(deps.character().context(), deps.hands().interactions(), shared.bringClose(),
                shared.toMainhand(), shared.innerNeeds(), deps.world()::scene, deps.world().blockScans(),
                shared.refusals(), deps.travel().walks(), deps.dropConfirmations(), deps.world().memory(),
                deps.guards()::protection, deps.guards().creatures(), shared.space(), deps.world().facilities(),
                new LiveHoldsSneak(deps.hands().inputs(), deps.character().context()), deps.compat().menuLayouts(),
                deps.hands().digging(), deps.guards().othersNotice(), deps.guards().rareLootNotice(),
                () -> shared.networks().stream().findFirst(),
                deps.compat().subWorldBlockAccesses(shared.playerServices()),
                new ClientCameraBooth(deps.world().cameraPictures()),
                deps.stores().configDirectory().resolveSibling("screenshots").resolve("maicraft"),
                deps.compat().machineTypes(shared.playerServices()));
    }

    /** 进食能力的一份：换手接在背包界面的原生搬运上，吃之前先把食物换到主手。 */
    private static EatModule eatModule(AbilityCatalog.Deps deps, AbilityCatalog.Shared shared) {
        return new EatModule(deps.character().backpack(), deps.character().offhand(),
                deps.character().hunger(), deps.character().foods(), deps.character().equipment(),
                deps.character().effects(), deps.items().itemTags(), deps.hands().useKeyProjection(),
                Optional.of(shared.toMainhand()), deps.kept());
    }

    /** 装备能力的一份：穿卸与换手走背包界面，卸下时背包满了用和拿东西同一份背包空间先腾一格。 */
    private static EquipModule equipModule(AbilityCatalog.Deps deps, AbilityCatalog.Shared shared) {
        return new EquipModule(deps.character().backpack(), deps.character().offhand(),
                deps.character().equipment(), deps.character().gearFit(), Optional.of(shared.space()),
                Optional.of(new ClientGearChanges(deps.character().context(), shared.toMainhand())),
                deps.items().itemTags());
    }

    /**
     * 丢弃能力的一份：丢东西的现场部件与腾地方共用；给了坐标就朝那一格扔，接住东西的高度按那一格方块顶面算，
     * 扔之前走近、换到主手与别的能力是同一套。
     */
    private static DropModule dropModule(AbilityCatalog.Deps deps, AbilityCatalog.Shared shared) {
        return new DropModule(deps.character().backpack(), deps.character().offhand(),
                deps.items().itemTags(), shared.dropping(),
                (itemId, count, cell, permissions) -> new TossesOnto(itemId, count, cell,
                        TossArc.catchHeightOf(deps.character().context().get(), cell), permissions, shared.bringClose(),
                        shared.toMainhand(), FirstPersonScene::of));
    }

    /**
     * 寻死：脱甲收图腾、挑死法走过去、重生后按原件穿回。穿卸与换手和装备共用一套，
     * 保护判断与许可检查点是这个世界的那一份。
     */
    private static void registerSuicide(AbilityRegistry registry, AbilityCatalog.Deps deps, AbilityCatalog.Shared shared) {
        registry.register(SuicideModule.live(deps.character().context(), deps.travel().walks(),
                deps.hands().interactions(), shared.toMainhand(),
                new ClientGearChanges(deps.character().context(), shared.toMainhand()), deps.character().effects(),
                deps.guards().protection(), shared.permission(), deps.channels().chat(), deps.world().keepInventory()));
    }
}
