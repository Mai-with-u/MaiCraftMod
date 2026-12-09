// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.bot;

import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.GameProfileCache;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 服务端角色的在线态机与生命周期协调器（底层按 UUID 建表预留多角色扩展）。
 *
 * <p>维护同一账号在 {@link ServerBotState} 四个状态之间的合法转移：
 * 唤醒上线进入 {@code PlayerList} 并读取真实存档、每刻推进物理与状态检查、
 * 温和或强制下线落盘移出、以及真人同 UUID 登录时的原子交接（触发交接回调 -> 落盘 -> 移出服务端角色 -> 放行真人）。
 */
public final class ServerBotRoster {
    private static final Logger LOG = LoggerFactory.getLogger(ServerBotRoster.class);

    /** 交接过渡态超时恢复上限：真人若在配置阶段意外断连，30 秒后自动回到离线避免永久锁死。 */
    public static final long DEFAULT_HANDOVER_TIMEOUT_NANOS = 30_000_000_000L;

    /** 下线模式：温和下线先执行收尾回调再落盘，强制下线直接停步落盘并移出。 */
    public enum SleepMode {
        GRACEFUL,
        FORCE
    }

    /** 唤醒请求的结果分类，用于向控制层映射 200/409/500 等响应。 */
    public enum WakeStatus {
        SPAWNED,
        ALREADY_BOT_ONLINE,
        CLIENT_ONLINE,
        HANDING_OVER,
        FAILED
    }

    /** 唤醒选项：独立区块视距上限与消息反馈监听器。 */
    public record WakeOptions(int viewDistance, @Nullable ServerBotPacketListener.FeedbackSink feedbackSink) {
        /** 使用默认视距（6）与空反馈监听器。 */
        public static WakeOptions defaults() {
            return new WakeOptions(ServerBotPlayer.DEFAULT_VIEW_DISTANCE, null);
        }
    }

    /** 唤醒结果：包含状态分类、上线后的服务端角色引用（成功时非空）与中文说明。 */
    public record WakeResult(WakeStatus status, @Nullable ServerBotPlayer bot, String message) {
        /** 本次请求是否成功拉起了服务端角色。 */
        public boolean spawned() {
            return this.status == WakeStatus.SPAWNED;
        }
    }

    /** 下线结果：说明是否执行了真实下线、下线后的最新状态及原因摘要。 */
    public record SleepResult(boolean slept, ServerBotState state, String message) {}

    /** 原子交接前回调：供上层暂停任务、冲刷世界记忆与写入交接事件。 */
    @FunctionalInterface
    public interface HandoverHook {
        void beforeHandover(UUID uuid, @Nullable ServerBotPlayer bot);
    }

    /** 温和下线前回调：供上层暂停进行中的目标并完成收尾持久化。 */
    @FunctionalInterface
    public interface SleepHook {
        void beforeSleep(UUID uuid, @Nullable ServerBotPlayer bot, SleepMode mode, String reason);
    }

    /**
     * 其他玩家进服/退服回调：只对真人玩家发（服务端角色自己的上下线走交接与下线回调），
     * 供上层向事件流发玩家上线/下线事件。
     */
    @FunctionalInterface
    public interface PresenceHook {
        void onPresence(UUID uuid, @Nullable String playerName, boolean joined);
    }

    /**
     * 与真实服务端世界交互的窄接口：生产环境对接 {@link MinecraftServer}，离线测试使用内存替身。
     */
    interface WorldSeat {
        boolean isRealPlayerOnline(UUID uuid);

        @Nullable ServerBotPlayer spawnBot(GameProfile profile, WakeOptions options,
                                           Consumer<Component> onExternalDisconnect);

        void saveAndRemoveBot(UUID uuid, @Nullable ServerBotPlayer bot);

        void tickBot(UUID uuid, @Nullable ServerBotPlayer bot);

        boolean isBotPresent(UUID uuid, @Nullable ServerBotPlayer bot);

        /** 在唤醒前后台预取角色签名皮肤；waitMillis 大于 0 时仅应在非主线程短暂等待。 */
        default void prepareSkin(UUID uuid, long waitMillis) {}

        /** 停服清理世界接入资源（例如停止后台皮肤拉取线程）。 */
        default void closeSeat() {}
    }

