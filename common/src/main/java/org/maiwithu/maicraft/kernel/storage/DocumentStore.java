// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.storage;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.UnaryOperator;
import org.sqlite.JDBC;
import org.sqlite.SQLiteConfig;

/**
 * 所有世界共用一个 SQLite 文档库：每个文档按范围、世界身份和键定位，事务提交成功才算写进去了。
 *
 * <p>这里只负责库文件本身的创建、打开、关闭和键值读写；每种文档里存什么、怎么编解码，
 * 由各能力或后续的任务模型自己决定。</p>
 */
public final class DocumentStore {
    /** 库文件固定叫这个名字，放在各游戏目录的 config 下；与旧版本的数据文件互不重叠。 */
    public static final String FILE_NAME = "state.sqlite";
    // application_id 写进库文件头：误指到别的程序或旧版本建的同名库时，直接拒绝打开，不猜表结构。
    private static final int APPLICATION_ID = 0x4d414932;
    private static final int FORMAT_VERSION = 1;
    private final Path file;
    private final ConcurrentHashMap<String, AtomicLong> scopeVersions = new ConcurrentHashMap<>();
    private final AtomicLong globalVersion = new AtomicLong();
    /** 库文件建表与 WAL 模式初始化锁与完成标志：首次建库后跳过重复建表检查与 WAL 写锁争抢。 */
    private final Object initializeLock = new Object();
    private volatile boolean initialized;

    public DocumentStore(Path file) { this.file = file.toAbsolutePath().normalize(); }

    /** 单条文档超过字节预算时整条拒绝，不做截断：被截断的文档恢复出来是错的。 */
    public static final class OverBudget extends IOException {
        OverBudget() { super("document_exceeds_budget"); }
    }

    /** 增量同步读出的一条文档或删除墓碑：附带在权威库中的严格单调递增版本号。 */
    public record SyncEntry(String scope, String identity, String key, long revision, boolean deleted, String payload) {
        public SyncEntry {
            Objects.requireNonNull(scope, "scope");
            Objects.requireNonNull(identity, "identity");
            Objects.requireNonNull(key, "key");
        }
    }

    /** 一次批量原子写入或删除的文档变更项。 */
    public record SyncMutation(String scope, String identity, String key, boolean deleted, String payload) {
        public SyncMutation {
            Objects.requireNonNull(scope, "scope");
            Objects.requireNonNull(identity, "identity");
            Objects.requireNonNull(key, "key");
            if (!deleted && payload == null) throw new IllegalArgumentException("非删除变更必须携带正文");
        }
    }

    /** 外部附属库（如独立图纸库）编入统一同步版本号时的变更元数据。 */
    public record ExternalRevision(String scope, String identity, String key, boolean deleted) {
        public ExternalRevision {
            Objects.requireNonNull(scope, "scope");
            Objects.requireNonNull(identity, "identity");
            Objects.requireNonNull(key, "key");
        }
    }

    /** 读取一个文档；库文件还不存在时按"没有"返回，而不是报错。 */
    public String read(String scope, String identity, String key, int limit) throws IOException {
        if (Files.notExists(file)) return null;
        try (var connection = open()) { return readRow(connection, scope, identity, key, limit); }
        catch (SQLException failure) { throw new IOException("document_read_failed", failure); }
    }

    /** 写入一个文档；onlyIfAbsent 为真时，键已存在就不动原文并返回假，用于只允许第一个写入者生效的场合。 */
    public boolean write(String scope, String identity, String key, String json, boolean onlyIfAbsent) throws IOException {
        Files.createDirectories(file.getParent());
        String conflict = onlyIfAbsent ? "DO NOTHING" : "DO UPDATE SET payload=excluded.payload";
        try (var connection = open(); var transaction = connection.createStatement()) {
            transaction.execute("BEGIN IMMEDIATE");
            try {
                boolean changed;
                try (var statement = connection.prepareStatement("INSERT INTO documents VALUES(?,?,?,?) "
                        + "ON CONFLICT(scope,identity_key,document_key) " + conflict)) {
                    bind(statement, scope, identity, key, json);
                    changed = statement.executeUpdate() != 0;
                }
                if (changed) recordRevision(connection, scope, identity, key, false);
                transaction.execute("COMMIT");
                if (changed) bumpScopeVersion(scope);
                return changed;
            } catch (SQLException | RuntimeException failure) {
                rollbackQuietly(transaction, failure);
                throw failure;
            }
        } catch (SQLException failure) { throw new IOException("document_write_failed", failure); }
    }

