// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.inventory.containers;

import java.util.Map;
import java.util.function.Consumer;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 按真实点击顺序核对倒空和回包两次结算，停在中途也不补点第二次。 */
class BucketFeedTest {
    @BeforeAll
    static void 引导物品注册表() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void 等待机器稍后倒空再取原格的桶() {
        var opening = new BucketMenuDouble(1, 0);
        var feed = feed(opening);
        int[] waited = {0};
        ActionStatus result = run(feed, menu -> {
            if (menu.container.getFirst().is(Items.WATER_BUCKET) && ++waited[0] == 8) {
                menu.container.set(0, new ItemStack(Items.BUCKET));
            }
        }, opening.menu);
        assertInstanceOf(ActionStatus.Done.class, result);
        assertEquals(1, feed.delivered());
        assertEquals(1, feed.recovered().getFirst().count());
        assertTrue(opening.menu.container.getFirst().isEmpty());
        assertTrue(opening.menu.container.get(1).is(Items.BUCKET));
        assertTrue(opening.menu.player.getFirst().is(Items.BUCKET));
        assertTrue(opening.menu.closed);
    }

    @Test
    void 输入格排在升级格后_从实际输入格投料并取回() {
        var opening = new BucketMenuDouble(1, 0);
        var feed = new BucketInput("test:machine", ignored -> 2, (at, permissions) -> opening)
                .feed(BlockPos.ZERO, Map.of("minecraft:water_bucket", 1), Permissions.DEFAULT);
        assertInstanceOf(ActionStatus.Done.class, run(feed, menu -> {
            if (menu.container.get(2).is(Items.WATER_BUCKET)) menu.container.set(2, new ItemStack(Items.BUCKET));
        }, opening.menu));
        assertTrue(opening.menu.container.getFirst().isEmpty());
        assertTrue(opening.menu.container.get(1).is(Items.BUCKET));
        assertTrue(opening.menu.container.get(2).isEmpty());
        assertEquals(1, feed.recovered().getFirst().count());
    }

    @Test
    void 机器换成别的界面或原格已占用时不挪无关物品() {
        for (boolean changed : new boolean[]{true, false}) {
            var opening = new BucketMenuDouble(1, 1);
            if (changed) opening.menu.menuType = "test:other";
            else opening.menu.container.set(0, new ItemStack(Items.BUCKET));
            var feed = feed(opening);
            assertInstanceOf(ActionStatus.Failed.class, run(feed, menu -> {}, opening.menu));
            assertEquals(0, feed.delivered());
            assertTrue(feed.recovered().isEmpty());
            assertTrue(opening.menu.player.getFirst().is(Items.WATER_BUCKET));
            assertTrue(opening.menu.closed);
        }
    }

    @Test
    void 满桶放入后界面消失不拿别的格里的空桶当收水证明() {
        var opening = new BucketMenuDouble(2, 0);
        var feed = feed(opening);
        assertInstanceOf(ActionStatus.Failed.class, run(feed, menu -> {
            if (menu.container.getFirst().is(Items.WATER_BUCKET)) menu.closed = true;
        }, opening.menu));
        assertEquals(0, feed.delivered());
        assertTrue(feed.recovered().isEmpty());
        assertTrue(opening.menu.player.get(1).is(Items.WATER_BUCKET));
    }

    @Test
    void 倒空时背包刚好被占满_只记机器收下流体() {
        var opening = new BucketMenuDouble(1, 1);
        var feed = feed(opening);
        assertInstanceOf(ActionStatus.Failed.class, run(feed, menu -> {
            if (menu.container.getFirst().is(Items.BUCKET)) {
                for (int i = 0; i < menu.player.size(); i++) menu.player.set(i, new ItemStack(Items.STONE, 64));
            }
        }, opening.menu));
        assertEquals(1, feed.delivered());
        assertTrue(feed.recovered().isEmpty());
        assertTrue(opening.menu.container.getFirst().is(Items.BUCKET));
        assertTrue(opening.menu.closed);
    }

    @Test
    void 储罐输出格只取这次新增的一只桶() {
        var opening = new BucketMenuDouble(1, 0);
        var feed = new BucketInput("test:machine", ignored -> 0, ignored -> 1, (at, permissions) -> opening)
                .feed(BlockPos.ZERO, Map.of("minecraft:water_bucket", 1), Permissions.DEFAULT);
        assertInstanceOf(ActionStatus.Done.class, run(feed, menu -> {
            if (menu.container.getFirst().is(Items.WATER_BUCKET)) {
                menu.container.set(0, ItemStack.EMPTY);
                menu.container.set(1, new ItemStack(Items.BUCKET, 2));
            }
        }, opening.menu));
        assertEquals(1, feed.delivered());
        assertEquals(1, opening.menu.container.get(1).getCount());
        assertEquals(1, feed.recovered().getFirst().count());
    }

    @Test
    void 储罐输入格清空但输出格没有新增空桶不算接收() {
        var opening = new BucketMenuDouble(1, 0);
        var feed = new BucketInput("test:machine", ignored -> 0, ignored -> 1, (at, permissions) -> opening)
                .feed(BlockPos.ZERO, Map.of("minecraft:water_bucket", 1), Permissions.DEFAULT);
        assertInstanceOf(ActionStatus.Failed.class, run(feed, menu -> {
            if (menu.container.getFirst().is(Items.WATER_BUCKET)) menu.container.set(0, ItemStack.EMPTY);
        }, opening.menu));
        assertEquals(0, feed.delivered());
        assertEquals(1, opening.menu.container.get(1).getCount());
        assertTrue(feed.recovered().isEmpty());
    }

    private BucketFeed feed(BucketMenuDouble opening) {
        return opening.input().feed(BlockPos.ZERO, Map.of("minecraft:water_bucket", 1), Permissions.DEFAULT);
    }

    private ActionStatus run(BucketFeed feed, Consumer<ContainerTransferTest.FakeTransferMenu> update,
            ContainerTransferTest.FakeTransferMenu menu) {
        for (int tick = 0; tick < 100; tick++) {
            update.accept(menu);
            ActionStatus status = feed.tick(TickContext.of(tick, null));
            if (!(status instanceof ActionStatus.Running)) return status;
        }
        throw new AssertionError("投桶没有收场");
    }
}
