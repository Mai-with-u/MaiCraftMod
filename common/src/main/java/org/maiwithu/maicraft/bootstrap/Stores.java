// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import java.nio.file.Path;
import java.util.Objects;

import org.maiwithu.maicraft.ability.design.api.DesignStore;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;

/**
 * 存放位置：这个世界的文档库、实例设计文档库与世界身份编号、实例的配置目录——
 * 设计库、机器档案与导出按它们落盘。新加一个落盘的去处，加在这里并传入所在组即可。
 */
record Stores(
        DocumentStore worldDocuments,
        /** 实例共享的设计图纸文档库：建筑设计能力与双端同步器共用同一条常驻长连接。 */
        DocumentStore designDocuments,
        /** 这个世界的身份编号：机器档案按它分开存。 */
        String worldKey,
        /** 这个游戏实例的配置目录：设计库放在这里，导出写到实例的 schematics 目录。 */
        Path configDirectory,
        /** 角色实际开箱和夜休走过的路，按自己的世界与身份保存。 */
        DecisionExperience experience) {

    Stores(DocumentStore worldDocuments, String worldKey, Path configDirectory) {
        this(worldDocuments, new DocumentStore(DesignStore.fileIn(Objects.requireNonNull(configDirectory, "configDirectory"))),
                worldKey, configDirectory, new DecisionExperience(worldDocuments, worldKey));
    }

    /** 实际启动创建测试另传一份已接好世界时钟与档位的经验实例，其余落盘位置照常按世界编号和配置目录建。 */
    Stores(DocumentStore worldDocuments, String worldKey, Path configDirectory, DecisionExperience experience) {
        this(worldDocuments, new DocumentStore(DesignStore.fileIn(Objects.requireNonNull(configDirectory, "configDirectory"))),
                worldKey, configDirectory, experience);
    }

    Stores {
        Objects.requireNonNull(worldDocuments, "worldDocuments");
        Objects.requireNonNull(experience, "experience");
        Objects.requireNonNull(designDocuments, "designDocuments");
        Objects.requireNonNull(worldKey, "worldKey");
        Objects.requireNonNull(configDirectory, "configDirectory");
    }
}