    public boolean contains(String scope, String identity, String key) throws IOException {
        if (Files.notExists(file)) return false;
        try (var connection = open(); var statement = connection.prepareStatement(
                "SELECT 1 FROM documents WHERE scope=? AND identity_key=? AND document_key=?")) {
            statement.setString(1, scope); statement.setString(2, identity); statement.setString(3, key);
            try (var result = statement.executeQuery()) { return result.next(); }
        } catch (SQLException failure) { throw new IOException("document_lookup_failed", failure); }
    }

    /**
     * 一个范围、一个世界身份下所有文档的键，按键排序；库文件还不存在时是空表。
     * 只列键不读正文：要按内容找（例如哪份机器档案盖住了某一格）的调用方，再逐篇按键读。
     */
    public List<String> keys(String scope, String identity) throws IOException {
        if (Files.notExists(file)) return List.of();
        try (var connection = open(); var statement = connection.prepareStatement(
                "SELECT document_key FROM documents WHERE scope=? AND identity_key=? ORDER BY document_key")) {
            statement.setString(1, scope); statement.setString(2, identity);
            List<String> keys = new ArrayList<>();
            try (var result = statement.executeQuery()) {
                while (result.next()) keys.add(result.getString(1));
            }
            return List.copyOf(keys);
        } catch (SQLException failure) { throw new IOException("document_list_failed", failure); }
    }

    /**
     * 读改写一个文档：先取写锁再在同一个事务里完成读、改、写，两个并发修改不会各自基于旧文互相覆盖。
     * 改写结果超过预算时整个事务回滚，原文保持不动。
     */
    public String update(String scope, String identity, String key, int limit, UnaryOperator<String> update) throws IOException {
        Files.createDirectories(file.getParent());
        try (var connection = open(); var transaction = connection.createStatement()) {
            transaction.execute("BEGIN IMMEDIATE");
            try {
                String next = update.apply(readRow(connection, scope, identity, key, limit));
                if (next.getBytes(StandardCharsets.UTF_8).length > limit) throw new OverBudget();
                try (var statement = connection.prepareStatement("INSERT INTO documents VALUES(?,?,?,?) "
                        + "ON CONFLICT(scope,identity_key,document_key) DO UPDATE SET payload=excluded.payload")) {
                    bind(statement, scope, identity, key, next);
                    statement.executeUpdate();
                }
                recordRevision(connection, scope, identity, key, false);
                transaction.execute("COMMIT");
                bumpScopeVersion(scope);
                return next;
            } catch (SQLException | IOException | RuntimeException failure) {
                rollbackQuietly(transaction, failure);
                throw failure;
            }
        } catch (SQLException failure) { throw new IOException("document_update_failed", failure); }
    }

    /**
     * 把一个世界身份名下的文档整体改挂到另一个身份名下：新身份名下还一条文档都没有时才搬，已经在用就不动，
     * 不把两份数据混在一起。先取写锁再在同一个事务里核对与改挂，返回搬了几条；库文件还不存在时什么都不做。
     */
    public int moveIdentity(String from, String to) throws IOException {
        if (Files.notExists(file)) return 0;
        try (var connection = open(); var transaction = connection.createStatement()) {
            transaction.execute("BEGIN IMMEDIATE");
            try {
                int moved = 0;
                boolean taken;
                try (var check = connection.prepareStatement("SELECT 1 FROM documents WHERE identity_key=? LIMIT 1")) {
                    check.setString(1, to);
                    try (var result = check.executeQuery()) { taken = result.next(); }
                }
                if (!taken) {
                    List<String[]> movedRows = listIdentityRows(connection, from);
                    try (var statement = connection.prepareStatement(
                            "UPDATE documents SET identity_key=? WHERE identity_key=?")) {
                        statement.setString(1, to); statement.setString(2, from);
                        moved = statement.executeUpdate();
                    }
                    // 身份改挂后同步刷新旧身份墓碑与新身份版本号，保证增量同步与底层文档保持一致。
                    for (String[] row : movedRows) {
                        recordRevision(connection, row[0], from, row[1], true);
                        recordRevision(connection, row[0], to, row[1], false);
                    }
                }
                transaction.execute("COMMIT");
                if (moved > 0) globalVersion.incrementAndGet();
                return moved;
            } catch (SQLException | RuntimeException failure) {
                rollbackQuietly(transaction, failure);
                throw failure;
            }
        } catch (SQLException failure) { throw new IOException("document_move_failed", failure); }
    }

