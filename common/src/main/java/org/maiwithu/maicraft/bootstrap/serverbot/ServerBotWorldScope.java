// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap.serverbot;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.storage.LevelResource;
import org.jetbrains.annotations.Nullable;
import org.maiwithu.maicraft.ability.design.api.BuildingArchives;
import org.maiwithu.maicraft.ability.machine.MachineAbilities;
import org.maiwithu.maicraft.ability.timer.Timers;
import org.maiwithu.maicraft.behavior.acquire.engine.CarriedItems;
import org.maiwithu.maicraft.behavior.acquire.engine.ItemsInUse;
import org.maiwithu.maicraft.behavior.acquire.LiveCarryReads;
import org.maiwithu.maicraft.behavior.acquire.mining.Campground;
import org.maiwithu.maicraft.behavior.acquire.mining.VanillaBlockDrops;
import org.maiwithu.maicraft.behavior.approach.UnreachableFromHere;
import org.maiwithu.maicraft.behavior.combat.CombatMemory;
import org.maiwithu.maicraft.behavior.combat.LiveCombatSenses;
import org.maiwithu.maicraft.behavior.combat.ModRangedWeapons;
import org.maiwithu.maicraft.behavior.combat.SparPartner;
import org.maiwithu.maicraft.behavior.interaction.BlockBreaking;
import org.maiwithu.maicraft.behavior.interaction.ClientGameRefusals;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.interaction.NativeBlockBreaking;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.inventory.ReservedItems;
import org.maiwithu.maicraft.behavior.inventory.StoredReservations;
import org.maiwithu.maicraft.behavior.inventory.containers.RareLootNotice;
import org.maiwithu.maicraft.behavior.inventory.drops.ClientDropPickup;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientMovesToMainhand;
import org.maiwithu.maicraft.behavior.inventory.hands.LiveDigToolRule;
import org.maiwithu.maicraft.behavior.lighting.FollowLighting;
import org.maiwithu.maicraft.behavior.lighting.LightingWorld;
import org.maiwithu.maicraft.behavior.lighting.LiveLightingWorld;
import org.maiwithu.maicraft.behavior.perception.ClientCampPitSight;
import org.maiwithu.maicraft.behavior.perception.ClientCaveOpeningSight;
import org.maiwithu.maicraft.behavior.perception.ClientEntitySight;
import org.maiwithu.maicraft.behavior.perception.ClientEnvironmentSight;
import org.maiwithu.maicraft.behavior.perception.ClientNearbyBlocksSight;
import org.maiwithu.maicraft.behavior.perception.ClientRareSightingWatch;
import org.maiwithu.maicraft.behavior.perception.ClientSelfSight;
import org.maiwithu.maicraft.behavior.perception.FacilityKinds;
import org.maiwithu.maicraft.behavior.perception.OverheadGrid;
import org.maiwithu.maicraft.behavior.perception.Scene;
import org.maiwithu.maicraft.behavior.perception.SceneRefresher;
import org.maiwithu.maicraft.behavior.perception.TableVisibility;
import org.maiwithu.maicraft.behavior.perception.SceneSelf;
import org.maiwithu.maicraft.behavior.perception.looking.IdleLooking;
import org.maiwithu.maicraft.behavior.permission.ClientCreatureSituations;
import org.maiwithu.maicraft.behavior.permission.ClientVillagers;
import org.maiwithu.maicraft.behavior.permission.FarmlandIrrigation;
import org.maiwithu.maicraft.behavior.permission.LowValueTerrainBlocks;
import org.maiwithu.maicraft.behavior.permission.OthersThingsNotice;
import org.maiwithu.maicraft.behavior.permission.PermissionCheck;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.permission.ReadsBlockOwnership;
import org.maiwithu.maicraft.behavior.permission.RegionsSnapshot;
import org.maiwithu.maicraft.behavior.permission.TrustedPlayers;
import org.maiwithu.maicraft.behavior.survival.LiveSuicideWayOut;
import org.maiwithu.maicraft.behavior.survival.beds.SleptBeds;
import org.maiwithu.maicraft.behavior.travel.settle.TravelProgressListener;
import org.maiwithu.maicraft.behavior.worldmemory.MemoryKind;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.bootstrap.GameTickWork;
import org.maiwithu.maicraft.bootstrap.DecisionExperience;
import org.maiwithu.maicraft.bootstrap.InstanceConfig;
import org.maiwithu.maicraft.bootstrap.ModFeatures;
import org.maiwithu.maicraft.bootstrap.NotesGoalGains;
import org.maiwithu.maicraft.bootstrap.OwnHomeSnapshot;
import org.maiwithu.maicraft.bootstrap.PlayerViews;
import org.maiwithu.maicraft.bootstrap.ReadySequenceSteps;
import org.maiwithu.maicraft.bootstrap.SettlesReservations;
import org.maiwithu.maicraft.bootstrap.StructureProtectionSnapshot;
import org.maiwithu.maicraft.bootstrap.SurvivalWiring;
import org.maiwithu.maicraft.compat.CompatModule;
import org.maiwithu.maicraft.compat.CompatRegistry;
import org.maiwithu.maicraft.compat.SupportedMod;
import org.maiwithu.maicraft.game.interaction.ServerBotInteractionSender;
import org.maiwithu.maicraft.game.loader.LoaderEnvironment;
import org.maiwithu.maicraft.game.menu.ServerBotMenuActions;
import org.maiwithu.maicraft.game.player.InputDriver;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.ReadsFoodValues;
import org.maiwithu.maicraft.game.player.ServerBotPlayerContext;
import org.maiwithu.maicraft.game.player.StandingFacing;
import org.maiwithu.maicraft.game.serverlink.DirectServerReads;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.game.world.BlockVisibilityTable;
import org.maiwithu.maicraft.game.world.ClientLightLevels;
import org.maiwithu.maicraft.game.world.DropConfirmations;
import org.maiwithu.maicraft.game.world.EntityVisibilityTable;
import org.maiwithu.maicraft.game.world.FurnaceFuels;
import org.maiwithu.maicraft.game.world.GeneratedTerrain;
import org.maiwithu.maicraft.game.world.KeepInventoryRule;
import org.maiwithu.maicraft.game.world.OnlinePlayers;
import org.maiwithu.maicraft.game.world.ReadsLightLevels;
import org.maiwithu.maicraft.game.world.RegistryBlockTags;
import org.maiwithu.maicraft.game.world.RespawnPoint;
import org.maiwithu.maicraft.game.world.SaveIdentity;
import org.maiwithu.maicraft.kernel.ability.AbilityRegistry;
import org.maiwithu.maicraft.kernel.event.ChatEventLog;
import org.maiwithu.maicraft.kernel.event.EventPublishingGoalRunStore;
import org.maiwithu.maicraft.kernel.event.RuntimeMode;
import org.maiwithu.maicraft.kernel.event.StoredEventJournal;
import org.maiwithu.maicraft.kernel.event.TaskEvent;
import org.maiwithu.maicraft.kernel.event.TaskEventLog;
import org.maiwithu.maicraft.kernel.event.WorldMemoryChangedFacts;
import org.maiwithu.maicraft.kernel.goal.DocumentGoalRunStore;
import org.maiwithu.maicraft.kernel.goal.GoalRunDocument;
import org.maiwithu.maicraft.kernel.goal.GoalRunStore;
import org.maiwithu.maicraft.kernel.goal.GoalRunTable;
import org.maiwithu.maicraft.kernel.goal.InMemoryGoalRunStore;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.PlayerControlHandover;
import org.maiwithu.maicraft.kernel.interrupt.ControlLoop;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.kernel.task.TaskFactories;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.mcp.tool.GameThread;
import org.maiwithu.maicraft.mcp.tool.ToolDispatcher;
import org.maiwithu.maicraft.mcp.view.SelfBrief;
import org.maiwithu.maicraft.mcp.view.SelfView;
import org.maiwithu.maicraft.server.BlockOwnershipRecord;
import org.maiwithu.maicraft.server.ServerLinkServices;
import org.maiwithu.maicraft.server.ServerOperationRegistry;
import org.maiwithu.maicraft.server.WorldStateAuthority;
import org.maiwithu.maicraft.server.bot.ServerBotPlayer;
import org.maiwithu.maicraft.server.bot.ServerBotRoster;
import org.maiwithu.maicraft.server.bot.ServerBotState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 纯服务端模式的世界作用域：启动时创建并登记感知场景、世界记忆、预留、计时器、真实纯服务端寻路、
 * 安全生存需求控制循环（含随行补光与自动寻粮）、全套原版与联动可执行能力、五工具 MCP 分发器
 * 与持久化事件日志增量镜像，全链路零客户端类与零 Baritone 依赖。
 *
 * <p>本类只负责启动时的创建与登记；每刻推进在 {@link ServerBotWorldTickEnd}，
 * 会话进出在 {@link ServerBotWorldSession}，落盘、刷入与释放顺序在 {@link ServerBotWorldStoreSequence}。
 */
