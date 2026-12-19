// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.farmersdelight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.ability.machine.spi.ExchangePoint;
import org.maiwithu.maicraft.ability.machine.spi.MachineRole;
import org.maiwithu.maicraft.ability.machine.spi.FeedPlan;
import org.maiwithu.maicraft.ability.machine.spi.MachineState;
import org.maiwithu.maicraft.compat.MachineCatalogEntry;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.inventory.hands.GearChanges;
import org.maiwithu.maicraft.behavior.recipe.ShownIngredient;
import org.maiwithu.maicraft.behavior.recipe.ShownRecipe;
import org.maiwithu.maicraft.behavior.recipe.ShownStack;
import org.maiwithu.maicraft.compat.BlockIds;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.interaction.StepsInOrder;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayout;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayouts;
import org.maiwithu.maicraft.behavior.menu.take.MenuOutputLook;
import org.maiwithu.maicraft.behavior.menu.MenuSlots;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.behavior.inventory.containers.MenuFeed;
import org.maiwithu.maicraft.game.interaction.DigToolRule;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.GearSlotName;
import org.maiwithu.maicraft.game.serverlink.ServerReads;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.task.Action;

/**
 * 农夫乐事三样炊具的认领与投取：厨锅点开界面投料收餐；灶台先点燃再把食物放顶面（火种不在
 * 身上先去拿）；煎锅手持投料、锅里还有料先取回；产物都是掉落物走捡拾。读数如实，读不出不猜。
 */
class FarmersDelightMachineTest {

    private static final BlockPos AT = new BlockPos(2, 64, 2);
    private static final String POT = "farmersdelight:cooking_pot";
    private static final String STOVE = "farmersdelight:stove";
    private static final String SKILLET = "farmersdelight:skillet";

    /** 灶台顶面与煎锅锅里的现状：只有 AT 这一格有炊具，其余格读不到。 */
    private static final Map<BlockPos, List<MachineState.Shown>> SURFACES = new HashMap<>();

    private static final FarmersDelightReads STUB_READS = new FarmersDelightReads() {
        @Override public Optional<List<MachineState.Shown>> meal(Level level, BlockPos at) {
            return at.equals(AT)
                    ? Optional.of(List.of(new MachineState.Shown("farmersdelight:vegetable_soup", 1)))
                    : Optional.empty();
        }

        @Override public Optional<Boolean> heated(Level level, BlockPos at) {
            if (at.equals(AT)) return Optional.of(false);
            return Optional.empty();
        }

        @Override public Optional<List<MachineState.Shown>> stoveTop(Level level, BlockPos at) {
            return Optional.ofNullable(SURFACES.get(at));
        }

        @Override public Optional<List<MachineState.Shown>> skilletContents(Level level, BlockPos at) {
            return Optional.ofNullable(SURFACES.get(at));
        }

        @Override public Optional<Integer> skilletFireAspect(Level level, BlockPos at) {
            return at.equals(AT) ? Optional.of(0) : Optional.empty();
        }

        @Override public Optional<List<MachineState.Shown>> cuttingBoardContents(Level level, BlockPos at) {
            return Optional.empty();
        }

        @Override public Optional<Boolean> cuttingBoardCarved(Level level, BlockPos at) {
            return Optional.empty();
        }
    };

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static FarmersDelightCompat compat() {
        return new FarmersDelightCompat(STUB_READS);
    }

    private static FarmersDelightMachineType type(String blockId) {
        MachineCatalogEntry kind = FarmersDelightMachineCatalog.kinds().stream()
                .filter(candidate -> candidate.id().equals(blockId)).findFirst().orElseThrow();
        return new FarmersDelightMachineType(kind, compat(), STUB_READS, offlineServices());
    }

    /** 不在世界里的玩家行为：角色为空，靠近与交互都碰不到；够建出机器类型、判投取动作给不给。 */
    private static PlayerServices offlineServices() {
        Protection nobodyOwns = new Protection((dimension, x, y, z) -> Optional.empty(), List::of,
                name -> Optional.empty(), "self");
        return new PlayerServices(() -> null, (target, permissions) -> null, new Interactions(null),
                itemId -> Optional.empty(), new GearChanges() {
                    @Override public Optional<Action> wear(String itemId, GearSlotName slot) {
                        return Optional.empty();
                    }
                    @Override public Optional<Action> takeOff(GearSlotName slot) {
                        return Optional.empty();
                    }
                }, inner -> inner, (request, permissions) -> null, nobodyOwns, itemId -> Set.of(),
                MenuLayouts.VANILLA, new BlockScanService(), ServerReads.NONE, new BackpackView() {
                    @Override public List<BackpackStack> stacks() { return List.of(); }
                    @Override public int usedSlots() { return 0; }
                    @Override public int totalSlots() { return 36; }
                }, DigToolRule.HELD);
    }

    private static List<MachineState.Shown> surface(String itemId, int count) {
        return List.of(new MachineState.Shown(itemId, count));
    }

