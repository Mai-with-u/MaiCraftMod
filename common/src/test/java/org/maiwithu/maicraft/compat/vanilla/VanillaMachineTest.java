// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.vanilla;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.ability.machine.spi.ExchangePoint;
import org.maiwithu.maicraft.ability.machine.spi.FeedPlan;
import org.maiwithu.maicraft.ability.machine.spi.MachineRole;
import org.maiwithu.maicraft.ability.machine.spi.MachineState;
import org.maiwithu.maicraft.ability.machine.spi.MachineType;
import org.maiwithu.maicraft.behavior.acquire.engine.CarriedItems;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.inventory.containers.MenuFeed;
import org.maiwithu.maicraft.behavior.inventory.hands.GearChanges;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayouts;
import org.maiwithu.maicraft.behavior.menu.take.MenuOutputLook;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.recipe.ShownIngredient;
import org.maiwithu.maicraft.behavior.recipe.ShownRecipe;
import org.maiwithu.maicraft.behavior.recipe.ShownStack;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.compat.BlockIds;
import org.maiwithu.maicraft.compat.CompatRegistry;
import org.maiwithu.maicraft.compat.MachineCatalogEntry;
import org.maiwithu.maicraft.game.interaction.DigToolRule;
import org.maiwithu.maicraft.game.loader.LoaderEnvironment;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.GearSlotName;
import org.maiwithu.maicraft.game.serverlink.ServerReads;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.game.world.FurnaceFuels;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.task.Action;

/**
 * 原版机器的认领与投取：登记表装载联动清单后始终登记炉子两类（熔炉、烟熏炉）与带界面存取容器四类
 * （漏斗、木桶、投掷器、发射器），投料与取产物/存货都点开界面；炉子没点着时计划里补一份煤类燃料点火，
 * 身上没有就不硬投、如实说明；容器的进出口按各自自动流向写。
 */
class VanillaMachineTest {

    private static final BlockPos AT = new BlockPos(2, 64, 2);
    private static final String FURNACE = "minecraft:furnace";
    private static final String SMOKER = "minecraft:smoker";

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static VanillaMachineType type(String blockId) {
        MachineType type = VanillaMachineCatalog.kinds().stream()
                .filter(kind -> kind.id().equals(blockId))
                .map(kind -> new VanillaMachineType(kind, offlineServices(List.of(), itemId -> Set.of())))
                .findFirst().orElseThrow();
        return (VanillaMachineType) type;
    }

    private static VanillaContainerType containerType(String blockId) {
        MachineType type = VanillaMachineCatalog.containerKinds().stream()
                .filter(kind -> kind.id().equals(blockId))
                .map(kind -> new VanillaContainerType(kind, offlineServices(List.of(), itemId -> Set.of())))
                .findFirst().orElseThrow();
        return (VanillaContainerType) type;
    }

