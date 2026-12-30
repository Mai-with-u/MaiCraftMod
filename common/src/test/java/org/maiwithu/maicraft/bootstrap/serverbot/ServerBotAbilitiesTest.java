// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap.serverbot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.maiwithu.maicraft.ability.chat.ReadsChatEcho;
import org.maiwithu.maicraft.ability.chat.SendsChatMessage;
import org.maiwithu.maicraft.ability.design.api.BuildingArchives;
import org.maiwithu.maicraft.ability.design.api.DesignStore;
import org.maiwithu.maicraft.ability.timer.Timers;
import org.maiwithu.maicraft.behavior.acquire.engine.ItemsInUse;
import org.maiwithu.maicraft.behavior.acquire.LiveCarryReads;
import org.maiwithu.maicraft.behavior.acquire.mining.Campground;
import org.maiwithu.maicraft.behavior.acquire.mining.VanillaBlockDrops;
import org.maiwithu.maicraft.behavior.approach.UnreachableFromHere;
import org.maiwithu.maicraft.behavior.combat.CombatMemory;
import org.maiwithu.maicraft.behavior.combat.LiveCombatSenses;
import org.maiwithu.maicraft.behavior.combat.ModRangedWeapons;
import org.maiwithu.maicraft.behavior.combat.SparPartner;
import org.maiwithu.maicraft.behavior.construction.PlacementPrediction;
import org.maiwithu.maicraft.behavior.interaction.ClientGameRefusals;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.interaction.NativeBlockBreaking;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.inventory.ReservedItems;
import org.maiwithu.maicraft.behavior.inventory.containers.RareLootNotice;
import org.maiwithu.maicraft.behavior.inventory.drops.ClientDropPickup;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientMovesToMainhand;
import org.maiwithu.maicraft.behavior.inventory.hands.LiveDigToolRule;
import org.maiwithu.maicraft.behavior.lighting.FollowLighting;
import org.maiwithu.maicraft.behavior.lighting.LiveLightingWorld;
import org.maiwithu.maicraft.behavior.perception.ClientCampPitSight;
import org.maiwithu.maicraft.behavior.perception.FacilityKinds;
import org.maiwithu.maicraft.behavior.perception.Scene;
import org.maiwithu.maicraft.behavior.perception.bodylanguage.LookBackNeed;
import org.maiwithu.maicraft.behavior.perception.bodylanguage.PokesFelt;
import org.maiwithu.maicraft.behavior.permission.ClientCreatureSituations;
import org.maiwithu.maicraft.behavior.permission.OthersThingsNotice;
import org.maiwithu.maicraft.behavior.permission.PermissionCheck;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.permission.TrustedPlayers;
import org.maiwithu.maicraft.behavior.survival.SuicideWayOut;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.bootstrap.AcquisitionWiring;
import org.maiwithu.maicraft.bootstrap.DecisionExperience;
import org.maiwithu.maicraft.bootstrap.InstanceConfig;
import org.maiwithu.maicraft.bootstrap.ModFeatures;
import org.maiwithu.maicraft.bootstrap.PlayerViews;
import org.maiwithu.maicraft.bootstrap.SurvivalWiring;
import org.maiwithu.maicraft.compat.CompatRegistry;
import org.maiwithu.maicraft.game.ReceivedChat;
import org.maiwithu.maicraft.game.interaction.ServerBotInteractionSender;
import org.maiwithu.maicraft.game.menu.ServerBotMenuActions;
import org.maiwithu.maicraft.game.player.InputDriver;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.behavior.perception.bodylanguage.NonverbalExchange;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.game.world.BlockVisibilityTable;
import org.maiwithu.maicraft.game.world.EntityVisibilityTable;
import org.maiwithu.maicraft.game.world.ClientLightLevels;
import org.maiwithu.maicraft.game.world.DropConfirmations;
import org.maiwithu.maicraft.game.world.GeneratedTerrain;
import org.maiwithu.maicraft.game.world.KeepInventoryRule;
import org.maiwithu.maicraft.game.world.ReadsBlockTags;
import org.maiwithu.maicraft.kernel.ability.AbilityDoc;
import org.maiwithu.maicraft.kernel.ability.AbilityModule;
import org.maiwithu.maicraft.kernel.ability.AbilityRegistry;
import org.maiwithu.maicraft.kernel.ability.AbilitySpec;
import org.maiwithu.maicraft.kernel.ability.ExecutionMode;
import org.maiwithu.maicraft.kernel.ability.Listing;
import org.maiwithu.maicraft.kernel.ability.RuntimeSide;
import org.maiwithu.maicraft.kernel.event.ChatEventLog;
import org.maiwithu.maicraft.kernel.event.EventFacts;
import org.maiwithu.maicraft.kernel.event.PlayerPresenceFacts;
import org.maiwithu.maicraft.kernel.event.CursorLog;
import org.maiwithu.maicraft.kernel.event.RuntimeMode;
import org.maiwithu.maicraft.kernel.event.SessionHandoverFacts;
import org.maiwithu.maicraft.kernel.event.SessionStartedFacts;
import org.maiwithu.maicraft.kernel.event.StoredEventJournal;
import org.maiwithu.maicraft.kernel.event.TaskEvent;
import org.maiwithu.maicraft.kernel.event.TaskEventLog;
import org.maiwithu.maicraft.kernel.event.WorldMemoryChangedFacts;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.StepContext;
import org.maiwithu.maicraft.kernel.goal.StepDecision;
import org.maiwithu.maicraft.kernel.interrupt.ControlLoop;
import org.maiwithu.maicraft.kernel.param.ParamSpecs;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.kernel.task.TaskFactories;
import org.maiwithu.maicraft.server.bot.ServerBotMoveInput;

