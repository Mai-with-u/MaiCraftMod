// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.world;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;

import java.util.List;

/**
 * 双端统一的已加载实体遍历入口：把端侧遍历差异收口在游戏接口层，避免上层行为与能力直接依赖客户端世界类型。
 *
 * <p>服务端世界遍历已加载全部实体，客户端世界在惰性内部类中遍历渲染侧已同步实体，
 * 保证专用服务端运行时永不触发客户端类加载；两者均只读已加载世界，不触发区块加载。
 */
public final class WorldEntities {
    private WorldEntities() {}

    /** 返回当前世界已加载实体的只读遍历视图；未知世界类型或空引用时返回空列表。 */
    public static Iterable<Entity> loaded(Level level) {
        if (level == null) return List.of();
        // 先处理服务端世界，确保专用服务端路径不触发任何仅客户端类解析。
        if (level instanceof ServerLevel serverLevel) {
            return serverLevel.getAllEntities();
        }
        // 仅在逻辑客户端世界才进入惰性内部类读取渲染侧实体列表。
        if (level.isClientSide()) {
            return ClientOnly.loaded(level);
        }
        return List.of();
    }

    /** 仅客户端侧的实体遍历隔离类：专用服务端不会加载本类，避免 NoClassDefFoundError。 */
    private static final class ClientOnly {
        private ClientOnly() {}

        private static Iterable<Entity> loaded(Level level) {
            return level instanceof ClientLevel clientLevel ? clientLevel.entitiesForRendering() : List.of();
        }
    }
}