    private static final class AccountSlot {
        private ServerBotState state = ServerBotState.OFFLINE;
        private @Nullable ServerBotPlayer bot;
        private long handoverStartedNanos;
    }

    private final WorldSeat seat;
    private final LongSupplier clockNanos;
    private final long handoverTimeoutNanos;
    private final Map<UUID, AccountSlot> slots = new HashMap<>();
    private final Set<UUID> removingInternally = new HashSet<>();
    private final List<HandoverHook> handoverHooks = new CopyOnWriteArrayList<>();
    private final List<SleepHook> sleepHooks = new CopyOnWriteArrayList<>();
    private final List<PresenceHook> presenceHooks = new CopyOnWriteArrayList<>();

    /** 为真实 Minecraft 服务端创建角色在线态协调器。 */
    public ServerBotRoster(MinecraftServer server) {
        this(new MinecraftWorldSeat(Objects.requireNonNull(server, "server")),
                System::nanoTime, DEFAULT_HANDOVER_TIMEOUT_NANOS);
    }

    ServerBotRoster(WorldSeat seat, LongSupplier clockNanos, long handoverTimeoutNanos) {
        this.seat = Objects.requireNonNull(seat, "seat");
        this.clockNanos = Objects.requireNonNull(clockNanos, "clockNanos");
        this.handoverTimeoutNanos = Math.max(1L, handoverTimeoutNanos);
    }

    /** 登记真人登录抢占前的交接回调（在落盘与移出服务端角色之前同步调用）。 */
    public void addHandoverHook(HandoverHook hook) {
        this.handoverHooks.add(Objects.requireNonNull(hook, "hook"));
    }

    /** 移除已登记的交接回调。 */
    public void removeHandoverHook(HandoverHook hook) {
        this.handoverHooks.remove(hook);
    }

    /** 登记温和下线前的收尾回调。 */
    public void addSleepHook(SleepHook hook) {
        this.sleepHooks.add(Objects.requireNonNull(hook, "hook"));
    }

    /** 移除已登记的下线回调。 */
    public void removeSleepHook(SleepHook hook) {
        this.sleepHooks.remove(hook);
    }

    /** 登记其他玩家进服/退服回调。 */
    public void addPresenceHook(PresenceHook hook) {
        this.presenceHooks.add(Objects.requireNonNull(hook, "hook"));
    }

    /** 移除已登记的其他玩家进服/退服回调。 */
    public void removePresenceHook(PresenceHook hook) {
        this.presenceHooks.remove(hook);
    }

    /** 查询指定账号 UUID 当前的权威在线态。 */
    public synchronized ServerBotState stateOf(UUID uuid) {
        Objects.requireNonNull(uuid, "uuid");
        AccountSlot slot = this.slots.get(uuid);
        if (slot == null) {
            return this.seat.isRealPlayerOnline(uuid) ? ServerBotState.CLIENT_ONLINE : ServerBotState.OFFLINE;
        }
        reconcileTimeoutAndWorld(uuid, slot);
        return slot.state;
    }

    /** 查询指定账号当前在线的服务端角色；不在服务端角色在线态时返回空。 */
    public synchronized Optional<ServerBotPlayer> activeBot(UUID uuid) {
        Objects.requireNonNull(uuid, "uuid");
        AccountSlot slot = this.slots.get(uuid);
        if (slot == null) {
            return Optional.empty();
        }
        reconcileTimeoutAndWorld(uuid, slot);
        if (slot.state != ServerBotState.SERVER_BOT_ONLINE || slot.bot == null) {
            return Optional.empty();
        }
        return Optional.of(slot.bot);
    }

    /** 使用默认视距唤醒指定角色上线。 */
    public WakeResult wake(GameProfile profile) {
        return wake(profile, WakeOptions.defaults());
    }

