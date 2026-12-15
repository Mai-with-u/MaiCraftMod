// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.Vec3;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * 实体看得见结论表的预算行为：单刻重算上限、按远近与实体号错峰、眼睛瞬移提前补查、
 * 没算过的实体报不可见，上一刻整刻没再见到的条目下一刻开表时撤下。
 */
class EntityVisibilityTableTest {

    @BeforeAll
    static void bootRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static ItemEntity drop() {
        return new ItemEntity(EntityType.ITEM, null);
    }

    @Test
    void refreshIntervalScalesByDistanceHostilityAndPlayer() {
        assertEquals(4, EntityVisibilityTable.refreshIntervalTicks(100.0, false, false));
        assertEquals(4, EntityVisibilityTable.refreshIntervalTicks(2500.0, true, false));
        assertEquals(4, EntityVisibilityTable.refreshIntervalTicks(2500.0, false, true));
        assertEquals(10, EntityVisibilityTable.refreshIntervalTicks(900.0, false, false));
        assertEquals(20, EntityVisibilityTable.refreshIntervalTicks(3600.0, false, false));
    }

    @Test
    void staggeredNextRefreshAndEntityMovementStillScheduleRefresh() {
        for (int id = -5; id < 25; id++) {
            long next = EntityVisibilityTable.nextRefreshTick(100L, id, 10);
            assertTrue(next >= 101L && next <= 110L, "下一次刷新必须严格分散在 1..10 刻窗口内");
        }
        EntityVisibilityTable.CachedVisibility cached =
                new EntityVisibilityTable.CachedVisibility(true, 10.0, 64.0, 0.0, 110L, 1L);
        // 没到期、实体也没挪窝：不重算。眼睛挪多远都不再触发立刻重算——走路每刻挪 0.2 格，
        // 边走边把整张表打一遍，实机量到过单刻 2.6 秒。
        assertFalse(EntityVisibilityTable.dueForRefresh(cached, 109L, 10.05, 64.0, 0.0, 0.01));
        // 到期、实体挪出位移阈：要重算。
        assertTrue(EntityVisibilityTable.dueForRefresh(cached, 110L, 10.0, 64.0, 0.0, 0.01));
        assertTrue(EntityVisibilityTable.dueForRefresh(cached, 105L, 10.2, 64.0, 0.0, 0.01));
        assertTrue(EntityVisibilityTable.dueForRefresh(cached, 105L, 10.6, 64.0, 0.0, 0.25));
        assertFalse(EntityVisibilityTable.dueForRefresh(cached, 105L, 10.2, 64.0, 0.0, 0.25));
        // 没查过的新实体：要重算。
        assertTrue(EntityVisibilityTable.dueForRefresh(null, 105L, 10.0, 64.0, 0.0, 0.01));
    }

    @Test
    void refreshPriorityPutsPlayersAndHostilesFirstThenNearerOnes() {
        assertEquals(0, EntityVisibilityTable.refreshPriority(2500.0, true, false), "敌对优先，再远也在玩家与怪物一档");
        assertEquals(0, EntityVisibilityTable.refreshPriority(3600.0, false, true), "玩家优先");
        assertEquals(1, EntityVisibilityTable.refreshPriority(100.0, false, false), "16 格内一档");
        assertEquals(2, EntityVisibilityTable.refreshPriority(900.0, false, false), "48 格内一档");
        assertEquals(3, EntityVisibilityTable.refreshPriority(3600.0, false, false), "更远一档");
    }

    @Test
    void pickForRefreshKeepsHostilesAndNearestWithinBudgetWhenThousandsDue() {
        // 复现进服一刻涌入大批实体的场景：预算内先重算玩家与敌对，再按近到远补满，远处的留到下一刻。
        List<EntityVisibilityTable.Candidate> due = new ArrayList<>();
        for (int i = 0; i < 3000; i++) {
            double distSq = 40.0 + i;
            due.add(new EntityVisibilityTable.Candidate(null, false, distSq,
                    EntityVisibilityTable.refreshPriority(distSq, false, false)));
        }
        due.add(new EntityVisibilityTable.Candidate(null, true, 3600.0,
                EntityVisibilityTable.refreshPriority(3600.0, true, false)));
        List<EntityVisibilityTable.Candidate> picked =
                EntityVisibilityTable.pickForRefresh(due, EntityVisibilityTable.VISIBILITY_REFRESH_BUDGET);
        assertEquals(EntityVisibilityTable.VISIBILITY_REFRESH_BUDGET, picked.size(), "只重算预算内的几只");
        assertEquals(0, picked.get(0).priority(), "最先的是敌对");
        for (int i = 1; i < picked.size(); i++) {
            EntityVisibilityTable.Candidate previous = picked.get(i - 1);
            EntityVisibilityTable.Candidate current = picked.get(i);
            assertTrue(current.priority() > previous.priority()
                    || (current.priority() == previous.priority() && current.distSq() >= previous.distSq()),
                    "按档位升序，同档由近到远");
        }
        assertEquals(3, EntityVisibilityTable.pickForRefresh(due.subList(0, 3), 300).size(),
                "没超预算时一只不少全保留");
    }

