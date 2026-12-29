// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;
import org.maiwithu.maicraft.behavior.navigation.NavigationObstacles;

import org.maiwithu.maicraft.ability.design.api.BuildingArchives;
import org.maiwithu.maicraft.ability.design.api.DesignStore;
import org.maiwithu.maicraft.ability.machine.MachineAbilities;
import org.maiwithu.maicraft.ability.machine.api.ArchivedMachines;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.maiwithu.maicraft.behavior.combat.SparPartner;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.inventory.hands.LiveDigToolRule;
import org.maiwithu.maicraft.behavior.permission.FarmlandIrrigation;
import org.maiwithu.maicraft.behavior.permission.FunctionalBlocks;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.client.player.LocalPlayer;

import org.maiwithu.maicraft.behavior.approach.UnreachableFromHere;
import org.maiwithu.maicraft.behavior.navigation.PainfulBlocks;
import org.maiwithu.maicraft.behavior.navigation.WalkTo;
import org.maiwithu.maicraft.behavior.construction.ShowsPreview;
import org.maiwithu.maicraft.behavior.lighting.FollowLighting;
import org.maiwithu.maicraft.behavior.lighting.LightingWorld;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.interaction.UseKeyProjection;
import org.maiwithu.maicraft.behavior.navigation.baritone.ClearanceWhitelist;
import org.maiwithu.maicraft.behavior.navigation.engine.ServerWalkDriver;
import org.maiwithu.maicraft.behavior.permission.ClientCreatureSituations;
import org.maiwithu.maicraft.behavior.permission.ClientVillagers;
import org.maiwithu.maicraft.behavior.navigation.baritone.NavigationProtection;
import org.maiwithu.maicraft.behavior.inventory.containers.RareLootNotice;
import org.maiwithu.maicraft.behavior.permission.LowValueTerrainBlocks;
import org.maiwithu.maicraft.behavior.permission.OthersThingsNotice;
import org.maiwithu.maicraft.behavior.permission.OwnershipMap;
import org.maiwithu.maicraft.behavior.permission.PermissionCheck;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.permission.TrustedPlayers;
import org.maiwithu.maicraft.behavior.permission.RegionsSnapshot;
import org.maiwithu.maicraft.behavior.acquire.mining.Campground;
import org.maiwithu.maicraft.behavior.perception.ClientCampPitSight;
import org.maiwithu.maicraft.behavior.perception.ClientCaveOpeningSight;
import org.maiwithu.maicraft.behavior.perception.ClientRareSightingWatch;
import org.maiwithu.maicraft.behavior.worldmemory.MemoryKind;
import org.maiwithu.maicraft.behavior.perception.ClientEntitySight;
import org.maiwithu.maicraft.behavior.perception.SceneSelf;
import org.maiwithu.maicraft.behavior.perception.ClientEnvironmentSight;
import org.maiwithu.maicraft.behavior.perception.ClientNearbyBlocksSight;
import org.maiwithu.maicraft.behavior.perception.ClientSelfSight;
import org.maiwithu.maicraft.behavior.perception.ClientSubtitleEar;
import org.maiwithu.maicraft.behavior.perception.FacilityKinds;
import org.maiwithu.maicraft.behavior.perception.OverheadGrid;
import org.maiwithu.maicraft.behavior.perception.Scene;
import org.maiwithu.maicraft.behavior.perception.SceneRefresher;
import org.maiwithu.maicraft.behavior.perception.TableVisibility;
import org.maiwithu.maicraft.behavior.perception.bodylanguage.NonverbalExchange;
import org.maiwithu.maicraft.behavior.combat.CombatSenses;
import org.maiwithu.maicraft.behavior.interaction.NativeBlockBreaking;
import org.maiwithu.maicraft.behavior.survival.LiveSuicideWayOut;
import org.maiwithu.maicraft.behavior.survival.SuicideWayOut;
import org.maiwithu.maicraft.behavior.survival.beds.SleptBeds;
import org.maiwithu.maicraft.behavior.travel.modes.PortalMode;
import org.maiwithu.maicraft.behavior.travel.planning.ClientTravelWorldView;
import org.maiwithu.maicraft.behavior.travel.settle.TravelProgress;
import org.maiwithu.maicraft.behavior.travel.settle.TravelProgressListener;
import org.maiwithu.maicraft.behavior.acquire.mining.ChainMiningLedger;
import org.maiwithu.maicraft.behavior.acquire.trade.ClientTradeMenuReads;
import org.maiwithu.maicraft.behavior.acquire.engine.ItemsInUse;
import org.maiwithu.maicraft.game.world.BlockVisibilityTable;
import org.maiwithu.maicraft.game.world.DropConfirmations;
import org.maiwithu.maicraft.game.world.EntityVisibilityTable;
import org.maiwithu.maicraft.behavior.acquire.LiveCarryReads;
import org.maiwithu.maicraft.behavior.acquire.cook.RegistryToolRequirements;
import org.maiwithu.maicraft.behavior.menu.client.ClientOpenScreenReads;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.game.ChatChannel;
import org.maiwithu.maicraft.game.SubtitleFeed;
import org.maiwithu.maicraft.game.interaction.InteractionSender;
import org.maiwithu.maicraft.game.menu.MenuActions;
import org.maiwithu.maicraft.game.player.InputDriver;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerControlBoundary;
import org.maiwithu.maicraft.game.serverlink.ServerLinkSession;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.game.world.GeneratedTerrain;
import org.maiwithu.maicraft.game.world.KeepInventoryRule;
import org.maiwithu.maicraft.game.world.ReadsLightLevels;
import org.maiwithu.maicraft.game.world.RespawnPoint;
import org.maiwithu.maicraft.kernel.ability.AbilityRegistry;
import org.maiwithu.maicraft.kernel.event.ChatEventLog;
import org.maiwithu.maicraft.kernel.event.TaskEventSink;
import org.maiwithu.maicraft.kernel.goal.DocumentGoalRunStore;
import org.maiwithu.maicraft.kernel.goal.GoalRunDocument;
import org.maiwithu.maicraft.kernel.goal.GoalRunStore;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.behavior.inventory.ReservedItems;
import org.maiwithu.maicraft.behavior.inventory.StoredReservations;
import org.maiwithu.maicraft.behavior.inventory.spi.CarriedBackpack;
import org.maiwithu.maicraft.behavior.inventory.spi.NetworkStorage;
import org.maiwithu.maicraft.game.world.OnlinePlayers;
import org.maiwithu.maicraft.game.world.SaveIdentity;
import org.maiwithu.maicraft.kernel.storage.LegacyWorldKeys;
import org.maiwithu.maicraft.kernel.storage.StateIdentity;
import org.maiwithu.maicraft.game.world.FurnaceFuels;
import org.maiwithu.maicraft.compat.CompatRegistry;
import org.maiwithu.maicraft.behavior.perception.looking.IdleLooking;
import org.maiwithu.maicraft.game.world.RegistryBlockTags;
import org.maiwithu.maicraft.mcp.view.MenuView;
import org.maiwithu.maicraft.mcp.view.SelfBrief;
import org.maiwithu.maicraft.mcp.view.SelfView;
import org.maiwithu.maicraft.ability.timer.Timers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 进世界时创建、退世界时丢弃的这一份现场：世界记忆、感知场景，并把能力按清单登记进客户端共用的注册表。
 *
 * <p>世界身份由握手认出（存档自己的世界编号，服务器没报时按存档目录或服务器地址算），记忆按身份分开存；连到另一个世界时这份现场整体丢弃，
 * 不把上一个世界的东西带过来。每刻由启动侧先刷新保护侧快照、再调感知入口把周围看一遍、最后冲刷连拆通报
 * （见 {@link #observe}），各路读取接口读当刻的观察事实，交给场景整理。
 */
public final class WorldScope {

    /** 寻路障碍服务：进世界装来源、退世界卸下，两条寻路管线与联动的乘坐排除共用这一份。 */
    private final NavigationObstacles obstacles;
    private static final Logger LOG = LoggerFactory.getLogger(WorldScope.class);
    /** 游戏时间不到这么多刻（一分钟）的世界算刚建好：不搬旧版本按目录、地址存的记忆。 */
    private static final long NEW_WORLD_TICKS = 20 * 60;

    private final BlockScanService blockScans;
    private final SubtitleFeed subtitles;
    private final WorldMemory memory;
    private final PainfulBlocks pains;
    /** 这个世界的保护判断：能力挑方块、生存需求里要挖开的都问它，归属查询的在途请求只留一份。 */
    private final Protection protection;
    /** 动了别人放的容器与方块时发事件告诉宿主：连拆同一个人的方块在这里攒段收口。 */
    private final OthersThingsNotice othersNotice;
    /** 自家人：存储能不能用、被打要不要停工都按这一份。 */
    private final TrustedPlayers trusted;
    /** 方块归属按区块问服务端记下；角色走到哪先把周围问好。 */
    private final OwnershipMap ownership;
    /** 记住的区域每刻抄一份：寻路在后台线程上也要读。 */
    private final RegionsSnapshot regions;
    /** 圈出角色自己的家：最近睡过的床、她按图盖过的房子；客户端刻里隔几秒抄一次。 */
    private final OwnHomeSnapshot ownHome;
    /** 结构保护区快照：已登记在役建筑档案与在役世界机器档案，供寻路与取材无锁读取。 */
    private final StructureProtectionSnapshot structureProtection;
    /** 角色此刻所在的维度：寻路在后台线程上问保护时按它定位置。 */
    private volatile String dimension;
    /** 这个世界的权威状态文档库与实例设计图纸文档库：全程复用常驻长连接，离世界时统一释放。 */
    private final DocumentStore documents;
    private final DecisionExperience experience;
    /** 当前世界的尝试收集入口：生存与战斗旁路记录在世界建好后再取，不缓存旧世界。 */
    AttemptCollector experienceCollector() {
        return experience.collector();
    }
    private final DocumentStore designDocuments;
    /** 这个世界的目标运行存盘：退出游戏、换世界之后，没做完的目标从这里读回来；生产运行走后台合并异步落盘。 */
    private final DocumentGoalRunStore goalRuns;
    private final GoalHandover goalHandover;
    /** 设施分类：容器与工作设施按这个世界同步过来的方块标签认。 */
    private final FacilityKinds kinds;
    private final Scene scene;
    /** 每刻看一眼周围的感知入口：看的顺序、到期失效与稀有撞见都在它里面，构造时接上各路读取接口。 */
    private SceneRefresher sceneRefresh;
    /**
     * 设施观察的读取接口：只建一个。每刻新建会每刻重新遍历整张方块注册表找床（大型整合包里几万种方块），
     * 还会每刻重复登记同一批方块，扫描索引的引用计数只增不减。告示牌也由它读，牌子上的字按画面上显示的读：
     * 客户端开着文字过滤时读过滤后的那一份。当刻的现场由感知入口每刻在读设施前换上。
     */
    private final ClientNearbyBlocksSight facilitySight;
    /**
     * 看得见结论表（实体一张、方块一张）：感知每刻驱动，扫描与逐刻核对读表，这个世界一份。
     * 拍照取景这类当刻必须准的核对走表上的立即求值入口，当刻现算不读表。
     */
    private final EntityVisibilityTable entityVisibility = new EntityVisibilityTable();
    private final BlockVisibilityTable blockVisibility = new BlockVisibilityTable();
    /** 洞口观察的读取接口：扫一圈要两秒上下，跨刻接着扫，只建一个。 */
    private final ClientCaveOpeningSight openingSight = new ClientCaveOpeningSight();
    /** 营地地面坑的读取接口：每两秒扫一轮营地内的地面竖坑与爆炸弹坑，填坑能力也复用同一份。 */
    private ClientCampPitSight campPitSight;
    /** 看见罕见目标的读取接口：每刻看有没有 Boss 进入前方视野，每半秒看有没有天然稀有矿脉进入视野，去重后发事件。 */
    private final ClientRareSightingWatch rareSightings;
    private final TravelProgressListener travelProgress = new LatestTravelProgress();
    /** 闲时看：闲着时像人一样看看；看什么从这个世界的场景来，开箱看到的记进这个世界的记忆。 */
    private final IdleLooking idleLooking;
    /**
     * 这个世界的建筑档案库：observe(picture) 按档案名转过去看那一栋时读它的范围。
     * 和施工记账读写同一个文档库、同一个世界键，档案库本身不缓存，两边读到的一样。
     */
    private final BuildingArchives buildingArchives;
    /** 看界面要读的东西：开着的界面按这个世界认得出的界面（原版加联动模组的证明）读，交易界面再读报价。 */
    private final MenuView.Reads menus;
    /** 角色是谁、在哪个世界：进世界时读一次。 */
    private final SelfView.Identity selfIdentity;
    /** 认出的是哪个世界：这一趟进世界里不再变，宿主读事件、看自己时都带着它。 */
    private final SaveIdentity world;
    /** observe(self) 读的死亡不掉落与重生点：本机服务端上要交给服务端线程读，读到的记在这一份里，换世界跟着换。 */
    private final KeepInventoryRule keepInventory;
    private final RespawnPoint respawnPoint = new RespawnPoint();
    /** 走投无路时提的那句寻死出路：能力从角色读取接口拿，寻路与吃饭经启动一侧转到当前世界这一份。 */
    private final SuicideWayOut suicideWayOut;
    private final CompatRegistry compat;
    /** 当前世界的随身背包、挖掘加速与连锁统计账本，供自身观察直接读取。 */
    private final ModFeatures.WorldAbilities worldAbilities;
    /** 多人服权威世界状态双向增量同步器；单人世界或连接旧服务端时自动静默降级为纯本地存储。 */
    private final WorldStateClientSync worldStateSync;
    private final ExperienceSync experienceSync;
    /** 同步合入远端权威档案后用于立刻击穿快照节流的单调时钟偏移。 */
    private long snapshotClockBoostMillis;

    /** 保留最近一刻出行进展的收件口：宿主查任务面板时读它，不攒历史。 */
    private static final class LatestTravelProgress implements TravelProgressListener {
        private TravelProgress latest;

        @Override public void onTravelProgress(TravelProgress progress) {
            this.latest = progress;
        }
    }

    // 全仓唯一的保护判断：归属记录、记住的区域与地标、自家人之外再接两路现场读数，都读当刻的角色上下文。
    // 村庄按看得见村民认：收回睡过的床时村里的那张让开。读不到当刻的现场（还没进世界、人接管中）就按没看见算。
    // 自家人：所有者在实例配置里列的信任玩家；名单写名字的，按在线玩家对上编号。名单只管生物（驯服、自卫），不管存储。
    private static TrustedPlayers trustedPlayers(InstanceConfig instanceConfig, Minecraft minecraft) {
        return new TrustedPlayers(instanceConfig.trustedPlayers(), name -> OnlinePlayers.idByName(minecraft, name));
    }

    // 进世界时即抄一份记住区域的线程安全快照。
    private static RegionsSnapshot freshRegions(WorldMemory memory) {
        RegionsSnapshot snapshot = new RegionsSnapshot(memory);
        snapshot.refresh();
        return snapshot;
    }

    // 构造结构保护区快照：合并建筑档案库与在役世界机器档案库，进世界即先抄一次。
    private StructureProtectionSnapshot assembleStructureProtection(DocumentStore documents, String worldKey) {
        ArchivedMachines archivedMachines = MachineAbilities.archivedMachines(documents, worldKey);
        return new StructureProtectionSnapshot(buildingArchives, archivedMachines, System.currentTimeMillis());
    }

    // 角色自己的家按床与她盖过的房子圈（快照）；结构保护区覆盖已登记建筑、在役世界机器与耕地非无限灌溉水源。
    private Protection assembleProtection(WorldMemory memory, PlayerControlBoundary playerControl, String selfPlayerId) {
        return new Protection(ownership, regions, memory, selfPlayerId,
                new ClientVillagers(() -> playerControl.activeContext().map(context -> context.level()).orElse(null)),
                ownHome,
                id -> OnlinePlayers.nameOrSomeoneOffline(playerControl.activeContext().orElse(null), id),
                structureProtection,
                FarmlandIrrigation.live(() -> playerControl.activeContext().map(context -> context.level()).orElse(null)));
    }

    /**
     * 现场只在认出世界之后才建，记忆按世界身份分开存。客户端本体、控制权边界、服务端会话与认出的世界
     * 是现场从哪来的四样根本；看世界与量光、出手、走到、对外报事按组传入
     * （{@link ObservationSources}、{@link InteractionEntries}、{@link WalkSources}、{@link EventFeeds}），
     * 只会用一次的接口单独传。
     *
     * @param save 握手认出的世界
     */
    public WorldScope(Minecraft minecraft, SaveIdentity save, PlayerControlBoundary playerControl, ServerLinkSession session,
            AbilityRegistry abilities,
            ObservationSources observation, InteractionEntries interactionEntries, WalkSources walks, EventFeeds eventFeeds,
            CombatSenses senses, NonverbalExchange nonverbal, SparPartner sparPartner,
            InstanceConfig instanceConfig, Path configDirectory, CompatRegistry compat, SurvivalWiring survivalWiring,
            FollowLighting followLighting, ShowsPreview preview, ItemsInUse itemsInUse, ReservedItems reserved,
            DropConfirmations dropConfirmations, FurnaceFuels furnaceFuels, NavigationObstacles obstacles) {
        this.obstacles = Objects.requireNonNull(obstacles, "obstacles");
        // 现场原料按组拆开用，只用一次的当场从组里取。
        BlockScanService blockScans = observation.blockScans();
        Interactions interactions = interactionEntries.interactions();
        InteractionSender interactionSender = interactionEntries.interactionSender();
        MenuActions menuActions = interactionEntries.menuActions();
        LiveDigToolRule digTools = interactionEntries.digTools();
        TaskEventSink events = eventFeeds.events();
        // 游戏接口层认出是哪个存档或服务器，内核的世界身份只拿编号与目录：世界记忆按世界编号存，删档同名重建不串档。
        this.world = Objects.requireNonNull(save, "save");
        this.compat = Objects.requireNonNull(compat, "compat");
        StateIdentity identity = new StateIdentity(save.key(), save.directory(),
                save.directory().resolve(DocumentStore.FILE_NAME), "state");
        this.blockScans = Objects.requireNonNull(blockScans, "blockScans");
        this.subtitles = Objects.requireNonNull(observation.subtitles(), "subtitles");
        // 世界记忆与目标运行存在同一个文档库里，按世界身份分开；状态库与设计库均开启常驻长连接复用。
        this.documents = DocumentStore.persistent(identity.databaseFile());
        this.designDocuments = DocumentStore.persistent(DesignStore.fileIn(configDirectory));
        // 旧版本按存档目录或服务器地址存的记忆：第一次用世界编号进这个世界时决定搬不搬，先于读记忆、读目标。
        // 同一个决定也答出这个世界的数据在旧版本里存在哪个编号名下，宿主按它搬自己的旧数据。
        String worldKey = adoptLegacyMemory(documents, save, minecraft.level.getGameTime());
        // 角色是谁、在哪个世界：账号名、UUID 与世界在这一趟进世界里不会变，observe(self) 每次照抄。
        this.selfIdentity = new SelfView.Identity(minecraft.player.getGameProfile().getName(),
                minecraft.player.getUUID(), save, worldKey);
        this.experience = openExperience(minecraft);
        this.memory = WorldMemory.withAsyncPeriodicFlush(documents, identity.key()); // 客户端周期写盘交由后台合并去重守护线程，避免阻塞渲染主线程。
        // 吃过亏的方块：碰着就掉血的那几种记在所有世界共用的一份里，进世界读出来交给寻路绕开。
        this.pains = new PainfulBlocks(documents);
        // 同机切换账号时也只打开登录角色的目标。
        var goals = new GoalRunDocument(documents, identity.key(), minecraft.player.getUUID());
        this.goalRuns = DocumentGoalRunStore.withAsyncFlush(goals, abilities);
        // 预留跟着世界存：进这个世界读出上次写下的，之后每改一次写回同一个文档库。
        reserved.attach(new StoredReservations(documents, identity.key()));
        this.kinds = new FacilityKinds(new RegistryBlockTags());
        this.scene = new Scene(memory, kinds);
        // 设施读取接口跨刻复用一个；当刻的现场供给接在感知入口上（它在读设施前先换上这一刻的角色）。
        // 这行先建读取接口、感知入口后建：供给的取数在每刻读设施时才发生，那时入口已经建好。
        this.facilitySight = new ClientNearbyBlocksSight(blockScans, () -> sceneRefresh.observingContext(), kinds,
                minecraft::isTextFilteringEnabled, blockVisibility);
        // 保护判断：归属记录按区块问服务端，区域读每刻抄一份的快照，地标问世界记忆。
        this.ownership = new OwnershipMap(session, minecraft.player.getUUID().toString());
        this.regions = freshRegions(memory);
        this.trusted = trustedPlayers(instanceConfig, minecraft);
        this.buildingArchives = new BuildingArchives(documents, identity.key());
        this.ownHome = new OwnHomeSnapshot(memory, buildingArchives, System.currentTimeMillis());
        this.structureProtection = assembleStructureProtection(documents, identity.key());
        this.protection = assembleProtection(memory, playerControl, minecraft.player.getUUID().toString());
        this.othersNotice = new OthersThingsNotice(protection, kinds::isNaturalLootContainer, LowValueTerrainBlocks::isLowValueTerrainLive, events);
        RareLootNotice rareLootNotice = new RareLootNotice(protection, kinds::isNaturalLootContainer, memory, events);
        this.rareSightings = new ClientRareSightingWatch(blockScans, scene.seen(), ownership, memory, events);
        this.dimension = minecraft.level.dimension().location().toString();
        installNavigationProtection();
        obstacles.install(compat.obstacleSources()); // 原版硬碰撞实体源自动排前、联动随后；静态挡路绕开走，正在动的先等它过去
        // 当刻角色的供给者：感知、背包、聊天、看界面都从它拿这一刻的角色，不留到下一刻。
        Supplier<PlayerContext> now = () -> playerControl.activeContext().orElse(null);
        ClientCreatureSituations creatures = assemblePerceptionReads(now);
        // 死亡不掉落：单人读本机，连服务器读服务端握手时报的（改了再推）；寻死、寻死出路和 observe(self) 读同一份。
        this.keepInventory = new KeepInventoryRule(() -> session.capabilities().keepInventory());
        GeneratedTerrain generatedTerrain = generatedTerrain(session);
        this.suicideWayOut = new LiveSuicideWayOut(now, keepInventory);
        // 闲时看：读后看与闲看都从这个世界的场景来；开箱走原生交互与认得出的界面，配方页每次问登记表此刻有谁能翻。
        this.idleLooking = IdleLooking.live(now, scene, memory, kinds, protection, compat.menuLayouts(), interactions,
                compat::recipePages, instanceConfig.idleLooking());
        // 原生挖掘走生存需求共用的那套挖掘基础代码，每次要挖一格开一份；动了别人放的方块一并入账。
        Supplier<NativeBlockBreaking> diggings = diggingsOnSurvivalBases(interactionSender, menuActions, digTools, othersNotice);
        // 能力按清单登记进客户端全程共用的注册表，并拿回当前世界的随身背包、挖掘加速与连锁统计账本。
        this.worldAbilities = registerWorldAbilities(minecraft, playerControl, session, abilities, observation,
                interactionEntries, walks, eventFeeds, senses, nonverbal, sparPartner, instanceConfig, configDirectory,
                compat, survivalWiring, followLighting, preview, itemsInUse, reserved, dropConfirmations, furnaceFuels,
                obstacles, now, creatures, generatedTerrain, rareLootNotice, diggings, identity.key());
        this.menus = menuReads(now);
        // 多人服握手确认后自动拉取权威世界状态并在本地写入时推回；与设计能力共用同一份设计库长连接。
        boolean multiplayer = minecraft.getSingleplayerServer() == null;
        this.goalHandover = new GoalHandover(multiplayer, session.router(), goals, goalRuns);
        this.worldStateSync = new WorldStateClientSync(multiplayer, session.router(),
                documents, designDocuments, identity.key(), () -> refreshModelsAfterSync(reserved));
        this.experienceSync = new ExperienceSync(multiplayer, session.router(), identity.key(), experience);
    }

    // 观察终端与取货使用同一份世界内网络存储。
    private MenuView.Reads menuReads(Supplier<PlayerContext> now) {
        return new MenuView.Reads(new ClientOpenScreenReads(now, compat.menuLayouts()),
                new ClientTradeMenuReads(now), worldAbilities.networks());
    }

    private ModFeatures.WorldAbilities registerWorldAbilities(
            Minecraft minecraft, PlayerControlBoundary playerControl, ServerLinkSession session,
            AbilityRegistry abilities, ObservationSources observation, InteractionEntries interactionEntries,
            WalkSources walks, EventFeeds eventFeeds, CombatSenses senses, NonverbalExchange nonverbal,
            SparPartner sparPartner, InstanceConfig instanceConfig, Path configDirectory, CompatRegistry compat,
            SurvivalWiring survivalWiring, FollowLighting followLighting, ShowsPreview preview, ItemsInUse itemsInUse,
            ReservedItems reserved, DropConfirmations dropConfirmations, FurnaceFuels furnaceFuels,
            NavigationObstacles obstacles, Supplier<PlayerContext> now, ClientCreatureSituations creatures,
            GeneratedTerrain generatedTerrain, RareLootNotice rareLootNotice, Supplier<NativeBlockBreaking> diggings,
            String worldKey) {
        return AbilityCatalog.registerInWorld(new AbilityCatalog.Deps(
                characterReads(now, suicideWayOut),
                new ItemReads(LiveCarryReads.itemTags(), LiveCarryReads.itemRegistry(), new RegistryToolRequirements(), furnaceFuels),
                new WorldReads(scene, memory, blockScans, kinds, observation.lightLevels(), observation.lightingWorld(),
                        keepInventory, nonverbal, generatedTerrain, campPitSight, observation.cameraPictures(),
                        entityVisibility, blockVisibility, respawnPoint),
                senses,
                new Hands(interactionEntries.interactions(), interactionEntries.useKeyProjection(), diggings::get,
                        new InputDriver(playerControl), interactionEntries.digTools()),
                new Travel(walks.walksOnFoot(), walks.placedBlocks(), new ClientTravelWorldView(now),
                        travelProgress, walks.unreachable()),
                new Guards(protection, creatures, trusted, othersNotice, rareLootNotice),
                channels(minecraft, now, eventFeeds.events(), eventFeeds.timers(), session, eventFeeds.chatEvents()),
                new Stores(documents, designDocuments, worldKey, configDirectory, experience),
                compat, survivalWiring, followLighting, preview, itemsInUse, reserved, dropConfirmations,
                instanceConfig, sparPartner, obstacles), abilities);
    }

    // 按当前登录角色读本地经验，世界状态同步不会拿别人的开箱读数覆盖它。
    private DecisionExperience openExperience(Minecraft minecraft) {
        var local = new DecisionExperience(documents, world.key(),
                () -> minecraft.level == null ? -1 : minecraft.level.getGameTime());
        local.enter(minecraft.player.getUUID());
        return local;
    }

    // 远端权威同步合入本地文档库后立刻刷新全部内存缓存与保护快照，使最新地标、档案与吃亏方块当刻生效。
    private void refreshModelsAfterSync(ReservedItems reserved) {
        memory.reload();
        reserved.reload();
        pains.reload();
        regions.refresh();
        snapshotClockBoostMillis += OwnHomeSnapshot.REFRESH_MILLIS;
        long boostedNow = System.currentTimeMillis() + snapshotClockBoostMillis;
        ownHome.refresh(boostedNow);
        structureProtection.refresh(boostedNow);
    }

    private ClientCampPitSight assembleCampPitSight(ClientCreatureSituations creatures) {
        Campground campground = Campground.of(new PermissionCheck(protection, creatures), memory);
        return new ClientCampPitSight(campground, pos -> ownHome.insideArchivedBuilding(pos)
                || memory.recordsNear(pos, 2.5).stream().anyMatch(rec -> rec.kind() == MemoryKind.MACHINE));
    }

    /** 这个世界的实体看得见结论表：感知每刻驱动；启动侧经它把表递给没进世界就建好的逐刻核对。 */
    EntityVisibilityTable entityVisibility() {
        return entityVisibility;
    }

    /** 这个世界的方块看得见结论表：感知每刻驱动；启动侧经它把表递给没进世界就建好的扫描。 */
    BlockVisibilityTable blockVisibility() {
        return blockVisibility;
    }

    // 感知侧的跨刻读取接口在这里接齐：营地坑读取接口与填坑能力共用一份，感知入口把各路读取接口接成每刻一遍的扫描。
    // 俯视网格读当刻的角色上下文，以角色所在方块为中心画一张。
    private ClientCreatureSituations assemblePerceptionReads(Supplier<PlayerContext> now) {
        ClientCreatureSituations creatures = new ClientCreatureSituations(now, trusted);
        this.campPitSight = assembleCampPitSight(creatures);
        this.sceneRefresh = new SceneRefresher(scene, kinds,
                new ClientSelfSight(now),
                new ClientEnvironmentSight(now),
                new ClientEntitySight(now, trusted, entityVisibility),
                facilitySight,
                new ClientSubtitleEar(() -> subtitles),
                tickCurrent -> OverheadGrid.render(tickCurrent.level(),
                        tickCurrent.localPlayer().blockPosition(), OverheadGrid.DEFAULT_RADIUS),
                openingSight, campPitSight, rareSightings,
                new TableVisibility(entityVisibility, blockVisibility), compat.modSights());
        return creatures;
    }

    // 当刻角色全身读取接口按同一份角色供给者组装：背包、副手、饱食、口粮、装备、状态效果、合身度、坐标与寻死出路。
    private static CharacterReads characterReads(Supplier<PlayerContext> now, SuicideWayOut suicideWayOut) {
        return new CharacterReads(now, PlayerViews.backpack(now), LiveCarryReads.offhand(now),
                PlayerViews.hunger(now), PlayerViews.foods(now), PlayerViews.equipment(now),
                PlayerViews.effects(now), PlayerViews.gearFit(now),
                LiveCarryReads.characterPosition(now), suicideWayOut);
    }

    // 原生挖掘的基础代码：每次要挖一格开一份，动了别人放的方块经连拆通报入账。
    private static Supplier<NativeBlockBreaking> diggingsOnSurvivalBases(InteractionSender interactionSender,
            MenuActions menuActions, LiveDigToolRule digTools, OthersThingsNotice othersNotice) {
        return () -> new NativeBlockBreaking(interactionSender, menuActions, digTools, othersNotice);
    }

    // 对外通道：公屏聊天、世界刻号（没进世界按 0 兜底）、事件流、计时器、服务端会话与聊天事件流。
    private static Channels channels(Minecraft minecraft, Supplier<PlayerContext> now, TaskEventSink events,
            Timers timers, ServerLinkSession session, ChatEventLog chatEvents) {
        return new Channels(new ChatChannel(now),
                () -> minecraft.level == null ? 0 : minecraft.level.getGameTime(),
                events, timers, session, chatEvents);
    }

    /**
     * 旧版本的记忆按存档目录或服务器地址算的编号存着：玩过一阵的世界（旧版本里玩过的存档、连过的服务器）第一次在新版本里进，
     * 整体搬到世界编号名下接着用；刚建好的世界（游戏时间还不到一分钟）不搬，那份只可能是同名文件夹里删掉的旧存档留下的。
     * 搬不动时记日志、从空记忆开始，下次进来再试，不让它挡住进世界。
     *
     * @return 这个世界的数据在旧版本里存在哪个编号名下（observe(self) 的 world_key）：接手旧数据的是旧编号，
     *         刚建好的世界是世界编号；决定记不下来时按这一次现场的判断答
     */
    private static String adoptLegacyMemory(DocumentStore documents, SaveIdentity save, long gameTime) {
        boolean newWorld = gameTime < NEW_WORLD_TICKS;
        try {
            LegacyWorldKeys.Decision decision = LegacyWorldKeys.adopt(documents, save.legacyKey(), save.key(), newWorld);
            if (decision.moved() > 0) LOG.info("旧版本存下的 {} 条世界记忆搬到了这个世界的世界编号名下", decision.moved());
            return decision.worldKey();
        } catch (IOException failure) {
            LOG.warn("旧版本存下的世界记忆搬不过来，这次从空记忆开始，下次进来再试", failure);
            return newWorld || save.legacyKey() == null ? save.key() : save.legacyKey();
        }
    }

    // 世界生成铺的地形方块：现场等握手认出世界才建，这时欢迎包已经到了；按它建一份，换上寻路清障，采掘与挖楼梯也读这一份。
    private static GeneratedTerrain generatedTerrain(ServerLinkSession session) {
        GeneratedTerrain generated = GeneratedTerrain.reported(session.capabilities().generatedTerrain());
        ClearanceWhitelist.useGeneratedTerrain(generated);
        return generated;
    }

    /**
     * 寻路挖路、垫路也过这一份保护判断：只避开记住的区域与额外保护的地标，归属（谁放的）不拦。
     * 算路跑在后台线程上，碰不了当刻的角色上下文，保护判断本身不读现场，后台线程照样能问。
     * 被封死在小坑里、按任务许可挖不出去时：功能方块、记住的区域与记住的地点旁不挖，其余普通方块都能挖开出去。
     */
    private void installNavigationProtection() {
        NavigationProtection.installWorldRule(new NavigationProtection.CellRule() {
            @Override public boolean protects(int x, int y, int z, BlockState state) {
                WorldPosition at = new WorldPosition(x, y, z, dimension);
                // 寻路清障与垫路同时避开圈地保护与结构保护区，绝不为了抄近路挖穿建筑墙体或机器。
                return protection.blockProtectedAsSeen(at, Set.of())
                        || protection.structureBlockAt(at).protects();
            }

            @Override public boolean escapeBreakable(int x, int y, int z, BlockState state) {
                return protection.breakableWhenTrapped(new WorldPosition(x, y, z, dimension),
                        FunctionalBlocks.functional(state));
            }

            // 卡坑没出去时说挡着的方块是谁放的：和保护判断读同一份归属记录。
            @Override public Optional<String> placedByOther(int x, int y, int z) {
                return protection.placedByOther(new WorldPosition(x, y, z, dimension));
            }

            // 被困时先看是不是在自己家里：家里只水平拆一格墙出去再补回，不按坑里那样挖。
            @Override public boolean atOwnHome(int x, int y, int z) {
                return protection.homeOf(new WorldPosition(x, y, z, dimension)).isPresent();
            }

            @Override public boolean breakableAtHome(int x, int y, int z, BlockState state) {
                return protection.breakableAtHome(new WorldPosition(x, y, z, dimension), FunctionalBlocks.functional(state));
            }
        });
    }

    /**
     * 每刻的世界扫描：先把保护判断要的现场刷新一遍，再调感知入口把周围看一遍，最后冲刷连拆通报。
     * 没有角色（还没进世界、人接管中）这一刻什么都不做。
     *
     * @param goalUnderway 主目标在推进（含 sequence 一步接一步地做、等回答）：到期但东西还在的观察编号照留
     */
    public void observe(PlayerContext current, long gameTick, boolean goalUnderway) {
        LocalPlayer player = current.localPlayer();
        if (player == null) {
            return;
        }
        // 玩家自己打开的终端也会分包同步。没开界面就清掉上一页的进度。
        for (NetworkStorage network : worldAbilities.networks()) {
            network.watchTerminal(player.containerMenu == player.inventoryMenu ? null : player.containerMenu);
        }
        // 保护判断要的现场先刷新：维度、记住的区域、自己的家、结构保护区快照、角色周围的方块归属。
        // 这些快照是启动侧自己建的，刷新归建它的一方；维度是 volatile，寻路在后台线程上问保护时按它定位置。
        dimension = current.level().dimension().location().toString();
        long wallNow = System.currentTimeMillis();
        worldStateSync.tick(wallNow);
        // 角色的读数只从本人连接同步，不能随共享地标和档案给其他账号。
        experienceSync.tick(wallNow);
        regions.refresh();
        long nowMillis = wallNow + snapshotClockBoostMillis;
        ownHome.refresh(nowMillis);
        structureProtection.refresh(nowMillis);
        ownership.tick(dimension, player.blockPosition());
        // 每刻看一眼周围：看的顺序、先自身后其余、到期失效与稀有撞见都是感知入口的实现细节。
        sceneRefresh.refresh(current, gameTick, goalUnderway);
        // 步行、停留时也能认路，离开区块后再出发仍知道曾经见过的门。
        if (gameTick % 10 == 0) {
            for (var sight : compat.portalFaces()) PortalMode.observe(player, sight, memory);
        }
        // 动了别人放的东西的连拆账到点收段发事件。
        othersNotice.flushDue(gameTick);
    }

    /** 离开这个世界：先落盘并停掉世界记忆与目标运行写盘线程、尽力推送权威同步，再卸下保护并释放文档库长连接。 */
    public void leave() {
        // 离场时一刻只能发一个写入，先交回目标，经验仍能在下次登录合并。
        goalHandover.flushBeforeLeave();
        experienceSync.flushBeforeLeave();
        experience.close();
        memory.close();
        goalRuns.close();
        worldStateSync.flushBeforeLeave();
        othersNotice.flushNow();
        NavigationProtection.installWorldRule(NavigationProtection.CellRule.NONE);
        obstacles.uninstall();
        ownership.forgetAll();
        documents.close();
        designDocuments.close();
    }

    /** 动了别人放的东西的通报器：每刻看连拆收段，目标收尾或暂停前也先冲刷它。 */
    public OthersThingsNotice othersNotice() {
        return othersNotice;
    }

    /** 吃过亏须绕开的方块记账。 */
    public PainfulBlocks pains() {
        return pains;
    }

    /** 当前世界吃过亏须绕开的实时注册表方块集合，供自研纯世界寻路采集快照时读取。 */
    Set<Block> painfulBlockSet() {
        return ServerWalkDriver.resolvePainfulBlocks(pains);
    }

    public WorldMemory memory() {
        return memory;
    }

    /** 自家人名单（按在线玩家对上编号）。 */
    public TrustedPlayers trustedPlayers() {
        return trusted;
    }

    /** 这个世界的保护判断。 */
    public Protection protection() {
        return protection;
    }

    /** 握手后先核对当前角色的进度，运行期间继续交回新进度。 */
    boolean goalsReady() {
        return goalHandover.tick(System.currentTimeMillis());
    }

    /** 这个世界的目标运行存盘：进世界时交给目标运行表，读回上次没做完的目标。 */
    public GoalRunStore goalRuns() {
        return goalRuns;
    }

    /** 感知场景：观察视图与速写都从这里整理。 */
    /**
     * 结束事件附的一行自身摘要：这个世界场景里的自身观察（每刻刷新）、所在维度与开着的界面；
     * 刚进世界还没看清自己时为空，事件照发不附。
     */
    public Optional<String> selfBrief() {
        SceneSelf self = scene.self();
        return self == null ? Optional.empty() : Optional.of(SelfBrief.line(self, dimension, menus.screens().current()));
    }

    /** observe(self) 带的角色是谁：账号名、UUID 与所在的世界。 */
    public SelfView.Identity identity() {
        return selfIdentity;
    }

    /**
     * observe(self) 带的死一次会怎样：死亡不掉落开没开、会在哪重生。别人的服务器读不到重生点时，
     * 按世界记忆里最近睡过的床推断。只在客户端线程调用。
     */
    public SelfView.AfterDeath afterDeath() {
        return SelfView.afterDeath(keepInventory.read(), respawnPoint.read(), SleptBeds.latest(memory),
                respawnPoint.worldSpawn());
    }

    /** 走投无路时提的那句寻死出路。 */
    public SuicideWayOut suicideWayOut() {
        return suicideWayOut;
    }

    /** 每刻读一眼死亡不掉落：读要交给服务端线程，一直读着，看自己、提寻死出路时当场就有现成的值。只在客户端线程调用。 */
    public void readKeepInventory() {
        keepInventory.read();
    }

    /** 认出的是哪个世界：events 每一页都带它。 */
    public SaveIdentity world() {
        return world;
    }

    /** observe(menu) 读的界面：开着的界面与交易报价。 */
    public MenuView.Reads menus() {
        return menus;
    }

    /** 闲时看：启动每刻在控制循环之前推进它，读信息的路径读完告诉它读了什么。 */
    public IdleLooking idleLooking() {
        return idleLooking;
    }

    public BuildingArchives buildingArchives() {
        return buildingArchives;
    }

    public Scene scene() {
        return scene;
    }

    /** 出行进展的收件口；保留最近一刻，给宿主查询用。 */
    public TravelProgressListener travelProgress() {
        return travelProgress;
    }

    /** 此刻角色身上各栏位（含饰品栏、胸甲、副手与主背包）背着或揣着的随身背包摘要。 */
    public List<CarriedBackpack.CarriedPack> carriedBackpacks() {
        List<CarriedBackpack.CarriedPack> packs = new ArrayList<>();
        for (CarriedBackpack backpack : worldAbilities.carriedBackpacks()) {
            packs.addAll(backpack.carried());
        }
        return List.copyOf(packs);
    }

    /** 最近五分钟内角色点开终端记下的各物流网络存货快照（已加载区块中被拆掉的固定终端已在读取时剔除）。 */
    public List<NetworkStorage.RememberedNetwork> rememberedNetworks() {
        List<NetworkStorage.RememberedNetwork> remembered = new ArrayList<>();
        for (NetworkStorage network : worldAbilities.networks()) {
            remembered.addAll(network.rememberedNetworks());
        }
        return List.copyOf(remembered);
    }

    /** 当前世界真正就绪可用的模组能力代号（按字母排）。 */
    public List<String> modFeatures() {
        return ModFeatures.activeInWorld(compat, worldAbilities.breakAccelerators(), kinds.hasLootrContainers());
    }

    /** 本世界最近一次挖掘动作的连锁统计；还没挖过方块时返回 null。 */
    public ChainMiningLedger.Summary lastChainMining() {
        return worldAbilities.chainMining().lastSummary().orElse(null);
    }

    /** 最近一次场景刷新的分段耗时摘要，供慢刻诊断日志按需输出。 */
    public String lastSceneRefreshBreakdown() {
        return sceneRefresh == null ? "" : sceneRefresh.lastRefreshBreakdown();
    }
}
