// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.bot;

import com.mojang.authlib.GameProfile;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 服务端角色在线态机与生命周期协调器的离线测试：覆盖正常唤醒/下线、重复与并发唤醒冲突、
 * 真人在线拒绝唤醒、原子交接回调顺序与异常兜底、交接超时恢复及真人退服回到离线态。
 */
class ServerBotRosterTest {

    @Test
    void wakeTickAndGracefulSleepTransitionCleanly() {
        FakeWorldSeat seat = new FakeWorldSeat();
        AtomicLong clock = new AtomicLong(1_000L);
        ServerBotRoster roster = new ServerBotRoster(seat, clock::get, 5_000L);
        UUID uuid = UUID.randomUUID();
        GameProfile profile = new GameProfile(uuid, "BotAlice");
        List<String> events = new ArrayList<>();
        roster.addSleepHook((id, bot, mode, reason) -> events.add("sleepHook:" + mode + ":" + reason));

        assertEquals(ServerBotState.OFFLINE, roster.stateOf(uuid));

        ServerBotRoster.WakeResult first = roster.wake(profile);
        assertTrue(first.spawned());
        assertEquals(ServerBotState.SERVER_BOT_ONLINE, roster.stateOf(uuid));
        assertEquals(1, seat.spawnCount);

        // 重复唤醒返回已在线冲突，不二次生成角色。
        ServerBotRoster.WakeResult duplicate = roster.wake(profile);
        assertFalse(duplicate.spawned());
        assertEquals(ServerBotRoster.WakeStatus.ALREADY_BOT_ONLINE, duplicate.status());
        assertEquals(1, seat.spawnCount);

        roster.tick();
        assertEquals(1, seat.tickCount);

        ServerBotRoster.SleepResult slept = roster.sleep(uuid, ServerBotRoster.SleepMode.GRACEFUL, "idle_timeout");
        assertTrue(slept.slept());
        assertEquals(ServerBotState.OFFLINE, slept.state());
        assertEquals(ServerBotState.OFFLINE, roster.stateOf(uuid));
        assertEquals(List.of("sleepHook:GRACEFUL:idle_timeout"), events);
        assertEquals(1, seat.saveAndRemoveCount);
    }

    @Test
    void rejectsWakeWhenRealPlayerIsOnlineAndRecoversAfterLogout() {
        FakeWorldSeat seat = new FakeWorldSeat();
        ServerBotRoster roster = new ServerBotRoster(seat, System::nanoTime, 5_000L);
        UUID uuid = UUID.randomUUID();
        GameProfile profile = new GameProfile(uuid, "RealPlayer");

        seat.realPlayersOnline.add(uuid);
        roster.onRealPlayerJoined(uuid, "RealPlayer");
        assertEquals(ServerBotState.CLIENT_ONLINE, roster.stateOf(uuid));

        ServerBotRoster.WakeResult blocked = roster.wake(profile);
        assertFalse(blocked.spawned());
        assertEquals(ServerBotRoster.WakeStatus.CLIENT_ONLINE, blocked.status());
        assertEquals(0, seat.spawnCount);

        // 真人退服后恢复 OFFLINE，此时可再次唤醒服务端角色。
        seat.realPlayersOnline.remove(uuid);
        roster.onPlayerRemoved(uuid, "RealPlayer", false);
        assertEquals(ServerBotState.OFFLINE, roster.stateOf(uuid));

        ServerBotRoster.WakeResult woken = roster.wake(profile);
        assertTrue(woken.spawned());
        assertEquals(ServerBotState.SERVER_BOT_ONLINE, roster.stateOf(uuid));
    }

    @Test
    void handoverRunsHooksBeforeSaveAndTransitionsToClientOnline() {
        List<String> timeline = new ArrayList<>();
        FakeWorldSeat seat = new FakeWorldSeat(timeline);
        AtomicLong clock = new AtomicLong(10_000L);
        ServerBotRoster roster = new ServerBotRoster(seat, clock::get, 5_000L);
        UUID uuid = UUID.randomUUID();
        GameProfile profile = new GameProfile(uuid, "SharedAccount");

        // 即使第一个交接回调抛出异常，后续回调与落盘移出也必须继续执行，不能阻断真人登录。
        roster.addHandoverHook((id, bot) -> {
            timeline.add("hook1");
            throw new IllegalStateException("simulated hook error");
        });
        roster.addHandoverHook((id, bot) -> timeline.add("hook2:" + roster.stateOf(id).wireName()));

        assertTrue(roster.wake(profile).spawned());
        timeline.clear();

        // 模拟 PlayerList.remove 内部触发的移除回调不应把正在交接的状态错写成 OFFLINE。
        seat.onSaveAndRemove = id -> roster.onPlayerRemoved(id, null, true);

        assertTrue(roster.handoverToRealPlayer(uuid));
        assertEquals(ServerBotState.HANDING_OVER, roster.stateOf(uuid));
        assertEquals(List.of("hook1", "hook2:handing_over", "saveAndRemove:" + uuid), timeline);

        // 交接过渡期内拒绝新的唤醒请求。
        ServerBotRoster.WakeResult duringHandover = roster.wake(profile);
        assertEquals(ServerBotRoster.WakeStatus.HANDING_OVER, duringHandover.status());

        // 真人完成 placeNewPlayer 入服后切入 CLIENT_ONLINE，再退服回到 OFFLINE。
        seat.realPlayersOnline.add(uuid);
        roster.onRealPlayerJoined(uuid, "RealPlayer");
        assertEquals(ServerBotState.CLIENT_ONLINE, roster.stateOf(uuid));

        seat.realPlayersOnline.remove(uuid);
        roster.onPlayerRemoved(uuid, "RealPlayer", false);
        assertEquals(ServerBotState.OFFLINE, roster.stateOf(uuid));
    }

