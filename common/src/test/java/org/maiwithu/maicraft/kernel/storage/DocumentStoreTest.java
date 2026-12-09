// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.storage;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.JDBC;
import org.sqlite.SQLiteConfig;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 文档库的离线测试：全部走临时目录，不碰真实存档路径。 */
class DocumentStoreTest {
    private static final int LIMIT = 1024;

    @Test
    void writtenDocumentReadsBack(@TempDir Path temp) throws IOException {
        var store = new DocumentStore(temp.resolve("state.sqlite"));
        assertTrue(store.write("state", identity("world-a"), "checkpoint", "{\"hp\":10}", false));
        assertTrue(store.contains("state", identity("world-a"), "checkpoint"));
        assertEquals("{\"hp\":10}", store.read("state", identity("world-a"), "checkpoint", LIMIT));
    }

    @Test
    void keysListOneScopeAndIdentityInOrder(@TempDir Path temp) throws IOException {
        var store = new DocumentStore(temp.resolve("state.sqlite"));
        assertEquals(List.of(), store.keys("machine", identity("world-a")), "库还没建时是空表");
        store.write("machine", identity("world-a"), "b", "{}", false);
        store.write("machine", identity("world-a"), "a", "{}", false);
        store.write("machine", identity("world-b"), "c", "{}", false);
        store.write("state", identity("world-a"), "d", "{}", false);
        // 只列同一范围、同一世界的键：别的世界、别的用途的文档不混进来。
        assertEquals(List.of("a", "b"), store.keys("machine", identity("world-a")));
    }

    @Test
    void missingStoreReadsAsAbsent(@TempDir Path temp) throws IOException {
        var store = new DocumentStore(temp.resolve("state.sqlite"));
        assertFalse(store.contains("state", identity("world-a"), "checkpoint"));
        assertNull(store.read("state", identity("world-a"), "checkpoint", LIMIT));
    }

    @Test
    void onlyIfAbsentKeepsExistingValue(@TempDir Path temp) throws IOException {
        var store = new DocumentStore(temp.resolve("state.sqlite"));
        store.write("state", identity("world-a"), "claim", "first", false);
        assertFalse(store.write("state", identity("world-a"), "claim", "second", true));
        assertEquals("first", store.read("state", identity("world-a"), "claim", LIMIT));
    }

    @Test
    void updatesAndDeletesInPlace(@TempDir Path temp) throws IOException {
        var store = new DocumentStore(temp.resolve("state.sqlite"));
        store.write("state", identity("world-a"), "counter", "1", false);
        assertEquals("2", store.update("state", identity("world-a"), "counter", LIMIT, s -> String.valueOf(Integer.parseInt(s) + 1)));
        store.delete("state", identity("world-a"), "counter");
        assertNull(store.read("state", identity("world-a"), "counter", LIMIT));
    }

    @Test
    void overBudgetRejectsWholeDocument(@TempDir Path temp) throws IOException {
        var store = new DocumentStore(temp.resolve("state.sqlite"));
        String big = "x".repeat(LIMIT + 1);
        store.write("state", identity("world-a"), "big", big, false);
        // 读取和更新时按字节数拒绝；超预算的大文档不会先整个读进内存。
        assertThrows(DocumentStore.OverBudget.class, () -> store.read("state", identity("world-a"), "big", LIMIT));
        // 更新里超预算时事务回滚，原文保持不动。
        store.write("state", identity("world-a"), "small", "keep", false);
        assertThrows(DocumentStore.OverBudget.class,
                () -> store.update("state", identity("world-a"), "small", LIMIT, s -> s + big));
        assertEquals("keep", store.read("state", identity("world-a"), "small", LIMIT));
    }

    @Test
    void worldsWithSameFileStayIsolated(@TempDir Path temp) throws IOException {
        var store = new DocumentStore(temp.resolve("state.sqlite"));
        store.write("state", identity("world-a"), "checkpoint", "A", false);
        assertNull(store.read("state", identity("world-b"), "checkpoint", LIMIT));
        assertFalse(store.contains("state", identity("world-b"), "checkpoint"));
        // 另一个世界写同一个键，互不覆盖。
        store.write("state", identity("world-b"), "checkpoint", "B", false);
        assertEquals("A", store.read("state", identity("world-a"), "checkpoint", LIMIT));
        assertEquals("B", store.read("state", identity("world-b"), "checkpoint", LIMIT));
    }

