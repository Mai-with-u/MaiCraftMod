// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.perception;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.Interaction;
import net.minecraft.world.entity.Marker;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.entity.vehicle.MinecartChest;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.PushReaction;

import org.maiwithu.maicraft.behavior.permission.TrustedPlayers;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 实体观察过滤规则测试：剔除无交互入口的技术标记与强力胶附着实体，保留动态装置、座椅、战利品矿车与掉落物。 */
class ClientEntitySightTest {

    @BeforeAll
    static void bootRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** 模拟已涂抹在方块上的强力胶选区：不可选中、忽略触发与活塞、无周期位移同步且视线高度为零。 */
    private static final class StaticGlueAttachment extends Entity {
        StaticGlueAttachment(Level level) {
            super(EntityType.AREA_EFFECT_CLOUD, level);
        }

        @Override protected void defineSynchedData(SynchedEntityData.Builder builder) {}
        @Override protected void readAdditionalSaveData(CompoundTag tag) {}
        @Override protected void addAdditionalSaveData(CompoundTag tag) {}

        @Override public EntityDimensions getDimensions(Pose pose) {
            return EntityDimensions.scalable(1.0f, 1.0f).withEyeHeight(0.0f);
        }

        @Override public boolean isIgnoringBlockTriggers() {
            return true;
        }

        @Override public PushReaction getPistonPushReaction() {
            return PushReaction.IGNORE;
        }
    }

    /** 模拟动态结构装置实体：虽不可准星单选且忽略活塞与触发，但具备正尺寸视线高度与周期位置同步（间隔为 3 刻）。 */
    private static final class MovingContraption extends Entity {
        MovingContraption(Level level) {
            super(EntityType.MINECART, level);
        }

        @Override protected void defineSynchedData(SynchedEntityData.Builder builder) {}
        @Override protected void readAdditionalSaveData(CompoundTag tag) {}
        @Override protected void addAdditionalSaveData(CompoundTag tag) {}

        @Override public EntityDimensions getDimensions(Pose pose) {
            return EntityDimensions.scalable(1.0f, 1.0f);
        }

        @Override public boolean isPickable() {
            return false;
        }

        @Override public boolean isIgnoringBlockTriggers() {
            return true;
        }

        @Override public PushReaction getPistonPushReaction() {
            return PushReaction.IGNORE;
        }
    }

    /** 模拟座椅实体：不可直接准星选中且更新间隔为无穷大，但保留常规活塞反应且不忽略方块触发。 */
    private static final class SeatMount extends Entity {
        SeatMount(Level level) {
            super(EntityType.AREA_EFFECT_CLOUD, level);
        }

        @Override protected void defineSynchedData(SynchedEntityData.Builder builder) {}
        @Override protected void readAdditionalSaveData(CompoundTag tag) {}
        @Override protected void addAdditionalSaveData(CompoundTag tag) {}

        @Override public EntityDimensions getDimensions(Pose pose) {
            return EntityDimensions.scalable(0.25f, 0.35f);
        }
    }

    @Test
    void filtersVanillaTechnicalMarkersInteractionsAndPlacedGlue() {
        // 原版标记、隐形触发盒与强力胶选区都不应发观察编号。
        assertFalse(ClientEntitySight.observable(new Marker(EntityType.MARKER, null)));
        assertFalse(ClientEntitySight.observable(new Interaction(EntityType.INTERACTION, null)));
        assertFalse(ClientEntitySight.observable(new StaticGlueAttachment(null)));
    }

    @Test
    void preservesContraptionsSeatsVehiclesAndDrops() {
        // 动态结构装置、座椅、船、箱子矿车（含战利品矿车基类）、掉落物、经验球与盔甲架全部保留。
        assertTrue(ClientEntitySight.observable(new MovingContraption(null)));
        assertTrue(ClientEntitySight.observable(new SeatMount(null)));
        assertTrue(ClientEntitySight.observable(new Boat(EntityType.BOAT, null)));
        assertTrue(ClientEntitySight.observable(new MinecartChest(EntityType.CHEST_MINECART, null)));
        assertTrue(ClientEntitySight.observable(new ItemEntity(EntityType.ITEM, null)));
        assertTrue(ClientEntitySight.observable(new ExperienceOrb(EntityType.EXPERIENCE_ORB, null)));
        assertTrue(ClientEntitySight.observable(new ArmorStand(EntityType.ARMOR_STAND, null)));
    }

    @Test
    void refreshIntervalScalesByDistanceHostilityAndPlayer() {
        assertEquals(4, ClientEntitySight.refreshIntervalTicks(100.0, false, false));
        assertEquals(4, ClientEntitySight.refreshIntervalTicks(2500.0, true, false));
        assertEquals(4, ClientEntitySight.refreshIntervalTicks(2500.0, false, true));
        assertEquals(10, ClientEntitySight.refreshIntervalTicks(900.0, false, false));
        assertEquals(20, ClientEntitySight.refreshIntervalTicks(3600.0, false, false));
    }

