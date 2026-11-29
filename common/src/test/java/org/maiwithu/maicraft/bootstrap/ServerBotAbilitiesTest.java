// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.maiwithu.maicraft.ability.chat.ReadsChatEcho;
import org.maiwithu.maicraft.ability.chat.SendsChatMessage;
import org.maiwithu.maicraft.ability.quest.QuestModule;
import org.maiwithu.maicraft.ability.timer.Timers;
import org.maiwithu.maicraft.behavior.acquire.engine.LiveCarryReads;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.inventory.ReservedItems;
import org.maiwithu.maicraft.behavior.perception.FacilityKinds;
import org.maiwithu.maicraft.behavior.perception.Scene;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.game.ReceivedChat;
import org.maiwithu.maicraft.game.player.PlayerInput;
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
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.kernel.task.TaskFactories;
import org.maiwithu.maicraft.server.bot.ServerBotMoveInput;

/**
 * 纯服务端能力创建与登记、侧别过滤、事件日志增量镜像与输入安全退化的离线单测。
 */
class ServerBotAbilitiesTest {

    private static final String WORLD_KEY = "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789";

    @TempDir
    Path tempDir;

    @Test
    void 服务端能力注册表登记首批九项能力并自动跳过纯客户端能力() {
        DocumentStore documents = new DocumentStore(tempDir.resolve(DocumentStore.FILE_NAME));
        WorldMemory memory = new WorldMemory(documents, WORLD_KEY);
        ReadsBlockTags emptyTags = new ReadsBlockTags() {
            @Override public Set<String> tagsOf(String blockType) { return Set.of(); }
            @Override public Set<String> blocksIn(String tag) { return Set.of(); }
            @Override public Set<String> allBlockTypes() { return Set.of(); }
        };
        Scene scene = new Scene(memory, new FacilityKinds(emptyTags));
        TaskEventLog taskEvents = new TaskEventLog();
        ReservedItems reserved = new ReservedItems(LiveCarryReads.itemTags(), () -> null);
        ItemsToKeep kept = reserved.plus(id -> 0);
        Timers timers = new Timers(taskEvents);
        SendsChatMessage noOpSender = message -> true;
        ReadsChatEcho noOpEcho = new ReadsChatEcho() {
            @Override public boolean appearsInChat(String message) { return true; }
            @Override public long mark() { return 0L; }
            @Override public List<String> shownSince(long mark) { return List.of(); }
        };
        // 即使假装安装了 ftbquests，服务端注册表也必须按 RuntimeSide.CLIENT_ONLY 自动跳过 QuestModule。
        AbilityRegistry serverRegistry = AbilityRegistry.forServer(new TaskFactories(), mod -> true);

        ServerBotAbilities.registerMvp(serverRegistry, () -> null, scene, memory, reserved, kept,
                noOpSender, noOpEcho, timers, taskEvents, false);
        serverRegistry.register(new QuestModule(List.of()));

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
                "maicraft:sequence"), registeredIds);
        assertFalse(serverRegistry.find("maicraft:quest").isPresent());
        assertEquals(Optional.of(RuntimeSide.CLIENT_ONLY), serverRegistry.unsupportedSideFor("maicraft:quest"));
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
