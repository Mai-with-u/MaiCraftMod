// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap.serverbot;

import java.nio.file.Path;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import org.jetbrains.annotations.Nullable;
import org.maiwithu.maicraft.ability.design.api.DesignStore;
import org.maiwithu.maicraft.bootstrap.ServerStartup;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 服务端角色状态库与设计图纸库的打开与归属，启动时在这里决定一次：
 * 优先复用 ServerLinkServices 挂接的同一份权威库（复用的不释放）；权威未挂接时自建常驻长连接
 * （谁开的谁在停服时释放）；自建打开失败降级为 null（状态库降级时不开世界作用域，designs 库降级后
 * 由建造接线按文件按需打开并在使用点如实报错）。世界作用域只接收这里的结果，不再自己问权威、
 * 也不再对同一 SQLite 文件自开第二条连接。
 */
final class ServerBotStoreOwnership {
    private static final Logger LOG = LoggerFactory.getLogger(ServerBotStoreOwnership.class);

    private final @Nullable DocumentStore stateStore;
    private final boolean ownsStateStore;
    private final Path designsFile;
    private final @Nullable DocumentStore designStore;
    private final boolean ownsDesignStore;

    private ServerBotStoreOwnership(@Nullable DocumentStore stateStore, boolean ownsStateStore,
                                    Path designsFile, @Nullable DocumentStore designStore,
                                    boolean ownsDesignStore) {
        this.stateStore = stateStore;
        this.ownsStateStore = ownsStateStore;
        this.designsFile = designsFile;
        this.designStore = designStore;
        this.ownsDesignStore = ownsDesignStore;
    }

    /** 按当前服务端决定两份库的打开与归属；全部服务的打开判断只走这一处。 */
    static ServerBotStoreOwnership open(MinecraftServer server) {
        Path stateDir = server.getWorldPath(LevelResource.ROOT).resolve("data").resolve("maicraft");
        return decide(stateDir,
                ServerStartup.authorityStateStore(server),
                ServerStartup.authorityDesignStore(server),
                ServerStartup.authorityDesignsFile(server));
    }

    /**
     * 打开与归属判断的唯一实现；authority 三参传 null 表示权威未挂接。
     * 离线测试直接调这里注入权威场景，真实路径经 {@link #open} 汇集同样的三个权威入口。
     */
    static ServerBotStoreOwnership decide(Path stateDir, @Nullable DocumentStore authorityState,
            @Nullable DocumentStore authorityDesigns, @Nullable Path authorityDesignsFile) {
        // 状态库：复用权威实例就不自建；自建的打开失败按日志降级为 null，本次跳过状态落盘。
        DocumentStore stateStore = authorityState != null
                ? authorityState : openStateStoreSafely(stateDir.resolve(DocumentStore.FILE_NAME));
        boolean ownsStateStore = authorityState == null && stateStore != null;
        // designs 库同判一次；文件路径以权威登记的为准，权威未挂接时落在同一状态目录。
        Path designsFile = authorityDesignsFile != null
                ? authorityDesignsFile : stateDir.resolve(DesignStore.FILE_NAME);
        DocumentStore designStore = authorityDesigns != null
                ? authorityDesigns : openDesignStoreSafely(designsFile);
        boolean ownsDesignStore = authorityDesigns == null && designStore != null;
        return new ServerBotStoreOwnership(stateStore, ownsStateStore, designsFile, designStore, ownsDesignStore);
    }

    private static @Nullable DocumentStore openStateStoreSafely(Path storePath) {
        try {
            return DocumentStore.persistent(storePath);
        } catch (RuntimeException failure) {
            // 文档库的连接是惰性的，这里实际兜的是构造期异常；真正的读写失败发生在使用点并就地如实报错。
            LOG.error("打开服务端角色世界存储失败（{}），本次将跳过状态落盘", storePath, failure);
            return null;
        }
    }

    private static @Nullable DocumentStore openDesignStoreSafely(Path designsPath) {
        try {
            return DocumentStore.persistent(designsPath);
        } catch (RuntimeException failure) {
            LOG.error("打开服务端角色设计图纸库失败（{}），图纸读写将按需打开并在失败时如实报错", designsPath, failure);
            return null;
        }
    }

    /** 状态库实例：复用的权威库或自建常驻长连接；打开失败降级时为 null。 */
    @Nullable DocumentStore stateStore() { return stateStore; }

    /** 状态库是否由本现场自建：自建的停服时释放，复用权威库的不释放。 */
    boolean ownsStateStore() { return ownsStateStore; }

    /** 设计图纸库的文件路径：权威登记的路径，权威未挂接时为状态目录下的默认文件名。 */
    Path designsFile() { return designsFile; }

    /** 设计图纸库实例：复用的权威库或自建常驻长连接；打开失败降级时为 null。 */
    @Nullable DocumentStore designStore() { return designStore; }

    /** 设计图纸库是否由本现场自建：自建的停服时释放，复用权威库的不释放。 */
    boolean ownsDesignStore() { return ownsDesignStore; }
}
