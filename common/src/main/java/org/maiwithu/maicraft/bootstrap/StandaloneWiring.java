// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;

import org.maiwithu.maicraft.ability.chat.ChatAbility;
import org.maiwithu.maicraft.ability.chat.FindsListener;
import org.maiwithu.maicraft.ability.chat.LiveListeners;
import org.maiwithu.maicraft.ability.chat.ReadsChatEcho;
import org.maiwithu.maicraft.ability.chat.spi.TalkTo;
import org.maiwithu.maicraft.ability.explore.ExploreAbility;
import org.maiwithu.maicraft.ability.fish.FishModule;
import org.maiwithu.maicraft.ability.fight.FightModule;
import org.maiwithu.maicraft.ability.fight.LiveFightMoves;
import org.maiwithu.maicraft.ability.fight.LiveSeenTargets;
import org.maiwithu.maicraft.ability.fight.LiveSparView;
import org.maiwithu.maicraft.ability.find.FindModule;
import org.maiwithu.maicraft.ability.follow.FollowModule;
import org.maiwithu.maicraft.ability.follow.LiveFollowMoves;
import org.maiwithu.maicraft.ability.follow.LiveFollowView;
import org.maiwithu.maicraft.ability.bodylanguage.LiveNonverbalMoves;
import org.maiwithu.maicraft.ability.bodylanguage.NonverbalModule;
import org.maiwithu.maicraft.ability.gomoku.GomokuPlayModule;
import org.maiwithu.maicraft.ability.gomoku.LiveBoards;
import org.maiwithu.maicraft.ability.gomoku.spi.GomokuBoards;
import org.maiwithu.maicraft.ability.maid.LiveMaids;
import org.maiwithu.maicraft.ability.maid.MaidConfigureModule;
import org.maiwithu.maicraft.ability.maid.spi.MaidSettings;
import org.maiwithu.maicraft.ability.quest.QuestModule;
import org.maiwithu.maicraft.ability.remember.RememberAbility;
import org.maiwithu.maicraft.ability.reserve.ReserveAbility;
import org.maiwithu.maicraft.ability.sequence.SequenceModule;
import org.maiwithu.maicraft.ability.timer.TimerAbility;
import org.maiwithu.maicraft.ability.travel.TravelAbility;
import org.maiwithu.maicraft.behavior.combat.LiveBattleMoves;
import org.maiwithu.maicraft.behavior.combat.ModRangedWeapons;
import org.maiwithu.maicraft.behavior.explore.cave.RememberedCaveEntrances;
import org.maiwithu.maicraft.behavior.explore.endereye.ClientEnderEyes;
import org.maiwithu.maicraft.game.interaction.AttackKeyPress;
import org.maiwithu.maicraft.behavior.perception.ClientEntitySight;
import org.maiwithu.maicraft.behavior.perception.SeenCreatures;
import org.maiwithu.maicraft.behavior.perception.looking.LookAround;
import org.maiwithu.maicraft.behavior.approach.ApproachTarget;
import org.maiwithu.maicraft.behavior.acquire.mining.Campground;
import org.maiwithu.maicraft.behavior.acquire.mining.ClientCollectsBlocks;
import org.maiwithu.maicraft.behavior.acquire.mining.ClientStairsDown;
import org.maiwithu.maicraft.behavior.acquire.mining.ClientStairsUp;
import org.maiwithu.maicraft.behavior.acquire.mining.LiveStairsSite;
import org.maiwithu.maicraft.behavior.inventory.drops.ItemsTossedNotice;
import org.maiwithu.maicraft.behavior.interaction.LiveHoldsSneak;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.behavior.construction.ConstructionServices;
import org.maiwithu.maicraft.behavior.permission.PermissionCheck;
import org.maiwithu.maicraft.behavior.travel.modes.ClientDimensionWorld;
import org.maiwithu.maicraft.behavior.travel.modes.DimensionTravelServices;
import org.maiwithu.maicraft.behavior.travel.modes.LiveBlockUses;
import org.maiwithu.maicraft.behavior.travel.modes.LiveEntityUses;
import org.maiwithu.maicraft.behavior.travel.modes.PortalFinder;
import org.maiwithu.maicraft.behavior.travel.planning.DestinationResolver;
import org.maiwithu.maicraft.behavior.travel.planning.SceneSeenTargets;
import org.maiwithu.maicraft.game.ChatChannel;
import org.maiwithu.maicraft.game.interaction.ClientChatDraftScreen;
import org.maiwithu.maicraft.behavior.inventory.drops.ClientDropPickup;
import org.maiwithu.maicraft.game.player.ClientFishingHookFacts;
import org.maiwithu.maicraft.game.world.ClientCommandTree;
import org.maiwithu.maicraft.game.world.ClientLocalizedNames;
import org.maiwithu.maicraft.kernel.ability.AbilityRegistry;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.task.Action;

