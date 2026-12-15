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
import net.minecraft.world.item.Item;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.storage.LevelResource;
import org.jetbrains.annotations.Nullable;
import org.maiwithu.maicraft.ability.design.api.BuildingArchives;
import org.maiwithu.maicraft.ability.design.api.DesignStore;
import org.maiwithu.maicraft.ability.machine.MachineAbilities;
import org.maiwithu.maicraft.ability.timer.Timers;
import org.maiwithu.maicraft.behavior.acquire.engine.CarriedItems;
import org.maiwithu.maicraft.behavior.acquire.engine.ItemsInUse;
import org.maiwithu.maicraft.behavior.acquire.engine.LiveCarryReads;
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
import org.maiwithu.maicraft.bootstrap.InstanceConfig;
import org.maiwithu.maicraft.bootstrap.ModFeatures;
import org.maiwithu.maicraft.bootstrap.NotesGoalGains;
import org.maiwithu.maicraft.bootstrap.OwnHomeSnapshot;
import org.maiwithu.maicraft.bootstrap.PlayerViews;
import org.maiwithu.maicraft.bootstrap.ReadySequenceSteps;
import org.maiwithu.maicraft.bootstrap.ServerStartup;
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
 * 纯服务端模式的世界作用域：在服务端侧承载感知场景、世界记忆、预留、计时器、真实纯服务端寻路、
 * 安全生存需求控制循环（含随行补光与自动寻粮）、全套原版与联动可执行能力、五工具 MCP 分发器
 * 与持久化事件日志增量镜像，全链路零客户端类与零 Baritone 依赖。
 */