    @Test
    void identityDatabaseSitsBesideDirectory(@TempDir Path temp) {
        var identity = new StateIdentity(identity("world-a"), temp.resolve("state"));
        assertEquals(temp.resolve("state.sqlite"), identity.databaseFile());
    }

    @Test
    void identityKeyMustBeHexHash(@TempDir Path temp) {
        assertThrows(IllegalArgumentException.class, () -> new StateIdentity("not-a-hash", temp.resolve("state")));
    }

    @Test
    void scopeVersionAdvancesPerScopeAndOnMove(@TempDir Path temp) throws IOException {
        var store = new DocumentStore(temp.resolve("state.sqlite"));
        assertEquals(0L, store.scopeVersion("alpha"));
        assertTrue(store.write("alpha", identity("world-a"), "k1", "first", false));
        long alphaInitial = store.scopeVersion("alpha");
        assertEquals(1L, alphaInitial);
        assertEquals(0L, store.scopeVersion("beta"));

        // onlyIfAbsent 被现有键拦截时不推进版本号。
        assertFalse(store.write("alpha", identity("world-a"), "k1", "second", true));
        assertEquals(alphaInitial, store.scopeVersion("alpha"));

        store.update("alpha", identity("world-a"), "k1", LIMIT, old -> old + "!");
        assertEquals(alphaInitial + 1L, store.scopeVersion("alpha"));

        store.delete("alpha", identity("world-a"), "k1");
        assertEquals(alphaInitial + 2L, store.scopeVersion("alpha"));
        store.delete("alpha", identity("world-a"), "k1");
        assertEquals(alphaInitial + 2L, store.scopeVersion("alpha"));

        store.write("beta", identity("world-a"), "k2", "beta-value", false);
        long betaBeforeMove = store.scopeVersion("beta");
        assertEquals(1, store.moveIdentity(identity("world-a"), identity("world-b")));
        assertEquals(alphaInitial + 3L, store.scopeVersion("alpha"));
        assertEquals(betaBeforeMove + 1L, store.scopeVersion("beta"));
    }

    @Test
    void revisionsAdvanceMonotonicallyWithTombstonesAndWorldIsolation(@TempDir Path temp) throws IOException {
        var store = new DocumentStore(temp.resolve("state.sqlite"));
        String worldA = identity("world-a");
        String worldB = identity("world-b");
        assertEquals(0L, store.currentRevision());

        // 写入、更新、删除都会严格递增版本号；世界 A 与世界 B 按身份隔离。
        store.write("world-memory", worldA, "memory", "{\"a\":1}", false);
        long rev1 = store.currentRevision();
        assertEquals(1L, rev1);

        store.write("world-memory", worldB, "memory", "{\"b\":1}", false);
        long rev2 = store.currentRevision();
        assertEquals(2L, rev2);

        store.write("reserved-items", worldA, "reservations", "{\"r\":1}", false);
        long rev3 = store.currentRevision();
        assertEquals(3L, rev3);

        store.delete("reserved-items", worldA, "reservations");
        long rev4 = store.currentRevision();
        assertEquals(4L, rev4);

        // 全量读取（sinceRevision <= 0）只返回存活文档，不含已删除墓碑，且不泄露 worldB。
        List<DocumentStore.SyncEntry> fullA = store.changesSince(
                0L, List.of(worldA), List.of("world-memory", "reserved-items"), LIMIT);
        assertEquals(1, fullA.size());
        assertEquals("world-memory", fullA.getFirst().scope());
        assertFalse(fullA.getFirst().deleted());
        assertEquals("{\"a\":1}", fullA.getFirst().payload());

        // 增量读取（sinceRevision > 0）返回之后的删除墓碑，便于另一端同步删除。
        List<DocumentStore.SyncEntry> deltaA = store.changesSince(
                rev1, List.of(worldA), List.of("world-memory", "reserved-items"), LIMIT);
        assertEquals(1, deltaA.size());
        assertEquals("reserved-items", deltaA.getFirst().scope());
        assertTrue(deltaA.getFirst().deleted());
        assertEquals(rev4, deltaA.getFirst().revision());
        assertNull(deltaA.getFirst().payload());

        // 批量原子写入：任一条超预算时整批回滚，版本号与内容保持不变。
        String huge = "z".repeat(LIMIT + 1);
        assertThrows(DocumentStore.OverBudget.class, () -> store.applyMutations(List.of(
                new DocumentStore.SyncMutation("world-memory", worldA, "memory", false, "{\"a\":2}"),
                new DocumentStore.SyncMutation("world-memory", worldA, "huge", false, huge)), LIMIT));
        assertEquals(rev4, store.currentRevision());
        assertEquals("{\"a\":1}", store.read("world-memory", worldA, "memory", LIMIT));

        // 合法批量写入原子落盘并返回最新版本号。
        long rev6 = store.applyMutations(List.of(
                new DocumentStore.SyncMutation("world-memory", worldA, "memory", false, "{\"a\":3}"),
                new DocumentStore.SyncMutation("painful-blocks", "body", "blocks", false, "{\"blocks\":[]}")), LIMIT);
        assertEquals(rev4 + 2L, rev6);
        assertEquals("{\"a\":3}", store.read("world-memory", worldA, "memory", LIMIT));
    }

