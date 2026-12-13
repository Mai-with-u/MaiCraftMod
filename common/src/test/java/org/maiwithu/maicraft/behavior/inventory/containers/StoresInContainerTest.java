// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.inventory.containers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.menu.OpenedMenu;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 经界面存放与机器投料测试：按 #标签 经界面向机器投料能确认送达件数；
 * 机器附加格或漏斗在放进瞬间吃掉物品（passedThrough）时计入已投件数，不重复多投也不误报零件失败；
 * 倒桶进机器后空容器的去向（留在机器格里占位、或没留下）写进说明。
 */
class StoresInContainerTest {

    private static final BlockPos AT = new BlockPos(4, 64, 4);
    private static final TagKey<Item> GOLD_INGOTS = TagKey.create(Registries.ITEM,
            ResourceLocation.fromNamespaceAndPath("c", "ingots/gold"));
    private static final TagKey<Item> BOATS = TagKey.create(Registries.ITEM,
            ResourceLocation.fromNamespaceAndPath("minecraft", "boats"));

    @BeforeAll
    static void 引导注册表() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @BeforeEach
    void 绑定测试标签() {
        BuiltInRegistries.ITEM.bindTags(Map.of(
                GOLD_INGOTS, List.of(holder(Items.GOLD_INGOT)),
                BOATS, List.of(holder(Items.OAK_BOAT), holder(Items.SPRUCE_BOAT))));
    }

    private static Holder<Item> holder(Item item) {
        return BuiltInRegistries.ITEM.wrapAsHolder(item);
    }

    private static MenuOpening instantOpen(OpenedMenu menu) {
        return new MenuOpening() {
            private boolean opened;
            @Override public ActionStatus tick(TickContext context) {
                opened = true;
                return ActionStatus.done();
            }
            @Override public Optional<OpenedMenu> opened() {
                return opened ? Optional.of(menu) : Optional.empty();
            }
            @Override public String describe() { return "打开测试机器界面"; }
        };
    }

    @Test
    void 发电机燃料格留有空桶时先取回再投煤() {
        ContainerTransferTest.FakeTransferMenu menu = generator();
        MenuFeed feed = fuel(menu);
        assertInstanceOf(ActionStatus.Done.class, run(feed), feed.notes().toString());
        assertEquals(8, feed.delivered());
        assertEquals(1, menu.withdrawals);
        assertEquals("minecraft:bucket", feed.recovered().getFirst().what());
        assertEquals(1, feed.recovered().getFirst().count());
        assertTrue(menu.player.get(1).is(Items.BUCKET));
        assertTrue(menu.container.getFirst().is(Items.COAL));
        assertTrue(menu.closed);
    }

    @Test
    void 发电机背包满时只取一次空桶并关窗交回() {
        var menu = generator();
        for (int i = 1; i < menu.player.size(); i++) menu.player.set(i, new ItemStack(Items.STONE, 64));
        var feed = fuel(menu);
        assertInstanceOf(ActionStatus.Failed.class, run(feed));
        assertTrue(feed.recovered().isEmpty());
        assertEquals(1, menu.withdrawals);
        assertTrue(menu.container.getFirst().is(Items.BUCKET));
        assertTrue(menu.closed);
    }

    @Test
    void 发电机其他格的桶和燃料格的其他物品不取() {
        var menu = generator();
        menu.container.set(0, new ItemStack(Items.LAVA_BUCKET));
        menu.container.set(1, new ItemStack(Items.BUCKET));
        assertInstanceOf(ActionStatus.Failed.class, run(fuel(menu)));
        assertEquals(0, menu.withdrawals);
        menu = generator();
        menu.menuType = "mekanism:metallurgic_infuser";
        assertInstanceOf(ActionStatus.Failed.class, run(fuel(menu)));
        assertEquals(0, menu.withdrawals);
    }

    @Test
    void 发电机燃料格已经空着时直接投煤() {
        var menu = generator();
        menu.container.set(0, ItemStack.EMPTY);
        assertInstanceOf(ActionStatus.Done.class, run(fuel(menu)));
        assertEquals(0, menu.withdrawals);
        assertEquals(8, menu.container.getFirst().getCount());
    }

    private static ContainerTransferTest.FakeTransferMenu generator() {
        var menu = new ContainerTransferTest.FakeTransferMenu(false);
        menu.menuType = "mekanismgenerators:heat_generator";
        menu.player.set(0, new ItemStack(Items.COAL, 8));
        menu.container.set(0, new ItemStack(Items.BUCKET));
        // 其他格装着电池等物品，煤只能放进燃料格。
        for (int i = 1; i < menu.container.size(); i++) menu.container.set(i, new ItemStack(Items.IRON_INGOT));
        return menu;
    }

    private static MenuFeed fuel(ContainerTransferTest.FakeTransferMenu menu) {
        return new MenuFeed("热能发电机", AT, "mekanismgenerators:heat_generator", "minecraft:coal", 8,
                Permissions.DEFAULT, null, null, (cell, allowed) -> instantOpen(menu))
                .takeFirst("mekanismgenerators:heat_generator", 0, "minecraft:bucket");
    }

    private static ActionStatus run(MenuFeed feed) {
        ActionStatus status = ActionStatus.running();
        for (int i = 0; i < 40 && status instanceof ActionStatus.Running; i++) {
            status = feed.tick(TickContext.of(i, null));
        }
        return status;
    }

