// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.serverlink;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

import com.google.gson.JsonObject;

import org.maiwithu.maicraft.network.ServerOperationException;

/**
 * 纯服务端进程内直通的只读操作入口：不经网络收发与跨刻等待，发起查询时当场同步调用服务端权威读数，
 * 并把已结算的结果快照暂存在有界映射中供调用方立刻读回。
 *
 * <p>通过函数式回调由外部启动层注入服务端操作查询与执行入口，保持游戏接口层对服务端包的单向隔离。
 */
public final class DirectServerReads implements ServerReads {

    /** 默认保留的最近结果条数上限：只读快照供随后读取，超出后按写入先后淘汰旧条目。 */
    public static final int DEFAULT_MAX_ENTRIES = 256;

    private final Predicate<String> availableCheck;
    private final BiFunction<String, JsonObject, JsonObject> operationRunner;
    private final LongSupplier currentTick;
    private final int maxEntries;
    private final Map<UUID, ClientRequest.Snapshot> snapshots;

    /** 创建进程内直通只读入口，使用默认容量且不附带具体服务端刻。 */
    public DirectServerReads(Predicate<String> availableCheck,
                             BiFunction<String, JsonObject, JsonObject> operationRunner) {
        this(availableCheck, operationRunner, () -> -1L, DEFAULT_MAX_ENTRIES);
    }

    /** 创建进程内直通只读入口，附带当前服务端刻供给并使用默认容量上限。 */
    public DirectServerReads(Predicate<String> availableCheck,
                             BiFunction<String, JsonObject, JsonObject> operationRunner,
                             LongSupplier currentTick) {
        this(availableCheck, operationRunner, currentTick, DEFAULT_MAX_ENTRIES);
    }

    /** 创建进程内直通只读入口，可显式指定服务端刻供给与有界缓存上限。 */
    public DirectServerReads(Predicate<String> availableCheck,
                             BiFunction<String, JsonObject, JsonObject> operationRunner,
                             LongSupplier currentTick,
                             int maxEntries) {
        this.availableCheck = Objects.requireNonNull(availableCheck, "availableCheck");
        this.operationRunner = Objects.requireNonNull(operationRunner, "operationRunner");
        this.currentTick = Objects.requireNonNull(currentTick, "currentTick");
        if (maxEntries <= 0) {
            throw new IllegalArgumentException("maxEntries must be positive: " + maxEntries);
        }
        this.maxEntries = maxEntries;
        this.snapshots = new LinkedHashMap<>(Math.min(maxEntries, 32), 0.75f, false) {
            @Override protected boolean removeEldestEntry(Map.Entry<UUID, ClientRequest.Snapshot> eldest) {
                return size() > DirectServerReads.this.maxEntries;
            }
        };
    }

    @Override public boolean available(String operationId) {
        if (operationId == null || operationId.isBlank()) return false;
        return availableCheck.test(operationId);
    }

    @Override public Optional<UUID> ask(String operationId, JsonObject arguments) {
        // 先核对操作是否开放，未开放时直接返回空，避免白跑服务端读取实现。
        if (!available(operationId)) return Optional.empty();
        UUID requestId = UUID.randomUUID();
        JsonObject requestCopy = arguments == null ? new JsonObject() : arguments.deepCopy();
        long tick = currentTick.getAsLong();
        ClientRequest.Snapshot snapshot = runSynchronously(requestId, operationId, requestCopy, tick);
        synchronized (snapshots) {
            snapshots.put(requestId, snapshot);
        }
        return Optional.of(requestId);
    }

    @Override public Optional<ClientRequest.Snapshot> answer(UUID request) {
        if (request == null) return Optional.empty();
        synchronized (snapshots) {
            return Optional.ofNullable(snapshots.get(request));
        }
    }

    // 在服务端进程内当场执行只读操作，把正常返回、显式拒绝与意外异常统一折算为已结算的快照。
    private ClientRequest.Snapshot runSynchronously(UUID requestId, String operationId,
                                                    JsonObject requestCopy, long tick) {
        try {
            JsonObject result = operationRunner.apply(operationId, requestCopy);
            if (result == null) {
                return new ClientRequest.Snapshot(requestId, operationId, 1, false,
                        ClientRequest.Status.FAILED, ClientRequest.Effect.NOT_APPLIED, false,
                        "empty_result", "服务端未返回读数结果", tick, new JsonObject());
            }
            return new ClientRequest.Snapshot(requestId, operationId, 1, false,
                    ClientRequest.Status.SUCCEEDED, ClientRequest.Effect.APPLIED, false,
                    "ok", "", tick, result);
        } catch (ServerOperationException rejected) {
            String message = rejected.getMessage() == null ? "" : rejected.getMessage();
            return new ClientRequest.Snapshot(requestId, operationId, 1, false,
                    ClientRequest.Status.REJECTED, ClientRequest.Effect.NOT_APPLIED, false,
                    rejected.code(), message, tick, new JsonObject());
        } catch (RuntimeException failed) {
            String message = failed.getMessage() == null ? failed.getClass().getSimpleName() : failed.getMessage();
            return new ClientRequest.Snapshot(requestId, operationId, 1, false,
                    ClientRequest.Status.FAILED, ClientRequest.Effect.NOT_APPLIED, false,
                    "execution_failed", message, tick, new JsonObject());
        }
    }
}