    /** 删除一个文档；库里其他文档不受影响。真正删除已有文档时记一条删除墓碑并递增版本号。 */
    public void delete(String scope, String identity, String key) throws IOException {
        if (Files.notExists(file)) return;
        try (var connection = open(); var transaction = connection.createStatement()) {
            transaction.execute("BEGIN IMMEDIATE");
            try {
                boolean deleted;
                try (var statement = connection.prepareStatement(
                        "DELETE FROM documents WHERE scope=? AND identity_key=? AND document_key=?")) {
                    statement.setString(1, scope); statement.setString(2, identity); statement.setString(3, key);
                    deleted = statement.executeUpdate() > 0;
                }
                if (deleted) recordRevision(connection, scope, identity, key, true);
                transaction.execute("COMMIT");
                if (deleted) bumpScopeVersion(scope);
            } catch (SQLException | RuntimeException failure) {
                rollbackQuietly(transaction, failure);
                throw failure;
            }
        } catch (SQLException failure) { throw new IOException("document_delete_failed", failure); }
    }

    /** 当前文档库持久化同步版本号：每次真实写入、更新或删除严格单调递增；库不存在时为 0。 */
    public long currentRevision() throws IOException {
        if (Files.notExists(file)) return 0L;
        try (var connection = open()) {
            return readCurrentRevision(connection);
        } catch (SQLException failure) { throw new IOException("document_revision_read_failed", failure); }
    }

    /**
     * 读取指定身份与作用域集合下的同步文档条目：
     * {@code sinceRevision <= 0} 返回当前全部存活文档；{@code sinceRevision > 0} 返回版本号大于该值的变更与删除墓碑。
     * 条目按版本号、作用域、身份与键升序排列，便于确定性分页。
     */
    public List<SyncEntry> changesSince(long sinceRevision, Collection<String> identities,
                                        Collection<String> scopes, int payloadLimit) throws IOException {
        if (Files.notExists(file) || identities == null || identities.isEmpty() || scopes == null || scopes.isEmpty()) {
            return List.of();
        }
        List<String> identityList = List.copyOf(new LinkedHashSet<>(identities));
        List<String> scopeList = List.copyOf(new LinkedHashSet<>(scopes));
        try (var connection = open()) {
            return queryChanges(connection, sinceRevision, identityList, scopeList, payloadLimit);
        } catch (SQLException failure) { throw new IOException("document_sync_read_failed", failure); }
    }

    /**
     * 在单个写锁事务内原子应用一批文档变更（写入或删除墓碑），递增同步版本号并返回提交后的最新版本号。
     * 任一非删除条目超过字节预算时整批回滚并抛出 {@link OverBudget}。
     */
    public long applyMutations(List<SyncMutation> mutations, int payloadLimit) throws IOException {
        Objects.requireNonNull(mutations, "mutations");
        if (mutations.isEmpty()) return currentRevision();
        Files.createDirectories(file.getParent());
        Set<String> touchedScopes = new LinkedHashSet<>();
        try (var connection = open(); var transaction = connection.createStatement()) {
            transaction.execute("BEGIN IMMEDIATE");
            try {
                long latest = applyMutationsInTransaction(connection, mutations, payloadLimit, touchedScopes);
                transaction.execute("COMMIT");
                touchedScopes.forEach(this::bumpScopeVersion);
                return latest;
            } catch (SQLException | IOException | RuntimeException failure) {
                rollbackQuietly(transaction, failure);
                throw failure;
            }
        } catch (SQLException failure) { throw new IOException("document_batch_write_failed", failure); }
    }