    @Test
    void legacyDatabaseWithoutRevisionTablesUpgradesCompatibly(@TempDir Path temp) throws Exception {
        Path dbFile = temp.resolve("state.sqlite");
        String worldA = identity("legacy-world");
        // 按旧版库结构仅建 documents 表并写入 APPLICATION_ID 与 FORMAT_VERSION=1，不含同步版本表。
        var config = new SQLiteConfig();
        try (Connection connection = JDBC.createConnection("jdbc:sqlite:" + dbFile, config.toProperties());
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE documents (scope TEXT NOT NULL, identity_key TEXT NOT NULL, "
                    + "document_key TEXT NOT NULL, payload TEXT NOT NULL, "
                    + "PRIMARY KEY(scope,identity_key,document_key)) WITHOUT ROWID");
            statement.execute("INSERT INTO documents VALUES('world-memory','" + worldA + "','memory','{\"legacy\":true}')");
            statement.execute("PRAGMA application_id=" + 0x4d414932);
            statement.execute("PRAGMA user_version=1");
        }

        // 用新版 DocumentStore 打开老库：原有数据可读，自动补齐同步版本且不改库头。
        var store = new DocumentStore(dbFile);
        assertEquals("{\"legacy\":true}", store.read("world-memory", worldA, "memory", LIMIT));
        assertEquals(1L, store.currentRevision());
        List<DocumentStore.SyncEntry> full = store.changesSince(0L, List.of(worldA), List.of("world-memory"), LIMIT);
        assertEquals(1, full.size());
        assertEquals("{\"legacy\":true}", full.getFirst().payload());

        store.write("world-memory", worldA, "memory", "{\"legacy\":false}", false);
        assertEquals(2L, store.currentRevision());

        // 核对库文件头 APPLICATION_ID 与 user_version 保持原值，确保 100% 向后兼容。
        try (Connection connection = JDBC.createConnection("jdbc:sqlite:" + dbFile, config.toProperties());
             Statement statement = connection.createStatement();
             var result = statement.executeQuery("SELECT user_version, application_id FROM pragma_user_version, pragma_application_id")) {
            assertTrue(result.next());
            assertEquals(1, result.getInt(1));
            assertEquals(0x4d414932, result.getInt(2));
        }
    }

    @Test
    void externalRevisionsAdvanceUnifiedCursorIdempotently(@TempDir Path temp) throws IOException {
        var store = new DocumentStore(temp.resolve("state.sqlite"));
        assertEquals(0L, store.syncCursor("designs"));
        long rev1 = store.recordExternalRevisions("designs", 3L, List.of(
                new DocumentStore.ExternalRevision("design", "instance", "id-1", false)));
        assertEquals(1L, rev1);
        assertEquals(3L, store.syncCursor("designs"));

        // 同游标重复编入保持幂等，不空转版本号。
        long revSame = store.recordExternalRevisions("designs", 3L, List.of(
                new DocumentStore.ExternalRevision("design", "instance", "id-1", false)));
        assertEquals(1L, revSame);
    }