/**
 * 纯服务端全能力登记、按模组与侧别过滤、零客户端与零 Baritone 字节码检查、安全生存需求、
 * 事件日志增量镜像与输入安全退化的离线单测。
 */
class ServerBotAbilitiesTest {

    private static final String WORLD_KEY = "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789";

    private static final Set<String> VANILLA_ABILITIES = Set.of(
            "maicraft:use",
            "maicraft:eat",
            "maicraft:equip",
            "maicraft:drop",
            "maicraft:suicide",
            "maicraft:obtain",
            "maicraft:deposit",
            "maicraft:loot",
            "maicraft:fill_pit",
            "maicraft:enchant",
            "maicraft:anvil",
            "maicraft:sleep",
            "maicraft:gather",
            "maicraft:design",
            "maicraft:build",
            "maicraft:machine_inspect",
            "maicraft:machine_review",
            "maicraft:machine_configure",
            "maicraft:machine_run",
            "maicraft:machine_production",
            "maicraft:machine_take",
            "maicraft:machine_build",
            "maicraft:machine_connect",
            "maicraft:light",
            "maicraft:fight",
            "maicraft:follow",
            "maicraft:body_language",
            "maicraft:timer",
            "maicraft:fish",
            "maicraft:travel",
            "maicraft:find",
            "maicraft:explore",
            "maicraft:chat",
            "maicraft:reserve",
            "maicraft:remember",
            "maicraft:sequence");

    private static final Set<String> MOD_ABILITIES = Set.of(
            "maicraft:maid_configure",
            "maicraft:gomoku_play",
            "maicraft:quest",
            "maicraft:vehicle_assemble",
            "maicraft:vehicle_drive");

    @TempDir
    Path tempDir;