    @Test
    void eyeJumpPullsNextRefreshForwardWithoutEverPushingItBack() {
        // 瞬移后 1..10 刻内错峰补查；连刻瞬移（驾船疾飞）只提前不推后，档期追得上。
        for (int id = -3; id < 30; id++) {
            long jumped = EntityVisibilityTable.jumpedNextTick(5000L, 1000L, id);
            assertTrue(jumped >= 1001L && jumped <= 1010L, "瞬移后的检查必须散在 1..10 刻窗口内");
            long again = EntityVisibilityTable.jumpedNextTick(jumped, 1001L, id);
            assertEquals(jumped, again, "连刻瞬移不把档期往后推");
            assertTrue(EntityVisibilityTable.jumpedNextTick(1002L, 1000L, id) <= 1002L, "再怎么错峰也绝不比原档期更晚");
        }
    }

    @Test
    void unseenEntityReportsNotVisibleUntilFirstRefreshLands() {
        // 没算过的实体按不可见报：墙后的东西不能报成看见。
        EntityVisibilityTable table = new EntityVisibilityTable();
        ItemEntity drop = drop();
        assertFalse(table.visible(drop), "没算过的报不可见");
        assertFalse(table.visible(null), "没有实体可读也报不可见");

        // 驱动一遍：登记进候选、重算（离线没有世界，求值一律得不可见）、结论落表。
        table.beginTick(null, 100L, null);
        assertFalse(table.seen(drop, 40.0, false), "没算过仍然报不可见");
        assertEquals(1, table.dueCount(), "没算过的排进本刻候选");
        table.refreshDue(null, null);
        assertFalse(table.visible(drop), "重算过（离线求值不可见）仍如实报不可见");

        // 已有结论且没到期、实体也没挪窝：不再排候选。
        assertFalse(table.seen(drop, 40.0, false));
        assertEquals(0, table.dueCount(), "档期未到不重算");
    }

    @Test
    void perTickBudgetSpreadsRemainingEntitiesOverLaterTicks() {
        // 一刻涌入超过预算的实体：本刻只算预算内的几只，其余下一刻仍是候选接着算，逐步落表。
        EntityVisibilityTable table = new EntityVisibilityTable();
        List<ItemEntity> drops = new ArrayList<>();
        for (int i = 0; i < EntityVisibilityTable.VISIBILITY_REFRESH_BUDGET + 6; i++) {
            drops.add(drop());
        }
        table.beginTick(null, 100L, null);
        for (ItemEntity drop : drops) {
            table.seen(drop, 40.0, false);
        }
        table.refreshDue(null, null);
        assertEquals(EntityVisibilityTable.VISIBILITY_REFRESH_BUDGET, table.cachedCount(),
                "单刻只落预算内的结论");

        // 同一刻再驱动一遍（第二个驱动者）不再重算：预算才不会被翻倍。
        table.refreshDue(null, null);
        assertEquals(EntityVisibilityTable.VISIBILITY_REFRESH_BUDGET, table.cachedCount(),
                "同一刻第二次重算请求不落新结论");

        // 下一刻把没轮到的补上；再下一刻不再增长——错峰摊完就停，不每刻重算一遍。
        table.beginTick(null, 101L, null);
        for (ItemEntity drop : drops) {
            table.seen(drop, 40.0, false);
        }
        table.refreshDue(null, null);
        assertEquals(drops.size(), table.cachedCount(), "第二刻补齐预算外的候选");

        table.beginTick(null, 102L, null);
        for (ItemEntity drop : drops) {
            table.seen(drop, 40.0, false);
        }
        table.refreshDue(null, null);
        assertEquals(drops.size(), table.cachedCount(), "落表的结论数不再增长");
    }

    @Test
    void eyeJumpBringsChecksBackIntoTheQueueWithinTenTicks() {
        // 远档实体的结论落表后档期未到（散在最长 20 刻）；眼睛瞬移（传送、上下载具）后
        // 全部检查提前，10 刻内必须重新排进候选补查，不能等原档期慢慢到。
        EntityVisibilityTable table = new EntityVisibilityTable();
        ItemEntity drop = drop();
        table.beginTick(null, 100L, null);
        table.seen(drop, 3600.0, false);
        table.refreshDue(null, null);

        // 眼睛瞬移发生在这一刻的开表：上一刻的眼位与这一刻差了好几格。
        table.beginTick(null, 102L, new Vec3(0.5, 65.6, 0.5));
        table.seen(drop, 3600.0, false);
        table.refreshDue(null, null);
        table.beginTick(null, 103L, new Vec3(40.5, 70.0, 55.5));
        boolean queued = false;
        for (long tick = 103; tick <= 113 && !queued; tick++) {
            table.beginTick(null, tick, null);
            table.seen(drop, 3600.0, false);
            queued = table.dueCount() > 0;
            table.refreshDue(null, null);
        }
        assertTrue(queued, "瞬移后 10 刻内必须重新排进候选补查");
    }

    @Test
    void entriesMissedForAFullSweepAreDroppedOnTheNextBegin() {
        // 上一刻见过的实体这一刻不在了：结论保留一刻供表外读，再开清扫时撤下。
        EntityVisibilityTable table = new EntityVisibilityTable();
        ItemEntity drop = drop();
        table.beginTick(null, 100L, null);
        table.seen(drop, 40.0, false);
        table.refreshDue(null, null);
        assertEquals(1, table.cachedCount());

        // 没再见到的一刻：条目还在，表外还能读到结论。
        table.beginTick(null, 102L, null);
        assertEquals(1, table.cachedCount(), "缺勤一刻不撤条目");

        // 连续缺勤：再开清扫时撤下，回到没算过语义。
        table.beginTick(null, 103L, null);
        assertEquals(0, table.cachedCount(), "整刻没再见到才撤下");
        assertFalse(table.visible(drop), "撤下后回到没算过语义");
    }
}