/**
 * 不和别的能力共用现场部件的那些能力的登记：战斗、跟随、肢体动作、计时、钓鱼、出行、寻找、探索、
 * 聊天、改女仆设置、下五子棋、预留、记地点、按顺序做事、任务书、拍照、载具，从这份清单建出来登记。
 */
final class StandaloneWiring {

    private StandaloneWiring() {}

    /** 按清单顺序登记：战斗、跟随、肢体动作、计时、钓鱼、出行、寻找、探索、点名与杂项、拍照、载具。 */
    static void register(AbilityRegistry registry, AbilityCatalog.Deps deps, AbilityCatalog.Shared shared,
            Function<Permissions, ConstructionServices> construction) {
        PermissionCheck permission = shared.permission();
        PlayerServices services = shared.playerServices();
        // 战斗：感观与生存需求共用一份，观察编号与动手都接在真实客户端上，见 fightModule。
        registry.register(fightModule(deps, permission));

        // 跨维度出行的现场部件一次拼好：找门、进门、建门与末地门房间，出行与跟着过门共用。
        DimensionTravelServices portals = dimensionPortals(deps, shared, construction);

        // 跟随：常驻任务，目标从场景的观察编号找；坐车先认原版的船与骆驼、再问联动登记的（列车座位），过门走出行的跨维度段，
        // 帮打用和自卫同一套战斗动手，跟不过去、跟丢了经事件出口告诉宿主。
        registry.register(new FollowModule(deps.travel().walks(), new LiveFollowView(deps.world().scene().seen()),
                new LiveFollowMoves(deps.travel().walks(), deps.hands().interactions(),
                        deps.compat().rideAlongs(services), portals,
                        deps.senses(),
                        new LiveBattleMoves(deps.travel().walks(), deps.hands().useKeyProjection(),
                                new ModRangedWeapons(deps.compat()::rangedWeapons, deps.character().foods()),
                                deps.kept()),
                        new LiveHoldsSneak(deps.hands().inputs(), deps.character().context())),
                deps.channels().events()));

        // 肢体动作：看着人蹲起、点头、挥手、拍一下、扔东西给他、捡他扔来的；换手、走过去、捡东西用共用的那几份，
        // 不点名时对着最近冲角色做过肢体动作的人，做完告诉回头看回过他了；确认扔出后经事件出口发 items_tossed 事实事件。
        // 扔出结果末尾的物品名对照行走当前游戏语言的名称读取接口（同 observe 词表那一份成法）。
        registry.register(NonverbalModule.live(new LiveNonverbalMoves(deps.world().scene().seen(), deps.world().nonverbal(),
                shared.toMainhand(), deps.travel().walks(), shared.drops(), new AttackKeyPress()),
                new ItemsTossedNotice(deps.channels().events(), ClientLocalizedNames.builtIn())));

        // 计时：不占身体的"过 N 秒叫我"，往启动侧每刻看钟的那份计时表里挂；想过一会儿回来看都走它，角色这期间照常干活。
        registry.register(new TimerAbility(deps.channels().timers()));
        // 钓鱼：钓位几何与咬钩收竿都接上了；缺竿回到拿到物品的内需入口，捡钓获用顺手捡起同一套，钓获进正要用的东西防顺手消耗。
        registry.register(new FishModule(deps.character().context(), shared.innerNeeds(), shared.toMainhand(),
                deps.travel().walks(), shared.drops(), shared.space(),
                new ClientFishingHookFacts(deps.character().context()), deps.itemsInUse()::noteGained,
                deps.stores().experience().collector()));

        // 出行：目的地解析用当刻的世界、记住的地点与场景里的观察编号；走到由当前选中的寻路实现执行，
        // 路上垫的方块从走到实现方读回。跨维度的现场部件一次拼好：找门、进门、建门与末地门房间共用。
        // 联动登记的出行方式（电梯、喷气背包、火车）进世界时建好交给出行：远处或走不通时比它们的报价。
        // 回露天往上挖楼梯和往下挖楼梯读同一份现场、挖一格用同一套原生挖掘；钻洞进过的洞口从世界记忆里读，
        // 离得近先寻路走回去。
        registry.register(new TravelAbility(deps.travel().walks(),
                new DestinationResolver(deps.travel().travelWorld(), deps.world().memory(),
                        new SceneSeenTargets(deps.world()::scene)),
                deps.travel().placedBlocks(), deps.travel().travelProgress(), portals,
                deps.travel().travelWorld(), VehicleWiring.travelModes(deps, services, portals),
                new ClientStairsUp(new LiveStairsSite(deps.travel().walks(), deps.world().generatedTerrain()),
                        shared.digging(), permission),
                stairsDown(deps, shared), new RememberedCaveEntrances(deps.world().memory()),
                deps.guards().creatures(), deps.stores().experience().costs()));

        registerFind(registry, deps, shared);

        // 探索：观察推进与走行段在探索走行里，发现落进世界记忆并经事件出口告诉宿主；
        // 钻洞挑洞口挑的是场景此刻报的那几处，与 observe 看到的一致。
        registry.register(ExploreAbility.live(deps.character().context(), deps.world().blockScans(),
                deps.travel().walks(), deps.world().memory(), deps.channels().events(),
                () -> deps.world().scene().caveOpenings(), lookOnce(deps),
                deps.world().entitySight(), deps.world().blockSight(), deps.reserved()::shortBy, deps.stores().experience().costs()));

        registerNamedTargets(registry, deps, services);

        // 预留：只改预留表，当场完成；物品 ID 按物品注册表核对，写岔的一次报全。
        registry.register(new ReserveAbility(deps.reserved(), deps.items().itemRegistry()));

        // 记地点：只改世界记忆，当场完成；位置从角色、场景里的观察编号与已记的地点解析。
        registry.register(new RememberAbility(deps.world().memory(), deps.character().position(),
                new SceneSeenTargets(deps.world()::scene)));

        // 按顺序做事：逐步推进在目标推进里，这里只登记"接受步骤"的能力。
        registry.register(new SequenceModule());

        // 任务书：提交、勾选、领奖经登记表交来的任务书操作做；FTB 任务没装时能力不登记。
        registry.register(new QuestModule(deps.compat().questBooks(services)));
        // 拍照：仅客户端有渲染画面，支持构图退步、打开容器界面、快切还原 F5 与物理载具视角并落盘干净 JPEG。
        registry.register(PhotographWiring.photographModule(deps, shared));
        VehicleWiring.registerVehicles(registry, deps, services);
    }

