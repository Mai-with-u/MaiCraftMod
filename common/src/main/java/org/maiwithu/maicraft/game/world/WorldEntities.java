// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.world;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;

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

    /**
     * 返回中心点周围 {@code radiusBlocks} 格内的已加载实体遍历视图：以实体坐标到中心的距离计，
     * 恰好等于半径的算在内。端侧分派与单参 {@link #loaded(Level)} 同一条路，范围过滤只在遍历视图上
     * 原样滤掉范围外的，不重排也不复制，中心为空引用时返回空列表。
     */
    public static Iterable<Entity> loaded(Level level, Vec3 center, double radiusBlocks) {
        if (center == null) return List.of();
        Iterable<Entity> all = loaded(level);
        double radiusSquared = radiusBlocks * radiusBlocks;
        return () -> new Iterator<>() {
            private final Iterator<Entity> source = all.iterator();
            private Entity ahead;

            @Override public boolean hasNext() {
                while (ahead == null && source.hasNext()) {
                    Entity candidate = source.next();
                    if (candidate.distanceToSqr(center) <= radiusSquared) ahead = candidate;
                }
                return ahead != null;
            }

            @Override public Entity next() {
                if (!hasNext()) throw new NoSuchElementException();
                Entity found = ahead;
                ahead = null;
                return found;
            }
        };
    }

    /** 仅客户端侧的实体遍历隔离类：专用服务端不会加载本类，避免 NoClassDefFoundError。 */
    private static final class ClientOnly {
        private ClientOnly() {}

        private static Iterable<Entity> loaded(Level level) {
            return level instanceof ClientLevel clientLevel ? clientLevel.entitiesForRendering() : List.of();
        }
    }
}