    /** 读取附属库已并入统一版本号的同步游标；库不存在或从未记录时返回 0。 */
    public long syncCursor(String cursorName) throws IOException {
        Objects.requireNonNull(cursorName, "cursorName");
        if (Files.notExists(file)) return 0L;
        try (var connection = open(); var statement = connection.prepareStatement(
                "SELECT value FROM document_sync_cursors WHERE name=?")) {
            statement.setString(1, cursorName);
            try (var result = statement.executeQuery()) {
                return result.next() ? result.getLong(1) : 0L;
            }
        } catch (SQLException failure) { throw new IOException("document_cursor_read_failed", failure); }
    }

    /**
     * 把外部附属库（例如独立图纸库）的新增或删除元数据原子编入本库的统一严格单调递增版本号并推进游标，
     * 避免跨库各自编号导致单一 {@code since_revision} 漏同步。
     */
    public long recordExternalRevisions(String cursorName, long newCursorValue,
                                        List<ExternalRevision> entries) throws IOException {
        Objects.requireNonNull(cursorName, "cursorName");
        Objects.requireNonNull(entries, "entries");
        if (entries.isEmpty()) return currentRevision();
        Files.createDirectories(file.getParent());
        try (var connection = open(); var transaction = connection.createStatement()) {
            transaction.execute("BEGIN IMMEDIATE");
            try {
                long currentCursor = readSyncCursor(connection, cursorName);
                long latest = readCurrentRevision(connection);
                if (newCursorValue > currentCursor) {
                    for (ExternalRevision entry : entries) {
                        latest = recordRevision(connection, entry.scope(), entry.identity(), entry.key(), entry.deleted());
                    }
                    writeSyncCursor(connection, cursorName, newCursorValue);
                }
                transaction.execute("COMMIT");
                return latest;
            } catch (SQLException | RuntimeException failure) {
                rollbackQuietly(transaction, failure);
                throw failure;
            }
        } catch (SQLException failure) { throw new IOException("document_external_revision_failed", failure); }
    }

    /** 指定范围当前在本实例下的写入版本号：无写入时保持不变，供调用方跳过重复开库轮询。 */
    public long scopeVersion(String scope) {
        AtomicLong counter = scopeVersions.get(scope);
        return globalVersion.get() + (counter == null ? 0L : counter.get());
    }

    private void bumpScopeVersion(String scope) {
        scopeVersions.computeIfAbsent(scope, ignored -> new AtomicLong()).incrementAndGet();
    }

    private static void bind(PreparedStatement statement, String scope, String identity, String key, String json) throws SQLException {
        statement.setString(1, scope); statement.setString(2, identity);
        statement.setString(3, key); statement.setString(4, json);
    }

    private static String readRow(Connection connection, String scope, String identity, String key, int limit) throws IOException {
        // 先在 SQLite 内部量字节数再决定要不要把内容带进 JVM，超预算的大文档不会先整个读进内存。
        try (var statement = connection.prepareStatement("SELECT length(CAST(payload AS BLOB)), "
                + "CASE WHEN length(CAST(payload AS BLOB))<=? THEN payload END FROM documents "
                + "WHERE scope=? AND identity_key=? AND document_key=?")) {
            statement.setInt(1, limit); statement.setString(2, scope);
            statement.setString(3, identity); statement.setString(4, key);
            try (var result = statement.executeQuery()) {
                if (!result.next()) return null;
                if (result.getLong(1) > limit) throw new OverBudget();
                return result.getString(2);
            }
        } catch (SQLException failure) { throw new IOException("document_read_failed", failure); }
    }