    @BeforeAll
    static void 初始化原版注册表() {
        // 离线单测会创建矿车、盾牌等原版物品与方块常量，先完成原版注册表引导，避免同进程后续测试因类初始化失败级联报错。
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    record TestFixture(ServerBotAbilities.Parts parts, ServerBotNavigation navigation) implements AutoCloseable {
        @Override public void close() {
            navigation.close();
        }
    }

    @Test
    void 服务端能力注册表按模组安装状态登记全部原版与联动能力并拦截纯客户端能力() {
        DocumentStore documents = new DocumentStore(tempDir.resolve(DocumentStore.FILE_NAME));
        SurvivalWiring survivalWiring = new SurvivalWiring();

        // 未安装联动模组时，33 项原版能力全部就绪，5 项联动能力记入缺模组清单。
        AbilityRegistry vanillaOnly = AbilityRegistry.forServer(new TaskFactories(), mod -> false);
        try (TestFixture fixture = buildTestFixture(tempDir, documents, survivalWiring)) {
            ModFeatures.WorldAbilities worldAbilities = ServerBotAbilities.registerAll(vanillaOnly, fixture.parts(), null);
            assertNotNull(worldAbilities);
            assertTrue(survivalWiring.food().isPresent(), "登记 obtain 后必须自动接通饥饿寻粮引擎");

            Set<String> vanillaIds = vanillaOnly.all().stream()
                    .map(module -> module.spec().id())
                    .collect(Collectors.toSet());
            assertEquals(VANILLA_ABILITIES, vanillaIds);
            for (String modAbility : MOD_ABILITIES) {
                assertFalse(vanillaOnly.find(modAbility).isPresent(), "未装模组时不应登记 " + modAbility);
                assertFalse(vanillaOnly.missingModsFor(modAbility).isEmpty(), "应记录缺模组原因：" + modAbility);
            }
        }

        // 安装全部联动模组时，33 项原版与 5 项联动（含 quest）共 38 项全部就绪，且独立 CLIENT_ONLY 能力桩被拦截。
        DocumentStore modDocs = new DocumentStore(tempDir.resolve("mods-" + DocumentStore.FILE_NAME));
        AbilityRegistry allMods = AbilityRegistry.forServer(new TaskFactories(), mod -> true);
        try (TestFixture fixture = buildTestFixture(tempDir, modDocs, new SurvivalWiring())) {
            ServerBotAbilities.registerAll(allMods, fixture.parts(), null);
            allMods.register(clientOnlyStubAbility());

            Set<String> expectedAll = new HashSet<>(VANILLA_ABILITIES);
            expectedAll.addAll(MOD_ABILITIES);
            Set<String> actualAll = allMods.all().stream()
                    .map(module -> module.spec().id())
                    .collect(Collectors.toSet());
            assertEquals(expectedAll, actualAll);
            assertFalse(allMods.find("maicraft:client_only_probe").isPresent());
            assertEquals(Optional.of(RuntimeSide.CLIENT_ONLY),
                    allMods.unsupportedSideFor("maicraft:client_only_probe"));

            // 占位寻路方法必须已彻底退役。
            for (Method method : ServerBotAbilities.class.getDeclaredMethods()) {
                assertFalse("unavailableWalk".equals(method.getName()), "unavailableWalk 必须已退役");
            }
        }
    }

    @Test
    void 纯服务端接线类与放置预测字节码零客户端与零Baritone依赖() {
        JavaClasses imported = new ClassFileImporter().importClasses(
                ServerBotAbilities.class,
                AcquisitionWiring.class,
                ServerBotWorkWiring.class,
                ServerBotWorldScope.class,
                ServerBotNavigation.class,
                ServerBotTravelWiring.class,
                ServerBotSurvival.class,
                ServerBotSenses.class,
                ServerBotOpenScreenReads.class,
                ServerBotChat.class,
                ServerBotPlayerInput.class,
                PlacementPrediction.class);
        List<String> violations = new ArrayList<>();
        for (JavaClass type : imported) {
            for (Dependency dependency : type.getDirectDependenciesFromSelf()) {
                String target = dependency.getTargetClass().getName();
                if (target.startsWith("net.minecraft.client.")
                        || target.startsWith("baritone.")
                        || target.startsWith("org.maiwithu.maicraft.behavior.navigation.baritone.")
                        || target.equals("org.maiwithu.maicraft.behavior.navigation.PainfulBlocks")) {
                    violations.add(type.getSimpleName() + " -> " + target);
                }
            }
        }
        assertTrue(violations.isEmpty(), "纯服务端字节码不得引用客户端或 Baritone 类：" + violations);
    }

    @Test
    void 纯服务端安全生存需求清单包含随行补光并跳过坠落与换气通道() {
        DocumentStore documents = new DocumentStore(tempDir.resolve("survival-" + DocumentStore.FILE_NAME));
        WorldMemory memory = new WorldMemory(documents, WORLD_KEY);
        ReservedItems reserved = new ReservedItems(LiveCarryReads.itemTags(), () -> null);
        ItemsToKeep kept = reserved.plus(id -> 0);
        Interactions interactions = new Interactions(ServerBotAbilities.serverUseKeyProjection());
        ClientMovesToMainhand toMainhand = new ClientMovesToMainhand(() -> null);
        LiveDigToolRule digTools = new LiveDigToolRule(reserved, VanillaBlockDrops::dropSensitive);
        ServerBotMenuActions menuActions = new ServerBotMenuActions();
        ServerBotInteractionSender interactionSender = new ServerBotInteractionSender(menuActions);
        Protection protection = new Protection(
                (dim, x, y, z) -> Optional.empty(), List::of, memory, "server-bot-test");
        LiveCombatSenses senses = new LiveCombatSenses(
                new CombatMemory(), PlayerViews.foods(() -> null), ModRangedWeapons.none(), () -> protection);

        try (ServerBotNavigation navigation = new ServerBotNavigation(
                () -> null, interactions, toMainhand, digTools, protection, Set::of, () -> kept, documents)) {
            ControlLoop loop = ServerBotSurvival.controlLoop(new ServerBotSurvival.Parts(
                    new TaskEventLog(), interactions,
                    () -> new NativeBlockBreaking(interactionSender, menuActions, digTools),
                    toMainhand, navigation.walks(), senses, ModRangedWeapons.none(),
                    new ClientDropPickup(() -> null, navigation.walks(), new DropConfirmations()),
                    memory, uuid -> false, PlayerViews.foods(() -> null), PlayerViews.backpack(() -> null),
                    kept, SuicideWayOut.NONE, new SurvivalWiring(), new ClientLightLevels(() -> null),
                    protection, new FollowLighting(), () -> Permissions.DEFAULT.changeBlocks()));
            // 8 项安全生存需求 + 末尾 1 项插一下排队 = 9 项。
            List<String> needNames = loop.needs().stream().map(need -> need.name()).toList();
            assertEquals(9, needNames.size());
            assertTrue(needNames.containsAll(List.of("刨出", "着火", "自卫", "饥饿", "太暗", "夜晚", "贴边", "回去捡东西")));
            assertFalse(needNames.contains("换气"));
            assertFalse(needNames.contains("落地防护"));
            // 重复关闭寻路驱动应安全幂等。
            navigation.close();
        }
    }

    @Test
    void 传入回头看需求后服务端控制循环自动并入肢体回应() {
        DocumentStore documents = new DocumentStore(tempDir.resolve("lookback-" + DocumentStore.FILE_NAME));
        WorldMemory memory = new WorldMemory(documents, WORLD_KEY);
        ReservedItems reserved = new ReservedItems(LiveCarryReads.itemTags(), () -> null);
        ItemsToKeep kept = reserved.plus(id -> 0);
        Interactions interactions = new Interactions(ServerBotAbilities.serverUseKeyProjection());
        ClientMovesToMainhand toMainhand = new ClientMovesToMainhand(() -> null);
        LiveDigToolRule digTools = new LiveDigToolRule(reserved, VanillaBlockDrops::dropSensitive);
        ServerBotMenuActions menuActions = new ServerBotMenuActions();
        ServerBotInteractionSender interactionSender = new ServerBotInteractionSender(menuActions);
        Protection protection = new Protection(
                (dim, x, y, z) -> Optional.empty(), List::of, memory, "server-bot-test");
        LiveCombatSenses senses = new LiveCombatSenses(
                new CombatMemory(), PlayerViews.foods(() -> null), ModRangedWeapons.none(), () -> protection);
        LookBackNeed lookBack = new LookBackNeed(new PokesFelt() {
            @Override public Optional<Poke> latestPoke() { return Optional.empty(); }
            @Override public long lastActTowardMe(UUID who) { return Long.MIN_VALUE; }
        });

        try (ServerBotNavigation navigation = new ServerBotNavigation(
                () -> null, interactions, toMainhand, digTools, protection, Set::of, () -> kept, documents)) {
            ControlLoop loop = ServerBotSurvival.controlLoop(new ServerBotSurvival.Parts(
                    new TaskEventLog(), interactions,
                    () -> new NativeBlockBreaking(interactionSender, menuActions, digTools),
                    toMainhand, navigation.walks(), senses, ModRangedWeapons.none(),
                    new ClientDropPickup(() -> null, navigation.walks(), new DropConfirmations()),
                    memory, uuid -> false, PlayerViews.foods(() -> null), PlayerViews.backpack(() -> null),
                    kept, SuicideWayOut.NONE, new SurvivalWiring(), new ClientLightLevels(() -> null),
                    protection, new FollowLighting(), () -> Permissions.DEFAULT.changeBlocks(), lookBack));
            List<String> needNames = loop.needs().stream().map(need -> need.name()).toList();
            assertEquals(10, needNames.size());
            assertTrue(needNames.contains("回头看"));
            navigation.close();
        }
    }

    @Test
    void 增量镜像器将任务与聊天事件分主题落盘并跳过宿主登记的全部种类() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-11-29T12:00:00Z"), ZoneOffset.UTC);
        DocumentStore documents = new DocumentStore(tempDir.resolve(DocumentStore.FILE_NAME));
        StoredEventJournal selfJournal = new StoredEventJournal(documents, WORLD_KEY, "self", 100, fixedClock);
        StoredEventJournal chatJournal = new StoredEventJournal(documents, WORLD_KEY, "chat", 100, fixedClock);
        TaskEventLog taskEvents = new TaskEventLog();
        ChatEventLog chatEvents = new ChatEventLog();
        ServerBotJournalSync sync = new ServerBotJournalSync(taskEvents, chatEvents, selfJournal, chatJournal);

        // 宿主直接落盘清单里的每一种各发一条进内存流，镜像器都要跳过；
        // 清单外再发两条普通事件，镜像器照常落盘。
        for (TaskEvent.Kind kind : ServerBotHost.DIRECTLY_JOURNALED_KINDS) {
            taskEvents.publish(kind, "宿主落盘的" + kind, hostJournaledFacts(kind));
        }
        taskEvents.publish(TaskEvent.Kind.WORLD_MEMORY_CHANGED, "记住了营地",
                new WorldMemoryChangedFacts(WORLD_KEY, "minecraft:overworld", RuntimeMode.SERVER_BOT,
                        "u1", "place_remembered", "camp", "记住了营地"));
        taskEvents.publish(TaskEvent.Kind.TIMER_DUE, "计时到点");
        ReceivedChat.fromServer("测试系统播报", false).ifPresent(chatEvents::append);

        sync.syncNow();
        // 再次调用应幂等，不重复追加旧条目。
        sync.syncNow();

        CursorLog.Page<StoredEventJournal.Entry> selfPage = selfJournal.read(null, 0, 20);
        assertEquals(2, selfPage.events().size(), "登记清单里的种类不落盘，清单外的照常落盘");
        assertEquals("world_memory_changed", selfPage.events().get(0).payload().get("kind").getAsString());
        assertEquals("timer_due", selfPage.events().get(1).payload().get("kind").getAsString());

        CursorLog.Page<StoredEventJournal.Entry> chatPage = chatJournal.read(null, 0, 20);
        assertEquals(1, chatPage.events().size());
        assertTrue(chatPage.events().get(0).payload().toString().contains("测试系统播报"));
    }