    /** 战斗：感观与生存需求共用一份，观察编号与动手都接在真实客户端上；切磋的对手读同步数据。 */
    private static FightModule fightModule(AbilityCatalog.Deps deps, PermissionCheck permission) {
        return new FightModule(deps.senses(),
                new LiveSeenTargets(deps.world().scene().seen(), deps.world().entitySight()),
                new LiveFightMoves(deps.travel().walks(), deps.dropConfirmations(), deps.hands().useKeyProjection(),
                        new ModRangedWeapons(deps.compat()::rangedWeapons, deps.character().foods()),
                        // 拾荒和采集、打猎共用一套捡掉落物。
                        new ClientDropPickup(deps.character().context(), deps.travel().walks(),
                                deps.dropConfirmations()),
                        deps.kept()),
                permission, deps.character().suicideWayOut(),
                // 切磋：点名的玩家按名字或观察编号认，他的血与手上拿什么读同步数据；"正在和谁切磋"与挨打那边共用一份。
                new LiveSparView(deps.world().scene().seen()), deps.sparPartner(),
                deps.stores().experience().collector());
    }

    /**
     * 跨维度出行的现场部件一次拼好：找门、进门、建门与末地门房间，出行与跟着过门共用；
     * 右键实体（坐上载具）与按住潜行（下车）也是出行共用的两样，一并交给它。
     */
    private static DimensionTravelServices dimensionPortals(AbilityCatalog.Deps deps, AbilityCatalog.Shared shared,
            Function<Permissions, ConstructionServices> construction) {
        return new DimensionTravelServices(
                new ClientDimensionWorld(deps.character().context(),
                        new PortalFinder(deps.character().context(), deps.world().blockScans()),
                        deps.world().blockScans(), deps.compat().netherPortals()),
                deps.character().context(),
                deps.travel().walks(), shared.innerNeeds(), shared.toMainhand(),
                new LiveBlockUses(deps.hands().interactions()), construction,
                deps.world().memory(), deps.travel().placedBlocks(), deps.travel().travelProgress(),
                new LiveEntityUses(deps.hands().interactions()),
                new LiveHoldsSneak(deps.hands().inputs(), deps.character().context()));
    }

    /** 往下挖楼梯的现场部件：出行往上/往下挖台阶时走下一级，挖一格与捡这一级掉的东西共用采掘那一套。 */
    private static ClientStairsDown stairsDown(AbilityCatalog.Deps deps, AbilityCatalog.Shared shared) {
        // 往下走的垫脚是进度必需，"上一个目标刚拿到的"保护不该把它挡成没法垫：只过主人写下的预留。
        return new ClientStairsDown(
                new LiveStairsSite(deps.travel().walks(), deps.hands().interactions(), shared.toMainhand(),
                        deps.reserved(), deps.world().generatedTerrain()),
                shared.digging(), shared.drops(), shared.permission(),
                Campground.of(shared.permission(), deps.world().memory()));
    }