    /**
     * 唤醒指定角色以服务端角色身份上线：
     * 仅当该账号处于 {@link ServerBotState#OFFLINE} 且无同 UUID 真人在线时才允许拉起。
     */
    public synchronized WakeResult wake(GameProfile profile, WakeOptions options) {
        Objects.requireNonNull(profile, "profile");
        UUID uuid = Objects.requireNonNull(profile.getId(), "profile.id");
        WakeOptions effectiveOptions = options == null ? WakeOptions.defaults() : options;
        AccountSlot slot = this.slots.computeIfAbsent(uuid, ignored -> new AccountSlot());
        reconcileTimeoutAndWorld(uuid, slot);

        // 真人在线时严格拒绝唤醒，不踢真人也不产生双角色。
        if (slot.state == ServerBotState.CLIENT_ONLINE) {
            return new WakeResult(WakeStatus.CLIENT_ONLINE, null, "真人客户端已在线，拒绝唤醒服务端角色");
        }
        if (slot.state == ServerBotState.SERVER_BOT_ONLINE) {
            return new WakeResult(WakeStatus.ALREADY_BOT_ONLINE, slot.bot, "服务端角色已经在线");
        }
        if (slot.state == ServerBotState.HANDING_OVER) {
            return new WakeResult(WakeStatus.HANDING_OVER, null, "角色正在向真人客户端交接，暂不可唤醒");
        }
        try {
            // 同步执行进服流程，加载真实 playerdata 并广播给周围在线玩家。
            ServerBotPlayer spawned = this.seat.spawnBot(profile, effectiveOptions,
                    reason -> onExternalBotDisconnect(uuid));
            slot.bot = spawned;
            slot.state = ServerBotState.SERVER_BOT_ONLINE;
            slot.handoverStartedNanos = 0L;
            return new WakeResult(WakeStatus.SPAWNED, spawned, "服务端角色已上线");
        } catch (RuntimeException failure) {
            slot.bot = null;
            slot.state = ServerBotState.OFFLINE;
            LOG.error("唤醒服务端角色失败（uuid={}）", uuid, failure);
            return new WakeResult(WakeStatus.FAILED, null, "唤醒服务端角色失败：" + failure.getMessage());
        }
    }

    /**
     * 让服务端角色下线并保存完整存档：
     * 温和下线会先触发收尾回调，强制下线则立刻停步落盘并移出玩家列表。
     */
    public synchronized SleepResult sleep(UUID uuid, SleepMode mode, @Nullable String reason) {
        Objects.requireNonNull(uuid, "uuid");
        SleepMode effectiveMode = mode == null ? SleepMode.GRACEFUL : mode;
        String effectiveReason = reason == null ? "" : reason;
        AccountSlot slot = this.slots.get(uuid);
        if (slot == null) {
            ServerBotState current = stateOf(uuid);
            return new SleepResult(false, current, "服务端角色当前不在线");
        }
        reconcileTimeoutAndWorld(uuid, slot);
        if (slot.state != ServerBotState.SERVER_BOT_ONLINE) {
            return new SleepResult(false, slot.state, "当前状态为 " + slot.state.wireName() + "，无需执行服务端角色下线");
        }
        ServerBotPlayer bot = slot.bot;
        if (effectiveMode == SleepMode.GRACEFUL) {
            runSleepHooks(uuid, bot, effectiveMode, effectiveReason);
        }
        removeBotSafely(uuid, bot);
        slot.bot = null;
        slot.state = ServerBotState.OFFLINE;
        slot.handoverStartedNanos = 0L;
        return new SleepResult(true, ServerBotState.OFFLINE, "服务端角色已保存存档并下线");
    }

    /**
     * 真人同 UUID 登录时的原子交接：
     * 切入交接态 -> 触发交接前回调 -> 落盘并移出服务端角色 -> 放行真人客户端加载最新存档。
     *
     * @return 若原本处于服务端角色在线态并完成了交接返回 true；否则返回 false
     */
    public synchronized boolean handoverToRealPlayer(UUID uuid) {
        Objects.requireNonNull(uuid, "uuid");
        AccountSlot slot = this.slots.get(uuid);
        if (slot == null) {
            return false;
        }
        reconcileTimeoutAndWorld(uuid, slot);
        if (slot.state != ServerBotState.SERVER_BOT_ONLINE) {
            return false;
        }
        ServerBotPlayer bot = slot.bot;
        // 先标记交接中，阻断并发唤醒与外部移出钩子把状态误改回离线。
        slot.state = ServerBotState.HANDING_OVER;
        slot.handoverStartedNanos = this.clockNanos.getAsLong();
        runHandoverHooks(uuid, bot);
        removeBotSafely(uuid, bot);
        slot.bot = null;
        return true;
    }