    @Test
    void staggeredNextRefreshAndEntityMovementStillScheduleRefresh() {
        for (int id = -5; id < 25; id++) {
            long next = ClientEntitySight.nextRefreshTick(100L, id, 10);
            assertTrue(next >= 101L && next <= 110L, "下一次刷新必须严格分散在 1..10 刻窗口内");
        }
        ClientEntitySight.CachedVisibility cached =
                new ClientEntitySight.CachedVisibility(true, 10.0, 64.0, 0.0, 110L, 1L);
        // 没到期、实体也没挪窝：不重算。眼睛挪多远都不再触发立刻重算——走路每刻挪 0.2 格，
        // 旧逻辑"挪过 0.1 格全体立刻重算"边走边把整张表打一遍，实机量到过单刻 2.6 秒。
        assertFalse(ClientEntitySight.dueForRefresh(cached, 109L, 10.05, 64.0, 0.0, 0.01));
        // 到期、实体挪出位移阈：要重算。
        assertTrue(ClientEntitySight.dueForRefresh(cached, 110L, 10.0, 64.0, 0.0, 0.01));
        assertTrue(ClientEntitySight.dueForRefresh(cached, 105L, 10.2, 64.0, 0.0, 0.01));
        assertTrue(ClientEntitySight.dueForRefresh(cached, 105L, 10.6, 64.0, 0.0, 0.25));
        assertFalse(ClientEntitySight.dueForRefresh(cached, 105L, 10.2, 64.0, 0.0, 0.25));
        // 没查过的新实体：要重算。
        assertTrue(ClientEntitySight.dueForRefresh(null, 105L, 10.0, 64.0, 0.0, 0.01));
    }

    @Test
    void refreshPriorityPutsPlayersAndHostilesFirstThenNearerOnes() {
        assertEquals(0, ClientEntitySight.refreshPriority(2500.0, true, false), "敌对优先，再远也在玩家与怪物一档");
        assertEquals(0, ClientEntitySight.refreshPriority(3600.0, false, true), "玩家优先");
        assertEquals(1, ClientEntitySight.refreshPriority(100.0, false, false), "16 格内一档");
        assertEquals(2, ClientEntitySight.refreshPriority(900.0, false, false), "48 格内一档");
        assertEquals(3, ClientEntitySight.refreshPriority(3600.0, false, false), "更远一档");
    }

    @Test
    void pickForRefreshKeepsHostilesAndNearestWithinBudgetWhenThousandsDue() {
        // 复现进服一刻涌入大批实体的场景：预算内先重算玩家与敌对，再按近到远补满，远处的留到下一刻。
        List<ClientEntitySight.Candidate> due = new ArrayList<>();
        for (int i = 0; i < 3000; i++) {
            double distSq = 40.0 + i;
            due.add(new ClientEntitySight.Candidate(null, false, distSq,
                    ClientEntitySight.refreshPriority(distSq, false, false)));
        }
        due.add(new ClientEntitySight.Candidate(null, true, 3600.0, ClientEntitySight.refreshPriority(3600.0, true, false)));
        List<ClientEntitySight.Candidate> picked = ClientEntitySight.pickForRefresh(due, ClientEntitySight.VISIBILITY_REFRESH_BUDGET);
        assertEquals(ClientEntitySight.VISIBILITY_REFRESH_BUDGET, picked.size(), "只重算预算内的几只");
        assertEquals(0, picked.get(0).priority(), "最先的是敌对");
        for (int i = 1; i < picked.size(); i++) {
            ClientEntitySight.Candidate previous = picked.get(i - 1);
            ClientEntitySight.Candidate current = picked.get(i);
            assertTrue(current.priority() > previous.priority()
                    || (current.priority() == previous.priority() && current.distSq() >= previous.distSq()),
                    "按档位升序，同档由近到远");
        }
        assertEquals(3, ClientEntitySight.pickForRefresh(due.subList(0, 3), 300).size(),
                "没超预算时一只不少全保留");
    }

    @Test
    void eyeJumpPullsNextRefreshForwardWithoutEverPushingItBack() {
        // 瞬移后 1..10 刻内错峰补查；连刻瞬移（驾船疾飞）只提前不推后，档期追得上。
        for (int id = -3; id < 30; id++) {
            long jumped = ClientEntitySight.jumpedNextTick(5000L, 1000L, id);
            assertTrue(jumped >= 1001L && jumped <= 1010L, "瞬移后的检查必须散在 1..10 刻窗口内");
            long again = ClientEntitySight.jumpedNextTick(jumped, 1001L, id);
            assertEquals(jumped, again, "连刻瞬移不把档期往后推");
            assertTrue(ClientEntitySight.jumpedNextTick(1002L, 1000L, id) <= 1002L, "再怎么错峰也绝不比原档期更晚");
        }
    }

    @Test
    void staticFaceBuildsTypeIdItemTraitsAndUuidForDrops() {
        // 掉落物的观察静态面：类型注册名与 UUID 现成，特征表带物品与数量，下次重建按远近档期错峰。
        ItemEntity drop = new ItemEntity(EntityType.ITEM, null);
        drop.setItem(new ItemStack(Items.COBBLESTONE, 1));
        ClientEntitySight.CachedTraits face = ClientEntitySight.buildStaticFace(
                drop, null, TrustedPlayers.NOBODY, 40.0, false, 100L);
        assertEquals("minecraft:item", face.typeId);
        assertNotNull(face.uuid);
        assertNull(face.name, "没有名字牌的掉落物不带名字");
        assertEquals("minecraft:cobblestone", face.traits.get("物品"));
        assertEquals("1", face.traits.get("数量"));
        assertEquals(104L, face.nextRebuildTick, "16 格内按近档 4 刻后重建");
    }
}