final class ServerBotWorldScope implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(ServerBotWorldScope.class);
    private static final String CHAT_EVENT_TOPIC = "chat";

    private record ServerTickContext(long gameTick, PlayerContext player) implements TickContext {}

    private final MinecraftServer server;
    private final ServerBotRoster roster;
    private final ServerBotHost host;
    private final SaveIdentity saveIdentity;
    private final DocumentStore store;
    private final boolean ownsStore;
    private final Path designsFile;
    private final DocumentStore designStore;
    private final boolean ownsDesignStore;
    private final CompatRegistry compat;
    private final DirectServerReads serverReads;
    private final BuildingArchives buildingArchives;
    private final BlockScanService blockScans = new BlockScanService();
    private final WorldMemory memory;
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
    private final DocumentGoalRunStore goalRunStore;
    private final EventPublishingGoalRunStore publishingGoalRuns;
    private final GoalRunTable goals;
    private final GameTickWork tickWork = new GameTickWork("服务端");
    private final GameThread gameThread;
    private final ToolDispatcher dispatcher;
    private final ServerBotJournalSync journalSync;
    /** 角色身上事件的持久化日志：events(topic=self) 续读走它；打开失败降级时为 null。 */
    private final @Nullable StoredEventJournal selfJournal;
    /** 聊天事件的持久化日志：与任务事件分主题落盘，events(topic=chat) 续读也走它；打开失败降级时为 null。 */
    private final @Nullable StoredEventJournal chatJournal;
    private final ServerBotRoster.SleepHook sleepHook;
    private final ServerBotRoster.HandoverHook handoverHook;
    /** 服务端每刻各子系统故障隔离与慢刻分段诊断观察器。 */
    private final ServerBotTickWatch tickWatch = new ServerBotTickWatch();

    private volatile @Nullable ServerBotPlayer currentBot;
    private volatile @Nullable ServerBotPlayerContext activeContext;
    private Object sessionToken = new Object();
    private StandingFacing standingFacing = new StandingFacing();
    private @Nullable Item lastMainHandItem;
    private long mainHandHeldSince;
    private long lastInteractionTick = Long.MIN_VALUE;
    private long respawns;
    private long snapshotClockBoostMillis;
    private boolean enteredWorld;
    private boolean closed;

    ServerBotWorldScope(MinecraftServer server, ServerBotRoster roster, ServerBotHost host,
                        LoaderEnvironment loader, Path configDirectory, @Nullable DocumentStore documents,
                        @Nullable StoredEventJournal selfJournal, Clock clock) {
        this(server, roster, host, loader, configDirectory, documents, selfJournal, clock, null, ignored -> List.of());
    }

    ServerBotWorldScope(MinecraftServer server, ServerBotRoster roster, ServerBotHost host,
                        LoaderEnvironment loader, Path configDirectory, @Nullable DocumentStore documents,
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
        DocumentStore sharedState = documents != null ? documents : ServerStartup.authorityStateStore(server);
        this.ownsStore = sharedState == null;
        this.store = sharedState != null ? sharedState : DocumentStore.persistent(stateDir.resolve(DocumentStore.FILE_NAME));
        this.designsFile = resolveAuthorityDesignsFile(server, stateDir);
        DocumentStore sharedDesigns = ServerStartup.authorityDesignStore(server);
        this.ownsDesignStore = sharedDesigns == null;
        this.designStore = sharedDesigns != null ? sharedDesigns : DocumentStore.persistent(designsFile);
        String worldKey = host.worldKey();
        this.saveIdentity = new SaveIdentity(worldKey, SaveIdentity.Source.WORLD_ID_FILE,
                ServerBotRuntime.readLevelName(server), worldKey, stateDir, server.usesAuthentication());
        InstanceConfig instanceConfig = ServerBotRuntime.readInstanceConfigSafely(configDirectory);
        this.input = new ServerBotPlayerInput(this::onlineBot, () -> server.getTickCount());
        this.chat = new ServerBotChat(server, this::onlineBot, chatEvents);
        this.refusals = new ClientGameRefusals(chat.actionBarSupplier(), List::of, server::getTickCount, chatEvents);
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
        this.worldAbilities = registerAbilities(now, configDirectory, worldKey, kept, instanceConfig,
                loader.furnaceFuels(), lightLevels, new LiveLightingWorld(now), interactions, toMainhand,
                diggings, digTools, creatures, combatSenses, rangedWeapons);
        this.controlLoop = buildControlLoop(now, interactions, diggings, toMainhand, combatSenses, rangedWeapons, foods, kept, lightLevels);
        this.goalRunStore = DocumentGoalRunStore.withAsyncFlush(store, worldKey, abilities);
        this.publishingGoalRuns = buildGoalRunStore(goalRunStore, now);
        this.goals = new GoalRunTable(abilities, new InMemoryGoalRunStore(), memory, controlLoop, handover());
        this.gameThread = new ServerBotGameThread();
        this.selfJournal = selfJournal;
        this.chatJournal = ServerBotRuntime.openJournalSafely(store, worldKey, CHAT_EVENT_TOPIC, clock);
        this.journalSync = new ServerBotJournalSync(taskEvents, chatEvents, selfJournal, chatJournal);
        this.dispatcher = ServerBotWorkWiring.buildDispatcher(now, abilities, compat, scene, memory, buildingArchives,
                kinds, protection, reserved, worldAbilities, goals, gameThread, taskEvents, chatEvents,
                selfJournal, chatJournal, saveIdentity, server.getServerVersion(), this::selfIdentity, this::afterDeath,
                senses.idleLooking(), senses.idleLooking());
        this.sleepHook = (uuid, bot, mode, reason) -> onBotDetaching(uuid, reason);
        this.handoverHook = (uuid, bot) -> onBotDetaching(uuid, "真人客户端登录接管");
        attachHostAndRosterHooks();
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

    private static Path resolveAuthorityDesignsFile(MinecraftServer server, Path stateDir) {
        Path shared = ServerStartup.authorityDesignsFile(server);
        return shared != null ? shared : stateDir.resolve(DesignStore.FILE_NAME);
    }

    private ModFeatures.WorldAbilities registerAbilities(
            Supplier<PlayerContext> now, Path configDirectory, String worldKey, ItemsToKeep kept,
            InstanceConfig instanceConfig, FurnaceFuels furnaceFuels, ReadsLightLevels lightLevels,
            LightingWorld lightingWorld, Interactions interactions, ClientMovesToMainhand toMainhand,
            Supplier<BlockBreaking> diggings, LiveDigToolRule digTools, ClientCreatureSituations creatures,
            LiveCombatSenses combatSenses, ModRangedWeapons rangedWeapons) {
        TravelProgressListener travelProgress = ServerBotTravelWiring.latestTravelProgress();
        GeneratedTerrain generatedTerrain = GeneratedTerrain.reported(ServerLinkServices.generatedTerrain(server));
        InputDriver inputDriver = new InputDriver(this::optionalContext, input);
        return ServerBotAbilities.registerAll(abilities, new ServerBotAbilities.Parts(
                now, scene, memory, store, worldKey, configDirectory, designsFile, buildingArchives,
                kinds, campPitSight, blockScans, generatedTerrain, furnaceFuels, lightLevels, lightingWorld,
                followLighting, reserved, itemsInUse, kept, chat, chat, timers, taskEvents, instanceConfig,
                dropConfirmations, interactions, toMainhand, inputDriver, diggings, digTools, navigation.walks(),
                navigation.placedBlocks(), navigation.sneaks(), navigation.obstacles(), travelProgress,
                new UnreachableFromHere(this::activeGoalRun), protection, trusted, creatures, othersNotice,
                rareLootNotice, refusals, combatSenses, rangedWeapons, sparPartner, keepInventory,
                survivalWiring, compat, serverReads, entityVisibility, blockVisibility, senses.nonverbalExchange()), designStore);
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
                survivalWiring, lightLevels, protection, followLighting, this::activeBlockChanges, senses.lookBack()));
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
                openingSight, campPitSight, rareSightings, compat.modSights());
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
        if (closed || currentServer != server) return;
        ServerBotPlayer bot = onlineBot();
        if (bot == null) {
            advanceOfflineTick();
            return;
        }
        long tick = currentServer.getTickCount();
        chat.tick(tick);
        ensureBotSessionReady(bot, tick);
        ServerBotPlayerContext ctx = createTickContext(bot, tick);
        activeContext = ctx;
        TickContext tickContext = new ServerTickContext(tick, ctx);
        try {
            tickWatch.runTick(
                    () -> {
                        interactionSender.advance(ctx);
                        menuActions.advance(ctx);
                    },
                    () -> blockScans.tick(bot.serverLevel()),
                    () -> {
                        long nowMillis = System.currentTimeMillis() + snapshotClockBoostMillis;
                        ownHome.refresh(nowMillis);
                        structureProtection.refresh(nowMillis);
                        regions.refresh();
                    },
                    () -> sceneRefresh.refresh(ctx, tick, goals.mainGoal().isPresent()),
                    sceneRefresh::lastRefreshBreakdown,
                    // 先排空挂起的 MCP 请求，使 execute/observe/goal 在本刻立即生效并进入控制循环推进。
                    () -> tickWork.drain(tickContext),
                    () -> {
                        goals.tickAside(tickContext);
                        survivalWiring.tick(tick, taskEvents);
                        senses.tick(tickContext, controlLoop, goals);
                        senses.pointAtFinished(controlLoop.tick(tickContext));
                        othersNotice.flushDue(tick);
                        timers.tick(ctx);
                        publishingGoalRuns.tick();
                    },
                    journalSync::syncNow);
        } finally {
            ctx.expire();
            if (activeContext == ctx) {
                activeContext = null;
            }
        }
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
        detachSession("服务端运行现场关闭");
        // 关闭世界记忆、目标运行、聊天事件日志与寻路算路池，最后释放本作用域自建的文档库长连接。
        memory.close();
        goalRunStore.close();
        if (chatJournal != null) {
            chatJournal.close();
        }
        navigation.close();
        blockScans.dropAll();
        if (ownsDesignStore) designStore.close();
        if (ownsStore) store.close();
    }

    private void advanceOfflineTick() {
        expireActiveContext();
        tickWork.drain(null, this::notOnlineException);
        if (enteredWorld) {
            detachSession("服务端角色已离线");
        } else {
            journalSync.syncNow();
        }
    }

    private void ensureBotSessionReady(ServerBotPlayer bot, long tick) {
        if (bot != currentBot) {
            currentBot = bot;
            sessionToken = new Object();
            standingFacing = new StandingFacing();
            lastMainHandItem = null;
            mainHandHeldSince = tick;
            lastInteractionTick = Long.MIN_VALUE;
            combatMemory.clear();
            sparPartner.end();
            senses.forget();
            interactionSender.revokeForBoundary("服务端角色重新上线");
            menuActions.revokeForBoundary("服务端角色重新上线");
            if (!enteredWorld) {
                // 服务端角色唤醒上线前先重载权威库到内存缓存，使真人在线期间写入的新地标、档案、预留与吃亏方块立刻生效。
                reloadSharedWorldState();
                goals.enterWorld(memory, publishingGoalRuns);
                enteredWorld = true;
            }
        }
        Item held = bot.getMainHandItem().isEmpty() ? null : bot.getMainHandItem().getItem();
        if (held != lastMainHandItem) {
            lastMainHandItem = held;
            mainHandHeldSince = tick;
        }
    }

    /** 重载权威库中的世界记忆、目标运行、预留、吃亏方块与保护快照，保证双端交接零失忆。 */
    void reloadSharedWorldState() {
        memory.reload();
        goalRunStore.reload();
        reserved.reload();
        painfulBlocks = ServerBotNavigation.readPainfulBlocks(store);
        regions.refresh();
        snapshotClockBoostMillis += OwnHomeSnapshot.REFRESH_MILLIS;
        long boostedNow = System.currentTimeMillis() + snapshotClockBoostMillis;
        ownHome.refresh(boostedNow);
        structureProtection.refresh(boostedNow);
    }

    private ServerBotPlayerContext createTickContext(ServerBotPlayer bot, long tick) {
        return new ServerBotPlayerContext(bot, bot.serverLevel(), sessionToken, input, interactionSender,
                menuActions, standingFacing, mainHandHeldSince, tick, lastInteractionTick, respawns,
                claimedTick -> lastInteractionTick = claimedTick);
    }

    private void onBotDetaching(UUID uuid, String reason) {
        Optional<UUID> configured = host.configuredUuid();
        if (configured.isEmpty() || !configured.get().equals(uuid)) return;
        detachSession(reason);
    }

    private void detachSession(String reason) {
        othersNotice.flushNow();
        if (enteredWorld) {
            goals.leaveWorld();
            enteredWorld = false;
        }
        combatMemory.clear();
        sparPartner.end();
        senses.forget();
        timers.clear();
        input.releaseAll();
        interactionSender.revokeForBoundary(reason);
        menuActions.revokeForBoundary(reason);
        expireActiveContext();
        currentBot = null;
        // 交接或休眠时先将世界记忆、目标运行与事件日志同步落盘并核对权威版本号，确保真人客户端立刻拉到最新状态。
        // 新增可落盘的存储在这里按序加一行：先刷库与镜像，再核对权威，最后叫醒读者。
        memory.flush();
        goalRunStore.flush();
        reconcileAuthoritySafely();
        journalSync.syncNow();
        if (selfJournal != null) selfJournal.flush();
        if (chatJournal != null) chatJournal.flush();
        taskEvents.wakeReaders();
        chatEvents.wakeReaders();
        if (selfJournal != null) selfJournal.wakeReaders();
        if (chatJournal != null) chatJournal.wakeReaders();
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

    private void expireActiveContext() {
        ServerBotPlayerContext current = activeContext;
        if (current != null) {
            current.expire();
            activeContext = null;
        }
    }

    private @Nullable ServerBotPlayer onlineBot() {
        Optional<UUID> uuid = host.configuredUuid();
        if (uuid.isEmpty()) return null;
        return roster.activeBot(uuid.get()).filter(bot -> !bot.isRemoved()).orElse(null);
    }

    private @Nullable PlayerContext currentContext() {
        ServerBotPlayerContext ctx = activeContext;
        return ctx != null && ctx.isCurrent() ? ctx : null;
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

    // 把宿主落盘的会话起止与其他玩家上下线事件同步发布进内存事件流，供 events(topic="self") 实时读取；
    // 这些种类在宿主的直接落盘登记清单里（ServerBotHost.DIRECTLY_JOURNALED_KINDS），镜像器照清单跳过，
    // 不会向持久化日志重复写入。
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
        ensureBotSessionReady(bot, tick);
        ServerBotPlayerContext existing = activeContext;
        if (existing != null && existing.isCurrent()) {
            return work.apply(new ServerTickContext(tick, existing));
        }
        ServerBotPlayerContext temporary = createTickContext(bot, tick);
        activeContext = temporary;
        try {
            return work.apply(new ServerTickContext(tick, temporary));
        } finally {
            temporary.expire();
            if (activeContext == temporary) {
                activeContext = null;
            }
        }
    }
}