    // 打开连接并确认库的格式：WAL 允许多个读者同时读，NORMAL 在 WAL 模式下兼顾崩溃安全与写入速度，避免每笔提交触发长刷盘阻塞。
    Connection open() throws SQLException, IOException {
        boolean needsInit = !initialized || Files.notExists(file);
        var config = new SQLiteConfig();
        config.setBusyTimeout(5000);
        config.setSynchronous(SQLiteConfig.SynchronousMode.NORMAL);
        Connection connection = JDBC.createConnection("jdbc:sqlite:" + file, config.toProperties());
        try {
            if (needsInit) {
                synchronized (initializeLock) {
                    initialize(connection);
                    try (var statement = connection.createStatement()) { statement.execute("PRAGMA journal_mode=WAL"); }
                    initialized = true;
                }
            }
            return connection;
        } catch (SQLException | IOException | RuntimeException failure) {
            try { connection.close(); } catch (SQLException close) { failure.addSuppressed(close); }
            throw failure;
        }
    }

    /** 首次打开时建表；库已存在但归属或版本对不上时拒绝打开，避免把别人的数据当自己的读。 */
    private static void initialize(Connection connection) throws SQLException, IOException {
        try (var statement = connection.createStatement()) {
            int version, application;
            // 一次读出格式版本和归属，避免另一个线程正在首次建库时读到只写了一半的头信息。
            try (var result = statement.executeQuery("SELECT user_version, application_id FROM pragma_user_version, pragma_application_id")) {
                result.next(); version = result.getInt(1); application = result.getInt(2);
            }
            if (version == FORMAT_VERSION && application == APPLICATION_ID) {
                // 100% 兼容既有老库：保持 APPLICATION_ID 与 FORMAT_VERSION 不变，仅在缺同步版本表时懒升级并回填。
                if (!hasRevisionTables(statement)) ensureRevisionTablesInTransaction(connection, statement);
                return;
            }
            if (version != 0 || application != 0) throw new IOException("unsupported_document_database");
            // 两个地方可能同时首次保存：先取得写锁，再核对一遍并建同一套表。
            statement.execute("BEGIN IMMEDIATE");
            try {
                try (var result = statement.executeQuery("PRAGMA user_version")) { result.next(); version = result.getInt(1); }
                if (version == 0) {
                    try (var result = statement.executeQuery("SELECT count(*) FROM sqlite_master")) {
                        result.next();
                        if (result.getInt(1) != 0) throw new IOException("foreign_document_database");
                    }
                    statement.execute("CREATE TABLE documents (scope TEXT NOT NULL, identity_key TEXT NOT NULL, "
                            + "document_key TEXT NOT NULL, payload TEXT NOT NULL, "
                            + "PRIMARY KEY(scope,identity_key,document_key)) WITHOUT ROWID");
                    createRevisionSchema(statement);
                    statement.execute("PRAGMA application_id=" + APPLICATION_ID);
                    statement.execute("PRAGMA user_version=" + FORMAT_VERSION);
                } else {
                    try (var result = statement.executeQuery("PRAGMA application_id")) { result.next(); application = result.getInt(1); }
                    if (version != FORMAT_VERSION || application != APPLICATION_ID) throw new IOException("unsupported_document_database");
                    if (!hasRevisionTables(statement)) {
                        createRevisionSchema(statement);
                        backfillLegacyRevisions(connection);
                    }
                }
                statement.execute("COMMIT");
            } catch (SQLException | IOException failure) {
                rollbackQuietly(statement, failure);
                throw failure;
            }
        }
    }

    private static boolean hasRevisionTables(Statement statement) throws SQLException {
        try (var result = statement.executeQuery("SELECT count(*) FROM sqlite_master WHERE type='table' "
                + "AND name IN ('document_revisions','document_revision_seq','document_sync_cursors')")) {
            return result.next() && result.getInt(1) == 3;
        }
    }

    private static void ensureRevisionTablesInTransaction(Connection connection, Statement statement) throws SQLException {
        statement.execute("BEGIN IMMEDIATE");
        try {
            if (!hasRevisionTables(statement)) {
                createRevisionSchema(statement);
                backfillLegacyRevisions(connection);
            }
            statement.execute("COMMIT");
        } catch (SQLException | RuntimeException failure) {
            rollbackQuietly(statement, failure);
            throw failure;
        }
    }

