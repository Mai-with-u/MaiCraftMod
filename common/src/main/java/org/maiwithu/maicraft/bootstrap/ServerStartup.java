// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import com.google.gson.JsonObject;
import com.mojang.brigadier.CommandDispatcher;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.LevelResource;
import org.jetbrains.annotations.Nullable;
import org.maiwithu.maicraft.ability.design.DesignLimits;
import org.maiwithu.maicraft.ability.design.api.DesignStore;
import org.maiwithu.maicraft.bootstrap.serverbot.ServerBotHost;
import org.maiwithu.maicraft.bootstrap.serverbot.ServerBotHosts;
import org.maiwithu.maicraft.compat.CompatModule;
import org.maiwithu.maicraft.compat.SupportedMod;
import org.maiwithu.maicraft.game.ModIdentity;
import org.maiwithu.maicraft.game.loader.LoaderEnvironment;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.network.CharacterReachTolerance;
import org.maiwithu.maicraft.network.MaiCraftPayload;
import org.maiwithu.maicraft.network.ServerOperationException;
import org.maiwithu.maicraft.server.CharacterAccountCommand;
import org.maiwithu.maicraft.server.CharacterAccounts;
import org.maiwithu.maicraft.server.GeneratedTerrainBlocks;
import org.maiwithu.maicraft.server.OwnershipFile;
import org.maiwithu.maicraft.server.OwnershipQuery;
import org.maiwithu.maicraft.server.OwnershipSaver;
import org.maiwithu.maicraft.server.ServerConfirmations;
import org.maiwithu.maicraft.server.ServerLinkNetwork;
import org.maiwithu.maicraft.server.ServerLinkServices;
import org.maiwithu.maicraft.server.ServerOperationRegistry;
import org.maiwithu.maicraft.server.WorldIdFile;
import org.maiwithu.maicraft.server.WorldStateAuthority;
import org.maiwithu.maicraft.server.WorldStateSyncOps;
import org.maiwithu.maicraft.server.WorldStateSyncProtocol;
import org.maiwithu.maicraft.server.bot.ServerBotPlayer;
import org.maiwithu.maicraft.server.compat.ServerCompatModule;
import org.maiwithu.maicraft.server.compat.ServerCompatRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 启动的服务端一侧（独立服务器与客户端里的内置服务器都会执行）：方块归属记录、交互确认通道、存档的世界编号、
 * 只读的归属查询与服务端联动读数，服务端链路只对角色账号开放（服主用 /mai 管名单）。
 * 不引用任何仅客户端的类。
 */
public final class ServerStartup {
    private static final Logger LOG = LoggerFactory.getLogger(ServerStartup.class);

    /** 方块归属记录有改动时多久存一次盘：五分钟，和原版自动存档的节奏一样。 */
    private static final int OWNERSHIP_SAVE_INTERVAL_TICKS = 20 * 60 * 5;

    private ServerStartup() {}

    /**
     * 建好服务端一侧，返回接加载器服务端事件的接收端：首刻读回归属记录，之后定期存盘，停服再存一次。
     *
     * @param compatCatalog 这个加载器服务端一侧的联动清单；没有联动的加载器传空列表
     */
    // 世界生成数据读不出来（模组的数据坏了）不影响开服和握手：欢迎包里不带清单，客户端只按方块标签认天然地形。
    private static List<String> generatedTerrain(MinecraftServer server) {
        try {
            return GeneratedTerrainBlocks.collect(server.registryAccess());
        } catch (RuntimeException unreadable) {
            LOG.warn("读世界生成数据失败，握手时不报世界生成铺的地形方块，客户端只按方块标签认天然地形", unreadable);
            return null;
        }
    }

    static ServerLifecycle start(LoaderEnvironment loader, ServerConfirmations.Push push,
                                 List<SupportedMod<ServerCompatModule>> compatCatalog) {
        return start(loader, push, compatCatalog, ignored -> List.of());
    }