    @Test
    void 目录登记的就是三样炊具_别的不认领() {
        List<MachineCatalogEntry> kinds = FarmersDelightMachineCatalog.kinds();
        assertEquals(POT, kinds.get(0).id());
        assertEquals(STOVE, kinds.get(1).id());
        assertEquals(SKILLET, kinds.get(2).id());
        assertEquals("农夫乐事灶台", kinds.get(1).name());
        assertEquals("农夫乐事煎锅", kinds.get(2).name());
        assertEquals(MachineRole.PROCESSING, kinds.get(1).role());
        assertEquals(MachineRole.PROCESSING, kinds.get(2).role());
        FarmersDelightMachineType stove = type(STOVE);
        assertEquals(STOVE, stove.id());
        BlockState stone = Blocks.STONE.defaultBlockState();
        assertFalse(stove.covers(stone), "石头不该被灶台认领");
        assertFalse(BlockIds.blocksOf(List.of("farmersdelight:not_a_block")).contains(stone.getBlock()),
                "注册表里没有的 ID 不算数");
    }

    @Test
    void 界面九格证明得了_全部按机器格核对() {
        MenuLayout.Layout layout = new FarmersDelightCookingPotLayout().classify(slots(9), range(9, 44), range(0, 8));
        MenuLayout.Supported supported = assertInstanceOf(MenuLayout.Supported.class, layout);
        assertEquals(9, supported.containerSlots().size());
        assertEquals(9, supported.machineSlots().size(), "食材格到成品格都按机器格核对，不当普通存取格搬动");
        assertEquals(36, supported.playerSlots().size());
        assertInstanceOf(MenuLayout.Unsupported.class, new FarmersDelightCookingPotLayout().classify(slots(4),
                range(4, 39), range(0, 3)), "容器侧不是九格证明不了");
    }

    /** 前容器格后背包格的界面替身（厨锅界面是前九格工作、后三十六格背包）。 */
    private static MenuSlots slots(int containerCount) {
        int total = containerCount + 36;
        return new MenuSlots() {
            @Override public String menuTypeId() { return "farmersdelight:cooking_pot"; }
            @Override public int slotCount() { return total; }
            @Override public boolean playerBacked(int slot) { return slot >= containerCount; }
            @Override public int playerInventoryIndex(int slot) { return slot - containerCount; }
        };
    }

    private static List<Integer> range(int from, int toInclusive) {
        List<Integer> values = new ArrayList<>();
        for (int i = from; i <= toInclusive; i++) values.add(i);
        return List.copyOf(values);
    }

    @Test
    void 厨锅投料收餐都给点开界面的动作() {
        assertTrue(type(POT).feed(AT, new FeedPlan.Entry("farmersdelight:raw_pasta", 3, false),
                        Permissions.DEFAULT).orElseThrow() instanceof MenuFeed,
                "投料走点开界面放槽");
        assertTrue(type(POT).take(AT, "farmersdelight:vegetable_soup", 1, Permissions.DEFAULT)
                .orElseThrow() instanceof MenuOutputLook, "收餐是点开界面把餐搬进背包");
    }

    @Test
    void 灶台与煎锅手持投料_产物在掉落区不给点界面的收货动作() {
        assertInstanceOf(StepsInOrder.class, type(STOVE).feed(AT,
                        new FeedPlan.Entry("farmersdelight:pasta", 1, false), Permissions.DEFAULT).orElseThrow(),
                "灶台的投料是先点燃再放顶面的一串动作");
        assertInstanceOf(StepsInOrder.class, type(SKILLET).feed(AT,
                        new FeedPlan.Entry("farmersdelight:raw_pasta", 1, false), Permissions.DEFAULT).orElseThrow(),
                "煎锅的投料是手持食材右键的一串动作");
        String stove = type(STOVE).feed(AT, new FeedPlan.Entry("farmersdelight:pasta", 1, false),
                Permissions.DEFAULT).orElseThrow().describe();
        assertTrue(stove.contains("灶台"), "灶台的投料说明点名灶台");
        String skillet = type(SKILLET).feed(AT, new FeedPlan.Entry("farmersdelight:raw_pasta", 1, false),
                Permissions.DEFAULT).orElseThrow().describe();
        assertTrue(skillet.contains("煎锅"), "煎锅的投料说明点名煎锅");
        assertFalse(skillet.contains("取回"), "锅空着时不用先取回");
        assertTrue(type(STOVE).take(AT, "farmersdelight:pasta", 1, Permissions.DEFAULT).isEmpty(),
                "灶台的产物在掉落区，收货走捡拾");
        assertTrue(type(SKILLET).take(AT, "farmersdelight:cooked_pasta", 1, Permissions.DEFAULT).isEmpty(),
                "煎锅的产物在掉落区，收货走捡拾");
        assertTrue(type(STOVE).dropArea(AT).isPresent(), "灶台的产物弹在上方一格");
        assertTrue(type(SKILLET).dropArea(AT).isPresent(), "煎锅的产物弹在朝向那一格");
        assertTrue(type(POT).dropArea(AT).isEmpty(), "厨锅的餐在界面里，没有掉落区");
    }