    private static void createRevisionSchema(Statement statement) throws SQLException {
        statement.execute("CREATE TABLE IF NOT EXISTS document_revision_seq ("
                + "id INTEGER PRIMARY KEY CHECK (id = 1), current_revision INTEGER NOT NULL)");
        statement.execute("INSERT OR IGNORE INTO document_revision_seq(id, current_revision) VALUES (1, 0)");
        statement.execute("CREATE TABLE IF NOT EXISTS document_revisions ("
                + "scope TEXT NOT NULL, identity_key TEXT NOT NULL, document_key TEXT NOT NULL, "
                + "revision INTEGER NOT NULL, deleted INTEGER NOT NULL, "
                + "PRIMARY KEY(scope, identity_key, document_key)) WITHOUT ROWID");
        statement.execute("CREATE INDEX IF NOT EXISTS idx_document_revisions_rev ON document_revisions(revision)");
        statement.execute("CREATE TABLE IF NOT EXISTS document_sync_cursors ("
                + "name TEXT PRIMARY KEY, value INTEGER NOT NULL) WITHOUT ROWID");
    }

    // 旧库首次打开时为已有文档补录连续版本号，确保全量拉取与后续增量同步能看见升级前的数据。
    private static void backfillLegacyRevisions(Connection connection) throws SQLException {
        List<String[]> existing = new ArrayList<>();
        try (var query = connection.prepareStatement(
                "SELECT d.scope, d.identity_key, d.document_key FROM documents d "
                        + "LEFT JOIN document_revisions r ON r.scope=d.scope AND r.identity_key=d.identity_key "
                        + "AND r.document_key=d.document_key WHERE r.scope IS NULL "
                        + "ORDER BY d.scope, d.identity_key, d.document_key");
             var result = query.executeQuery()) {
            while (result.next()) {
                existing.add(new String[]{result.getString(1), result.getString(2), result.getString(3)});
            }
        }
        for (String[] row : existing) {
            recordRevision(connection, row[0], row[1], row[2], false);
        }
    }

    private static long recordRevision(Connection connection, String scope, String identity,
                                       String key, boolean deleted) throws SQLException {
        long next = readCurrentRevision(connection) + 1L;
        try (var bump = connection.prepareStatement("UPDATE document_revision_seq SET current_revision=? WHERE id=1")) {
            bump.setLong(1, next);
            bump.executeUpdate();
        }
        try (var upsert = connection.prepareStatement(
                "INSERT INTO document_revisions(scope, identity_key, document_key, revision, deleted) VALUES(?,?,?,?,?) "
                        + "ON CONFLICT(scope, identity_key, document_key) "
                        + "DO UPDATE SET revision=excluded.revision, deleted=excluded.deleted")) {
            upsert.setString(1, scope);
            upsert.setString(2, identity);
            upsert.setString(3, key);
            upsert.setLong(4, next);
            upsert.setInt(5, deleted ? 1 : 0);
            upsert.executeUpdate();
        }
        return next;
    }