    static ServerLifecycle start(LoaderEnvironment loader, ServerConfirmations.Push push,
                                 List<SupportedMod<ServerCompatModule>> compatCatalog,
                                 Function<Supplier<ServerPlayer>, List<SupportedMod<CompatModule>>> botCompatFactory) {
        Function<Supplier<ServerPlayer>, List<SupportedMod<CompatModule>>> resolvedBotCompat =
                botCompatFactory == null ? ignored -> List.of() : botCompatFactory;
        LOG.info("{} 通用部分启动（加载器：{}）", ModIdentity.NAME, loader.loaderName());
        ServerOperationRegistry operations = new ServerOperationRegistry();
        // 服务端链路只对角色账号开放，纯服务端角色自身由本服配置拉起同样准入只读查询。
        CharacterAccounts accounts = CharacterAccounts.read(loader.configDirectory());
        operations.setPolicy((player, operation) -> player instanceof ServerBotPlayer || accounts.admits(player));
        ServerLinkNetwork network = new ServerLinkNetwork(operations, accounts::admits);
        // 客户端可查询的只读操作：角色附近一个区块里哪些格是谁放的，格多时分页答。归属记录按服务器实例在第一个刻结束时从存档读回并登记。
        operations.register(OwnershipQuery.OPERATION, OwnershipQuery.VERSION, false, new OwnershipQuery());
        // 向准入的角色客户端声明本服务端带有角色距离容差钩子，供客户端到达复查与直发包对齐放行口径。
        operations.register(CharacterReachTolerance.OPERATION, CharacterReachTolerance.VERSION, false,
                (player, body) -> new JsonObject());
        // 世界状态权威增量同步：只读拉取（分页/分片不截断）与写入推送（原子落盘并递增权威版本）。
        operations.register(WorldStateSyncOps.SYNC_OPERATION, WorldStateSyncOps.VERSION, false,
                WorldStateSyncOps.syncOperation());
        operations.register(WorldStateSyncOps.PUSH_OPERATION, WorldStateSyncOps.VERSION, true,
                WorldStateSyncOps.pushOperation());
        // 只按已准入的登录角色找经验存档，客户端不能指定其他玩家的 UUID。
        operations.registerExchange(WorldStateSyncOps.EXPERIENCE_OPERATION, WorldStateSyncOps.EXPERIENCE_VERSION,
                (player, body) -> exchangeExperience(WorldStateSyncOps.requireAuthorizedAuthority(player),
                        player.getUUID(), body));
        registerGoalHandover(operations);
        // 服务端一侧的联动清单逐行检查并写日志：通过的联动入口把客户端读不到的模组读数登记成只读操作，握手时协商。
        ServerCompatLoading.load(compatCatalog, loader, new ServerCompatRegistry(operations));
        // 方块归属存盘：主线程只拍快照，压缩写盘在后台，存盘时不卡服。
        OwnershipSaver ownershipSaver = new OwnershipSaver();
        // 按服务端实例管理纯服务端角色现场、事件日志与同端口 HTTP 服务；停服时逐服释放，不跨存档残留。
        ServerBotHosts botHosts = new ServerBotHosts();
        // 这台服务器的服务只建一份：从存档读回归属记录、登记确认通道，再读出（第一次就生成）这个存档的世界编号，
        // 最后读一遍世界生成数据，记下往地上铺的实心方块，握手时报给客户端当天然地形认；角色账号名单一并挂入供距离钩子读取。
        Consumer<MinecraftServer> attach = server -> attachServerServices(
                server, loader, push, accounts, network, botHosts, operations, resolvedBotCompat);
        return buildLifecycle(accounts, network, push, ownershipSaver, botHosts, attach);
    }