    /** 通知名册该 UUID 的真人客户端已完成入服，状态切为 {@link ServerBotState#CLIENT_ONLINE}，并通知进服回调。 */
    public synchronized void onRealPlayerJoined(UUID uuid, @Nullable String playerName) {
        Objects.requireNonNull(uuid, "uuid");
        AccountSlot slot = this.slots.computeIfAbsent(uuid, ignored -> new AccountSlot());
        slot.bot = null;
        slot.state = ServerBotState.CLIENT_ONLINE;
        slot.handoverStartedNanos = 0L;
        runPresenceHooks(uuid, playerName, true);
    }

    /** 通知名册某名玩家已从玩家列表移除（支持真人退服与服务端角色被外部踢出）。 */
    public synchronized void onPlayerRemoved(ServerPlayer player) {
        Objects.requireNonNull(player, "player");
        onPlayerRemoved(player.getUUID(), player instanceof ServerBotPlayer ? null : player.getGameProfile().getName(),
                player instanceof ServerBotPlayer);
    }

    /**
     * 通知名册指定 UUID 已从玩家列表移除；包内开放便于离线单测验证。
     * 真人玩家状态真正翻回离线时返回 true，供调用方决定是否通知退服回调。
     */
    synchronized boolean onPlayerRemoved(UUID uuid, @Nullable String playerName, boolean wasBot) {
        Objects.requireNonNull(uuid, "uuid");
        // 内部主动执行交接或下线移除时，由外层流程统一收口状态，这里不抢写。
        if (this.removingInternally.contains(uuid)) {
            return false;
        }
        AccountSlot slot = this.slots.get(uuid);
        if (slot == null) {
            return false;
        }
        if (wasBot) {
            if (slot.state == ServerBotState.SERVER_BOT_ONLINE) {
                slot.bot = null;
                slot.state = ServerBotState.OFFLINE;
                slot.handoverStartedNanos = 0L;
                return true;
            }
            return false;
        }
        if (slot.state == ServerBotState.CLIENT_ONLINE || slot.state == ServerBotState.HANDING_OVER) {
            slot.bot = null;
            slot.state = ServerBotState.OFFLINE;
            slot.handoverStartedNanos = 0L;
            runPresenceHooks(uuid, playerName, false);
            return true;
        }
        return false;
    }

    /** 每服务器刻推进全部在线服务端角色的物理步，并巡检外部移除与超时交接。 */
    public synchronized void tick() {
        List<Map.Entry<UUID, AccountSlot>> snapshot = new ArrayList<>(this.slots.entrySet());
        for (Map.Entry<UUID, AccountSlot> entry : snapshot) {
            UUID uuid = entry.getKey();
            AccountSlot slot = entry.getValue();
            reconcileTimeoutAndWorld(uuid, slot);
            if (slot.state == ServerBotState.SERVER_BOT_ONLINE) {
                this.seat.tickBot(uuid, slot.bot);
            }
        }
    }

    /** 后台预取指定角色的签名皮肤（不持名册锁，可在启动或 HTTP 唤醒线程调用，避免阻塞主刻线程）。 */
    public void prepareSkin(UUID uuid, long waitMillis) {
        Objects.requireNonNull(uuid, "uuid");
        this.seat.prepareSkin(uuid, waitMillis);
    }

    /** 停服清理：对所有仍在线的服务端角色执行强制落盘下线，并关闭皮肤预取线程。 */
    public synchronized void shutdownAll() {
        List<UUID> active = new ArrayList<>();
        for (Map.Entry<UUID, AccountSlot> entry : this.slots.entrySet()) {
            if (entry.getValue().state == ServerBotState.SERVER_BOT_ONLINE) {
                active.add(entry.getKey());
            }
        }
        for (UUID uuid : active) {
            sleep(uuid, SleepMode.FORCE, "server_shutdown");
        }
        this.seat.closeSeat();
    }