    @Test
    void opensWalWithNormalSynchronousAndKeepsLazyInitConsistent(@TempDir Path temp)
            throws IOException, SQLException {
        // 验证开启 WAL 与 NORMAL 同步模式，并在缓存初始化标志后保持多次及跨实例读写一致。
        Path dbFile = temp.resolve("state.sqlite");
        var store = new DocumentStore(dbFile);
        try (Connection connection = store.open();
             Statement statement = connection.createStatement()) {
            try (var mode = statement.executeQuery("PRAGMA journal_mode")) {
                assertTrue(mode.next());
                assertEquals("wal", mode.getString(1));
            }
            try (var sync = statement.executeQuery("PRAGMA synchronous")) {
                assertTrue(sync.next());
                assertEquals(1, sync.getInt(1), "WAL 模式下应采用 NORMAL(1) 同步等级");
            }
        }

        assertTrue(store.write("world-memory", identity("world-a"), "memory", "{\"v\":1}", false));
        assertTrue(store.write("world-memory", identity("world-a"), "memory", "{\"v\":2}", false));
        assertEquals("{\"v\":2}", store.read("world-memory", identity("world-a"), "memory", LIMIT));

        var reopened = new DocumentStore(dbFile);
        assertEquals("{\"v\":2}", reopened.read("world-memory", identity("world-a"), "memory", LIMIT));
    }

    @Test
    void persistentConnectionReusesHandleAcrossOperationsAndClosesCleanly(@TempDir Path temp) throws IOException {
        Path dbFile = temp.resolve("state.sqlite");
        String worldA = identity("world-persistent");
        try (DocumentStore store = DocumentStore.persistent(dbFile)) {
            // 首次建库前只读不建库也不占连接。
            assertNull(store.read("world-memory", worldA, "memory", LIMIT));
            assertFalse(store.hasOpenPersistentConnection());

            assertTrue(store.write("world-memory", worldA, "memory", "{\"v\":1}", false));
            assertTrue(store.hasOpenPersistentConnection(), "首次写入后应保持常驻长连接复用");
            assertEquals("{\"v\":1}", store.read("world-memory", worldA, "memory", LIMIT));
            assertEquals("{\"v\":2}", store.update("world-memory", worldA, "memory", LIMIT, old -> "{\"v\":2}"));
            assertTrue(store.hasOpenPersistentConnection(), "连续读写与更新后仍应复用同一长连接");

            // 事务内超预算回滚后长连接必须保持健康，后续写入不受影响。
            String huge = "x".repeat(LIMIT + 1);
            assertThrows(DocumentStore.OverBudget.class,
                    () -> store.update("world-memory", worldA, "memory", LIMIT, old -> huge));
            assertTrue(store.hasOpenPersistentConnection());
            assertEquals("{\"v\":2}", store.read("world-memory", worldA, "memory", LIMIT));
            assertTrue(store.write("world-memory", worldA, "extra", "{\"ok\":true}", false));

            // 同文件其他只读实例应能通过 WAL 立即读到最新提交。
            var reader = new DocumentStore(dbFile);
            assertEquals("{\"ok\":true}", reader.read("world-memory", worldA, "extra", LIMIT));
        }

        // close 后幂等释放数据库连接，且重新打开后数据完整留存。
        try (DocumentStore reopened = DocumentStore.persistent(dbFile)) {
            assertEquals("{\"v\":2}", reopened.read("world-memory", worldA, "memory", LIMIT));
            assertEquals("{\"ok\":true}", reopened.read("world-memory", worldA, "extra", LIMIT));
            reopened.close();
            assertFalse(reopened.hasOpenPersistentConnection());
            reopened.close();
        }
    }

    /** 测试里直接用明文算出世界身份键，行为与世界身份判别用的一致。 */
    private static String identity(String world) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(world.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