    /** 宿主登记清单里各事件种类的最小事实：会话与交接带归档锚点，玩家上下线带在场的玩家。 */
    private static EventFacts hostJournaledFacts(TaskEvent.Kind kind) {
        return switch (kind) {
            case SESSION_STARTED -> new SessionStartedFacts(WORLD_KEY, "minecraft:overworld",
                    RuntimeMode.SERVER_BOT, "u1", "manual", "测试启动");
            case SESSION_HANDOVER -> new SessionHandoverFacts(WORLD_KEY, "minecraft:overworld",
                    RuntimeMode.SERVER_BOT, "u1", "测试休眠", "测试结束", List.of(), List.of(), List.of(), 0);
            case PLAYER_JOINED, PLAYER_LEFT -> new PlayerPresenceFacts("别的玩家", "u2");
            default -> throw new IllegalArgumentException("清单里出现了没有事实造法的种类：" + kind);
        };
    }

    @Test
    void 离线状态下服务端玩家输入返回未接管且所有输入调用安全空转() {
        ServerBotPlayerInput input = new ServerBotPlayerInput(() -> null, () -> 10L);

        assertFalse(input.automationOwnsControls());
        assertFalse(input.humanTookOver());
        input.applyMovement(new PlayerInput.Movement(
                1.0f, 0.0f, true, false, false), 10L);
        input.requestLook(90.0f, 0.0f, 10L);
        input.requestImmediateLook(90.0f, 0.0f, 10L);
        input.alignLook(90.0f, 0.0f, 10L);
        input.clearLook();
        input.keepSneakingUntil(15L);
        assertTrue(input.sneakingOnlyKept());
        input.releaseAll();
        assertFalse(input.sneakingOnlyKept());
    }

