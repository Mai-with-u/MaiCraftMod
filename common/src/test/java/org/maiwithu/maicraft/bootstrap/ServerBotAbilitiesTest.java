// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.maiwithu.maicraft.ability.chat.ReadsChatEcho;
import org.maiwithu.maicraft.ability.chat.SendsChatMessage;
import org.maiwithu.maicraft.ability.quest.QuestModule;
import org.maiwithu.maicraft.ability.timer.Timers;
import org.maiwithu.maicraft.behavior.acquire.engine.LiveCarryReads;
import org.maiwithu.maicraft.behavior.acquire.mining.VanillaBlockDrops;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.approach.UnreachableFromHere;
import org.maiwithu.maicraft.behavior.combat.CombatMemory;
import org.maiwithu.maicraft.behavior.combat.LiveCombatSenses;
import org.maiwithu.maicraft.behavior.combat.ModRangedWeapons;
import org.maiwithu.maicraft.behavior.combat.SparPartner;
import org.maiwithu.maicraft.behavior.interaction.ClientGameRefusals;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.interaction.NativeBlockBreaking;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.inventory.ReservedItems;
import org.maiwithu.maicraft.behavior.inventory.drops.ClientDropPickup;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientMovesToMainhand;
import org.maiwithu.maicraft.behavior.inventory.hands.LiveDigToolRule;
import org.maiwithu.maicraft.behavior.perception.FacilityKinds;
import org.maiwithu.maicraft.behavior.perception.Scene;
import org.maiwithu.maicraft.behavior.permission.ClientCreatureSituations;
import org.maiwithu.maicraft.behavior.permission.OthersThingsNotice;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.permission.TrustedPlayers;
import org.maiwithu.maicraft.behavior.survival.SuicideWayOut;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.game.ReceivedChat;
import org.maiwithu.maicraft.game.interaction.ServerBotInteractionSender;
import org.maiwithu.maicraft.game.menu.ServerBotMenuActions;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.game.world.DropConfirmations;
import org.maiwithu.maicraft.game.world.KeepInventoryRule;
import org.maiwithu.maicraft.game.world.ReadsBlockTags;
import org.maiwithu.maicraft.kernel.ability.AbilityRegistry;
import org.maiwithu.maicraft.kernel.ability.RuntimeSide;
import org.maiwithu.maicraft.kernel.event.ChatEventLog;
import org.maiwithu.maicraft.kernel.event.CursorLog;
import org.maiwithu.maicraft.kernel.event.RuntimeMode;
import org.maiwithu.maicraft.kernel.event.SessionHandoverFacts;
import org.maiwithu.maicraft.kernel.event.SessionStartedFacts;
import org.maiwithu.maicraft.kernel.event.StoredEventJournal;
import org.maiwithu.maicraft.kernel.event.TaskEvent;
import org.maiwithu.maicraft.kernel.event.TaskEventLog;
import org.maiwithu.maicraft.kernel.event.WorldMemoryChangedFacts;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.interrupt.ControlLoop;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TaskFactories;
import org.maiwithu.maicraft.server.bot.ServerBotMoveInput;

/**
 * 纯服务端能力创建与登记、侧别过滤、零客户端与零 Baritone 字节码检查、安全生存需求、
 * 事件日志增量镜像与输入安全退化的离线单测。
 */
class ServerBotAbilitiesTest {

    private static final String WORLD_KEY = "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789";

    @TempDir
    Path tempDir;

