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
 * <p>客户端世界遍历渲染侧已同步实体，服务端世界遍历已加载全部实体；两者均只读已加载世界，不触发区块加载。
 */
public final class WorldEntities {
    private WorldEntities() {}

    /** 返回当前世界已加载实体的只读遍历视图；未知世界类型或空引用时返回空列表。 */
    public static Iterable<Entity> loaded(Level level) {
        // 客户端读同步到本机的实体列表，服务端读服务端世界已加载实体，上层无需关心具体端侧类型。
        if (level instanceof ClientLevel clientLevel) {
            return clientLevel.entitiesForRendering();
        }
        if (level instanceof ServerLevel serverLevel) {
            return serverLevel.getAllEntities();
        }
        return List.of();
    }
}