    @Test
    void handoverRecoversToOfflineIfRealClientDropsBeforeJoining() {
        FakeWorldSeat seat = new FakeWorldSeat();
        AtomicLong clock = new AtomicLong(1_000L);
        ServerBotRoster roster = new ServerBotRoster(seat, clock::get, 500L);
        UUID uuid = UUID.randomUUID();

        assertTrue(roster.wake(new GameProfile(uuid, "BotDrop")).spawned());
        assertTrue(roster.handoverToRealPlayer(uuid));
        assertEquals(ServerBotState.HANDING_OVER, roster.stateOf(uuid));

        // 超过交接超时阈值仍未入服，状态自动恢复 OFFLINE，避免永久卡死。
        clock.addAndGet(600L);
        assertEquals(ServerBotState.OFFLINE, roster.stateOf(uuid));
    }

    @Test
    void concurrentWakeCallsAllowOnlyOneSpawn() throws Exception {
        FakeWorldSeat seat = new FakeWorldSeat();
        ServerBotRoster roster = new ServerBotRoster(seat, System::nanoTime, 5_000L);
        UUID uuid = UUID.randomUUID();
        GameProfile profile = new GameProfile(uuid, "ConcurrentBot");

        int threads = 6;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ServerBotRoster.WakeResult>> futures = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return roster.wake(profile);
                }));
            }
            ready.await();
            start.countDown();

            int spawned = 0;
            int alreadyOnline = 0;
            for (Future<ServerBotRoster.WakeResult> future : futures) {
                ServerBotRoster.WakeResult result = future.get();
                if (result.status() == ServerBotRoster.WakeStatus.SPAWNED) {
                    spawned++;
                } else if (result.status() == ServerBotRoster.WakeStatus.ALREADY_BOT_ONLINE) {
                    alreadyOnline++;
                }
            }
            assertEquals(1, spawned);
            assertEquals(threads - 1, alreadyOnline);
            assertEquals(1, seat.spawnCount);
        }
    }

    @Test
    void forceSleepSkipsSleepHooks() {
        FakeWorldSeat seat = new FakeWorldSeat();
        ServerBotRoster roster = new ServerBotRoster(seat, System::nanoTime, 5_000L);
        UUID uuid = UUID.randomUUID();
        List<String> hooks = new ArrayList<>();
        roster.addSleepHook((id, bot, mode, reason) -> hooks.add("called"));

        assertTrue(roster.wake(new GameProfile(uuid, "ForceBot")).spawned());
        ServerBotRoster.SleepResult result = roster.sleep(uuid, ServerBotRoster.SleepMode.FORCE, "emergency");

        assertTrue(result.slept());
        assertEquals(ServerBotState.OFFLINE, roster.stateOf(uuid));
        assertTrue(hooks.isEmpty());
    }

    @Test
    void presenceHooksFireForRealPlayerJoinAndLeaveOnly() {
        FakeWorldSeat seat = new FakeWorldSeat();
        ServerBotRoster roster = new ServerBotRoster(seat, System::nanoTime, 5_000L);
        UUID uuid = UUID.randomUUID();
        List<String> presence = new ArrayList<>();
        roster.addPresenceHook((id, name, joined) -> presence.add(name + ":" + joined));

        // 真人入服与退服各通知一次；同一玩家重复的移除通知（例如 Mixin 与加载器事件都到）不重复发。
        roster.onRealPlayerJoined(uuid, "Alex");
        assertEquals(List.of("Alex:true"), presence);

        assertTrue(roster.onPlayerRemoved(uuid, "Alex", false));
        assertFalse(roster.onPlayerRemoved(uuid, "Alex", false));
        assertEquals(List.of("Alex:true", "Alex:false"), presence);

        // 服务端角色被移除（wasBot）状态照常收口，但不通知玩家上下线回调。
        UUID botUuid = UUID.randomUUID();
        roster.wake(new GameProfile(botUuid, "BotBob"));
        assertTrue(roster.onPlayerRemoved(botUuid, null, true));
        assertEquals(List.of("Alex:true", "Alex:false"), presence);
    }

    private static final class FakeWorldSeat implements ServerBotRoster.WorldSeat {
        final Set<UUID> realPlayersOnline = new HashSet<>();
        final Set<UUID> botsOnline = new HashSet<>();
        final List<String> timeline;
        Consumer<UUID> onSaveAndRemove;
        int spawnCount;
        int saveAndRemoveCount;
        int tickCount;

        FakeWorldSeat() {
            this(new ArrayList<>());
        }

        FakeWorldSeat(List<String> timeline) {
            this.timeline = timeline;
        }

        @Override
        public boolean isRealPlayerOnline(UUID uuid) {
            return this.realPlayersOnline.contains(uuid);
        }

        @Override
        public ServerBotPlayer spawnBot(GameProfile profile, ServerBotRoster.WakeOptions options,
                                        Consumer<Component> onExternalDisconnect) {
            this.spawnCount++;
            this.botsOnline.add(profile.getId());
            this.timeline.add("spawn:" + profile.getId());
            return null;
        }

        @Override
        public void saveAndRemoveBot(UUID uuid, ServerBotPlayer bot) {
            this.saveAndRemoveCount++;
            this.botsOnline.remove(uuid);
            this.timeline.add("saveAndRemove:" + uuid);
            if (this.onSaveAndRemove != null) {
                this.onSaveAndRemove.accept(uuid);
            }
        }

        @Override
        public void tickBot(UUID uuid, ServerBotPlayer bot) {
            this.tickCount++;
        }

        @Override
        public boolean isBotPresent(UUID uuid, ServerBotPlayer bot) {
            return this.botsOnline.contains(uuid);
        }
    }
}