    private static void attachServerServices(MinecraftServer server, LoaderEnvironment loader,
                                             ServerConfirmations.Push push, CharacterAccounts accounts,
                                             ServerLinkNetwork network, ServerBotHosts botHosts,
                                             ServerOperationRegistry operations,
                                             Function<Supplier<ServerPlayer>, List<SupportedMod<CompatModule>>> botCompatFactory) {
        String[] resolvedWorldId = new String[1];
        ServerLinkServices.attachIfAbsent(server,
                () -> OwnershipFile.of(server).load(),
                () -> new ServerConfirmations(push, network::hasSession),
                () -> {
                    resolvedWorldId[0] = WorldIdFile.of(server).loadOrCreate();
                    return resolvedWorldId[0];
                },
                () -> generatedTerrain(server),
                () -> accounts,
                () -> createAuthority(server.getWorldPath(LevelResource.ROOT),
                        resolvedWorldId[0] != null && !resolvedWorldId[0].isBlank()
                                ? resolvedWorldId[0]
                                : ServerBotHost.fallbackWorldKey(server.getWorldPath(LevelResource.ROOT))));
        botHosts.attachIfAbsent(server, loader, () -> ServerLinkServices.worldId(server), operations, botCompatFactory);
    }

    /** 基于世界存档目录创建共享的权威世界状态中枢（权威 state.sqlite 与 designs.sqlite 统一走常驻长连接）。 */
    static WorldStateAuthority createAuthority(Path worldRoot, String worldId) {
        Path stateFile = WorldStateAuthority.defaultStateFile(worldRoot);
        Path designsFile = WorldStateAuthority.defaultDesignsFile(worldRoot);
        DocumentStore stateStore = DocumentStore.persistent(stateFile);
        DocumentStore designStore = DocumentStore.persistent(designsFile);
        return new WorldStateAuthority(stateFile, designsFile, worldId,
                new AuthorityStorage(stateStore, designStore));
    }

    /** 取出当前服务端挂接的权威状态文档库实例，供服务端角色与客户端同步共用同一份库。 */
    public static @Nullable DocumentStore authorityStateStore(MinecraftServer server) {
        WorldStateAuthority authority = ServerLinkServices.worldStateAuthority(server);
        if (authority != null && authority.storage() instanceof AuthorityStorage storage) {
            return storage.stateStore();
        }
        return null;
    }

    /** 取出当前服务端挂接的权威设计文档库实例，供服务端角色图纸能力复用同一条长连接。 */
    public static @Nullable DocumentStore authorityDesignStore(MinecraftServer server) {
        WorldStateAuthority authority = ServerLinkServices.worldStateAuthority(server);
        if (authority != null && authority.storage() instanceof AuthorityStorage storage) {
            return storage.designStore();
        }
        return null;
    }

    /** 取出当前服务端挂接的权威设计库路径，未挂接时返回 null。 */
    public static @Nullable Path authorityDesignsFile(MinecraftServer server) {
        WorldStateAuthority authority = ServerLinkServices.worldStateAuthority(server);
        return authority == null ? null : authority.designsFile();
    }

    /** 只有登录连接能指定角色，交接包里不接收账号参数。 */
    public static void registerGoalHandover(ServerOperationRegistry operations) {
        operations.registerExchange(WorldStateSyncOps.GOALS_OPERATION, WorldStateSyncOps.GOALS_VERSION,
                (player, body) -> exchangeGoals(WorldStateSyncOps.requireAuthorizedAuthority(player),
                        player.getUUID(), body));
    }

    static JsonObject exchangeGoals(WorldStateAuthority authority, UUID player, JsonObject body) {
        if (!(authority.storage() instanceof AuthorityStorage storage)) {
            throw ServerOperationException.notApplied("authority_unavailable", "服务端尚未挂接目标存档");
        }
        return GoalExchange.reply(authority, storage.stateStore(), player, body);
    }

    /** 经验交给服务端角色同一份库，回到纯服务端时能直接沿用客户端最后一次开箱的读数。 */
    static JsonObject exchangeExperience(WorldStateAuthority authority, UUID playerId, JsonObject body) {
        if (!(authority.storage() instanceof AuthorityStorage storage)) {
            throw ServerOperationException.notApplied("authority_unavailable", "服务端尚未挂接决策经验存档");
        }
        return ExperienceExchange.reply(authority, storage.stateStore(), playerId, body);
    }