    private void onExternalBotDisconnect(UUID uuid) {
        synchronized (this) {
            if (this.removingInternally.contains(uuid)) {
                return;
            }
            AccountSlot slot = this.slots.get(uuid);
            if (slot == null || slot.state != ServerBotState.SERVER_BOT_ONLINE) {
                return;
            }
            ServerBotPlayer bot = slot.bot;
            removeBotSafely(uuid, bot);
            slot.bot = null;
            slot.state = ServerBotState.OFFLINE;
            slot.handoverStartedNanos = 0L;
        }
    }

    private void removeBotSafely(UUID uuid, @Nullable ServerBotPlayer bot) {
        this.removingInternally.add(uuid);
        try {
            this.seat.saveAndRemoveBot(uuid, bot);
        } finally {
            this.removingInternally.remove(uuid);
        }
    }

    private void runHandoverHooks(UUID uuid, @Nullable ServerBotPlayer bot) {
        for (HandoverHook hook : this.handoverHooks) {
            try {
                hook.beforeHandover(uuid, bot);
            } catch (RuntimeException failure) {
                // 单个交接前回调失败不得阻断落盘与真人登录放行。
                LOG.warn("执行服务端角色交接前回调失败（uuid={}）", uuid, failure);
            }
        }
    }

    private void runSleepHooks(UUID uuid, @Nullable ServerBotPlayer bot, SleepMode mode, String reason) {
        for (SleepHook hook : this.sleepHooks) {
            try {
                hook.beforeSleep(uuid, bot, mode, reason);
            } catch (RuntimeException failure) {
                LOG.warn("执行服务端角色下线前回调失败（uuid={}）", uuid, failure);
            }
        }
    }

    private void runPresenceHooks(UUID uuid, @Nullable String playerName, boolean joined) {
        for (PresenceHook hook : this.presenceHooks) {
            try {
                hook.onPresence(uuid, playerName, joined);
            } catch (RuntimeException failure) {
                LOG.warn("执行玩家上下线回调失败（uuid={}）", uuid, failure);
            }
        }
    }

    private void reconcileTimeoutAndWorld(UUID uuid, AccountSlot slot) {
        if (slot.state == ServerBotState.HANDING_OVER) {
            long elapsed = this.clockNanos.getAsLong() - slot.handoverStartedNanos;
            if (elapsed >= this.handoverTimeoutNanos) {
                slot.bot = null;
                slot.handoverStartedNanos = 0L;
                slot.state = this.seat.isRealPlayerOnline(uuid)
                        ? ServerBotState.CLIENT_ONLINE
                        : ServerBotState.OFFLINE;
            }
            return;
        }
        if (slot.state == ServerBotState.SERVER_BOT_ONLINE && !this.seat.isBotPresent(uuid, slot.bot)) {
            slot.bot = null;
            slot.state = this.seat.isRealPlayerOnline(uuid)
                    ? ServerBotState.CLIENT_ONLINE
                    : ServerBotState.OFFLINE;
            return;
        }
        if (slot.state == ServerBotState.OFFLINE && this.seat.isRealPlayerOnline(uuid)) {
            slot.state = ServerBotState.CLIENT_ONLINE;
        } else if (slot.state == ServerBotState.CLIENT_ONLINE && !this.seat.isRealPlayerOnline(uuid)) {
            slot.state = ServerBotState.OFFLINE;
        }
    }

    /** 生产环境的世界接入实现：通过原版 PlayerList 加载存档、加入世界与同步落盘移出。 */
    private static final class MinecraftWorldSeat implements WorldSeat {
        private final MinecraftServer server;
        private final ServerBotSkins skins;

        private MinecraftWorldSeat(MinecraftServer server) {
            this.server = server;
            this.skins = ServerBotSkins.forServer(server);
        }

        @Override
        public boolean isRealPlayerOnline(UUID uuid) {
            ServerPlayer existing = this.server.getPlayerList().getPlayer(uuid);
            return existing != null && !(existing instanceof ServerBotPlayer);
        }