    @Test
    void 清空视角目标时保留当前移动输入且无玩家上下文时界面读取接口返回空() {
        ServerBotMoveInput moveInput = new ServerBotMoveInput();
        moveInput.setMovement(1.0F, 0.0F, false, false, false, 5);
        moveInput.setLookTarget(90.0F, 15.0F);
        assertTrue(moveInput.hasLookTarget());
        assertEquals(5, moveInput.remainingHoldTicks());

        moveInput.clearLookTarget();
        assertFalse(moveInput.hasLookTarget());
        assertEquals(5, moveInput.remainingHoldTicks());

        ServerBotOpenScreenReads screenReads = new ServerBotOpenScreenReads(() -> null);
        assertTrue(screenReads.current().isEmpty());
    }

    static TestFixture buildTestFixture(Path tempDir, DocumentStore documents, SurvivalWiring survivalWiring) {
        WorldMemory memory = new WorldMemory(documents, WORLD_KEY);
        ReadsBlockTags emptyTags = new ReadsBlockTags() {
            @Override public Set<String> tagsOf(String blockType) { return Set.of(); }
            @Override public Set<String> blocksIn(String tag) { return Set.of(); }
            @Override public Set<String> allBlockTypes() { return Set.of(); }
        };
        FacilityKinds kinds = new FacilityKinds(emptyTags);
        Scene scene = new Scene(memory, kinds);
        TaskEventLog taskEvents = new TaskEventLog();
        ChatEventLog chatEvents = new ChatEventLog();
        ReservedItems reserved = new ReservedItems(LiveCarryReads.itemTags(), () -> null);
        ItemsInUse itemsInUse = new ItemsInUse(LiveCarryReads.itemTags());
        ItemsToKeep kept = reserved.plus(itemsInUse);
        Timers timers = new Timers(taskEvents);
        SendsChatMessage noOpSender = message -> true;
        ReadsChatEcho noOpEcho = new ReadsChatEcho() {
            @Override public boolean appearsInChat(String message) { return true; }
            @Override public long mark() { return 0L; }
            @Override public List<String> shownSince(long mark) { return List.of(); }
        };
        Interactions interactions = new Interactions(ServerBotAbilities.serverUseKeyProjection());
        ClientMovesToMainhand toMainhand = new ClientMovesToMainhand(() -> null);
        LiveDigToolRule digTools = new LiveDigToolRule(reserved, VanillaBlockDrops::dropSensitive);
        ServerBotMenuActions menuActions = new ServerBotMenuActions();
        ServerBotInteractionSender interactionSender = new ServerBotInteractionSender(menuActions);
        Protection protection = new Protection(
                (dim, x, y, z) -> Optional.empty(), List::of, memory, "server-bot-test");
        TrustedPlayers trusted = new TrustedPlayers(List.of(), name -> Optional.empty());
        ClientCreatureSituations creatures = new ClientCreatureSituations(() -> null, trusted);
        LiveCombatSenses combatSenses = new LiveCombatSenses(
                new CombatMemory(), PlayerViews.foods(() -> null), ModRangedWeapons.none(), () -> protection);
        ServerBotNavigation navigation = new ServerBotNavigation(
                () -> null, interactions, toMainhand, digTools, protection, Set::of, () -> kept, documents);
        ClientCampPitSight campPitSight = new ClientCampPitSight(
                Campground.of(new PermissionCheck(protection, creatures), memory), pos -> false);
        ServerBotPlayerInput botInput = new ServerBotPlayerInput(() -> null, () -> 0L);
        ServerBotAbilities.Parts parts = new ServerBotAbilities.Parts(
                () -> null, scene, memory, documents, new DecisionExperience(documents, WORLD_KEY), WORLD_KEY, tempDir,
                tempDir.resolve(DesignStore.FILE_NAME), new BuildingArchives(documents, WORLD_KEY),
                kinds, campPitSight, new BlockScanService(), GeneratedTerrain.NONE, stack -> 0,
                new ClientLightLevels(() -> null), new LiveLightingWorld(() -> null), new FollowLighting(),
                reserved, itemsInUse, kept, noOpSender, noOpEcho, timers, taskEvents, InstanceConfig.defaults(),
                new DropConfirmations(), interactions, toMainhand, new InputDriver(Optional::empty, botInput),
                () -> new NativeBlockBreaking(interactionSender, menuActions, digTools),
                digTools, navigation.walks(), navigation.placedBlocks(), navigation.sneaks(),
                navigation.obstacles(), ServerBotTravelWiring.ignoringTravelProgress(), UnreachableFromHere.none(),
                protection, trusted, creatures, OthersThingsNotice.NONE, RareLootNotice.NONE,
                new ClientGameRefusals(() -> null, List::of, () -> 0L, chatEvents),
                combatSenses, ModRangedWeapons.none(), new SparPartner(),
                KeepInventoryRule.forServer(() -> false), survivalWiring, CompatRegistry.empty(),
                ServerBotAbilities.directServerReads(() -> null, null, () -> 0L),
                new EntityVisibilityTable(), new BlockVisibilityTable(), NonverbalExchange.NONE,
                // 重生点离线读不到：睡觉的选床比较与收场按"读不到"交代。
                () -> null);
        return new TestFixture(parts, navigation);
    }

    /** 独立纯客户端能力桩：用于验证服务端注册表严格拦截 CLIENT_ONLY 能力并记录原因。 */
    private static AbilityModule clientOnlyStubAbility() {
        return new AbilityModule() {
            @Override public AbilitySpec spec() {
                return new AbilitySpec(
                        "maicraft:client_only_probe",
                        "仅客户端能力探针",
                        AbilityDoc.forAbility("remember"),
                        ParamSpecs.EMPTY,
                        Set.of(),
                        ExecutionMode.READ_ONLY,
                        Set.of(),
                        List.of(),
                        Listing.HIDDEN,
                        RuntimeSide.CLIENT_ONLY);
            }

            @Override public StepDecision decide(StepContext step) {
                return new StepDecision.Finish(TaskResult.done("测试"));
            }

            @Override public void registerTasks(TaskFactories factories) {}
        };
    }
}