    /** 钻洞每走一段停下转头看一圈给观众看；所有者在实例配置里关了闲时看就站着看，不转头。 */
    private static Supplier<Action> lookOnce(AbilityCatalog.Deps deps) {
        return deps.config().idleLooking() ? () -> LookAround.once(RandomGenerator.getDefault()) : () -> null;
    }

    /** 寻找：方块与实体扫已加载区，结构查记过的产地线索；要塞附近没有线索时扔末影之眼指路。
     *  实体的类型、可见与特征读感知的同一份实体观察，命中直接在场景的观察编号表上领编号。 */
    private static void registerFind(AbilityRegistry registry, AbilityCatalog.Deps deps, AbilityCatalog.Shared shared) {
        // 扫描附近时原地环顾给观众看；所有者在实例配置里关了闲时看就站着扫。
        Supplier<Action> lookWhileScanning = deps.config().idleLooking()
                ? () -> LookAround.whileWaiting(RandomGenerator.getDefault())
                : () -> null;
        registry.register(FindModule.live(deps.character().context(), deps.world().blockScans(),
                new ClientEntitySight(deps.character().context(), deps.guards().trusted(), deps.world().entitySight()),
                deps.guards().creatures(),
                deps.world().memory(),
                deps.world().scene(),
                new ClientEnderEyes(deps.character().context(), deps.travel().walks(), shared.toMainhand(),
                        shared.drops()),
                lookWhileScanning, deps.world().blockSight()));
    }

    /**
     * 点名一只生物或一件模组摆设的能力：聊天（对它说话）、改女仆设置、下五子棋。联动的说话办法、改女仆设置的办法、
     * 下五子棋的办法进世界时建一次，点名时逐个问它们；谁都不认时如实说它所属的模组装没装、联动登没登记上。
     */
    private static void registerNamedTargets(AbilityRegistry registry, AbilityCatalog.Deps deps, PlayerServices services) {
        List<TalkTo> talkTos = deps.compat().talkTos(services);
        List<MaidSettings> maidSettings = deps.compat().maidSettings(services);
        SeenCreatures creatures = new SeenCreatures(deps.world()::scene, deps.character().context(),
                deps.compat()::whyNotWorking);
        // 聊天：发送与回显确认都走游戏聊天通道；是否放行游戏命令由所有者的实例配置决定。
        registry.register(chatModule(deps, new LiveListeners(creatures, () -> talkTos)));
        // 改女仆设置：车万女仆装了才上架；联动没登记上时点名她如实说联动没登记。
        registry.register(new MaidConfigureModule(new LiveMaids(creatures, () -> maidSettings)));
        // 下五子棋：车万女仆装了才上架；点名的棋盘按方块所属的模组说联动登没登记上。
        List<GomokuBoards> gomokuBoards = deps.compat().gomokuBoards(services);
        registry.register(new GomokuPlayModule(new LiveBoards(deps.world()::scene, deps.character().context(),
                () -> gomokuBoards, deps.compat()::whyNotWorking)));
    }

    /** 聊天能力的一份：命令的完成依据（提交后聊天栏冒出的反馈行）与聊天回显同出一个聊天栏日志。
     *  包私有是给总装测试的接口：测试从这里取组装好的能力，钉住实例配置接进了逐字打字开关。 */
    static ChatAbility chatModule(AbilityCatalog.Deps deps) {
        return chatModule(deps, FindsListener.NONE);
    }

    private static ChatAbility chatModule(AbilityCatalog.Deps deps, FindsListener listeners) {
        ChatChannel chat = deps.channels().chat();
        ReadsChatEcho echo = new ReadsChatEcho() {
            @Override public boolean appearsInChat(String message) { return chat.appearsInChat(message); }
            // 游戏命令不回显成聊天：发前记下聊天栏的记号，发后读这之后服务器回了什么。
            @Override public long mark() { return chat.mark(); }
            @Override public List<String> shownSince(long mark) { return chat.shownSince(mark); }
        };
        // 逐字打字开的是真实聊天框，框里放的是草稿；提交仍走聊天通道。
        // 管理员命令认不认得出，单人时问内置服务器的命令树；连远程服务器时只按名单认。
        ClientCommandTree commandTree = new ClientCommandTree();
        // 逐字打字开关必须从实例配置接进来：它决定发话任务一开始是逐字打草稿，还是整句直接提交。
        return new ChatAbility(chat::send, echo, new ClientChatDraftScreen(), deps.config().allowGameCommands(),
                deps.config().chatTypewriter(), commandTree::adminOnly, listeners);
    }
}