    @Test
    void 经界面按物品标签投料能确认送达并关上界面() {
        ContainerTransferTest.FakeTransferMenu menu = new ContainerTransferTest.FakeTransferMenu(false);
        menu.player.set(0, new ItemStack(Items.GOLD_INGOT, 4));
        MenuFeed feed = new MenuFeed("压印器", AT, "ae2:inscriber", "#c:ingots/gold", 4,
                Permissions.DEFAULT, null, null, (cell, allowed) -> instantOpen(menu));

        ActionStatus last = ActionStatus.running();
        for (int i = 0; i < 30 && !(last instanceof ActionStatus.Done); i++) {
            last = feed.tick(TickContext.of(i, null));
        }
        assertInstanceOf(ActionStatus.Done.class, last);
        assertEquals(4, feed.delivered());
        assertTrue(menu.closed);
    }

    @Test
    void 快速机器放进瞬间吃掉物品时计入已投件数_不多投也不误报一件没放进去() {
        // 身上有 5 块煤，只需往灌注机附加格投 1 块煤，机器点击瞬间就把这 1 块煤吃成灌注物（容器格仍空）：
        // MenuFeed 经 passedThrough 记入 1 件已送达后立即收工，背包剩 4 块煤，不再多投第 2 轮或误报失败。
        ContainerTransferTest.FakeTransferMenu menu = new ContainerTransferTest.FakeTransferMenu(true);
        menu.player.set(0, new ItemStack(Items.COAL, 5));
        MenuFeed feed = new MenuFeed("冶金灌注机", AT, "mekanism:metallurgic_infuser", "minecraft:coal", 1,
                Permissions.DEFAULT, null, null, (cell, allowed) -> instantOpen(menu));

        ActionStatus last = ActionStatus.running();
        for (int i = 0; i < 40 && !(last instanceof ActionStatus.Done) && !(last instanceof ActionStatus.Failed); i++) {
            last = feed.tick(TickContext.of(i, null));
        }
        assertInstanceOf(ActionStatus.Done.class, last);
        assertEquals(1, feed.delivered());
        assertEquals(4, menu.player.get(0).getCount(), "只投了要的 1 件，没有因为容器格被吃空再多投一轮");
        assertTrue(!feed.notes().isEmpty(), "留下一条背包与容器变化不一致的说明");
        assertTrue(feed.notes().stream().noneMatch(note -> note.contains("抽走")), feed.notes().toString());
    }

    @Test
    void 倒桶进发电机_空桶留在机器格里_说明写明占着槽位() {
        // 热能发电机这类：岩浆桶放进燃料格的瞬间岩浆被抽走，空桶留在格里占位。
        ContainerTransferTest.FakeTransferMenu menu = new ContainerTransferTest.FakeTransferMenu(true);
        menu.convertsTo = new ItemStack(Items.BUCKET);
        menu.player.set(0, new ItemStack(Items.LAVA_BUCKET, 1));
        MenuFeed feed = new MenuFeed("热能发电机", AT, "mekanismgenerators:heat_generator",
                "minecraft:lava_bucket", 1, Permissions.DEFAULT, null, null, (cell, allowed) -> instantOpen(menu));

        ActionStatus last = ActionStatus.running();
        for (int i = 0; i < 40 && !(last instanceof ActionStatus.Done); i++) {
            last = feed.tick(TickContext.of(i, null));
        }
        assertInstanceOf(ActionStatus.Done.class, last);
        assertEquals(1, feed.delivered());
        assertTrue(feed.notes().stream().anyMatch(note -> note.contains("minecraft:lava_bucket 是容器类物品")
                        && note.contains("minecraft:bucket ×1") && note.contains("留在了机器的槽里占位")
                        && note.contains("不腾出来别的料放不进这个槽")),
                feed.notes().toString());
    }

    @Test
    void 倒桶进发电机_空桶没留在机器格里_照实说可能被机器收走() {
        ContainerTransferTest.FakeTransferMenu menu = new ContainerTransferTest.FakeTransferMenu(true);
        menu.player.set(0, new ItemStack(Items.LAVA_BUCKET, 1));
        MenuFeed feed = new MenuFeed("热能发电机", AT, "mekanismgenerators:heat_generator",
                "minecraft:lava_bucket", 1, Permissions.DEFAULT, null, null, (cell, allowed) -> instantOpen(menu));

        ActionStatus last = ActionStatus.running();
        for (int i = 0; i < 40 && !(last instanceof ActionStatus.Done); i++) {
            last = feed.tick(TickContext.of(i, null));
        }
        assertInstanceOf(ActionStatus.Done.class, last);
        assertTrue(feed.notes().stream().anyMatch(note -> note.contains("没有容器留在机器格里")),
                feed.notes().toString());
    }

    @Test
    void 投的不是容器类物品_不加去向说明() {
        ContainerTransferTest.FakeTransferMenu menu = new ContainerTransferTest.FakeTransferMenu(false);
        menu.player.set(0, new ItemStack(Items.COAL, 2));
        MenuFeed feed = new MenuFeed("富集仓", AT, "mekanism:enrichment_chamber", "minecraft:coal", 2,
                Permissions.DEFAULT, null, null, (cell, allowed) -> instantOpen(menu));

        ActionStatus last = ActionStatus.running();
        for (int i = 0; i < 40 && !(last instanceof ActionStatus.Done); i++) {
            last = feed.tick(TickContext.of(i, null));
        }
        assertInstanceOf(ActionStatus.Done.class, last);
        assertTrue(feed.notes().stream().noneMatch(note -> note.contains("容器类物品")),
                feed.notes().toString());
    }
}