    private static ServerLifecycle buildLifecycle(CharacterAccounts accounts, ServerLinkNetwork network,
                                                  ServerConfirmations.Push push, OwnershipSaver ownershipSaver,
                                                  ServerBotHosts botHosts, Consumer<MinecraftServer> attach) {
        return new ServerLifecycle() {
            @Override public void tickEnd(MinecraftServer server) {
                // 首刻建好本服务器的服务与服务端角色现场；每刻推进角色物理并在每 20 刻巡检自动休眠。
                attach.accept(server);
                botHosts.tickEnd(server);
                // 服主中途改了死亡不掉落：推给有会话的角色，寻死和看自己照新值读。
                network.watchRules(server, push);
                if (server.getTickCount() % OWNERSHIP_SAVE_INTERVAL_TICKS == 0) {
                    ownershipSaver.saveLater(server);
                }
            }

            @Override public void stopped(MinecraftServer server) {
                // 停服前先收尾服务端角色、保存玩家存档并关闭内嵌 HTTP 服务，再完成归属落盘与服务端清理。
                botHosts.stopped(server);
                ownershipSaver.saveAndWait(server);
                ServerLinkServices.detach(server);
                network.stopped(server);
                LOG.info("{} 服务端已停止", ModIdentity.NAME);
            }

            @Override public void clientEnvelope(ServerPlayer player, MaiCraftPayload payload,
                                                 Consumer<JsonObject> reply) {
                // 客户端的握手可能赶在服务器第一个刻结束之前到：先把服务建好，欢迎包里才有世界编号可报。
                attach.accept(player.serverLevel().getServer());
                network.receive(player, payload, reply);
            }

            @Override public void clientDisconnected(ServerPlayer player) {
                WorldStateAuthority authority = ServerLinkServices.worldStateAuthority(player.serverLevel().getServer());
                if (authority != null) authority.clearStagedFor(player.getUUID());
                network.disconnected(player);
                botHosts.playerDisconnected(player);
            }

            @Override public void clientWorldChanged(ServerPlayer player) {
                network.worldChanged(player);
            }

            @Override public void playerBrokeBlock(ServerPlayer player, BlockPos position, BlockState state) {
                // 方块被拆了，这一格原来的归属就不再对应任何方块。
                var ownership = ServerLinkServices.ownership(player.serverLevel().getServer());
                if (ownership != null) {
                    ownership.forget(player.serverLevel().dimension().location().toString(), position);
                }
                var confirmations = ServerLinkServices.confirmations(player.serverLevel().getServer());
                if (confirmations != null) confirmations.broke(player, position, state);
            }

            // 服主管角色账号名单与服务端角色的 /mai：传入延迟解析代理宿主，确保命令登记早于首刻也不拿到空引用。
            @Override public void registerCommands(CommandDispatcher<CommandSourceStack> dispatcher) {
                CharacterAccountCommand.register(dispatcher, accounts,
                        player -> network.admissionChanged(player, push), botHosts.commandProxy());
            }
        };
    }

    /**
     * 服务端权威状态库与设计库的统一存储适配器：
     * 持有同一份 {@link DocumentStore} 实例供服务端角色复用，并将独立设计库的变更游标编入统一全局同步版本号。
     */
    private static final class AuthorityStorage implements WorldStateAuthority.Storage {
        private static final String DESIGN_CURSOR = "designs";

        private final DocumentStore stateStore;
        private final DocumentStore designStore;

        AuthorityStorage(DocumentStore stateStore, DocumentStore designStore) {
            this.stateStore = Objects.requireNonNull(stateStore, "stateStore");
            this.designStore = Objects.requireNonNull(designStore, "designStore");
        }

        DocumentStore stateStore() {
            return stateStore;
        }

        DocumentStore designStore() {
            return designStore;
        }

        @Override
        public synchronized void close() {
            // 停服时依次关闭两份权威文档库长连接，触发最终 WAL 合并并释放数据库连接。
            stateStore.close();
            designStore.close();
        }