final class ServerBotWorldScope implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(ServerBotWorldScope.class);
    private static final String CHAT_EVENT_TOPIC = "chat";

    private final MinecraftServer server;
    private final ServerBotRoster roster;
    private final ServerBotHost host;
    private final SaveIdentity saveIdentity;
    /** 世界状态库长连接：复用权威库或自建，启动时已在这里决定；状态库打不开时本次不会创建本作用域。 */
    private final DocumentStore store;
    private final boolean ownsStore;
    private final Path designsFile;
    /** 设计图纸库长连接：复用权威库或自建；自建打开失败降级为 null，建造接线按文件按需打开并在使用点如实报错。 */
    private final @Nullable DocumentStore designStore;
    private final boolean ownsDesignStore;
    private final CompatRegistry compat;
    private final DirectServerReads serverReads;
    private final BuildingArchives buildingArchives;
    private final BlockScanService blockScans = new BlockScanService();
    private final WorldMemory memory;
    private final DecisionExperience experience;
    private volatile Set<Block> painfulBlocks;
    private final RegionsSnapshot regions;
    private final OwnHomeSnapshot ownHome;
    private final StructureProtectionSnapshot structureProtection;
    private final TrustedPlayers trusted;
    private final Protection protection;
    private final OthersThingsNotice othersNotice;
    private final RareLootNotice rareLootNotice;
    private final FacilityKinds kinds = new FacilityKinds(new RegistryBlockTags());
    private final Scene scene;
    /** 看得见结论表（实体一张、方块一张）：感知每刻驱动，扫描与逐刻核对读表；纯服务端角色与直播客户端各一份。 */
    private final EntityVisibilityTable entityVisibility = new EntityVisibilityTable();
    private final BlockVisibilityTable blockVisibility = new BlockVisibilityTable();
    private final ClientCaveOpeningSight openingSight = new ClientCaveOpeningSight();
    private final ClientCampPitSight campPitSight;
    private final ClientRareSightingWatch rareSightings;
    private final SceneRefresher sceneRefresh;
    private final KeepInventoryRule keepInventory;
    private final FollowLighting followLighting = new FollowLighting();
    private final ItemsInUse itemsInUse = new ItemsInUse(LiveCarryReads.itemTags());
    private final ServerBotPlayerInput input;
    private final ServerBotMenuActions menuActions = new ServerBotMenuActions();
    private final ServerBotInteractionSender interactionSender = new ServerBotInteractionSender(menuActions);
    private final DropConfirmations dropConfirmations = new DropConfirmations();
    private final TaskEventLog taskEvents = new TaskEventLog();
    private final ChatEventLog chatEvents = new ChatEventLog();
    private final ServerBotChat chat;
    private final ClientGameRefusals refusals;
    private final Timers timers = new Timers(taskEvents);
    private final ReservedItems reserved;
    private final CombatMemory combatMemory = new CombatMemory();
    private final SparPartner sparPartner = new SparPartner();
    private final ServerBotSenses senses;
    private final SurvivalWiring survivalWiring = new SurvivalWiring();
    private final ServerBotNavigation navigation;
    private final AbilityRegistry abilities;
    private final ModFeatures.WorldAbilities worldAbilities;
    private final ControlLoop controlLoop;
    private final GoalRunLifecycle goalRuns;
    private EventPublishingGoalRunStore publishingGoalRuns;
    private final GoalRunTable goals;
    private final GameTickWork tickWork = new GameTickWork("服务端");
    private final GameThread gameThread;
    /** 一件东西能烧多久，由加载器回答（含模组燃料）：能力登记与查配方时候选做法清单共读这一份。 */
    private final FurnaceFuels furnaceFuels;
    private final ToolDispatcher dispatcher;
    private final ServerBotJournalSync journalSync;
    /** 世界状态库的刷入、落盘与释放顺序：四个触发点（交接、重进、关闭、停服经关闭）都调它。 */
    private final ServerBotWorldStoreSequence storeSequence;
    /** 会话进出：上线复位、交接与休眠离场、当刻角色上下文的建立与失效。 */
    private final ServerBotWorldSession session;
    /** 每刻推进：在线时按分段刷新与推进任务循环，离线时排空请求并做离场或镜像同步。 */
    private final ServerBotWorldTickEnd tickEndSteps;
    /** 角色身上事件的持久化日志：events(topic=self) 续读走它；打开失败降级时为 null。 */
    private final @Nullable StoredEventJournal selfJournal;
    /** 聊天事件的持久化日志：与任务事件分主题落盘，events(topic=chat) 续读也走它；打开失败降级时为 null。 */
    private final @Nullable StoredEventJournal chatJournal;
    private final ServerBotRoster.SleepHook sleepHook;
    private final ServerBotRoster.HandoverHook handoverHook;
    /** 服务端每刻各子系统故障隔离与慢刻分段诊断观察器。 */
    private final ServerBotTickWatch tickWatch = new ServerBotTickWatch();

    private boolean closed;

    ServerBotWorldScope(MinecraftServer server, ServerBotRoster roster, ServerBotHost host,
                        LoaderEnvironment loader, Path configDirectory, ServerBotStoreOwnership stores,
                        @Nullable StoredEventJournal selfJournal, Clock clock,
                        @Nullable ServerOperationRegistry operations,
                        Function<Supplier<ServerPlayer>, List<SupportedMod<CompatModule>>> botCompatFactory) {
        this.server = Objects.requireNonNull(server, "server");
        this.roster = Objects.requireNonNull(roster, "roster");
        this.host = Objects.requireNonNull(host, "host");
        Objects.requireNonNull(loader, "loader");
        Objects.requireNonNull(configDirectory, "configDirectory");
        Objects.requireNonNull(clock, "clock");
        this.compat = loadBotCompat(botCompatFactory, this::onlineBot, loader);
        this.serverReads = ServerBotAbilities.directServerReads(this::onlineBot, operations, server::getTickCount);
        Path stateDir = server.getWorldPath(LevelResource.ROOT).resolve("data").resolve("maicraft");
        // 两份库的打开与归属在启动时已决定一次：这里只接收结果，不再问权威、也不对同一 SQLite 文件自开连接。
        // 状态库缺失时本次不会创建本作用域（构造在这里快速失败，由 Runtime 的作用域容错降级为仅 /control 端点）。
        this.store = Objects.requireNonNull(stores.stateStore(), "stateStore");
        this.ownsStore = stores.ownsStateStore();
        this.designsFile = stores.designsFile();
        this.designStore = stores.designStore();
        this.ownsDesignStore = stores.ownsDesignStore();
        String worldKey = host.worldKey();
        this.saveIdentity = new SaveIdentity(worldKey, SaveIdentity.Source.WORLD_ID_FILE,
                ServerBotRuntime.readLevelName(server), worldKey, stateDir, server.usesAuthentication());
        InstanceConfig instanceConfig = ServerBotRuntime.readInstanceConfigSafely(configDirectory);
        this.input = new ServerBotPlayerInput(this::onlineBot, () -> server.getTickCount());
        this.chat = new ServerBotChat(server, this::onlineBot, chatEvents);
        this.refusals = new ClientGameRefusals(chat.actionBarSupplier(), List::of, server::getTickCount, chatEvents);
        this.experience = new DecisionExperience(store, worldKey, () -> server.overworld().getGameTime());
        this.memory = WorldMemory.withAsyncPeriodicFlush(store, worldKey);
        this.memory.setChangeListener(this::onWorldMemoryChanged);
        this.painfulBlocks = ServerBotNavigation.readPainfulBlocks(store);
        this.regions = freshRegions(memory);
        this.trusted = new TrustedPlayers(instanceConfig.trustedPlayers(), name -> OnlinePlayers.idByName(server, name));
        this.buildingArchives = new BuildingArchives(store, worldKey);
        long nowMillis = System.currentTimeMillis();
        this.ownHome = new OwnHomeSnapshot(memory, buildingArchives, nowMillis);
        this.structureProtection = new StructureProtectionSnapshot(
                buildingArchives, MachineAbilities.archivedMachines(store, worldKey), nowMillis);
        Supplier<PlayerContext> now = this::currentContext;
        this.protection = buildProtection(now);
        this.othersNotice = new OthersThingsNotice(protection, kinds::isNaturalLootContainer, LowValueTerrainBlocks::isLowValueTerrainLive, taskEvents);
        this.rareLootNotice = new RareLootNotice(protection, kinds::isNaturalLootContainer, memory, taskEvents);
        ClientCreatureSituations creatures = new ClientCreatureSituations(now, trusted);
        this.campPitSight = buildCampPitSight(creatures);
        this.scene = new Scene(memory, kinds);
        this.rareSightings = new ClientRareSightingWatch(blockScans, scene.seen(), serverBlockOwnership(), memory, taskEvents);
        this.sceneRefresh = buildSceneRefresher(now);
        this.keepInventory = KeepInventoryRule.forServer(() -> server.getGameRules().getBoolean(GameRules.RULE_KEEPINVENTORY));
        this.reserved = buildReserved(store, worldKey);
        ItemsToKeep kept = reserved.plus(itemsInUse);
        Interactions interactions = new Interactions(ServerBotAbilities.serverUseKeyProjection());
        ClientMovesToMainhand toMainhand = new ClientMovesToMainhand(now);
        LiveDigToolRule digTools = new LiveDigToolRule(reserved, VanillaBlockDrops::dropSensitive);
        Supplier<BlockBreaking> diggings = () -> new NativeBlockBreaking(interactionSender, menuActions, digTools, othersNotice);
        ReadsFoodValues foods = PlayerViews.foods(now);
        ModRangedWeapons rangedWeapons = new ModRangedWeapons(compat::rangedWeapons, foods);
        LiveCombatSenses combatSenses = new LiveCombatSenses(combatMemory, foods, rangedWeapons, () -> protection, () -> entityVisibility);
        this.navigation = new ServerBotNavigation(now, interactions, toMainhand, digTools, protection,
                this::activeProtectedLandmarks, () -> kept, this::painfulBlocks, compat.obstacleSources());
        this.senses = new ServerBotSenses(now, scene, memory, kinds, protection, taskEvents,
                combatMemory, sparPartner, instanceConfig.idleLooking(), () -> entityVisibility);
        this.abilities = AbilityRegistry.forServer(new TaskFactories(), loader::isModLoaded);
        ReadsLightLevels lightLevels = new ClientLightLevels(now);
        this.furnaceFuels = loader.furnaceFuels();
        this.worldAbilities = registerAbilities(now, configDirectory, worldKey, kept, instanceConfig,
                furnaceFuels, lightLevels, new LiveLightingWorld(now), interactions, toMainhand,
                diggings, digTools, creatures, combatSenses, rangedWeapons);
        this.controlLoop = buildControlLoop(now, interactions, diggings, toMainhand, combatSenses, rangedWeapons, foods, kept, lightLevels);
        this.goalRuns = new GoalRunLifecycle(now);
        this.goals = new GoalRunTable(abilities, new InMemoryGoalRunStore(), memory, controlLoop, handover());
        taskEvents.track(goals::playId, goals::revision);
        this.gameThread = new ServerBotGameThread();
        this.selfJournal = selfJournal;
        this.chatJournal = ServerBotRuntime.openJournalSafely(store, worldKey, CHAT_EVENT_TOPIC, clock);
        this.journalSync = new ServerBotJournalSync(taskEvents, chatEvents, selfJournal, chatJournal);
        this.storeSequence = buildStoreSequence();
        this.session = buildSession();
        this.tickEndSteps = buildTickEnd();
        this.dispatcher = buildDispatcher(now);
        this.sleepHook = (uuid, bot, mode, reason) -> session.onBotDetaching(uuid, reason);
        this.handoverHook = (uuid, bot) -> session.onBotDetaching(uuid, "真人客户端登录接管");
        attachHostAndRosterHooks();
    }

    // 五工具分发器接齐观察视图与查资料；闲时转头看接口直接用感知的同一个，读资料与看结果都能自然带动视线。
    private ToolDispatcher buildDispatcher(Supplier<PlayerContext> now) {
        return ServerBotWorkWiring.buildDispatcher(now, abilities, compat, scene, memory, buildingArchives,
                kinds, protection, reserved, worldAbilities, goals, gameThread, taskEvents, chatEvents,
                selfJournal, chatJournal, saveIdentity, server.getServerVersion(), this::selfIdentity,
                this::afterDeath, senses.idleLooking(), senses.idleLooking(), furnaceFuels);
    }

    // 落盘、刷入与释放的顺序只在这里登记一次；新增可落盘的存储时给序列类的方法按位置加一步。
    private ServerBotWorldStoreSequence buildStoreSequence() {
        return new ServerBotWorldStoreSequence(
                new MemoryLifecycle(memory), goalRuns, new ExperienceLifecycle(),
                reserved::reload,
                () -> this.painfulBlocks = ServerBotNavigation.readPainfulBlocks(store), regions::refresh,
                ownHome::refresh, structureProtection::refresh, this::reconcileAuthoritySafely,
                journalSync::syncNow, taskEvents::wakeReaders, chatEvents::wakeReaders,
                selfJournal == null ? null : new StoredEventJournalLifecycle(selfJournal),
                chatJournal == null ? null : new StoredEventJournalLifecycle(chatJournal),
                navigation::close, blockScans::dropAll,
                ownsDesignStore ? designStore::close : () -> { },
                ownsStore ? store::close : () -> { });
    }

    // 会话进出的每一步用方法引用交给会话类；落盘顺序在序列类登记，不在会话类重复。
    private ServerBotWorldSession buildSession() {
        return new ServerBotWorldSession(host::configuredUuid, input, interactionSender, menuActions,
                othersNotice::flushNow, goals::leaveWorld, () -> goals.enterWorld(memory, publishingGoalRuns),
                storeSequence::reloadFromAuthority, storeSequence::flushForHandover, storeSequence::syncJournals,
                combatMemory::clear, sparPartner::end, senses::forget, timers::clear, input::releaseAll,
                interactionSender::revokeForBoundary, menuActions::revokeForBoundary);
    }

    // 每刻推进要读的现场全部来自已创建好的实例，只登记推进顺序，不登记落盘顺序。
    private ServerBotWorldTickEnd buildTickEnd() {
        return new ServerBotWorldTickEnd(server, this::isClosed, this::onlineBot, this::notOnlineException,
                session, storeSequence, chat, tickWork, tickWatch, blockScans, ownHome, structureProtection,
                regions, sceneRefresh, goals, survivalWiring, senses, controlLoop, othersNotice, timers,
                taskEvents, () -> publishingGoalRuns.tick(), interactionSender, menuActions);
    }

    private static CompatRegistry loadBotCompat(
            @Nullable Function<Supplier<ServerPlayer>, List<SupportedMod<CompatModule>>> factory,
            Supplier<ServerPlayer> botSupplier, LoaderEnvironment loader) {
        Function<Supplier<ServerPlayer>, List<SupportedMod<CompatModule>>> resolved =
                factory == null ? ignored -> List.of() : factory;
        return CompatRegistry.load(resolved.apply(botSupplier), loader);
    }

    private static RegionsSnapshot freshRegions(WorldMemory memory) {
        RegionsSnapshot snapshot = new RegionsSnapshot(memory);
        snapshot.refresh();
        return snapshot;
    }

    private ModFeatures.WorldAbilities registerAbilities(
            Supplier<PlayerContext> now, Path configDirectory, String worldKey, ItemsToKeep kept,
            InstanceConfig instanceConfig, FurnaceFuels furnaceFuels, ReadsLightLevels lightLevels,
            LightingWorld lightingWorld, Interactions interactions, ClientMovesToMainhand toMainhand,
            Supplier<BlockBreaking> diggings, LiveDigToolRule digTools, ClientCreatureSituations creatures,
            LiveCombatSenses combatSenses, ModRangedWeapons rangedWeapons) {
        TravelProgressListener travelProgress = ServerBotTravelWiring.ignoringTravelProgress();
        GeneratedTerrain generatedTerrain = GeneratedTerrain.reported(ServerLinkServices.generatedTerrain(server));
        InputDriver inputDriver = new InputDriver(this::optionalContext, input);
        return ServerBotAbilities.registerAll(abilities, new ServerBotAbilities.Parts(
                now, scene, memory, store, experience, worldKey, configDirectory, designsFile, buildingArchives,
                kinds, campPitSight, blockScans, generatedTerrain, furnaceFuels, lightLevels, lightingWorld,
                followLighting, reserved, itemsInUse, kept, chat, chat, timers, taskEvents, instanceConfig,
                dropConfirmations, interactions, toMainhand, inputDriver, diggings, digTools, navigation.walks(),
                navigation.placedBlocks(), navigation.sneaks(), navigation.obstacles(), travelProgress,
                new UnreachableFromHere(this::activeGoalRun), protection, trusted, creatures, othersNotice,
                rareLootNotice, refusals, combatSenses, rangedWeapons, sparPartner, keepInventory,
                survivalWiring, compat, serverReads, entityVisibility, blockVisibility, senses.nonverbalExchange(),
                this::readRespawn), designStore);
    }

    private ControlLoop buildControlLoop(Supplier<PlayerContext> now, Interactions interactions,
                                         Supplier<BlockBreaking> diggings, ClientMovesToMainhand toMainhand,
                                         LiveCombatSenses combatSenses, ModRangedWeapons rangedWeapons,
                                         ReadsFoodValues foods, ItemsToKeep kept, ReadsLightLevels lightLevels) {
        ClientDropPickup dropPickup = new ClientDropPickup(now, navigation.walks(), dropConfirmations);
        return ServerBotSurvival.controlLoop(new ServerBotSurvival.Parts(
                taskEvents, interactions, diggings, toMainhand, navigation.walks(), combatSenses,
                rangedWeapons, dropPickup, memory, uuid -> trusted.includes(uuid.toString()), foods,
                PlayerViews.backpack(now), kept, new LiveSuicideWayOut(now, keepInventory),
                survivalWiring, lightLevels, protection, followLighting, this::activeBlockChanges, senses.lookBack(),
                experience.collector()));
    }

    private ClientCampPitSight buildCampPitSight(ClientCreatureSituations creatures) {
        Campground campground = Campground.of(new PermissionCheck(protection, creatures), memory);
        return new ClientCampPitSight(campground,
                pos -> ownHome.insideArchivedBuilding(pos)
                        || memory.recordsNear(pos, 2.5).stream().anyMatch(rec -> rec.kind() == MemoryKind.MACHINE));
    }

    private SceneRefresher buildSceneRefresher(Supplier<PlayerContext> now) {
        return new SceneRefresher(scene, kinds, new ClientSelfSight(now), new ClientEnvironmentSight(now),
                new ClientEntitySight(now, trusted, entityVisibility),
                new ClientNearbyBlocksSight(blockScans, this::observingContext, kinds, () -> false, blockVisibility), List::of,
                ctx -> OverheadGrid.render(ctx.gameLevel(), ctx.player().blockPosition(), OverheadGrid.DEFAULT_RADIUS),
                openingSight, campPitSight, rareSightings,
                new TableVisibility(entityVisibility, blockVisibility), compat.modSights());
    }

    private ReservedItems buildReserved(DocumentStore store, String worldKey) {
        ReservedItems items = new ReservedItems(LiveCarryReads.itemTags(), this::carriedNow);
        items.attach(new StoredReservations(store, worldKey));
        return items;
    }

    private EventPublishingGoalRunStore buildGoalRunStore(DocumentGoalRunStore docStore, Supplier<PlayerContext> now) {
        GoalRunStore docGoalRuns = new SettlesReservations(new NotesGoalGains(docStore, itemsInUse), reserved);
        return new EventPublishingGoalRunStore(docGoalRuns, taskEvents, this::selfBrief,
                new ReadySequenceSteps(abilities, now));
    }

    private void attachHostAndRosterHooks() {
        host.setFeedbackListener(senses.feedbackSink(chat, dropConfirmations, this::onlineBot));
        host.setHostEventListener(this::forwardHostEvent);
        host.setActiveGoalSummarySupplier(this::activeGoalSummary);
        roster.addSleepHook(sleepHook);
        roster.addHandoverHook(handoverHook);
    }

    /** 返回供 {@link ServerBotToolRelay} 挂接的完整五工具分发器。 */
    ToolDispatcher dispatcher() { return dispatcher; }

    /** 返回本服务端世界作用域加载的联动注册表（供构建技能资源库过滤已安装模组）。 */
    CompatRegistry compat() { return compat; }

    /** 返回本服务端世界作用域感知与闲时转头组装器（供测试核对）。 */
    ServerBotSenses senses() { return senses; }

    /** 返回本服务端世界作用域已登记的能力注册表（供单测核对）。 */
    AbilityRegistry abilities() { return abilities; }

    /** 返回本服务端世界作用域共享的游戏拒绝读取接口（动作栏提示与服务端系统消息）。 */
    ClientGameRefusals refusals() { return refusals; }

    /** 返回本服务端世界作用域共享的掉落物生成与拾取确认读取接口。 */
    DropConfirmations dropConfirmations() { return dropConfirmations; }

    /** 返回本服务端世界作用域复用的权威设计图纸库路径。 */
    Path designsFile() { return designsFile; }

    /** 返回本服务端世界作用域共享的世界记忆实例（供交接与同步测试核对）。 */
    WorldMemory memory() { return memory; }

    /** 返回本服务端世界作用域共享的预留清单（供交接与同步测试核对）。 */
    ReservedItems reserved() { return reserved; }

    /** 返回本服务端世界作用域共享的吃过亏方块集合（零 Baritone 依赖，供交接与同步测试核对）。 */
    Set<Block> painfulBlocks() { return painfulBlocks; }

    /** 每服务端刻结束调用：维护当刻角色上下文、刷新感知、排空 MCP 主线程请求、推进任务与镜像事件日志。 */
    void tickEnd(MinecraftServer currentServer) {
        tickEndSteps.tickEnd(currentServer);
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        roster.removeSleepHook(sleepHook);
        roster.removeHandoverHook(handoverHook);
        host.setFeedbackListener(null);
        host.setHostEventListener(null);
        host.setActiveGoalSummarySupplier(null);
        session.detach("服务端运行现场关闭");
        storeSequence.closeAll();
    }

    /** 作用域是否已关闭：停服后残留的每刻回调直接跳过。 */
    boolean isClosed() {
        return closed;
    }

    private void reconcileAuthoritySafely() {
        WorldStateAuthority authority = ServerLinkServices.worldStateAuthority(server);
        if (authority == null) return;
        try {
            authority.currentRevision();
        } catch (IOException failure) {
            LOG.warn("交接落盘后核对权威世界状态版本号失败", failure);
        }
    }

    private @Nullable ServerBotPlayer onlineBot() {
        Optional<UUID> uuid = host.configuredUuid();
        if (uuid.isEmpty()) return null;
        return roster.activeBot(uuid.get()).filter(bot -> !bot.isRemoved()).orElse(null);
    }

    private @Nullable PlayerContext currentContext() {
        return session.liveContext();
    }

    private Optional<PlayerContext> optionalContext() {
        return Optional.ofNullable(currentContext());
    }

    private @Nullable PlayerContext observingContext() {
        return sceneRefresh == null ? null : sceneRefresh.observingContext();
    }

    private OptionalLong activeGoalRun() {
        return goals == null ? OptionalLong.empty()
                : goals.mainGoal().map(run -> OptionalLong.of(run.id())).orElseGet(OptionalLong::empty);
    }

    private Set<String> activeProtectedLandmarks() {
        return goals == null || goals.mainGoal().isEmpty()
                ? Set.of() : goals.mainGoal().orElseThrow().goal().permissions().protectedLandmarks();
    }

    private Permissions.BlockChanges activeBlockChanges() {
        return goals == null || goals.mainGoal().isEmpty()
                ? Permissions.DEFAULT.changeBlocks() : goals.mainGoal().orElseThrow().goal().permissions().changeBlocks();
    }

    private Protection buildProtection(Supplier<PlayerContext> now) {
        String selfId = host.configuredUuid().map(UUID::toString).orElse("");
        Supplier<Level> currentLevel = () -> {
            PlayerContext ctx = now.get();
            return ctx == null ? null : ctx.gameLevel();
        };
        return new Protection(serverBlockOwnership(), regions, memory, selfId,
                new ClientVillagers(currentLevel), ownHome,
                id -> OnlinePlayers.nameOrSomeoneOffline(now.get(), id),
                structureProtection, FarmlandIrrigation.live(currentLevel));
    }

    private ReadsBlockOwnership serverBlockOwnership() {
        return (dimension, x, y, z) -> {
            BlockOwnershipRecord ownership = ServerLinkServices.ownership(server);
            if (ownership == null) return Optional.empty();
            return ownership.ownerOf(dimension, new BlockPos(x, y, z))
                    .map(owner -> new ReadsBlockOwnership.PlacedBy(owner.playerId().toString()));
        };
    }

    private PlayerControlHandover handover() {
        return new PlayerControlHandover() {
            @Override public boolean automationOwnsControls() { return input.automationOwnsControls(); }
            @Override public void requestControl() {}
            @Override public boolean humanTookOver() { return false; }
        };
    }

    private @Nullable SelfView.Identity selfIdentity() {
        ServerBotPlayer bot = onlineBot();
        if (bot == null) return null;
        return new SelfView.Identity(bot.getGameProfile().getName(), bot.getUUID(), saveIdentity, host.worldKey());
    }

    /** 读服务端角色此刻的真实重生点：睡觉的选床比较、估算说明与夜休收场都按它说；角色不在线时答读不到。 */
    private RespawnPoint.Reading readRespawn() {
        ServerBotPlayer bot = onlineBot();
        return RespawnPoint.readOnServer(server, bot == null ? null : bot.getUUID());
    }

    private @Nullable SelfView.AfterDeath afterDeath() {
        ServerBotPlayer bot = onlineBot();
        if (bot == null) return null;
        RespawnPoint.Reading respawn = RespawnPoint.readOnServer(server, bot.getUUID());
        BlockPos spawn = server.overworld().getSharedSpawnPos();
        RespawnPoint.Spot worldSpawn = new RespawnPoint.Spot(
                spawn.getX(), spawn.getY(), spawn.getZ(), Level.OVERWORLD.location().toString(),
                RespawnPoint.Source.WORLD_SPAWN);
        return SelfView.afterDeath(keepInventory.read(), respawn, SleptBeds.latest(memory), Optional.of(worldSpawn));
    }

    private Optional<String> selfBrief() {
        SceneSelf self = scene.self();
        ServerBotPlayer bot = onlineBot();
        if (self == null || bot == null) return Optional.empty();
        String dimension = bot.serverLevel().dimension().location().toString();
        return Optional.of(SelfBrief.line(self, dimension, Optional.empty()));
    }

    private @Nullable String activeGoalSummary() {
        return goals.mainGoal()
                .map(run -> {
                    String purpose = run.goal().purpose();
                    return purpose == null || purpose.isBlank()
                            ? run.goal().ability()
                            : run.goal().ability() + "：" + purpose;
                })
                .orElse(null);
    }

    // 把宿主落盘的会话起止与其他玩家上下线事件同步发布进内存事件流，供 events(topic="self") 实时读取；这些种类在宿主的直接落盘登记清单里（ServerBotHost.DIRECTLY_JOURNALED_KINDS），镜像器照清单跳过、不会向持久化日志重复写入。
    private void forwardHostEvent(TaskEvent event) {
        if (event == null) return;
        taskEvents.publish(event.kind(), event.message(), event.facts());
    }

    private @Nullable Map<String, Integer> carriedNow() {
        PlayerContext ctx = currentContext();
        if (ctx == null) return null;
        return CarriedItems.byItem(PlayerViews.backpack(() -> ctx), LiveCarryReads.offhand(() -> ctx));
    }

    private void onWorldMemoryChanged(String changeKind, String targetName, String summary) {
        ServerBotPlayer bot = onlineBot();
        String dimension = bot != null && bot.serverLevel() != null
                ? bot.serverLevel().dimension().location().toString()
                : Level.OVERWORLD.location().toString();
        String playerUuid = bot != null
                ? bot.getUUID().toString()
                : host.configuredUuid().map(UUID::toString).orElse("");
        WorldMemoryChangedFacts facts = new WorldMemoryChangedFacts(
                host.worldKey(), dimension, RuntimeMode.SERVER_BOT, playerUuid,
                changeKind, targetName, summary);
        taskEvents.publish(TaskEvent.Kind.WORLD_MEMORY_CHANGED, summary, facts);
        journalSync.syncNow();
    }

    private GameThread.NotInWorld notOnlineException() {
        ServerBotState state = host.currentOnlineState();
        String message = switch (state) {
            case OFFLINE -> "服务端角色当前不在线（offline）：请先通过 /control/wake 唤醒后再试";
            case CLIENT_ONLINE -> "真人客户端正使用该角色在线（client_online）：当前不可操作服务端角色";
            case HANDING_OVER -> "服务端角色正在交接状态（handing_over）：请稍后再试";
            case SERVER_BOT_ONLINE -> "服务端角色尚未就绪，请稍后再试";
        };
        return new GameThread.NotInWorld(message);
    }

    /** 把世界记忆的刷入、落盘、释放转成落盘顺序要的三种批量动作。 */
    private record MemoryLifecycle(WorldMemory memory) implements ServerBotWorldStoreSequence.StoreLifecycle {
        @Override public void reload() { memory.reload(); }
        @Override public void flush() { memory.flush(); }
        @Override public void close() { memory.close(); }
    }

    /** 唤醒时才有本次上线的角色身份，交接前把最后确认的读数写完。 */
    private final class ExperienceLifecycle implements ServerBotWorldStoreSequence.StoreLifecycle {
        @Override public void reload() { experience.enter(host.configuredUuid().orElse(null)); }
        // 交接后客户端会写这份存档，连同旧写入队列一起收尾，避免醒来时拿旧快照覆盖它。
        @Override public void flush() { experience.close(); }
        @Override public void close() { experience.close(); }
    }

    /** 唤醒时才知道本次角色。交接前关掉写盘线程，下一次连停滞提醒也按本次目标重建。 */
    private final class GoalRunLifecycle implements ServerBotWorldStoreSequence.StoreLifecycle {
        private final Supplier<PlayerContext> now;
        private DocumentGoalRunStore current;

        GoalRunLifecycle(Supplier<PlayerContext> now) {
            this.now = now;
        }

        @Override public void reload() {
            close();
            UUID player = host.configuredUuid().orElseThrow();
            current = DocumentGoalRunStore.withAsyncFlush(new GoalRunDocument(store, host.worldKey(), player), abilities);
            publishingGoalRuns = buildGoalRunStore(current, now);
        }

        @Override public void flush() { close(); }

        @Override public void close() {
            if (current != null) current.close();
            current = null;
            publishingGoalRuns = null;
        }
    }

    /** 把一份持久化事件日志的落盘、叫醒读者、关闭转成落盘顺序要的三种收尾动作。 */
    private record StoredEventJournalLifecycle(StoredEventJournal journal)
            implements ServerBotWorldStoreSequence.EventJournalLifecycle {
        @Override public void flush() { journal.flush(); }
        @Override public void wakeReaders() { journal.wakeReaders(); }
        @Override public void close() { journal.close(); }
    }

    /** 服务端主线程派发入口：非服务端角色在线态直接带状态名拒绝，主线程直行、外部线程经队列排空。 */
    private final class ServerBotGameThread implements GameThread {
        @Override
        public <T> T call(Function<TickContext, T> work) {
            Objects.requireNonNull(work, "work");
            if (host.currentOnlineState() != ServerBotState.SERVER_BOT_ONLINE) {
                throw notOnlineException();
            }
            if (server.isSameThread()) {
                return runOnServerThreadNow(work);
            }
            return tickWork.call(work);
        }
    }

    private <T> T runOnServerThreadNow(Function<TickContext, T> work) {
        ServerBotPlayer bot = onlineBot();
        if (bot == null) {
            throw notOnlineException();
        }
        long tick = server.getTickCount();
        session.ensureReady(bot, tick);
        ServerBotPlayerContext existing = session.liveContext();
        if (existing != null) {
            return work.apply(new ServerBotTickContext(tick, existing));
        }
        ServerBotPlayerContext temporary = session.createTickContext(bot, tick);
        session.activate(temporary);
        try {
            return work.apply(new ServerBotTickContext(tick, temporary));
        } finally {
            session.expire(temporary);
        }
    }
}
