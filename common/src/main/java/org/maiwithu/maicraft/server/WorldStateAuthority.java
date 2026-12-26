// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 服务端世界状态权威中枢：按服务端实例统一管理当前世界的权威状态库路径（{@code <world>/data/maicraft/state.sqlite}）、
 * 权威建筑设计库路径（{@code <world>/data/maicraft/designs.sqlite}）、同步作用域白名单、严格单调递增同步版本读写，
 * 以及客户端大文档分片上传的临时暂存区。
 *
 * <p>本类位于服务端层，通过 {@link Storage} 接口与底层文档库解耦，保持分层单向；
 * 服务端角色与直播客户端均经由同一份权威存储读写世界记忆、建筑/机器档案、预留、吃亏方块与设计图纸。目标运行只在同一角色交接时传送。</p>
 */
public final class WorldStateAuthority implements AutoCloseable {

    /** 权威状态库文件名，与文档库固定文件名一致。 */
    public static final String STATE_FILE_NAME = "state.sqlite";
    /** 权威设计图纸库文件名，与设计存储固定文件名一致。 */
    public static final String DESIGNS_FILE_NAME = "designs.sqlite";

    // 同步作用域词汇表与身份映射的唯一事实源在 WorldStateSyncProtocol；这里保留原名供既有调用方引用。
    public static final String SCOPE_WORLD_MEMORY = WorldStateSyncProtocol.SCOPE_WORLD_MEMORY;
    public static final String SCOPE_BUILDING_ARCHIVE = WorldStateSyncProtocol.SCOPE_BUILDING_ARCHIVE;
    public static final String SCOPE_BUILDING_ARCHIVE_NAMES = WorldStateSyncProtocol.SCOPE_BUILDING_ARCHIVE_NAMES;
    public static final String SCOPE_MACHINE_ARCHIVE = WorldStateSyncProtocol.SCOPE_MACHINE_ARCHIVE;
    public static final String SCOPE_MACHINE_ARCHIVE_META = WorldStateSyncProtocol.SCOPE_MACHINE_ARCHIVE_META;
    public static final String SCOPE_RESERVED_ITEMS = WorldStateSyncProtocol.SCOPE_RESERVED_ITEMS;
    public static final String SCOPE_PAINFUL_BLOCKS = WorldStateSyncProtocol.SCOPE_PAINFUL_BLOCKS;
    public static final String SCOPE_DESIGN = WorldStateSyncProtocol.SCOPE_DESIGN;

    /** 预留作用域的协议简称别名：客户端请求传 reservations 时自动映射到底层 reserved-items。 */
    public static final String SCOPE_ALIAS_RESERVATIONS = WorldStateSyncProtocol.SCOPE_ALIAS_RESERVATIONS;
    /** 吃过亏方块在文档库中的固定身份键（不分世界，跟着角色走）。 */
    public static final String PAINFUL_BLOCKS_IDENTITY = WorldStateSyncProtocol.PAINFUL_BLOCKS_IDENTITY;

    /** 允许在双端同步的全部底层文档作用域（顺序稳定，便于确定性分页）。 */
    public static final Set<String> ALL_SCOPES = WorldStateSyncProtocol.ALL_SCOPES;

    /** 单条文档允许的最大字符预算（8M 字符，覆盖世界记忆、大建筑档案与设计图纸上限）。 */
    public static final int MAX_DOCUMENT_CHARS = 8 * 1024 * 1024;
    /** 单个玩家同时进行中的分片上传槽位上限，防止未收尾分片无限占用内存。 */
    private static final int MAX_ACTIVE_UPLOADS_PER_PLAYER = 16;
    /** 单条分片上传允许的最大分片数。 */
    private static final int MAX_CHUNKS_PER_UPLOAD = 4096;

    /** 权威库中一条可同步的文档记录或删除墓碑。 */
    public record Entry(String scope, String key, long revision, boolean deleted, String payload) {
        public Entry {
            Objects.requireNonNull(scope, "scope");
            Objects.requireNonNull(key, "key");
        }
    }

    /** 客户端推送到权威库的单条写入或删除变更。 */
    public record Mutation(String scope, String key, boolean deleted, String payload) {
        public Mutation {
            Objects.requireNonNull(scope, "scope");
            Objects.requireNonNull(key, "key");
            if (!deleted && payload == null) {
                throw new IllegalArgumentException("非删除变更必须提供正文");
            }
        }
    }

    /** 一次权威快照或增量读取的结果：包含快照时刻的最新全局版本号与有序条目列表。 */
    public record SyncSnapshot(long revision, List<Entry> entries) {
        public SyncSnapshot {
            entries = List.copyOf(entries);
        }
    }

    /** 底层文档存储读写接口：由启动层桥接到权威文档库与设计库，隔离服务端层与内核层依赖。 */
    public interface Storage {
        /** 把附属设计库的外部写入编入统一版本号并返回最新版本号。 */
        long reconcile() throws IOException;

