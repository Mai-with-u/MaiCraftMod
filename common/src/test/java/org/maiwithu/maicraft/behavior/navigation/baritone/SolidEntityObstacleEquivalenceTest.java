// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.baritone;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.entity.vehicle.ChestBoat;
import net.minecraft.world.entity.vehicle.Minecart;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.navigation.spi.MovingStructure;
import org.maiwithu.maicraft.behavior.navigation.spi.NavSolidEntityObstacles;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * 两份硬碰撞实体障碍来源的等价对照：baritone 管线的 {@code SolidEntityObstacles} 与
 * 引擎管线共用的 {@code NavSolidEntityObstacles} 对同一批实体要给出完全相同的
 * 硬碰撞结论与障碍结构，合并成一份之前先用它锁住行为。
 */
class SolidEntityObstacleEquivalenceTest {

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** 模拟潜影贝这类无须加载世界即可构造的硬壳碰撞实体（canBeCollidedWith 为 true）。 */
    private static final class SolidShellEntity extends Entity {
        SolidShellEntity() {
            super(EntityType.SHULKER, null);
        }

        @Override protected void defineSynchedData(SynchedEntityData.Builder builder) {}
        @Override protected void readAdditionalSaveData(CompoundTag tag) {}
        @Override protected void addAdditionalSaveData(CompoundTag tag) {}

        @Override public boolean canBeCollidedWith() {
            return true;
        }
    }

    /** 模拟离线的步行或乘船角色替身，避免无世界环境下触发原版骑乘事件分发。 */
    private static final class OfflineRider extends Entity {
        private final Entity mount;

        OfflineRider(Entity mount) {
            super(EntityType.ARMOR_STAND, null);
            this.mount = mount;
        }

        @Override protected void defineSynchedData(SynchedEntityData.Builder builder) {}
        @Override protected void readAdditionalSaveData(CompoundTag tag) {}
        @Override protected void addAdditionalSaveData(CompoundTag tag) {}

        @Override public Entity getVehicle() {
            return mount;
        }
    }

    @Test
    void 两份来源对同一批实体给出相同的硬碰撞结论() {
        // 停着的船、运输船、硬壳该算障碍；角色自身、正乘坐的船、可穿过的矿车与掉落物不算；
        // 每种情形两份来源要给同一个结论，合并成一份之前在这里锁住。
        Boat riddenBoat = new Boat(EntityType.BOAT, null);
        riddenBoat.setPos(0.5, 64.0, 0.5);

        OfflineRider viewer = new OfflineRider(riddenBoat);
        viewer.setPos(0.5, 64.0, 0.5);

        Boat parkedBoat = new Boat(EntityType.BOAT, null);
        parkedBoat.setPos(2.5, 64.0, 0.5);

        ChestBoat chestBoat = new ChestBoat(EntityType.CHEST_BOAT, null);
        chestBoat.setPos(4.5, 64.0, 0.5);

        SolidShellEntity shell = new SolidShellEntity();
        shell.setPos(6.5, 64.0, 0.5);

        Minecart cart = new Minecart(EntityType.MINECART, null);
        cart.setPos(8.5, 64.0, 0.5);

        ItemEntity drop = new ItemEntity(EntityType.ITEM, null);
        drop.setPos(9.5, 64.0, 0.5);

        java.util.ArrayList<Entity> entities = new java.util.ArrayList<>();
        java.util.Collections.addAll(entities, parkedBoat, chestBoat, shell, riddenBoat, viewer, cart, drop, null);
        for (Entity entity : entities) {
            assertEquals(SolidEntityObstacles.isSolidObstacle(entity, viewer),
                    NavSolidEntityObstacles.isSolidObstacle(entity, viewer),
                    "实体 " + (entity == null ? "null" : entity.getClass().getSimpleName()) + " 两份来源结论不一致");
        }
    }

    @Test
    void 同一只实体两份来源换算出相同的障碍结构() {
        Boat rowing = new Boat(EntityType.BOAT, null);
        rowing.setPos(2.25, 64.0, 0.5);
        rowing.xo = 2.0;
        rowing.yo = 64.0;
        rowing.zo = 0.5;

        MovingStructure expected = SolidEntityObstacles.toStructure(rowing);
        MovingStructure actual = NavSolidEntityObstacles.toStructure(rowing);
        assertEquals(expected.id(), actual.id());
        assertEquals(expected.boxes(), actual.boxes());
        assertEquals(expected.bounds(), actual.bounds());
        assertEquals(expected.complete(), actual.complete());
        assertEquals(expected.motion(), actual.motion(), "平移中的船两份来源都该给同一条前导运动");
        assertEquals(expected.shaft(), actual.shaft());
        assertEquals(expected.carriesPlayer(), actual.carriesPlayer());
    }

    @Test
    void 停着的船两份来源都判静止() {
        Boat parked = new Boat(EntityType.BOAT, null);
        parked.setPos(2.0, 64.0, 0.5);
        parked.xo = 2.0;
        parked.yo = 64.0;
        parked.zo = 0.5;
        assertSame(SolidEntityObstacles.toStructure(parked).motion().getClass(),
                NavSolidEntityObstacles.toStructure(parked).motion().getClass());
    }
}