        @Override
        public ServerBotPlayer spawnBot(GameProfile profile, WakeOptions options,
                                        Consumer<Component> onExternalDisconnect) {
            GameProfile resolved = resolveProfile(profile);
            int effectiveViewDistance = ServerBotPlayer.clampViewDistance(this.server, options.viewDistance());
            ServerBotConnection connection = new ServerBotConnection();
            ServerBotPlayer bot = new ServerBotPlayer(
                    this.server,
                    this.server.overworld(),
                    resolved,
                    effectiveViewDistance,
                    options.feedbackSink()
            );
            CommonListenerCookie cookie = new CommonListenerCookie(
                    resolved,
                    0,
                    ServerBotPlayer.defaultClientOptions(effectiveViewDistance),
                    false
            );
            // 经原版 placeNewPlayer 入服：自动读取 world/playerdata/<uuid>.dat、恢复维度坐标并广播给周围玩家。
            this.server.getPlayerList().placeNewPlayer(connection, bot, cookie);
            if (bot.connection instanceof ServerBotPacketListener botListener) {
                botListener.setOnDisconnectRequested(onExternalDisconnect);
            }
            return bot;
        }

        @Override
        public void saveAndRemoveBot(UUID uuid, @Nullable ServerBotPlayer bot) {
            if (bot == null) {
                return;
            }
            bot.moveInput().clearAll();
            // 原版 PlayerList.remove 内部先执行 save(player) 写入完整 playerdata，再同步移出世界与在线名单。
            if (this.server.getPlayerList().getPlayer(uuid) == bot || !bot.isRemoved()) {
                this.server.getPlayerList().remove(bot);
            }
            if (bot.connection instanceof ServerBotPacketListener botListener) {
                botListener.closeLoopback();
            }
        }

        @Override
        public void tickBot(UUID uuid, @Nullable ServerBotPlayer bot) {
            if (bot != null) {
                bot.drivePhysicsIfNeeded();
            }
        }

        @Override
        public boolean isBotPresent(UUID uuid, @Nullable ServerBotPlayer bot) {
            if (bot == null || bot.isRemoved()) {
                return false;
            }
            return this.server.getPlayerList().getPlayer(uuid) == bot;
        }

        @Override
        public void prepareSkin(UUID uuid, long waitMillis) {
            if (waitMillis <= 0L) {
                this.skins.prefetch(uuid, null);
            } else {
                this.skins.awaitPrefetch(uuid, waitMillis);
            }
        }

        @Override
        public void closeSeat() {
            this.skins.close();
        }

        private GameProfile resolveProfile(GameProfile requested) {
            GameProfile base = requested;
            GameProfileCache cache = this.server.getProfileCache();
            if (cache != null) {
                Optional<GameProfile> cached = cache.get(requested.getId());
                if (cached.isPresent()) {
                    GameProfile found = cached.get();
                    if (!found.getProperties().isEmpty() || requested.getName() == null || requested.getName().isBlank()) {
                        base = found;
                    }
                }
            }
            // 原版 usercache.json 不存 textures，优先合并已缓存的签名皮肤；未命中时后台拉取并在到达后刷新外观。
            GameProfile withSkin = this.skins.applyCachedTextures(base);
            if (withSkin.getProperties().get(ServerBotSkins.TEXTURES_PROPERTY).isEmpty()) {
                UUID uuid = withSkin.getId();
                this.skins.prefetch(uuid, textures -> refreshOnlineBotSkin(uuid, textures));
            }
            return withSkin;
        }

        // 后台拉到签名皮肤后切回服务端主线程写入在线角色档案并广播玩家列表刷新包，让附近玩家及时看到真实皮肤。
        private void refreshOnlineBotSkin(UUID uuid, List<Property> textures) {
            this.server.execute(() -> {
                ServerPlayer player = this.server.getPlayerList().getPlayer(uuid);
                if (!(player instanceof ServerBotPlayer bot) || bot.isRemoved()) {
                    return;
                }
                if (!bot.getGameProfile().getProperties().get(ServerBotSkins.TEXTURES_PROPERTY).isEmpty()) {
                    return;
                }
                bot.getGameProfile().getProperties().putAll(ServerBotSkins.TEXTURES_PROPERTY, textures);
                this.server.getPlayerList().broadcastAll(new ClientboundPlayerInfoRemovePacket(List.of(uuid)));
                this.server.getPlayerList().broadcastAll(ClientboundPlayerInfoUpdatePacket.createPlayerInitializing(List.of(bot)));
            });
        }
    }
}