        /** 读取自指定版本号之后的变更（{@code sinceRevision <= 0} 返回指定作用域的全部存活文档）。 */
        SyncSnapshot readSince(long sinceRevision, String worldId, Set<String> scopes) throws IOException;

        /** 在当前世界身份下原子写入或删除一批文档，返回提交后的最新全局版本号。 */
        long applyMutations(String worldId, List<Mutation> mutations) throws IOException;

        /** 停服释放底层长连接等存储资源；默认无操作，供内存替身实现忽略。 */
        default void close() {}
    }

    private record UploadKey(UUID playerId, String uploadId) {}

    private static final class StagedUpload {
        final String scope;
        final String key;
        final String[] chunks;
        int receivedCount;
        int totalChars;

        StagedUpload(String scope, String key, int chunkCount) {
            this.scope = scope;
            this.key = key;
            this.chunks = new String[chunkCount];
        }
    }

    private final Path stateFile;
    private final Path designsFile;
    private final String worldId;
    private final Storage storage;
    private final Map<UploadKey, StagedUpload> stagedUploads = new LinkedHashMap<>();

    public WorldStateAuthority(Path stateFile, Path designsFile, String worldId, Storage storage) {
        this.stateFile = Objects.requireNonNull(stateFile, "stateFile").toAbsolutePath().normalize();
        this.designsFile = Objects.requireNonNull(designsFile, "designsFile").toAbsolutePath().normalize();
        this.worldId = Objects.requireNonNull(worldId, "worldId");
        this.storage = Objects.requireNonNull(storage, "storage");
    }

    /** 默认的权威状态库路径：{@code <world>/data/maicraft/state.sqlite}。 */
    public static Path defaultStateFile(Path worldRoot) {
        return Objects.requireNonNull(worldRoot, "worldRoot")
                .resolve("data").resolve("maicraft").resolve(STATE_FILE_NAME).toAbsolutePath().normalize();
    }

    /** 默认的权威设计库路径：{@code <world>/data/maicraft/designs.sqlite}。 */
    public static Path defaultDesignsFile(Path worldRoot) {
        return Objects.requireNonNull(worldRoot, "worldRoot")
                .resolve("data").resolve("maicraft").resolve(DESIGNS_FILE_NAME).toAbsolutePath().normalize();
    }

    /** 返回本服权威状态库路径。 */
    public Path stateFile() {
        return stateFile;
    }

    /** 返回本服权威设计图纸库路径。 */
    public Path designsFile() {
        return designsFile;
    }

    /** 返回本权威库绑定的世界编号。 */
    public String worldId() {
        return worldId;
    }

    /** 返回底层存储接口，供启动层按需取出共享实例复用。 */
    public Storage storage() {
        return storage;
    }

    /** 整理外部附属库变更并返回当前权威全局版本号。 */
    public long currentRevision() throws IOException {
        return storage.reconcile();
    }

    /** 读取指定版本号之后、限定作用域集合内的权威变更或全量快照。 */
    public SyncSnapshot readSince(long sinceRevision, Set<String> scopes) throws IOException {
        Set<String> normalized = normalizeScopes(scopes);
        return storage.readSince(sinceRevision, worldId, normalized);
    }

    /** 将一批变更原子写入权威库并返回最新全局版本号。 */
    public long applyMutations(List<Mutation> mutations) throws IOException {
        Objects.requireNonNull(mutations, "mutations");
        if (mutations.isEmpty()) {
            return currentRevision();
        }
        List<Mutation> normalized = mutations.stream()
                .map(mutation -> new Mutation(normalizeSingleScope(mutation.scope()),
                        validateKey(mutation.key()), mutation.deleted(), mutation.payload()))
                .toList();
        return storage.applyMutations(worldId, normalized);
    }

    /**
     * 接收客户端推送的一片大文档数据：按玩家与上传编号暂存，全部到齐后拼出完整变更并移出暂存区。
     * 同一上传编号若出现作用域、键或总片数不一致，立刻拒绝以防脏拼接。
     */
    public synchronized Optional<Mutation> stageChunk(UUID playerId, String uploadId, String rawScope,
                                                      String rawKey, int chunkIndex, int chunkCount,
                                                      String chunkPayload) {
        return collect(playerId, uploadId, normalizeSingleScope(rawScope), validateKey(rawKey),
                chunkIndex, chunkCount, chunkPayload, MAX_DOCUMENT_CHARS);
    }

    /** 角色私有分片与公共文档共享上传配额，作用域和角色均由服务端指定。 */
    public synchronized Optional<String> stageExperience(UUID playerId, WorldStateSyncProtocol.PushItem item,
                                                         int limit) {
        return collect(playerId, item.uploadId(), WorldStateSyncOps.EXPERIENCE_OPERATION, playerId.toString(),
                item.chunkIndex(), item.chunkCount(), item.payload(), limit).map(Mutation::payload);
    }