    @BeforeAll
    static void 初始化原版注册表() {
        // 离线单测会创建矿车、盾牌等原版物品与方块常量，先完成原版注册表引导，避免同进程后续测试因类初始化失败级联报错。
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void 服务端能力注册表登记全部十五项可执行能力并屏蔽未开放与纯客户端能力() {
        DocumentStore documents = new DocumentStore(tempDir.resolve(DocumentStore.FILE_NAME));
        WorldMemory memory = new WorldMemory(documents, WORLD_KEY);
        ReadsBlockTags emptyTags = new ReadsBlockTags() {
            @Override public Set<String> tagsOf(String blockType) { return Set.of(); }
            @Override public Set<String> blocksIn(String tag) { return Set.of(); }
            @Override public Set<String> allBlockTypes() { return Set.of(); }
        };
        Scene scene = new Scene(memory, new FacilityKinds(emptyTags));
        TaskEventLog taskEvents = new TaskEventLog();
        ChatEventLog chatEvents = new ChatEventLog();
        ReservedItems reserved = new ReservedItems(LiveCarryReads.itemTags(), () -> null);
        ItemsToKeep kept = reserved.plus(id -> 0);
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
        SurvivalWiring survivalWiring = new SurvivalWiring();

        // 即使假装安装了 ftbquests，服务端注册表也必须按 RuntimeSide.CLIENT_ONLY 自动跳过 QuestModule。
        AbilityRegistry serverRegistry = AbilityRegistry.forServer(new TaskFactories(), mod -> true);
        try (ServerBotNavigation navigation = new ServerBotNavigation(
                () -> null, interactions, toMainhand, digTools, protection, Set::of, () -> kept, documents)) {
            ServerBotAbilities.Parts parts = new ServerBotAbilities.Parts(
                    () -> null, scene, memory, new BlockScanService(), reserved, kept,
                    noOpSender, noOpEcho, timers, taskEvents, false, new DropConfirmations(),
                    interactions, toMainhand,
                    () -> new NativeBlockBreaking(interactionSender, menuActions, digTools),
                    digTools, navigation.walks(), navigation.placedBlocks(), navigation.sneaks(),
                    ServerBotTravelWiring.latestTravelProgress(), UnreachableFromHere.none(),
                    protection, trusted, creatures, OthersThingsNotice.NONE,
                    new ClientGameRefusals(() -> null, List::of, () -> 0L, chatEvents),
                    combatSenses, new SparPartner(), KeepInventoryRule.forServer(() -> false), survivalWiring);
            ServerBotAbilities.registerAll(serverRegistry, parts);
            serverRegistry.register(new QuestModule(List.of()));

            // 与 observe、lookup 合计构成 17 项可用能力。
            Set<String> registeredIds = serverRegistry.all().stream()
                    .map(module -> module.spec().id())
                    .collect(Collectors.toSet());
            assertEquals(Set.of(
                    "maicraft:chat",
                    "maicraft:body_language",
                    "maicraft:eat",
                    "maicraft:equip",
                    "maicraft:drop",
                    "maicraft:remember",
                    "maicraft:reserve",
                    "maicraft:timer",
                    "maicraft:sequence",
                    "maicraft:travel",
                    "maicraft:follow",
                    "maicraft:explore",
                    "maicraft:find",
                    "maicraft:sleep",
                    "maicraft:fight"), registeredIds);
            assertFalse(serverRegistry.find("maicraft:quest").isPresent());
            assertFalse(serverRegistry.find("maicraft:obtain").isPresent());
            assertFalse(serverRegistry.find("maicraft:build").isPresent());
            assertFalse(serverRegistry.find("maicraft:gather").isPresent());
            assertEquals(Optional.of(RuntimeSide.CLIENT_ONLY), serverRegistry.unsupportedSideFor("maicraft:quest"));

            // 占位寻路方法必须已彻底退役。
            for (Method method : ServerBotAbilities.class.getDeclaredMethods()) {
                assertFalse("unavailableWalk".equals(method.getName()), "unavailableWalk 必须已退役");
            }
        }
    }

    @Test
    void 纯服务端接线类字节码零客户端与零Baritone依赖() {
        JavaClasses imported = new ClassFileImporter().importClasses(
                ServerBotAbilities.class,
                ServerBotWorldScope.class,
                ServerBotNavigation.class,
                ServerBotTravelWiring.class,
                ServerBotSurvival.class);
        List<String> violations = new ArrayList<>();
        for (JavaClass type : imported) {
            for (Dependency dependency : type.getDirectDependenciesFromSelf()) {
                String target = dependency.getTargetClass().getName();
                if (target.startsWith("net.minecraft.client.")
                        || target.startsWith("baritone.")
                        || target.startsWith("org.maiwithu.maicraft.behavior.navigation.baritone.")
                        || target.equals("org.maiwithu.maicraft.behavior.navigation.PainfulBlocks")
                        || target.equals("org.maiwithu.maicraft.behavior.construction.PlacementPrediction")) {
                    violations.add(type.getSimpleName() + " -> " + target);
                }
            }
        }
        assertTrue(violations.isEmpty(), "纯服务端字节码不得引用客户端或 Baritone 类：" + violations);
    }

    @Test
    void 服务端安全内需缺料返回NEED_ITEM且安全生存需求清单不含坠落与换气通道() {
        ItemNeeds fallback = ServerBotTravelWiring.deferredNeedItemFallback();
        Action action = fallback.actionFor(
                new ItemRequest(WantedItem.ofTag("minecraft:beds"), 1, "测试备床"),
                Permissions.DEFAULT);
        ActionStatus status = action.tick(null);
        ActionStatus.Failed failed = assertInstanceOf(ActionStatus.Failed.class, status);
        assertEquals(Problem.Kind.NEED_ITEM, failed.problem().kind());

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
                    toMainhand, navigation.walks(), senses,
                    new ClientDropPickup(() -> null, navigation.walks(), new DropConfirmations()),
                    memory, uuid -> false, PlayerViews.foods(() -> null), PlayerViews.backpack(() -> null),
                    kept, SuicideWayOut.NONE, new SurvivalWiring(), () -> Permissions.DEFAULT.changeBlocks()));
            // 7 项安全生存需求 + 末尾 1 项插一下排队 = 8 项。
            List<String> needNames = loop.needs().stream().map(need -> need.name()).toList();
            assertEquals(8, needNames.size());
            assertTrue(needNames.containsAll(List.of("刨出", "着火", "自卫", "饥饿", "夜晚", "贴边", "回去捡东西")));
            assertFalse(needNames.contains("换气"));
            assertFalse(needNames.contains("落地防护"));
            // 重复关闭寻路驱动应安全幂等。
            navigation.close();
        }
    }

    @Test
    void 增量镜像器将任务与聊天事件分主题落盘并跳过重复的会话起止事件() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-11-29T12:00:00Z"), ZoneOffset.UTC);
        DocumentStore documents = new DocumentStore(tempDir.resolve(DocumentStore.FILE_NAME));
        StoredEventJournal selfJournal = new StoredEventJournal(documents, WORLD_KEY, "self", 100, fixedClock);
        StoredEventJournal chatJournal = new StoredEventJournal(documents, WORLD_KEY, "chat", 100, fixedClock);
        TaskEventLog taskEvents = new TaskEventLog();
        ChatEventLog chatEvents = new ChatEventLog();
        ServerBotJournalSync sync = new ServerBotJournalSync(taskEvents, chatEvents, selfJournal, chatJournal);

        // 先发布四类任务事件：SESSION_STARTED 与 SESSION_HANDOVER 应跳过，其余两条增量落盘。
        taskEvents.publish(TaskEvent.Kind.SESSION_STARTED, "启动",
                new SessionStartedFacts(WORLD_KEY, "minecraft:overworld", RuntimeMode.SERVER_BOT,
                        "u1", "manual", "测试启动"));
        taskEvents.publish(TaskEvent.Kind.WORLD_MEMORY_CHANGED, "记住了营地",
                new WorldMemoryChangedFacts(WORLD_KEY, "minecraft:overworld", RuntimeMode.SERVER_BOT,
                        "u1", "place_remembered", "camp", "记住了营地"));
        taskEvents.publish(TaskEvent.Kind.TIMER_DUE, "计时到点");
        taskEvents.publish(TaskEvent.Kind.SESSION_HANDOVER, "交接",
                new SessionHandoverFacts(WORLD_KEY, "minecraft:overworld", RuntimeMode.SERVER_BOT,
                        "u1", "测试休眠", "测试结束", List.of(), List.of(), List.of(), 0));
        ReceivedChat.fromServer("测试系统播报", false).ifPresent(chatEvents::append);

        sync.syncNow();
        // 再次调用应幂等，不重复追加旧条目。
        sync.syncNow();

        CursorLog.Page<StoredEventJournal.Entry> selfPage = selfJournal.read(null, 0, 20);
        assertEquals(2, selfPage.events().size());
        assertEquals("world_memory_changed", selfPage.events().get(0).payload().get("kind").getAsString());
        assertEquals("timer_due", selfPage.events().get(1).payload().get("kind").getAsString());

        CursorLog.Page<StoredEventJournal.Entry> chatPage = chatJournal.read(null, 0, 20);
        assertEquals(1, chatPage.events().size());
        assertTrue(chatPage.events().get(0).payload().toString().contains("测试系统播报"));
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
    void 清空视角目标时保留当前移动输入且无玩家上下文时界面读端返回空() {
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
}
