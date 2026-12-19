// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap.serverbot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.maiwithu.maicraft.ability.design.api.DesignStore;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;

/**
 * 状态库与 designs 库打开与归属决策的锁定测试：权威在就复用同一实例且不登记释放，
 * 权威缺席就自建并登记释放，两份库的判断互不影响；全部打开判断只在决策这一处发生。
 */
class ServerBotStoreOwnershipTest {

    @Test
    void 权威缺席时自建两份库并登记归属释放(@TempDir Path temp) throws IOException {
        Path stateDir = temp.resolve("maicraft");
        Files.createDirectories(stateDir);
        ServerBotStoreOwnership stores = ServerBotStoreOwnership.decide(stateDir, null, null, null);

        // 自建的长连接是谁开的谁释放；两份库都落在同一状态目录下，且是各自独立的实例。
        assertTrue(stores.ownsStateStore(), "权威缺席时应自建状态库并登记释放");
        assertTrue(stores.ownsDesignStore(), "权威缺席时应自建 designs 库并登记释放");
        assertEquals(stateDir.resolve(DesignStore.FILE_NAME), stores.designsFile());
        assertTrue(stores.stateStore() != stores.designStore(), "状态库与 designs 库应为两个独立实例");
        // 文档库长连接是惰性的：决策本身不建库文件，首次读写才建立。
        assertFalse(Files.exists(stateDir.resolve(DocumentStore.FILE_NAME)), "决策阶段不应提前建库文件");
        stores.stateStore().close();
        stores.designStore().close();
    }

    @Test
    void 权威在时复用同一实例且不登记释放(@TempDir Path temp) {
        Path stateDir = temp.resolve("maicraft");
        Path authorityDesignsFile = temp.resolve("authority").resolve(DesignStore.FILE_NAME);
        try (DocumentStore authorityState = DocumentStore.persistent(stateDir.resolve("authority-state.sqlite"));
             DocumentStore authorityDesigns = DocumentStore.persistent(stateDir.resolve("authority-designs.sqlite"))) {
            ServerBotStoreOwnership stores = ServerBotStoreOwnership.decide(
                    stateDir, authorityState, authorityDesigns, authorityDesignsFile);

            assertSame(authorityState, stores.stateStore(), "权威在时应复用同一份状态库实例");
            assertSame(authorityDesigns, stores.designStore(), "权威在时应复用同一份 designs 库实例");
            assertFalse(stores.ownsStateStore(), "复用权威库不登记释放");
            assertFalse(stores.ownsDesignStore(), "复用权威库不登记释放");
            assertEquals(authorityDesignsFile, stores.designsFile(), "designs 文件路径以权威登记的为准");
        }
    }

    @Test
    void 权威只挂接状态库时designs库自建于权威登记的文件路径(@TempDir Path temp) {
        Path stateDir = temp.resolve("maicraft");
        Path authorityDesignsFile = temp.resolve("authority").resolve(DesignStore.FILE_NAME);
        try (DocumentStore authorityState = DocumentStore.persistent(stateDir.resolve("authority-state.sqlite"))) {
            ServerBotStoreOwnership stores = ServerBotStoreOwnership.decide(
                    stateDir, authorityState, null, authorityDesignsFile);

            assertFalse(stores.ownsStateStore(), "状态库仍复用权威实例");
            assertTrue(stores.ownsDesignStore(), "designs 权威缺席时应自建并登记释放");
            assertEquals(authorityDesignsFile, stores.designsFile(), "自建也落在权威登记的文件路径上，不另开默认路径");
        }
    }

    @Test
    void designs权威缺席且无登记路径时自建于状态目录默认文件(@TempDir Path temp) {
        Path stateDir = temp.resolve("maicraft");
        try (DocumentStore authorityState = DocumentStore.persistent(stateDir.resolve("authority-state.sqlite"))) {
            ServerBotStoreOwnership stores = ServerBotStoreOwnership.decide(stateDir, authorityState, null, null);

            assertEquals(stateDir.resolve(DesignStore.FILE_NAME), stores.designsFile(), "无权威登记路径时落在状态目录默认文件");
            assertTrue(stores.ownsDesignStore(), "designs 权威缺席时应自建并登记释放");
        }
    }
}
