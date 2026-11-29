// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import com.mojang.authlib.GameProfile;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.GameProfileCache;
import org.jetbrains.annotations.Nullable;
import org.maiwithu.maicraft.kernel.event.RuntimeMode;
import org.maiwithu.maicraft.kernel.event.SessionHandoverFacts;
import org.maiwithu.maicraft.kernel.event.SessionStartedFacts;
import org.maiwithu.maicraft.kernel.event.StoredEventJournal;
import org.maiwithu.maicraft.kernel.event.TaskEvent;
import org.maiwithu.maicraft.kernel.event.TaskEventLog;
import org.maiwithu.maicraft.server.bot.ServerBotPacketListener;
import org.maiwithu.maicraft.server.bot.ServerBotPlayer;
import org.maiwithu.maicraft.server.bot.ServerBotRoster;
import org.maiwithu.maicraft.server.bot.ServerBotState;
import org.maiwithu.maicraft.server.control.ServerBotConfig;
import org.maiwithu.maicraft.server.control.ServerBotControlHost;
import org.maiwithu.maicraft.server.control.ServerBotGuardrail;
import org.maiwithu.maicraft.server.control.ServerBotGuardrail.DenyReason;
import org.maiwithu.maicraft.server.control.ServerBotGuardrail.SessionCheck;
import org.maiwithu.maicraft.server.control.ServerBotGuardrail.WakeEvaluation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 服务端角色控制宿主实现：把 {@code /control/*} 与 {@code /mai bot} 的状态查询、唤醒、休眠与安全策略更新
 * 安全派发到服务端主线程执行，维护会话起止、空闲计时、持久化事件日志写入与同趟防重交接收尾。
 */
public final class ServerBotHost implements ServerBotControlHost {
    private static final Logger LOG = LoggerFactory.getLogger(ServerBotHost.class);

    /** HTTP 线程切回服务端主线程等待执行的默认超时毫秒数。 */
    static final long SERVER_THREAD_TIMEOUT_MILLIS = 10_000L;
    private static final String DEFAULT_DIMENSION = "minecraft:overworld";
    private static final String DEFAULT_BOT_NAME = "MaiCraftBot";
    private static final String RUNTIME_MODE_SERVER_BOT = "server_bot";
    private static final String RUNTIME_MODE_CLIENT = "client";

    private final ServerAccess access;
    private final String worldKey;
    private final @Nullable StoredEventJournal journal;
    private final Clock clock;
    private final ServerBotRoster.SleepHook sleepHook;
    private final ServerBotRoster.HandoverHook handoverHook;

    private volatile ServerBotConfig config;
    private volatile Supplier<String> activeGoalSummarySupplier = () -> null;
    private volatile @Nullable ServerBotPacketListener.FeedbackSink feedbackListener;
    private volatile @Nullable Consumer<TaskEvent> sessionEventListener;
    private volatile @Nullable UUID resolvedConfiguredUuid;
    // 主线程更新会话引用、HTTP/MCP 虚拟线程经 recordActivity() 并发读取，需 volatile 保证安全发布与可见性。
    private volatile @Nullable ActiveSession activeSession;

    /** 角色或真人在世界中的位置与身份快照，供只读状态查询复用。 */
    record PlayerLocation(String dimension, Coordinates position, @Nullable String playerName) {}

    /** 与真实服务端世界交互的窄接缝：生产环境绑定 {@link MinecraftServer}，离线测试使用内存替身。 */
    interface ServerAccess {
        boolean isSameThread();

        <T> T submitToServerThread(Supplier<T> work, long timeoutMillis);

        double currentTps();

        Optional<GameProfile> resolveProfile(@Nullable UUID configuredUuid, String configuredName);

        ServerBotState stateOf(UUID uuid);

        Optional<PlayerLocation> onlinePlayerLocation(UUID uuid, ServerBotState state);

        ServerBotRoster.WakeResult wakeBot(GameProfile profile, int viewDistance,
                                           ServerBotPacketListener.FeedbackSink feedbackSink);

        ServerBotRoster.SleepResult sleepBot(UUID uuid, ServerBotRoster.SleepMode mode, String reason);

        void addSleepHook(ServerBotRoster.SleepHook hook);

        void removeSleepHook(ServerBotRoster.SleepHook hook);

        void addHandoverHook(ServerBotRoster.HandoverHook hook);

        void removeHandoverHook(ServerBotRoster.HandoverHook hook);

        void saveConfig(ServerBotConfig updatedConfig) throws IOException;
    }

    /** 基于真实 Minecraft 服务端实例构造控制宿主并挂接下线与交接回调。 */
    public static ServerBotHost forServer(MinecraftServer server, ServerBotRoster roster, ServerBotConfig config,
                                          Path configDirectory, String worldKey,
                                          @Nullable StoredEventJournal journal, Clock clock) {
        Objects.requireNonNull(server, "server");
        Objects.requireNonNull(roster, "roster");
        Objects.requireNonNull(configDirectory, "configDirectory");
        ServerAccess access = new MinecraftServerAccess(server, roster, configDirectory);
        return new ServerBotHost(access, config, worldKey, journal, clock);
    }

    ServerBotHost(ServerAccess access, ServerBotConfig config, String worldKey,
                  @Nullable StoredEventJournal journal, Clock clock) {
        this.access = Objects.requireNonNull(access, "access");
        this.config = Objects.requireNonNull(config, "config");
        this.worldKey = Objects.requireNonNull(worldKey, "worldKey");
        this.journal = journal;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.sleepHook = this::onBeforeSleep;
        this.handoverHook = this::onBeforeHandover;
        this.access.addSleepHook(this.sleepHook);
        this.access.addHandoverHook(this.handoverHook);
        if (this.config.characterUuid() != null) {
            this.resolvedConfiguredUuid = this.config.characterUuid();
        } else if (this.access.isSameThread()) {
            configuredProfile();
        }
    }

    /** 根据服务端平均每刻耗时纳秒换算实时 TPS（上限 20.0）。 */
    static double computeTps(long averageTickTimeNanos) {
        if (averageTickTimeNanos <= 0L) return 20.0;
        return Math.min(20.0, 1_000_000_000.0 / Math.max(50_000_000.0, (double) averageTickTimeNanos));
    }

    /** 存档尚无持久化世界编号时，用归一化存档根路径的 SHA-256（64 位小写十六进制）作为兜底世界键。 */
    static String fallbackWorldKey(Path worldRoot) {
        String normalized = Objects.requireNonNull(worldRoot, "worldRoot").toAbsolutePath().normalize().toString();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(normalized.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("缺少 SHA-256 摘要算法", impossible);
        }
    }

    @Override
    public boolean isEnabled() {
        return config.enabled();
    }

    @Override
    public StatusSnapshot status() {
        return runOnServerThread(this::readStatusOnServerThread);
    }

    @Override
    public WakeResult wake(WakeRequest request) {
        Objects.requireNonNull(request, "request");
        return runOnServerThread(() -> wakeOnServerThread(request));
    }

    @Override
    public SleepResult sleep(SleepRequest request) {
        Objects.requireNonNull(request, "request");
        return runOnServerThread(() -> sleepOnServerThread(request));
    }

    @Override
    public ServerBotGuardrail guardrail() {
        return config.guardrail();
    }

    @Override
    public ServerBotGuardrail updateGuardrail(ServerBotGuardrail next) {
        Objects.requireNonNull(next, "guardrail");
        return runOnServerThread(() -> updateGuardrailOnServerThread(next));
    }

    /** 刷新当前在线服务端角色的最近活动时间；供后续 MCP 工具调用时重置空闲自动休眠倒计时。 */
    public void recordActivity() {
        ActiveSession session = this.activeSession;
        if (session != null) {
            session.lastActivityAt = clock.instant();
        }
    }

    /** 登记当前活跃目标摘要读取口；供后续接入目标运行表时向状态快照提供实时摘要。 */
    public void setActiveGoalSummarySupplier(@Nullable Supplier<String> supplier) {
        this.activeGoalSummarySupplier = supplier == null ? () -> null : supplier;
    }

    /** 登记服务端角色消息反馈转发口（系统消息、玩家聊天与动作栏提示），在唤醒挂入环回连接时同步触发。 */
    public void setFeedbackListener(@Nullable ServerBotPacketListener.FeedbackSink listener) {
        this.feedbackListener = listener;
    }

    /** 登记会话起止事件转发口，使 {@code events(topic="self")} 与持久化事件日志共用同一份事件语义。 */
    void setSessionEventListener(@Nullable Consumer<TaskEvent> listener) {
        this.sessionEventListener = listener;
    }

    /**
     * 读取配置角色的权威 UUID：优先取活跃会话 UUID，其次在主线程经 ProfileCache 解析并缓存，
     * 跨线程读缓存值，避免正版服仅填 {@code characterName} 时误退化为离线 UUID。
     */
    Optional<UUID> configuredUuid() {
        ActiveSession session = this.activeSession;
        if (session != null) {
            return Optional.of(session.playerUuid);
        }
        if (access.isSameThread()) {
            Optional<GameProfile> resolved = configuredProfile();
            if (resolved.isPresent()) {
                return Optional.of(resolved.get().getId());
            }
        }
        UUID cached = this.resolvedConfiguredUuid;
        if (cached != null) {
            return Optional.of(cached);
        }
        ServerBotConfig current = this.config;
        if (current.characterUuid() != null) {
            return Optional.of(current.characterUuid());
        }
        String trimmed = current.characterName() == null ? "" : current.characterName().trim();
        return trimmed.isEmpty() ? Optional.empty() : Optional.of(UUIDUtil.createOfflinePlayerUUID(trimmed));
    }

    /** 快速读取配置角色当前的权威在线态；未配置角色身份时返回 OFFLINE。 */
    ServerBotState currentOnlineState() {
        Optional<UUID> uuid = configuredUuid();
        return uuid.map(access::stateOf).orElse(ServerBotState.OFFLINE);
    }

    /** 当前生效的服务端角色配置快照。 */
    public ServerBotConfig config() {
        return config;
    }

    /** 当前存档使用的世界键。 */
    public String worldKey() {
        return worldKey;
    }

    /** 当前绑定的持久化事件日志（初始化失败降级时可能为 null）。 */
    public @Nullable StoredEventJournal journal() {
        return journal;
    }

    /** 在服务端主线程每 20 刻巡检一次运行中会话：命中时段外、超最长时长或空闲超时即自动温和休眠。 */
    void checkRunningSession() {
        if (!isEnabled()) return;
        ActiveSession session = this.activeSession;
        if (session == null) return;
        if (access.stateOf(session.playerUuid) != ServerBotState.SERVER_BOT_ONLINE) {
            this.activeSession = null;
            return;
        }
        SessionCheck check = config.guardrail().evaluateRunningSession(
                clock.instant(), session.startedAt, session.lastActivityAt,
                session.effectiveDurationSeconds, session.effectiveIdleTimeoutSeconds);
        if (check.shouldSleep()) {
            LOG.info("服务端角色触发自动休眠（{}）：{}", check.trigger(), check.reason());
            sleepOnServerThread(new SleepRequest(SleepMode.GRACEFUL, check.reason()));
        }
    }

    /** 停服前在主线程为仍在进行的会话写入一次交接事件，避免强制下线遗漏收尾记录。 */
    void onServerStopping() {
        ActiveSession session = this.activeSession;
        if (session == null) return;
        finishSessionOnce(session.playerUuid, null, "服务器关闭");
        this.activeSession = null;
    }

    /** 卸载名册钩子，供运行现场关闭与测试收尾调用。 */
    void detachHooks() {
        access.removeSleepHook(sleepHook);
        access.removeHandoverHook(handoverHook);
    }

    /** 若当前配置角色正以服务端角色在线，则强制下线该角色（不波及同服其他角色）。 */
    void sleepConfiguredBotIfOnline(String reason) {
        Optional<GameProfile> profile = configuredProfile();
        if (profile.isEmpty()) return;
        UUID uuid = profile.get().getId();
        if (access.stateOf(uuid) == ServerBotState.SERVER_BOT_ONLINE) {
            finishSessionOnce(uuid, null, reason);
            access.sleepBot(uuid, ServerBotRoster.SleepMode.FORCE, reason);
            this.activeSession = null;
        }
    }

    // 跨线程防死锁：已在服务端主线程时直接执行，HTTP 虚拟线程等外部线程通过 submit 切回主线程执行。
    private <T> T runOnServerThread(Supplier<T> work) {
        if (access.isSameThread()) {
            return work.get();
        }
        return access.submitToServerThread(work, SERVER_THREAD_TIMEOUT_MILLIS);
    }

    private StatusSnapshot readStatusOnServerThread() {
        ServerBotConfig currentConfig = this.config;
        double tps = access.currentTps();
        Optional<GameProfile> resolved = configuredProfile();
        if (resolved.isEmpty()) {
            return new StatusSnapshot(OnlineState.OFFLINE, worldKey, null, null, null,
                    tps, null, null, null, null, currentConfig.guardrail(), null, null, null);
        }
        GameProfile profile = resolved.get();
        UUID uuid = profile.getId();
        ServerBotState botState = access.stateOf(uuid);
        OnlineState onlineState = mapOnlineState(botState);
        Optional<PlayerLocation> location = access.onlinePlayerLocation(uuid, botState);
        String name = location.map(PlayerLocation::playerName).filter(n -> !n.isBlank()).orElse(profile.getName());
        String runtimeMode = runtimeModeOf(botState);
        ActiveSession session = botState == ServerBotState.SERVER_BOT_ONLINE ? activeSessionFor(uuid) : null;
        Instant startedAt = session == null ? null : session.startedAt;
        Instant lastActivityAt = session == null ? null : session.lastActivityAt;
        Long remainingDuration = null;
        Long remainingIdle = null;
        if (session != null) {
            SessionCheck check = currentConfig.guardrail().evaluateRunningSession(
                    clock.instant(), session.startedAt, session.lastActivityAt,
                    session.effectiveDurationSeconds, session.effectiveIdleTimeoutSeconds);
            remainingDuration = check.remainingDurationSeconds();
            remainingIdle = check.remainingIdleSeconds();
        }
        String goalSummary = botState == ServerBotState.SERVER_BOT_ONLINE ? readGoalSummary() : null;
        return new StatusSnapshot(
                onlineState,
                worldKey,
                location.map(PlayerLocation::dimension).orElse(null),
                location.map(PlayerLocation::position).orElse(null),
                goalSummary,
                tps,
                startedAt,
                lastActivityAt,
                remainingDuration,
                remainingIdle,
                currentConfig.guardrail(),
                runtimeMode,
                name,
                uuid);
    }

    private WakeResult wakeOnServerThread(WakeRequest request) {
        if (!isEnabled()) {
            return new WakeResult(WakeStatus.DISABLED, "服务端角色未启用", readStatusOnServerThread(), null, null);
        }
        Optional<GameProfile> resolved = configuredProfile();
        if (resolved.isEmpty()) {
            return new WakeResult(WakeStatus.INVALID_REQUEST,
                    "未在配置中指定服务端角色身份（characterUuid 或 characterName），请先完善 config/maicraft-server.json",
                    readStatusOnServerThread(), null, null);
        }
        GameProfile profile = resolved.get();
        UUID uuid = profile.getId();
        ServerBotState currentState = access.stateOf(uuid);
        if (currentState == ServerBotState.CLIENT_ONLINE) {
            return new WakeResult(WakeStatus.CLIENT_ONLINE, "真人客户端正使用该角色在线，禁止唤醒服务端角色",
                    readStatusOnServerThread(), null, null);
        }
        if (currentState == ServerBotState.HANDING_OVER) {
            return new WakeResult(WakeStatus.HANDING_OVER, "角色正在交接状态，请稍后再试",
                    readStatusOnServerThread(), null, null);
        }
        if (currentState == ServerBotState.SERVER_BOT_ONLINE) {
            ActiveSession existing = activeSessionFor(uuid);
            return new WakeResult(WakeStatus.ALREADY_ONLINE, "服务端角色已经在线", readStatusOnServerThread(),
                    existing == null ? null : existing.effectiveDurationSeconds,
                    existing == null ? null : existing.effectiveIdleTimeoutSeconds);
        }
        WakeEvaluation evaluation;
        try {
            evaluation = config.guardrail().evaluateWake(
                    clock.instant(), access.currentTps(), request.durationSeconds(), request.idleTimeoutSeconds());
        } catch (IllegalArgumentException invalid) {
            return new WakeResult(WakeStatus.INVALID_REQUEST, invalid.getMessage(),
                    readStatusOnServerThread(), null, null);
        }
        if (!evaluation.allowed()) {
            WakeStatus denied = evaluation.denyReason() == DenyReason.OUTSIDE_ALLOWED_WINDOW
                    ? WakeStatus.OUTSIDE_ALLOWED_WINDOW
                    : WakeStatus.LOW_TPS;
            return new WakeResult(denied, evaluation.message(), readStatusOnServerThread(), null, null);
        }
        return spawnAndRecordSession(profile, request, evaluation);
    }

    private WakeResult spawnAndRecordSession(GameProfile profile, WakeRequest request, WakeEvaluation evaluation) {
        AtomicInteger chatCounter = new AtomicInteger();
        ServerBotPacketListener.FeedbackSink feedbackSink = new ServerBotPacketListener.FeedbackSink() {
            @Override public void onSystemChat(Component content, boolean overlay) {
                if (!overlay) chatCounter.incrementAndGet();
                ServerBotPacketListener.FeedbackSink listener = feedbackListener;
                if (listener != null) listener.onSystemChat(content, overlay);
            }

            @Override public void onPlayerChat(UUID sender, Component content) {
                chatCounter.incrementAndGet();
                ServerBotPacketListener.FeedbackSink listener = feedbackListener;
                if (listener != null) listener.onPlayerChat(sender, content);
            }

            @Override public void onActionBar(Component text) {
                ServerBotPacketListener.FeedbackSink listener = feedbackListener;
                if (listener != null) listener.onActionBar(text);
            }

            @Override public void onEntityAdded(int entityId) {
                ServerBotPacketListener.FeedbackSink listener = feedbackListener;
                if (listener != null) listener.onEntityAdded(entityId);
            }

            @Override public void onEntitySynced(int entityId) {
                ServerBotPacketListener.FeedbackSink listener = feedbackListener;
                if (listener != null) listener.onEntitySynced(entityId);
            }

            @Override public void onTakeItemEntity(ClientboundTakeItemEntityPacket packet) {
                ServerBotPacketListener.FeedbackSink listener = feedbackListener;
                if (listener != null) listener.onTakeItemEntity(packet);
            }
        };
        ServerBotRoster.WakeResult spawned = access.wakeBot(profile, config.botViewDistance(), feedbackSink);
        return switch (spawned.status()) {
            case SPAWNED -> {
                Instant now = clock.instant();
                String dimension = dimensionOf(spawned.bot(), profile.getId());
                ActiveSession session = new ActiveSession(profile.getId(), now, now,
                        evaluation.effectiveDurationSeconds(), evaluation.effectiveIdleTimeoutSeconds(),
                        dimension, chatCounter);
                this.activeSession = session;
                recordSessionStarted(profile.getId(), dimension, request.reason());
                yield new WakeResult(WakeStatus.WOKEN, "服务端角色已上线", readStatusOnServerThread(),
                        evaluation.effectiveDurationSeconds(), evaluation.effectiveIdleTimeoutSeconds());
            }
            case ALREADY_BOT_ONLINE -> new WakeResult(WakeStatus.ALREADY_ONLINE, spawned.message(),
                    readStatusOnServerThread(), null, null);
            case CLIENT_ONLINE -> new WakeResult(WakeStatus.CLIENT_ONLINE, spawned.message(),
                    readStatusOnServerThread(), null, null);
            case HANDING_OVER -> new WakeResult(WakeStatus.HANDING_OVER, spawned.message(),
                    readStatusOnServerThread(), null, null);
            case FAILED -> throw new IllegalStateException(spawned.message());
        };
    }

    private SleepResult sleepOnServerThread(SleepRequest request) {
        if (!isEnabled()) {
            return new SleepResult(SleepStatus.DISABLED, "服务端角色未启用", null);
        }
        Optional<GameProfile> resolved = configuredProfile();
        if (resolved.isEmpty()) {
            return new SleepResult(SleepStatus.ALREADY_OFFLINE, "服务端角色当前不在线", null);
        }
        UUID uuid = resolved.get().getId();
        ServerBotState currentState = access.stateOf(uuid);
        if (currentState == ServerBotState.HANDING_OVER) {
            return new SleepResult(SleepStatus.HANDING_OVER, "角色正在向真人客户端交接，请稍候", null);
        }
        if (currentState != ServerBotState.SERVER_BOT_ONLINE) {
            this.activeSession = null;
            return new SleepResult(SleepStatus.ALREADY_OFFLINE, "服务端角色当前不在线", null);
        }
        String effectiveReason = request.reason().isEmpty() ? "请求休眠下线" : request.reason();
        ServerBotRoster.SleepMode rosterMode = request.mode() == SleepMode.FORCE
                ? ServerBotRoster.SleepMode.FORCE
                : ServerBotRoster.SleepMode.GRACEFUL;
        // 强制下线时底层名册不调用温和下线回调，因此先在主线程落盘一次交接事件，再执行移出。
        SessionSummary summary = request.mode() == SleepMode.FORCE
                ? finishSessionOnce(uuid, null, effectiveReason)
                : null;
        ServerBotRoster.SleepResult slept = access.sleepBot(uuid, rosterMode, effectiveReason);
        if (!slept.slept()) {
            if (slept.state() == ServerBotState.HANDING_OVER) {
                return new SleepResult(SleepStatus.HANDING_OVER, slept.message(), null);
            }
            return new SleepResult(SleepStatus.ALREADY_OFFLINE, slept.message(), null);
        }
        // 温和下线正常已在回调中发出交接事件；这里按同一防重标记取回或兜底补齐摘要。
        SessionSummary finalSummary = summary != null ? summary : finishSessionOnce(uuid, null, effectiveReason);
        this.activeSession = null;
        return new SleepResult(SleepStatus.SLEPT, slept.message(), finalSummary);
    }

    private ServerBotGuardrail updateGuardrailOnServerThread(ServerBotGuardrail next) {
        ServerBotConfig updated = config.withGuardrail(next);
        try {
            access.saveConfig(updated);
        } catch (IOException failure) {
            throw new UncheckedIOException("保存服务端安全策略失败", failure);
        }
        this.config = updated;
        // 运行中的会话同步按更严格的新上限收口，保证策略修改立即生效。
        ActiveSession session = this.activeSession;
        if (session != null) {
            session.effectiveDurationSeconds = Math.min(
                    session.effectiveDurationSeconds, next.maxSessionDurationSeconds());
            session.effectiveIdleTimeoutSeconds = Math.min(
                    session.effectiveIdleTimeoutSeconds, next.idleTimeoutSeconds());
        }
        return updated.guardrail();
    }

    private void onBeforeSleep(UUID uuid, @Nullable ServerBotPlayer bot,
                               ServerBotRoster.SleepMode mode, String reason) {
        String effectiveReason = reason == null || reason.isBlank() ? "请求休眠下线" : reason;
        finishSessionOnce(uuid, bot, effectiveReason);
    }

    private void onBeforeHandover(UUID uuid, @Nullable ServerBotPlayer bot) {
        finishSessionOnce(uuid, bot, "真人客户端登录接管");
        ActiveSession session = this.activeSession;
        if (session != null && session.playerUuid.equals(uuid)) {
            this.activeSession = null;
        }
    }

    // 同一趟会话无论经温和休眠、强制休眠、自动巡检、真人交接还是停服收尾，均只发出一次 session_handover 事件。
    private SessionSummary finishSessionOnce(UUID uuid, @Nullable ServerBotPlayer bot, String reason) {
        ActiveSession session = activeSessionFor(uuid);
        Instant now = clock.instant();
        if (session == null) {
            return new SessionSummary(now, now, reason, List.of(), List.of(), List.of(), 0);
        }
        if (session.handoverEmitted && session.summary != null) {
            return session.summary;
        }
        session.handoverEmitted = true;
        String dimension = dimensionOf(bot, uuid);
        session.lastDimension = dimension;
        SessionSummary summary = new SessionSummary(
                session.startedAt,
                now,
                reason,
                List.of(),
                List.of(),
                List.of(),
                session.recentChatCount.get());
        session.summary = summary;
        recordSessionHandover(uuid, dimension, reason, summary);
        return summary;
    }

    private void recordSessionStarted(UUID uuid, String dimension, String rawReason) {
        String reason = rawReason == null || rawReason.isBlank() ? "唤醒服务端角色" : rawReason;
        String summary = "服务端角色已上线：" + reason;
        SessionStartedFacts facts = new SessionStartedFacts(
                worldKey, dimension, RuntimeMode.SERVER_BOT, uuid.toString(), reason, summary);
        TaskEvent event = new TaskEvent(1L, TaskEvent.Kind.SESSION_STARTED, TaskEventLog.NO_GOAL,
                summary, null, null, List.of(), facts);
        if (journal != null) {
            appendJournalSafely(event);
        }
        notifySessionEventListener(event);
    }

    private void recordSessionHandover(UUID uuid, String dimension, String reason, SessionSummary summary) {
        String headline = "服务端角色结束会话：" + reason;
        SessionHandoverFacts facts = new SessionHandoverFacts(
                worldKey,
                dimension,
                RuntimeMode.SERVER_BOT,
                uuid.toString(),
                reason,
                headline,
                summary.completedGoals(),
                summary.changedLandmarks(),
                summary.changedBuildings(),
                summary.recentChatCount());
        TaskEvent event = new TaskEvent(1L, TaskEvent.Kind.SESSION_HANDOVER, TaskEventLog.NO_GOAL,
                headline, null, null, List.of(), facts);
        if (journal != null) {
            appendJournalSafely(event);
        }
        notifySessionEventListener(event);
    }

    private void notifySessionEventListener(TaskEvent event) {
        Consumer<TaskEvent> listener = this.sessionEventListener;
        if (listener == null) return;
        try {
            listener.accept(event);
        } catch (RuntimeException failure) {
            LOG.warn("转发服务端会话事件到内存事件流失败（{}）", event.kind(), failure);
        }
    }

    private void appendJournalSafely(TaskEvent event) {
        try {
            journal.appendTaskEvent(event);
        } catch (RuntimeException failure) {
            // 事件落盘异常只记日志，不阻断服务端角色上线、休眠或真人登录交接。
            LOG.warn("写入持久化事件日志失败（{}）", event.kind(), failure);
        }
    }

    private Optional<GameProfile> configuredProfile() {
        ServerBotConfig current = this.config;
        Optional<GameProfile> resolved = access.resolveProfile(current.characterUuid(), current.characterName());
        this.resolvedConfiguredUuid = resolved.map(GameProfile::getId).orElse(null);
        return resolved;
    }

    private @Nullable ActiveSession activeSessionFor(UUID uuid) {
        ActiveSession session = this.activeSession;
        return session != null && session.playerUuid.equals(uuid) ? session : null;
    }

    private String dimensionOf(@Nullable ServerBotPlayer bot, UUID uuid) {
        if (bot != null && bot.serverLevel() != null) {
            return bot.serverLevel().dimension().location().toString();
        }
        Optional<PlayerLocation> location = access.onlinePlayerLocation(uuid, ServerBotState.SERVER_BOT_ONLINE);
        if (location.isPresent() && location.get().dimension() != null) {
            return location.get().dimension();
        }
        ActiveSession session = activeSessionFor(uuid);
        return session != null && session.lastDimension != null ? session.lastDimension : DEFAULT_DIMENSION;
    }

    private @Nullable String readGoalSummary() {
        try {
            String summary = activeGoalSummarySupplier.get();
            return summary == null || summary.isBlank() ? null : summary;
        } catch (RuntimeException failure) {
            LOG.warn("读取活跃目标摘要失败", failure);
            return null;
        }
    }

    private static OnlineState mapOnlineState(ServerBotState state) {
        return switch (state) {
            case OFFLINE -> OnlineState.OFFLINE;
            case CLIENT_ONLINE -> OnlineState.CLIENT_ONLINE;
            case SERVER_BOT_ONLINE -> OnlineState.SERVER_BOT_ONLINE;
            case HANDING_OVER -> OnlineState.HANDING_OVER;
        };
    }

    private static @Nullable String runtimeModeOf(ServerBotState state) {
        return switch (state) {
            case SERVER_BOT_ONLINE -> RUNTIME_MODE_SERVER_BOT;
            case CLIENT_ONLINE -> RUNTIME_MODE_CLIENT;
            case OFFLINE, HANDING_OVER -> null;
        };
    }

    private static final class ActiveSession {
        final UUID playerUuid;
        final Instant startedAt;
        volatile Instant lastActivityAt;
        int effectiveDurationSeconds;
        int effectiveIdleTimeoutSeconds;
        String lastDimension;
        final AtomicInteger recentChatCount;
        boolean handoverEmitted;
        @Nullable SessionSummary summary;

        private ActiveSession(UUID playerUuid, Instant startedAt, Instant lastActivityAt,
                              int effectiveDurationSeconds, int effectiveIdleTimeoutSeconds,
                              String lastDimension, AtomicInteger recentChatCount) {
            this.playerUuid = playerUuid;
            this.startedAt = startedAt;
            this.lastActivityAt = lastActivityAt;
            this.effectiveDurationSeconds = effectiveDurationSeconds;
            this.effectiveIdleTimeoutSeconds = effectiveIdleTimeoutSeconds;
            this.lastDimension = lastDimension;
            this.recentChatCount = recentChatCount;
        }
    }

    /** 生产环境的服务端访问实现：对接真实 {@link MinecraftServer} 与 {@link ServerBotRoster}。 */
    private static final class MinecraftServerAccess implements ServerAccess {
        private final MinecraftServer server;
        private final ServerBotRoster roster;
        private final Path configDirectory;

        private MinecraftServerAccess(MinecraftServer server, ServerBotRoster roster, Path configDirectory) {
            this.server = server;
            this.roster = roster;
            this.configDirectory = configDirectory;
        }

        @Override public boolean isSameThread() {
            return server.isSameThread();
        }

        @Override public <T> T submitToServerThread(Supplier<T> work, long timeoutMillis) {
            try {
                return server.submit(work::get).get(timeoutMillis, TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("等待服务端主线程执行时被中断", interrupted);
            } catch (TimeoutException timeout) {
                throw new IllegalStateException("等待服务端主线程执行超时（" + timeoutMillis + "ms）", timeout);
            } catch (ExecutionException failed) {
                if (failed.getCause() instanceof RuntimeException runtime) throw runtime;
                throw new IllegalStateException("服务端主线程执行失败", failed.getCause());
            }
        }

        @Override public double currentTps() {
            return computeTps(server.getAverageTickTimeNanos());
        }

        @Override public Optional<GameProfile> resolveProfile(@Nullable UUID configuredUuid, String configuredName) {
            String trimmedName = configuredName == null ? "" : configuredName.trim();
            if (configuredUuid == null && trimmedName.isEmpty()) {
                return Optional.empty();
            }
            GameProfileCache cache = server.getProfileCache();
            if (configuredUuid != null) {
                if (cache != null) {
                    Optional<GameProfile> cached = cache.get(configuredUuid);
                    if (cached.isPresent()) {
                        GameProfile found = cached.get();
                        if (!found.getProperties().isEmpty() || trimmedName.isEmpty()) {
                            return Optional.of(found);
                        }
                    }
                }
                return Optional.of(new GameProfile(
                        configuredUuid, trimmedName.isEmpty() ? DEFAULT_BOT_NAME : trimmedName));
            }
            if (cache != null) {
                Optional<GameProfile> cached = cache.get(trimmedName);
                if (cached.isPresent()) return cached;
            }
            return Optional.of(new GameProfile(UUIDUtil.createOfflinePlayerUUID(trimmedName), trimmedName));
        }

        @Override public ServerBotState stateOf(UUID uuid) {
            return roster.stateOf(uuid);
        }

        @Override public Optional<PlayerLocation> onlinePlayerLocation(UUID uuid, ServerBotState state) {
            if (state == ServerBotState.SERVER_BOT_ONLINE) {
                return roster.activeBot(uuid).map(MinecraftServerAccess::snapshotOf);
            }
            if (state == ServerBotState.CLIENT_ONLINE) {
                ServerPlayer player = server.getPlayerList().getPlayer(uuid);
                if (player != null && !(player instanceof ServerBotPlayer)) {
                    return Optional.of(snapshotOf(player));
                }
            }
            return Optional.empty();
        }

        @Override public ServerBotRoster.WakeResult wakeBot(GameProfile profile, int viewDistance,
                                                            ServerBotPacketListener.FeedbackSink feedbackSink) {
            return roster.wake(profile, new ServerBotRoster.WakeOptions(viewDistance, feedbackSink));
        }

        @Override public ServerBotRoster.SleepResult sleepBot(UUID uuid, ServerBotRoster.SleepMode mode,
                                                              String reason) {
            return roster.sleep(uuid, mode, reason);
        }

        @Override public void addSleepHook(ServerBotRoster.SleepHook hook) {
            roster.addSleepHook(hook);
        }

        @Override public void removeSleepHook(ServerBotRoster.SleepHook hook) {
            roster.removeSleepHook(hook);
        }

        @Override public void addHandoverHook(ServerBotRoster.HandoverHook hook) {
            roster.addHandoverHook(hook);
        }

        @Override public void removeHandoverHook(ServerBotRoster.HandoverHook hook) {
            roster.removeHandoverHook(hook);
        }

        @Override public void saveConfig(ServerBotConfig updatedConfig) throws IOException {
            updatedConfig.save(configDirectory);
        }

        private static PlayerLocation snapshotOf(ServerPlayer player) {
            String dimension = player.serverLevel().dimension().location().toString();
            Coordinates position = new Coordinates(player.getX(), player.getY(), player.getZ());
            return new PlayerLocation(dimension, position, player.getGameProfile().getName());
        }
    }
}