    private static long readCurrentRevision(Connection connection) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT current_revision FROM document_revision_seq WHERE id=1");
             var result = statement.executeQuery()) {
            return result.next() ? result.getLong(1) : 0L;
        }
    }

    private static long readSyncCursor(Connection connection, String cursorName) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT value FROM document_sync_cursors WHERE name=?")) {
            statement.setString(1, cursorName);
            try (var result = statement.executeQuery()) {
                return result.next() ? result.getLong(1) : 0L;
            }
        }
    }

    private static void writeSyncCursor(Connection connection, String cursorName, long value) throws SQLException {
        try (var statement = connection.prepareStatement(
                "INSERT INTO document_sync_cursors(name, value) VALUES(?,?) "
                        + "ON CONFLICT(name) DO UPDATE SET value=excluded.value")) {
            statement.setString(1, cursorName);
            statement.setLong(2, value);
            statement.executeUpdate();
        }
    }

    private static List<String[]> listIdentityRows(Connection connection, String identity) throws SQLException {
        List<String[]> rows = new ArrayList<>();
        try (var query = connection.prepareStatement(
                "SELECT scope, document_key FROM documents WHERE identity_key=? ORDER BY scope, document_key")) {
            query.setString(1, identity);
            try (var result = query.executeQuery()) {
                while (result.next()) rows.add(new String[]{result.getString(1), result.getString(2)});
            }
        }
        return rows;
    }

    private static long applyMutationsInTransaction(Connection connection, List<SyncMutation> mutations,
                                                    int payloadLimit, Set<String> touchedScopes)
            throws SQLException, IOException {
        long latest = readCurrentRevision(connection);
        for (SyncMutation mutation : mutations) {
            if (mutation.deleted()) {
                try (var delete = connection.prepareStatement(
                        "DELETE FROM documents WHERE scope=? AND identity_key=? AND document_key=?")) {
                    delete.setString(1, mutation.scope());
                    delete.setString(2, mutation.identity());
                    delete.setString(3, mutation.key());
                    delete.executeUpdate();
                }
                latest = recordRevision(connection, mutation.scope(), mutation.identity(), mutation.key(), true);
            } else {
                if (mutation.payload().getBytes(StandardCharsets.UTF_8).length > payloadLimit) throw new OverBudget();
                try (var upsert = connection.prepareStatement("INSERT INTO documents VALUES(?,?,?,?) "
                        + "ON CONFLICT(scope,identity_key,document_key) DO UPDATE SET payload=excluded.payload")) {
                    bind(upsert, mutation.scope(), mutation.identity(), mutation.key(), mutation.payload());
                    upsert.executeUpdate();
                }
                latest = recordRevision(connection, mutation.scope(), mutation.identity(), mutation.key(), false);
            }
            touchedScopes.add(mutation.scope());
        }
        return latest;
    }

    private static List<SyncEntry> queryChanges(Connection connection, long sinceRevision,
                                                List<String> identities, List<String> scopes,
                                                int payloadLimit) throws SQLException, IOException {
        StringBuilder sql = new StringBuilder("SELECT r.scope, r.identity_key, r.document_key, r.revision, r.deleted, "
                + "CASE WHEN r.deleted=1 THEN 0 ELSE length(CAST(d.payload AS BLOB)) END, "
                + "CASE WHEN r.deleted=1 THEN NULL WHEN length(CAST(d.payload AS BLOB))<=? THEN d.payload END "
                + "FROM document_revisions r LEFT JOIN documents d "
                + "ON d.scope=r.scope AND d.identity_key=r.identity_key AND d.document_key=r.document_key "
                + "WHERE r.identity_key IN (").append(placeholders(identities.size()))
                .append(") AND r.scope IN (").append(placeholders(scopes.size())).append(")");
        if (sinceRevision <= 0L) {
            sql.append(" AND r.deleted=0");
        } else {
            sql.append(" AND r.revision>?");
        }
        sql.append(" ORDER BY r.revision ASC, r.scope ASC, r.identity_key ASC, r.document_key ASC");
        List<SyncEntry> entries = new ArrayList<>();
        try (var statement = connection.prepareStatement(sql.toString())) {
            int index = 1;
            statement.setInt(index++, payloadLimit);
            for (String identity : identities) statement.setString(index++, identity);
            for (String scope : scopes) statement.setString(index++, scope);
            if (sinceRevision > 0L) statement.setLong(index, sinceRevision);
            try (var result = statement.executeQuery()) {
                while (result.next()) {
                    boolean deleted = result.getInt(5) != 0;
                    long byteLength = result.getLong(6);
                    if (!deleted && byteLength > payloadLimit) throw new OverBudget();
                    entries.add(new SyncEntry(result.getString(1), result.getString(2), result.getString(3),
                            result.getLong(4), deleted, deleted ? null : result.getString(7)));
                }
            }
        }
        return List.copyOf(entries);
    }

    private static String placeholders(int count) {
        StringBuilder out = new StringBuilder(count * 2 - 1);
        for (int i = 0; i < count; i++) {
            if (i > 0) out.append(',');
            out.append('?');
        }
        return out.toString();
    }

    private static void rollbackQuietly(Statement transaction, Throwable failure) {
        try { transaction.execute("ROLLBACK"); }
        catch (SQLException rollback) { failure.addSuppressed(rollback); }
    }
}
