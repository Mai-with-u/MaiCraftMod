// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.maiwithu.maicraft.behavior.combat.CombatSenses;
import org.maiwithu.maicraft.behavior.combat.LiveBattleMoves;
import org.maiwithu.maicraft.behavior.combat.ModRangedWeapons;
import org.maiwithu.maicraft.behavior.interaction.BlockBreaking;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.inventory.drops.PicksUpDrops;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientMovesToMainhand;
import org.maiwithu.maicraft.behavior.navigation.WalkTo;
import org.maiwithu.maicraft.behavior.survival.LiveNightAndEdgeMoves;
import org.maiwithu.maicraft.behavior.survival.SuicideWayOut;
import org.maiwithu.maicraft.behavior.survival.SurvivalSituation;
import org.maiwithu.maicraft.behavior.survival.burning.BurningNeed;
import org.maiwithu.maicraft.behavior.survival.burning.LiveBurningMoves;
import org.maiwithu.maicraft.behavior.survival.burning.LiveBurningView;
import org.maiwithu.maicraft.behavior.survival.defense.SelfDefenseNeed;
import org.maiwithu.maicraft.behavior.survival.digout.DigOutNeed;
import org.maiwithu.maicraft.behavior.survival.fall.EdgeProximityNeed;
import org.maiwithu.maicraft.behavior.survival.fall.LiveEdgeView;
import org.maiwithu.maicraft.behavior.survival.hunger.EatsCarriedFood;
import org.maiwithu.maicraft.behavior.survival.hunger.HungerNeed;
import org.maiwithu.maicraft.behavior.survival.hunger.LiveHungerView;
import org.maiwithu.maicraft.behavior.survival.night.LiveNightView;
import org.maiwithu.maicraft.behavior.survival.night.NightfallNeed;
import org.maiwithu.maicraft.behavior.survival.recover.LostItemsNeed;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.game.menu.LeftoverScreens;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.ReadsFoodValues;
import org.maiwithu.maicraft.kernel.event.TaskEventSink;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.interrupt.ControlLoop;
import org.maiwithu.maicraft.kernel.interrupt.SurvivalNeed;

/**
 * 纯服务端安全生存需求清单：按急迫优先级组合零客户端、零 Baritone 依赖的七项生存需求
 * （被埋刨出、着火脱险、遇敌自卫、饥饿进食、天黑自动找床、悬崖退避与死亡跑回捡掉落物），
 * 并在切换任务时经服务端安全关闭残留界面。
 */
final class ServerBotSurvival {

    private ServerBotSurvival() {}

    /** 构建纯服务端安全生存需求的依赖组。 */
    record Parts(
            TaskEventSink taskEvents,
            Interactions interactions,
            Supplier<BlockBreaking> diggings,
            ClientMovesToMainhand toMainhand,
            WalkTo walks,
            CombatSenses combatSenses,
            PicksUpDrops dropPickup,
            WorldMemory memory,
            Predicate<UUID> trusted,
            ReadsFoodValues foods,
            BackpackView backpack,
            ItemsToKeep kept,
            SuicideWayOut suicideWayOut,
            SurvivalWiring survivalWiring,
            Supplier<Permissions.BlockChanges> mainBlockChanges) {

        Parts {
            Objects.requireNonNull(taskEvents, "taskEvents");
            Objects.requireNonNull(interactions, "interactions");
            Objects.requireNonNull(diggings, "diggings");
            Objects.requireNonNull(toMainhand, "toMainhand");
            Objects.requireNonNull(walks, "walks");
            Objects.requireNonNull(combatSenses, "combatSenses");
            Objects.requireNonNull(dropPickup, "dropPickup");
            Objects.requireNonNull(memory, "memory");
            Objects.requireNonNull(trusted, "trusted");
            Objects.requireNonNull(foods, "foods");
            Objects.requireNonNull(backpack, "backpack");
            Objects.requireNonNull(kept, "kept");
            Objects.requireNonNull(suicideWayOut, "suicideWayOut");
            Objects.requireNonNull(survivalWiring, "survivalWiring");
            Objects.requireNonNull(mainBlockChanges, "mainBlockChanges");
        }
    }

    /** 按急迫程度创建纯服务端控制循环；跳过依赖 Baritone 静态状态的坠落与换气通道需求。 */
    static ControlLoop controlLoop(Parts parts) {
        Objects.requireNonNull(parts, "parts");
        // 饿了优先吃随身食物；纯服务端尚未接入自动寻粮引擎时传 Optional::empty，缺粮如实回报而不崩溃。
        EatsCarriedFood foodMoves = new EatsCarriedFood(
                parts.backpack(), parts.foods(), parts.toMainhand(),
                parts.interactions().heldProjection(), parts.kept(),
                Optional::empty, parts.suicideWayOut());
        LiveBattleMoves defenseMoves = new LiveBattleMoves(
                parts.walks(), parts.interactions().heldProjection(),
                ModRangedWeapons.none(), parts.kept());
        List<SurvivalNeed> needs = List.of(
                // 被埋在实心方块里窒息时最先刨开头顶脱困。
                new DigOutNeed(new SurvivalSituation.FromPlayer(), parts.diggings()),
                // 岩浆或着火掉血速度高于普通怪击，排在自卫之前优先脱险垫脚。
                new BurningNeed(new LiveBurningView(),
                        new LiveBurningMoves(parts.interactions(), parts.toMainhand(),
                                parts.kept(), parts.mainBlockChanges()),
                        parts.taskEvents()),
                // 遇敌自卫反击、举盾与撤离，打完顺手捡回掉落物，撤离优先朝记过的"家"跑。
                new SelfDefenseNeed(parts.combatSenses(), defenseMoves, parts.taskEvents(), parts.trusted())
                        .pickingUp(parts.dropPickup())
                        .knowingHome(parts::memory),
                // 饿了在干活间隙吃随身食物，血量见底或饿到不能疾跑时更快介入。
                new HungerNeed(new LiveHungerView(parts.foods(), parts.kept()), foodMoves, parts.taskEvents()),
                // 天黑自动找床去睡，受睡觉能力的 auto_off / auto_on 开关统一控制。
                new NightfallNeed(new LiveNightView(parts.combatSenses()),
                        parts.survivalWiring(), parts.survivalWiring(), parts.survivalWiring(),
                        parts.survivalWiring(), parts.survivalWiring().autoSleep()),
                // 站到高崖边沿时自动退回安全站位。
                new EdgeProximityNeed(new LiveEdgeView(), LiveNightAndEdgeMoves.retreat(parts.walks())),
                // 死亡后五分钟内尝试跑回死亡点捡回掉落物。
                new LostItemsNeed(LiveNightAndEdgeMoves.players(),
                        LiveNightAndEdgeMoves.lostItems(parts.walks(), parts.dropPickup())));
        ControlLoop loop = new ControlLoop(needs, parts.taskEvents());
        // 切换主任务或临时任务前先安全关闭上一件事遗留的容器界面。
        loop.onTaskSwitch(context -> LeftoverScreens.close(context.player()));
        return loop;
    }
}