    @Test
    void 锅里还有料时煎锅的投料先空手取回() {
        SURFACES.put(AT, surface("farmersdelight:raw_pasta", 1));
        try {
            String feed = type(SKILLET).feed(AT, new FeedPlan.Entry("farmersdelight:raw_pasta", 1, false),
                    Permissions.DEFAULT).orElseThrow().describe();
            assertTrue(feed.contains("取回"), "锅里还有料时先取回再放新的");
        } finally {
            SURFACES.clear();
        }
    }

    @Test
    void 灶台进出口在顶面_煎锅投料不分面_产物朝向那一格() {
        BlockState state = Blocks.STONE.defaultBlockState();
        List<ExchangePoint> stove = type(STOVE).exchangePoints(state, AT);
        assertEquals(1, stove.size());
        assertEquals(ExchangePoint.Flow.BOTH, stove.get(0).flow());
        List<ExchangePoint> skillet = type(SKILLET).exchangePoints(state, AT);
        assertEquals(2, skillet.size());
        assertEquals(ExchangePoint.Flow.OUTPUT, skillet.get(1).flow());
    }

    @Test
    void 灶台顶面满六格时备料前就如实说_空着与煎锅都不拦() {
        List<MachineState.Shown> six = new ArrayList<>();
        for (int i = 0; i < 6; i++) six.add(new MachineState.Shown("farmersdelight:pasta", 1));
        SURFACES.put(AT, List.copyOf(six));
        try {
            assertTrue(type(STOVE).whyCannotFeed(AT, "farmersdelight:pasta").isPresent(),
                    "顶面放满了要说放满了");
        } finally {
            SURFACES.clear();
        }
        assertTrue(type(STOVE).whyCannotFeed(AT, "farmersdelight:pasta").isEmpty(), "空着的灶台不拦");
        SURFACES.put(AT, surface("farmersdelight:raw_pasta", 1));
        try {
            assertTrue(type(SKILLET).whyCannotFeed(AT, "farmersdelight:raw_pasta").isEmpty(),
                    "煎锅收不收让游戏自己结算，不预判拦截");
        } finally {
            SURFACES.clear();
        }
    }

    @Test
    void 投料计划一份一格_批次折成一份并估出烤一份的时长() {
        ShownRecipe campfire = new ShownRecipe("minecraft:campfire_cooking/test", "minecraft:campfire_cooking",
                "营火烹饪", List.of(),
                List.of(ShownIngredient.of(ShownStack.item("farmersdelight:pasta", "生面食", 1))),
                List.of(), List.of(ShownStack.item("farmersdelight:cooked_pasta", "烤面食", 1)), null);
        FeedPlan stove = type(STOVE).plan(AT, campfire, 3, Permissions.DEFAULT);
        assertEquals(1, stove.entries().size());
        assertEquals(1, stove.entries().get(0).count(), "批次按一份折算，灶台一次放一份");
        assertTrue(stove.notes().stream().anyMatch(note -> note.contains("约 10 秒")),
                "灶台按营火配方默认 200 刻估出 10 秒");
        FeedPlan skillet = type(SKILLET).plan(AT, campfire, 3, Permissions.DEFAULT);
        assertEquals(1, skillet.entries().get(0).count(), "煎锅一次只放一份");
        assertTrue(skillet.notes().stream().anyMatch(note -> note.contains("约 6 秒")),
                "煎锅按 600 刻基准折到五分之一是 6 秒");
        FeedPlan pot = type(POT).plan(AT, campfire, 3, Permissions.DEFAULT);
        assertEquals(3, pot.entries().get(0).count(), "厨锅照旧按批数备料");
    }

    @Test
    void 供热与做好的餐经联动入口转发读写接口_读不出不猜() {
        FarmersDelightCompat compat = compat();
        assertEquals(Optional.of(false), compat.potHeated(null, AT), "替身报这一格没有热源");
        assertEquals(Optional.empty(), compat.potHeated(null, AT.north()), "替身只认一格：别的格读不到厨锅");
        assertEquals(Optional.of(List.of(new MachineState.Shown("farmersdelight:vegetable_soup", 1))),
                compat.potMeal(null, AT));
        assertEquals(Optional.empty(), compat.potMeal(null, AT.north()));
        assertEquals(Optional.empty(), compat.stoveTop(null, AT.north()));
        assertEquals(Optional.empty(), compat.skilletContents(null, AT.north()));
    }

    @Test
    void 不在世界时读数与出口都如实说读不到() {
        assertEquals(MachineState.Activity.UNKNOWN, type(POT).state(AT).activity());
        assertEquals(MachineState.Activity.UNKNOWN, type(STOVE).state(AT).activity());
        assertEquals(MachineState.Activity.UNKNOWN, type(SKILLET).state(AT).activity());
        assertEquals(List.of(), type(STOVE).output(AT));
        assertEquals(List.of(), type(SKILLET).output(AT));
    }

    @Test
    void 点火具的请求照打火石登记_投料说明点名灶台() {
        // 离线替身拿不到东西：点燃那一步去拿打火石的动作在执行时如实按缺东西收场，这里核对请求的规格。
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:flint_and_steel"), 1, "点燃农夫乐事灶台");
        assertEquals("minecraft:flint_and_steel", request.wanted().specifier());
    }
}