    /** 同一人的每组目标分片必须基于同一次交接，换版本或换人均不能接着拼。 */
    public synchronized Optional<String> stageGoals(UUID player, String base, WorldStateSyncProtocol.PushItem item,
                                                   int limit) {
        return collect(player, item.uploadId(), WorldStateSyncOps.GOALS_OPERATION, base,
                item.chunkIndex(), item.chunkCount(), item.payload(), limit).map(Mutation::payload);
    }

    private Optional<Mutation> collect(UUID playerId, String uploadId, String scope, String key,
                                       int chunkIndex, int chunkCount, String chunkPayload, int limit) {
        Objects.requireNonNull(playerId, "playerId");
        if (uploadId == null || uploadId.isBlank() || uploadId.length() > 128) {
            throw new IllegalArgumentException("upload_id 不合法");
        }
        if (chunkCount < 2 || chunkCount > MAX_CHUNKS_PER_UPLOAD) {
            throw new IllegalArgumentException("chunk_count 超出允许范围：" + chunkCount);
        }
        if (chunkIndex < 0 || chunkIndex >= chunkCount) {
            throw new IllegalArgumentException("chunk_index 超出分片范围：" + chunkIndex);
        }
        if (chunkPayload == null) {
            throw new IllegalArgumentException("分片正文不能为空");
        }
        UploadKey uploadKey = new UploadKey(playerId, uploadId);
        StagedUpload staged = stagedUploads.get(uploadKey);
        if (staged == null) {
            ensurePlayerUploadCapacity(playerId);
            staged = new StagedUpload(scope, key, chunkCount);
            stagedUploads.put(uploadKey, staged);
        } else if (!staged.scope.equals(scope) || !staged.key.equals(key) || staged.chunks.length != chunkCount) {
            stagedUploads.remove(uploadKey);
            throw new IllegalArgumentException("同一分片上传的元信息前后不一致");
        }
        if (staged.chunks[chunkIndex] == null) {
            staged.totalChars += chunkPayload.length();
            if (staged.totalChars > limit) {
                stagedUploads.remove(uploadKey);
                throw new IllegalArgumentException("分片合并后超出文档字符上限");
            }
            staged.chunks[chunkIndex] = chunkPayload;
            staged.receivedCount++;
        } else if (!staged.chunks[chunkIndex].equals(chunkPayload)) {
            stagedUploads.remove(uploadKey);
            throw new IllegalArgumentException("重复上传的分片内容与先前不一致");
        }
        if (staged.receivedCount < staged.chunks.length) {
            return Optional.empty();
        }
        stagedUploads.remove(uploadKey);
        StringBuilder merged = new StringBuilder(staged.totalChars);
        for (String piece : staged.chunks) {
            merged.append(piece);
        }
        return Optional.of(new Mutation(staged.scope, staged.key, false, merged.toString()));
    }

    /** 玩家断线时清理该玩家未收尾的临时上传分片，避免残留内存。 */
    public synchronized void clearStagedFor(UUID playerId) {
        if (playerId == null) return;
        stagedUploads.keySet().removeIf(key -> key.playerId().equals(playerId));
    }

    /** 停服时清理全部未收尾的临时上传分片。 */
    public synchronized void clearAllStaged() {
        stagedUploads.clear();
    }

    /** 停服时清理临时上传分片并释放底层权威状态库与设计库长连接。 */
    @Override
    public void close() {
        clearAllStaged();
        storage.close();
    }

    /**
     * 规范化客户端请求的作用域集合：省略或空集合表示同步全部白名单作用域；
     * 建筑档案与机器档案会自动附带各自的名册与版本作用域，确保双端快照可立即感知变化。
     */
    public static Set<String> normalizeScopes(Collection<String> requested) {
        return WorldStateSyncProtocol.normalizeScopes(requested);
    }

    /** 校验并标准化单个同步作用域名称，拒绝白名单以外的内部作用域。 */
    public static String normalizeSingleScope(String rawScope) {
        return WorldStateSyncProtocol.normalizeSingleScope(rawScope);
    }

    /** 校验文档键合法性。 */
    public static String validateKey(String key) {
        if (key == null || key.isBlank() || key.length() > 256) {
            throw new IllegalArgumentException("文档键不能为空且长度不得超过 256");
        }
        return key;
    }

    private void ensurePlayerUploadCapacity(UUID playerId) {
        long active = stagedUploads.keySet().stream().filter(key -> key.playerId().equals(playerId)).count();
        if (active >= MAX_ACTIVE_UPLOADS_PER_PLAYER) {
            throw new IllegalArgumentException("并发分片上传数量超出上限");
        }
    }
}