        @Override
        public synchronized long reconcile() throws IOException {
            long designRevision = designStore.currentRevision();
            if (designRevision > 0L) {
                long syncedCursor = stateStore.syncCursor(DESIGN_CURSOR);
                if (designRevision > syncedCursor) {
                    List<DocumentStore.SyncEntry> changed = designStore.changesSince(
                            syncedCursor, List.of(DesignStore.INSTANCE), List.of(DesignStore.SCOPE),
                            DesignLimits.MAX_DRAWING_BYTES);
                    List<DocumentStore.ExternalRevision> externals = changed.stream()
                            .map(entry -> new DocumentStore.ExternalRevision(
                                    DesignStore.SCOPE, DesignStore.INSTANCE, entry.key(), entry.deleted()))
                            .toList();
                    if (!externals.isEmpty()) {
                        stateStore.recordExternalRevisions(DESIGN_CURSOR, designRevision, externals);
                    }
                }
            }
            return stateStore.currentRevision();
        }

        @Override
        public synchronized WorldStateAuthority.SyncSnapshot readSince(
                long sinceRevision, String worldId, Set<String> scopes) throws IOException {
            long latest = reconcile();
            Set<String> identities = new LinkedHashSet<>();
            identities.add(worldId);
            if (scopes.contains(WorldStateAuthority.SCOPE_PAINFUL_BLOCKS)) {
                identities.add(WorldStateAuthority.PAINFUL_BLOCKS_IDENTITY);
            }
            if (scopes.contains(WorldStateAuthority.SCOPE_DESIGN)) {
                identities.add(DesignStore.INSTANCE);
            }
            List<DocumentStore.SyncEntry> rawEntries = stateStore.changesSince(
                    sinceRevision, identities, scopes, WorldStateAuthority.MAX_DOCUMENT_CHARS);
            List<WorldStateAuthority.Entry> filtered = new ArrayList<>(rawEntries.size());
            for (DocumentStore.SyncEntry entry : rawEntries) {
                String expectedIdentity = WorldStateSyncProtocol.identityForScope(entry.scope(), worldId);
                if (!expectedIdentity.equals(entry.identity())) {
                    continue;
                }
                String payload = entry.payload();
                if (WorldStateAuthority.SCOPE_DESIGN.equals(entry.scope()) && !entry.deleted() && payload == null) {
                    // 设计图纸正文存在独立的 designs.sqlite 中，此处按统一索引键补读原文。
                    payload = designStore.read(DesignStore.SCOPE, DesignStore.INSTANCE,
                            entry.key(), DesignLimits.MAX_DRAWING_BYTES);
                    if (payload == null) {
                        continue;
                    }
                }
                filtered.add(new WorldStateAuthority.Entry(
                        entry.scope(), entry.key(), entry.revision(), entry.deleted(), payload));
            }
            return new WorldStateAuthority.SyncSnapshot(latest, filtered);
        }

        @Override
        public synchronized long applyMutations(
                String worldId, List<WorldStateAuthority.Mutation> mutations) throws IOException {
            List<DocumentStore.SyncMutation> stateMutations = new ArrayList<>();
            List<DocumentStore.SyncMutation> designMutations = new ArrayList<>();
            for (WorldStateAuthority.Mutation mutation : mutations) {
                String scope = mutation.scope();
                String identity = WorldStateSyncProtocol.identityForScope(scope, worldId);
                DocumentStore.SyncMutation target = new DocumentStore.SyncMutation(
                        scope, identity, mutation.key(), mutation.deleted(), mutation.payload());
                if (WorldStateAuthority.SCOPE_DESIGN.equals(scope)) {
                    designMutations.add(target);
                } else {
                    stateMutations.add(target);
                }
            }
            if (!stateMutations.isEmpty()) {
                stateStore.applyMutations(stateMutations, WorldStateAuthority.MAX_DOCUMENT_CHARS);
            }
            if (!designMutations.isEmpty()) {
                designStore.applyMutations(designMutations, DesignLimits.MAX_DRAWING_BYTES);
            }
            return reconcile();
        }

    }
}
