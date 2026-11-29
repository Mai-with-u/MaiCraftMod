// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.storage;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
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