    /** 不在世界里的玩家行为：角色为空，靠近与交互都碰不到；够建出机器类型、判投取动作给不给。 */
    private static PlayerServices offlineServices(List<BackpackStack> backpack,
            Function<String, Set<String>> itemTags) {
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
                }, inner -> inner, (request, permissions) -> null, nobodyOwns,
                tags -> itemTags.apply(tags), MenuLayouts.VANILLA, new BlockScanService(), ServerReads.NONE,
                new BackpackView() {
                    @Override public List<BackpackStack> stacks() { return backpack; }
                    @Override public int usedSlots() { return backpack.size(); }
                    @Override public int totalSlots() { return 36; }
                }, DigToolRule.HELD);
    }

    @Test
    void 目录登记的就是熔炉与烟熏炉_别的不认领() {
        List<MachineCatalogEntry> kinds = VanillaMachineCatalog.kinds();
        assertEquals(FURNACE, kinds.get(0).id());
        assertEquals(SMOKER, kinds.get(1).id());
        assertEquals("熔炉", kinds.get(0).name());
        assertEquals("烟熏炉", kinds.get(1).name());
        assertEquals(MachineRole.PROCESSING, kinds.get(0).role());
        assertEquals(MachineRole.PROCESSING, kinds.get(1).role());
        VanillaMachineType furnace = type(FURNACE);
        assertTrue(furnace.covers(Blocks.FURNACE.defaultBlockState()), "熔炉方块该被熔炉认领");
        assertTrue(type(SMOKER).covers(Blocks.SMOKER.defaultBlockState()), "烟熏炉方块该被烟熏炉认领");
        BlockState stone = Blocks.STONE.defaultBlockState();
        assertFalse(furnace.covers(stone), "石头不该被认领");
        assertFalse(BlockIds.blocksOf(List.of("minecraft:not_a_block")).contains(stone.getBlock()),
                "注册表里没有的 ID 不算数");
    }

    @Test
    void 容器目录登记漏斗木桶投掷器发射器_箱子末影箱这类不进目录() {
        List<MachineCatalogEntry> containers = VanillaMachineCatalog.containerKinds();
        assertEquals(4, containers.size());
        assertEquals("minecraft:hopper", containers.get(0).id());
        assertEquals("漏斗", containers.get(0).name());
        assertEquals(MachineRole.LOGISTICS, containers.get(0).role());
        assertEquals("minecraft:barrel", containers.get(1).id());
        assertEquals("木桶", containers.get(1).name());
        assertEquals(MachineRole.STORAGE, containers.get(1).role());
        assertEquals("minecraft:dropper", containers.get(2).id());
        assertEquals(MachineRole.LOGISTICS, containers.get(2).role());
        assertEquals("minecraft:dispenser", containers.get(3).id());
        assertEquals(MachineRole.LOGISTICS, containers.get(3).role());
        // 箱子与木桶族已有按容器标签走的一套（obtain/存东西按容器认），机器目录只收漏斗与触发类方格容器；
        // 木桶既是容器也常被当机器格，目录里照登。
        VanillaContainerType hopper = containerType("minecraft:hopper");
        assertTrue(hopper.covers(Blocks.HOPPER.defaultBlockState()), "漏斗方块该被漏斗认领");
        assertTrue(containerType("minecraft:barrel").covers(Blocks.BARREL.defaultBlockState()));
        assertTrue(containerType("minecraft:dropper").covers(Blocks.DROPPER.defaultBlockState()));
        assertTrue(containerType("minecraft:dispenser").covers(Blocks.DISPENSER.defaultBlockState()));
        assertFalse(hopper.covers(Blocks.CHEST.defaultBlockState()), "箱子不该被容器机器类型认领");
        assertFalse(hopper.covers(Blocks.STONE.defaultBlockState()));
    }

    @Test
    void 登记表装载联动清单后始终登记原版炉子与四类容器() {
        CompatRegistry registry = CompatRegistry.load(List.of(), new EmptyLoader());
        List<MachineType> types = registry.machineTypes(offlineServices(List.of(), itemId -> Set.of()));
        assertEquals(6, types.stream().filter(type -> type.modId().equals("minecraft")).count(),
                "空联动清单也有熔炉、烟熏炉与漏斗、木桶、投掷器、发射器四型容器机器");
        assertTrue(types.stream().anyMatch(type -> type.id().equals(FURNACE)));
        assertTrue(types.stream().anyMatch(type -> type.id().equals(SMOKER)));
        assertTrue(types.stream().anyMatch(type -> type.id().equals("minecraft:hopper")));
        assertTrue(types.stream().anyMatch(type -> type.id().equals("minecraft:barrel")));
        assertTrue(types.stream().anyMatch(type -> type.id().equals("minecraft:dropper")));
        assertTrue(types.stream().anyMatch(type -> type.id().equals("minecraft:dispenser")));
    }

    @Test
    void 容器投料取物都给点开界面的动作_内容在外面读不到() {
        VanillaContainerType barrel = containerType("minecraft:barrel");
        assertInstanceOf(MenuFeed.class, barrel.feed(AT, new FeedPlan.Entry("minecraft:iron_ingot", 3, false),
                        Permissions.DEFAULT).orElseThrow(),
                "投料走点开界面放槽");
        assertInstanceOf(MenuOutputLook.class, barrel.take(AT, "minecraft:iron_ingot", 1, Permissions.DEFAULT)
                .orElseThrow(), "取物是点开界面把点名的那样东西搬进背包");
        assertFalse(barrel.outputVisible(AT), "容器内容在界面里，站在外面读不到");
        assertTrue(barrel.output(AT).isEmpty(), "读不到就不列，不猜");
        assertTrue(barrel.dropArea(AT).isEmpty(), "容器不弹产物，没有掉落区");
    }

    @Test
    void 容器进出口按各自的自动流向_漏斗上方进朝向出() {
        // 漏斗：上方吸进（INPUT），朝向面送出（OUTPUT）；默认朝向下。
        VanillaContainerType hopper = containerType("minecraft:hopper");
        List<ExchangePoint> hopperPoints = hopper.exchangePoints(Blocks.HOPPER.defaultBlockState(), AT);
        assertEquals(2, hopperPoints.size());
        assertEquals(ExchangePoint.Flow.INPUT, hopperPoints.get(0).flow());
        assertEquals(Direction.UP, hopperPoints.get(0).side());
        assertEquals(ExchangePoint.Flow.OUTPUT, hopperPoints.get(1).flow());
        assertEquals(Direction.DOWN, hopperPoints.get(1).side());

        // 发射器：朝向面是触发出口（默认朝北），另有打开界面放取的点；投掷器同型。
        VanillaContainerType dispenser = containerType("minecraft:dispenser");
        List<ExchangePoint> dispenserPoints = dispenser.exchangePoints(Blocks.DISPENSER.defaultBlockState(), AT);
        assertEquals(2, dispenserPoints.size());
        assertEquals(Direction.NORTH, dispenserPoints.get(0).side());
        assertEquals(ExchangePoint.Flow.OUTPUT, dispenserPoints.get(0).flow());
        assertNull(dispenserPoints.get(1).side());
        assertEquals(ExchangePoint.Flow.BOTH, dispenserPoints.get(1).flow());

        // 木桶没有自动流向：只有打开界面放取的一个点。
        List<ExchangePoint> barrelPoints = containerType("minecraft:barrel")
                .exchangePoints(Blocks.BARREL.defaultBlockState(), AT);
        assertEquals(1, barrelPoints.size());
        assertNull(barrelPoints.get(0).side());
        assertEquals(ExchangePoint.Flow.BOTH, barrelPoints.get(0).flow());
    }

    @Test
    void 容器不在世界里读状态就如实说读不到() {
        MachineState state = containerType("minecraft:hopper").state(AT);
        assertEquals(MachineState.Activity.UNKNOWN, state.activity());
        assertTrue(state.note().contains("读不到"), "读不到要写原因");
    }

    @Test
    void 投料收产物都给点开界面的动作_产物在外面读不到() {
        VanillaMachineType furnace = type(FURNACE);
        assertInstanceOf(MenuFeed.class, furnace.feed(AT, new FeedPlan.Entry("minecraft:iron_ore", 3, false),
                        Permissions.DEFAULT).orElseThrow(),
                "投料走点开界面放槽，能烧的游戏自己收进原料格");
        assertInstanceOf(MenuOutputLook.class, furnace.take(AT, "minecraft:iron_ingot", 1, Permissions.DEFAULT)
                .orElseThrow(), "收产物是点开界面把输出格搬进背包");
        assertFalse(furnace.outputVisible(AT), "产物在界面输出格里，站在外面读不到");
        assertTrue(furnace.output(AT).isEmpty(), "读不到就不列，不猜");
        assertTrue(furnace.dropArea(AT).isEmpty(), "产物不落地，没有掉落区");
    }

    @Test
    void 进出口按漏斗的接法_上方原料_侧面燃料_下方产物() {
        List<ExchangePoint> points = type(FURNACE).exchangePoints(Blocks.FURNACE.defaultBlockState(), AT);
        assertEquals(3, points.size());
        assertEquals(ExchangePoint.Flow.INPUT, points.get(0).flow());
        assertEquals(Direction.UP, points.get(0).side());
        assertEquals(ExchangePoint.Flow.INPUT, points.get(1).flow());
        assertEquals(Direction.DOWN, points.get(2).side());
        assertEquals(ExchangePoint.Flow.OUTPUT, points.get(2).flow());
    }

    @Test
    void 不在世界里读状态就如实说读不到() {
        MachineState state = type(SMOKER).state(AT);
        assertEquals(MachineState.Activity.UNKNOWN, state.activity());
        assertTrue(state.note().contains("读不到"), "读不到要写原因");
    }

    @Test
    void 炉子没点着时计划补一份煤类燃料点火_身上没有就不硬投() {
        ShownRecipe recipe = smeltingRecipe();
        FeedPlan empty = type(FURNACE).plan(AT, recipe, 1, Permissions.DEFAULT);
        assertTrue(empty.entries().stream().noneMatch(entry -> entry.item().startsWith("#")),
                "身上没有煤类燃料时不硬投");
        assertTrue(empty.notes().stream().anyMatch(note -> note.contains("煤类燃料")),
                "点不着的事实写进说明");
        FeedPlan withCoal = new VanillaMachineType(catalogEntry(FURNACE),
                offlineServices(List.of(coalStack()), VanillaMachineTest::coalTags))
                .plan(AT, recipe, 1, Permissions.DEFAULT);
        assertEquals("#minecraft:coals", withCoal.entries().getLast().item(),
                "有煤类燃料时随料投一份点火");
        assertTrue(withCoal.notes().stream().anyMatch(note -> note.contains("点火")),
                "投燃料这件事写进说明");
    }

    @Test
    void 身上有煤按标签清点() {
        int carried = CarriedItems.matching(backpackView(List.of(coalStack())), null,
                WantedItem.ofTag("minecraft:coals"), VanillaMachineTest::coalTags);
        assertTrue(carried > 0, "煤挂 minecraft:coals 标签，按标签清点得到");
    }

    private static ShownRecipe smeltingRecipe() {
        return new ShownRecipe(null, "minecraft:smelting", "熔炼", List.of(),
                List.of(ShownIngredient.of(new ShownStack(ShownStack.Kind.ITEM, "minecraft:iron_ore",
                        "铁矿石", 1, 1.0))),
                List.of(), List.of(), null);
    }

    private static MachineCatalogEntry catalogEntry(String blockId) {
        return VanillaMachineCatalog.kinds().stream()
                .filter(kind -> kind.id().equals(blockId)).findFirst().orElseThrow();
    }

    private static BackpackStack coalStack() {
        return new BackpackStack("minecraft:coal", 3, 64, false, false, false, false);
    }

    private static Set<String> coalTags(String itemId) {
        return "minecraft:coal".equals(itemId) ? Set.of("minecraft:coals") : Set.of();
    }

    private static BackpackView backpackView(List<BackpackStack> stacks) {
        return new BackpackView() {
            @Override public List<BackpackStack> stacks() { return stacks; }
            @Override public int usedSlots() { return stacks.size(); }
            @Override public int totalSlots() { return 36; }
        };
    }

    /** 什么联动模组都没装的加载器替身：原版机器不依赖任何模组，空清单也要登记。 */
    private static final class EmptyLoader implements LoaderEnvironment {
        @Override public String loaderName() { return "test"; }
        @Override public boolean isModLoaded(String modId) { return false; }
        @Override public Optional<String> modVersion(String modId) { return Optional.empty(); }
        @Override public Path gameDirectory() { return Path.of("."); }
        @Override public Path configDirectory() { return Path.of("."); }
        @Override public boolean isDevelopment() { return true; }
        @Override public FurnaceFuels furnaceFuels() { return stack -> 0; }
    }
}
