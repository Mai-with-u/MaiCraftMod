// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.mekanism;

import org.maiwithu.maicraft.game.interaction.DigToolRule;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import com.google.gson.JsonObject;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.ability.machine.spi.ExchangePoint;
import org.maiwithu.maicraft.ability.machine.spi.FuelUse;
import org.maiwithu.maicraft.ability.machine.spi.IngredientFeed;
import org.maiwithu.maicraft.ability.machine.spi.MachineRole;
import org.maiwithu.maicraft.ability.machine.spi.MachineSetting;
import org.maiwithu.maicraft.ability.machine.spi.MachineState;
import org.maiwithu.maicraft.ability.machine.spi.MachineType;
import org.maiwithu.maicraft.ability.machine.spi.NetworkReader;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.inventory.hands.GearChanges;
import org.maiwithu.maicraft.behavior.menu.MenuChannel;
import org.maiwithu.maicraft.behavior.menu.MenuContent;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayout;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayouts;
import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.menu.MenuSlots;
import org.maiwithu.maicraft.behavior.menu.OpenedMenu;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.game.interaction.FakePlayerContext;
import org.maiwithu.maicraft.game.menu.MenuActions;
import org.maiwithu.maicraft.game.menu.MenuConfirmation;
import org.maiwithu.maicraft.game.menu.PendingMenuAction;
import org.maiwithu.maicraft.game.menu.TestPendingMenuActions;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.recipe.ShownIngredient;
import org.maiwithu.maicraft.behavior.recipe.ShownStack;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.compat.CompatModule;
import org.maiwithu.maicraft.compat.CompatRegistry;
import org.maiwithu.maicraft.compat.SupportedMod;
import org.maiwithu.maicraft.compat.VerifiedVersions;
import org.maiwithu.maicraft.game.loader.LoaderEnvironment;
import org.maiwithu.maicraft.game.player.GearSlotName;
import org.maiwithu.maicraft.game.serverlink.DirectServerReads;
import org.maiwithu.maicraft.game.serverlink.ServerReads;
import org.maiwithu.maicraft.server.compat.mekanism.MekanismMachineReads;
import org.maiwithu.maicraft.server.compat.mekanism.MekanismServerCompat;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.game.world.FurnaceFuels;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;
import net.minecraft.world.entity.player.Player;

/** 通用机械的联动：交出的机器类型与管网读取器、侧面配置的设置项写法、管道连成哪一片。 */
class MekanismCompatTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** 读写实现替身：按测试摆的管道与机器侧面配置回答。 */
    static final class StubReads implements MekanismReads {
        final Map<BlockPos, Transmitter> pipes = new HashMap<>();
        final Map<BlockPos, SideConfig> sideConfigs = new HashMap<>();
        final Map<String, Boolean> openEject = new HashMap<>();
        boolean trackStarted;
        boolean trackStopped;
        boolean ejectSynced;
        int ejectToggles;
        Set<Integer> machineSlots = Set.of();
        @Override public int fluidInputSlot(Player player, BlockPos at) { return 2; }
        final Map<String, List<Conversion>> conversions = new HashMap<>();
        /** 打开着的机器界面里各格的内容：测试摆出来给状态读数折。 */
        Optional<Map<String, List<SlotContent>>> openSlotContents = Optional.empty();

        @Override public Optional<SideConfig> sideConfig(Level level, BlockPos at) {
            return Optional.ofNullable(sideConfigs.get(at));
        }
        @Override public Optional<FixedSides> fixedSides(Level level, BlockPos at) { return Optional.empty(); }
        @Override public boolean configurable(BlockState state) { return false; }
        @Override public Optional<Transmitter> transmitter(Level level, BlockPos at) {
            return Optional.ofNullable(pipes.get(at));
        }
        @Override public Optional<String> configuratorMode(ItemStack stack) { return Optional.empty(); }
        @Override public void nextConfiguratorMode() { }
        @Override public Set<Integer> openMachineSlots() { return machineSlots; }
        @Override public Optional<Map<String, Long>> openMachineChemicals(BlockPos at) { return Optional.empty(); }
        @Override public Optional<Map<String, List<SlotContent>>> openMachineSlotContents(Player player, BlockPos at) {
            return openSlotContents;
        }
        @Override public List<Conversion> conversionsTo(String chemicalId) {
            return conversions.getOrDefault(chemicalId, List.of());
        }
        @Override public Optional<SorterState> openSorter(BlockPos at) { return Optional.empty(); }
        @Override public void toggleSorterAutoEject(BlockPos at) { }
        @Override public void setSorterItemRule(BlockPos at, String itemId) { }
        @Override public void startTrackSideConfig(Player player, BlockPos at) { trackStarted = true; }
        @Override public void stopTrackSideConfig(Player player, BlockPos at) { trackStopped = true; }
        @Override public Optional<Map<String, Boolean>> openSideConfigEject(Player player, BlockPos at) {
            return ejectSynced ? Optional.of(Map.copyOf(openEject)) : Optional.empty();
        }
        @Override public void toggleAutoEject(Player player, BlockPos at, String medium) {
            ejectToggles++;
            openEject.computeIfPresent(medium, (k, v) -> !v);
        }
    }

    @Test
    void 装了对的版本交出目录里每种_兜底一种_四种管网() {
        SupportedMod<CompatModule> supported = new SupportedMod<>(MekanismCompat.MOD_ID, "通用机械",
                new VerifiedVersions("10.7.19", "10.8"), () -> new MekanismCompat(new StubReads()));
        CompatRegistry registry = CompatRegistry.load(List.of(supported), loader("10.7.19"));
        List<MachineType> types = registry.machineTypes(offline());
        // 注册表交出的是：通用机械目录每一种 + "其他 Mekanism 机器"兜底一条 + 原版炉子两条与容器四条（不进模组账、始终登记）。
        assertEquals(MekanismMachineCatalog.kinds().size() + 1 + 2 + 4, types.size());
        List<NetworkReader> readers = registry.networkReaders(offline());
        assertEquals(List.of("energy", "fluid", "item", "chemical"),
                readers.stream().map(reader -> reader.kind().id()).toList());
        // 侧面配置与配置器的写法挂到机器的物品资料页上。
        assertTrue(registry.knowledgeSources().getFirst().entriesAbout("mekanism:metallurgic_infuser").size() == 1);
        assertTrue(registry.knowledgeSources().getFirst().read(MekanismMachineKnowledge.INDEX).text()
                .contains("side.north.item"));
        assertTrue(registry.knowledgeSources().getFirst().read(MekanismMachineKnowledge.INDEX).text()
                .contains("eject.item"));
    }

    @Test
    void 经登记表投桶仍能识别分离器与储罐而泵不收满桶() {
        SupportedMod<CompatModule> supported = new SupportedMod<>(MekanismCompat.MOD_ID, "通用机械",
                new VerifiedVersions("10.7.19", "10.8"), () -> new MekanismCompat(new StubReads()));
        var registry = CompatRegistry.load(List.of(supported), loader("10.7.19"));
        var types = registry.machineTypes(offline()).stream().collect(Collectors.toMap(MachineType::id, type -> type));
        // 存东西和用机器都从登记后的投料接口拿到真实菜单号，不能把桶当作成品去查配方。
        var separator = types.get("mekanism:electrolytic_separator").feeding().orElseThrow().bucketInput();
        assertTrue(separator.isPresent());
        assertEquals(2, separator.orElseThrow().slotAt().applyAsInt(BlockPos.ZERO));
        var tank = types.get("mekanism:basic_fluid_tank").feeding().orElseThrow().bucketInput().orElseThrow();
        assertEquals("mekanism:fluid_tank", tank.menuType());
        assertTrue(MekanismMachineLayout.MACHINE_MENUS.contains(tank.menuType()));
        assertTrue(types.get("mekanism:electric_pump").feeding().orElseThrow().bucketInput().isEmpty());
    }

    @Test
    void 电解分离器与提纯仓在目录里_不再落进兜底的其他机器() {
        SupportedMod<CompatModule> supported = new SupportedMod<>(MekanismCompat.MOD_ID, "通用机械",
                new VerifiedVersions("10.7.19", "10.8"), () -> new MekanismCompat(new StubReads()));
        CompatRegistry registry = CompatRegistry.load(List.of(supported), loader("10.7.19"));
        Map<String, MachineType> byId = registry.machineTypes(offline()).stream()
                .collect(Collectors.toMap(MachineType::id, type -> type));
        // 巡检结果里这两台要有自己的编号与方块认领，而不是"其他 Mekanism 机器"兜底。
        for (String id : List.of("mekanism:electrolytic_separator", "mekanism:purification_chamber")) {
            MachineType type = byId.get(id);
            assertTrue(type != null, id + " 在目录里有自己的条目");
            assertTrue(type.role() == MachineRole.PROCESSING);
            assertTrue(MekanismMachineCatalog.kinds().stream().filter(kind -> kind.id().equals(id))
                    .allMatch(kind -> kind.blocks().contains(id)), id + " 认领自己的方块");
        }
        assertTrue(byId.containsKey(MekanismCompat.OTHER.id()), "兜底条目仍在，别的能配侧面的机器照样认得出侧面配置");
    }

    @Test
    void 侧面配置写成设置项_化学品只读不列_键拆得回方向与介质() {
        Map<Direction, String> item = new EnumMap<>(Direction.class);
        for (Direction side : Direction.values()) item.put(side, "none");
        item.put(Direction.NORTH, "output");
        MekanismReads.SideConfig config = new MekanismReads.SideConfig(Direction.SOUTH,
                Map.of("item", item, "chemical", item), Map.of("item", List.of("none", "input", "output")));
        List<MachineSetting> settings = SideSettings.of(config);
        assertEquals(6, settings.size(), "只有物品这一种能改的，六面各一项");
        MachineSetting north = settings.stream().filter(setting -> setting.key().equals("side.north.item"))
                .findFirst().orElseThrow();
        assertEquals("output", north.value());
        assertEquals(List.of("none", "input", "output"), north.choices());
        assertEquals(Optional.of(new SideSettings.Key(Direction.NORTH, "item")), SideSettings.parse("side.north.item"));
        assertTrue(SideSettings.parse("side.north.chemical").isEmpty(), "化学品不改");
        assertTrue(SideSettings.parse("north.item").isEmpty());
        assertEquals("configurate_energy", SideSettings.configuratorMode("energy"));
        List<ExchangePoint> points = SideSettings.points(config, BlockPos.ZERO);
        assertTrue(points.stream().anyMatch(point -> point.side() == Direction.NORTH
                && point.medium() == ExchangePoint.Medium.ITEM && point.flow() == ExchangePoint.Flow.OUTPUT));
    }

    @Test
    void 管道沿连着的面数成一片_机器算在连着它的那一片() {
        StubReads reads = new StubReads();
        BlockPos a = new BlockPos(0, 64, 0);
        reads.pipes.put(a, new MekanismReads.Transmitter(Set.of("energy"), Set.of(Direction.EAST), Set.of()));
        reads.pipes.put(a.east(), new MekanismReads.Transmitter(Set.of("energy"), Set.of(Direction.WEST),
                Set.of(Direction.EAST)));
        PipeNetworkReader reader = new PipeNetworkReader("energy", new MekanismCompat(reads), offline());
        PipeNetworkReader.Component found = reader.componentOf(a.east(), at -> Optional.ofNullable(reads.pipes.get(at)));
        assertEquals(Set.of(a, a.east()), found.cells());
        assertEquals(1, found.machines());
        assertEquals("energy@0,64,0", found.id());
        assertTrue(reader.lineMaterials().isEmpty(), "注册表里没有 Mekanism 的线缆方块时不给线材");
    }

    @Test
    void 机器界面只认真的机器格_一格都没有就证明不了() {
        StubReads reads = new StubReads();
        MekanismMachineLayout layout = new MekanismMachineLayout(new MekanismCompat(reads));
        MenuSlots slots = new MenuSlots() {
            @Override public String menuTypeId() { return "mekanism:enrichment_chamber"; }
            @Override public int slotCount() { return 40; }
            @Override public boolean playerBacked(int slot) { return slot >= 4; }
            @Override public int playerInventoryIndex(int slot) { return slot - 4; }
        };
        List<Integer> player = IntStream.range(4, 40).boxed().toList();
        // 0、1 是输入与输出格，2 是电池格，3 是升级那一页的虚拟格：读写实现只认前三格。
        reads.machineSlots = Set.of(0, 1, 2);
        MenuLayout.Layout supported = layout.classify(slots, player, List.of(0, 1, 2, 3));
        assertEquals(List.of(0, 1, 2), ((MenuLayout.Supported) supported).containerSlots());
        reads.machineSlots = Set.of();
        assertTrue(layout.classify(slots, player, List.of(0, 1, 2, 3)) instanceof MenuLayout.Unsupported);
        assertTrue(MekanismMachineLayout.MACHINE_MENUS.contains("mekanism:metallurgic_infuser"));
    }

    @Test
    void 电解分离器界面按同一套证明_进料出气与电池格是真机器格() {
        // 电解分离器的界面菜单类型必须进机器界面名单：缺了它联动层认不出布局，自动弹出开关（eject.chemical）就开不成。
        StubReads reads = new StubReads();
        MekanismMachineLayout layout = new MekanismMachineLayout(new MekanismCompat(reads));
        assertTrue(MekanismMachineLayout.MACHINE_MENUS.contains("mekanism:electrolytic_separator"),
                "电解分离器的界面在认得的菜单类型里");
        MenuSlots slots = new MenuSlots() {
            @Override public String menuTypeId() { return "mekanism:electrolytic_separator"; }
            @Override public int slotCount() { return 42; }
            @Override public boolean playerBacked(int slot) { return slot >= 6; }
            @Override public int playerInventoryIndex(int slot) { return slot - 6; }
        };
        // 升级格在前面，只有后面四格是机器物品格。流体输入格的实际菜单号是 2。
        reads.machineSlots = Set.of(2, 3, 4, 5);
        MenuLayout.Layout supported = layout.classify(slots, IntStream.range(6, 42).boxed().toList(),
                List.of(0, 1, 2, 3, 4, 5));
        assertEquals(List.of(2, 3, 4, 5), ((MenuLayout.Supported) supported).containerSlots());
    }

    @Test
    void 发电机界面按同一套证明_燃料格与电池格是真机器格() {
        StubReads reads = new StubReads();
        MekanismMachineLayout layout = new MekanismMachineLayout(new MekanismCompat(reads));
        MenuSlots slots = new MenuSlots() {
            @Override public String menuTypeId() { return "mekanismgenerators:heat_generator"; }
            @Override public int slotCount() { return 38; }
            @Override public boolean playerBacked(int slot) { return slot >= 2; }
            @Override public int playerInventoryIndex(int slot) { return slot - 2; }
        };
        // 热能发电机的界面：0 是燃料格，1 是电池格（TileEntityHeatGenerator 的两格），后面是角色背包。
        reads.machineSlots = Set.of(0, 1);
        MenuLayout.Layout supported = layout.classify(slots, IntStream.range(2, 38).boxed().toList(), List.of(0, 1));
        assertEquals(List.of(0, 1), ((MenuLayout.Supported) supported).containerSlots());
        for (String menu : List.of("heat_generator", "bio_generator", "gas_burning_generator", "solar_generator",
                "advanced_solar_generator", "wind_generator")) {
            assertTrue(MekanismMachineLayout.MACHINE_MENUS.contains("mekanismgenerators:" + menu), menu);
        }
    }

    @Test
    void 点名取东西_管道与分拣器给空_机器给点开界面取的动作() {
        StubReads reads = new StubReads();
        MekanismCompat compat = new MekanismCompat(reads);
        for (String id : List.of("mekanism:basic_universal_cable", "mekanism:basic_logistical_transporter",
                "mekanism:logistical_sorter")) {
            MekanismMachineCatalog.Kind kind = MekanismMachineCatalog.kinds().stream()
                    .filter(candidate -> candidate.id().equals(id)).findFirst().orElseThrow();
            MekanismMachineType noSlots = new MekanismMachineType(kind, compat, offline(), kind.blocks());
            assertTrue(noSlots.take(BlockPos.ZERO, "minecraft:bucket", 1, Permissions.DEFAULT).isEmpty(),
                    id + " 没有能存取的物品格，取不了东西");
        }
        MekanismMachineCatalog.Kind generator = MekanismMachineCatalog.kinds().stream()
                .filter(candidate -> candidate.id().equals("mekanismgenerators:heat_generator")).findFirst().orElseThrow();
        MekanismMachineType heatGenerator = new MekanismMachineType(generator, compat, offline(), generator.blocks());
        assertTrue(heatGenerator.take(BlockPos.ZERO, "minecraft:bucket", 1, Permissions.DEFAULT).isPresent(),
                "发电机有燃料格，点名取东西给得出取的动作");
    }

    @Test
    void 发电机分烧燃料与不吃料_出电面往外送_燃料面往里收() {
        Map<String, FuelUse.Kind> fuels = new HashMap<>();
        for (MekanismMachineCatalog.Kind kind : MekanismMachineCatalog.kinds()) {
            if (kind.role() == MachineRole.POWER_SOURCE) fuels.put(kind.id(), kind.fuel().kind());
        }
        assertEquals(FuelUse.Kind.FUEL, fuels.get("mekanismgenerators:heat_generator"));
        assertEquals(FuelUse.Kind.FUEL, fuels.get("mekanismgenerators:bio_generator"));
        assertEquals(FuelUse.Kind.FUEL, fuels.get("mekanismgenerators:gas_burning_generator"));
        assertEquals(FuelUse.Kind.NO_FUEL, fuels.get("mekanismgenerators:solar_generator"));
        assertEquals(FuelUse.Kind.NO_FUEL, fuels.get("mekanismgenerators:wind_generator"));
        assertTrue(MekanismMachineCatalog.kinds().stream().filter(kind -> kind.role() == MachineRole.PROCESSING)
                .allMatch(kind -> kind.fuel().kind() == FuelUse.Kind.RECIPE), "加工机器照配方投料");
        // 朝南的热能发电机：正面（南）出电，别的五面收燃料。
        MekanismReads.FixedSides fixed = new MekanismReads.FixedSides(Direction.SOUTH, Map.of(
                "energy", Set.of(Direction.SOUTH),
                "item", Set.of(Direction.NORTH, Direction.EAST, Direction.WEST, Direction.UP, Direction.DOWN)));
        List<ExchangePoint> points = SideSettings.generatorPoints(fixed, BlockPos.ZERO);
        assertEquals(6, points.size());
        assertTrue(points.stream().anyMatch(point -> point.side() == Direction.SOUTH
                && point.medium() == ExchangePoint.Medium.ENERGY && point.flow() == ExchangePoint.Flow.OUTPUT));
        assertTrue(points.stream().filter(point -> point.medium() == ExchangePoint.Medium.ITEM)
                .allMatch(point -> point.flow() == ExchangePoint.Flow.INPUT));
        assertTrue(new MekanismMachineKnowledge().read(MekanismMachineKnowledge.INDEX).text().contains("energy_out"));
    }

    /** 碳能从哪几样换：数据照 Mekanism 的化学品转化配方（chemical_conversion/carbon）。 */
    private static List<MekanismReads.Conversion> carbon() {
        return List.of(new MekanismReads.Conversion("mekanism:dust_coal", 10),
                new MekanismReads.Conversion("minecraft:coal", 10),
                new MekanismReads.Conversion("minecraft:charcoal", 10),
                new MekanismReads.Conversion("minecraft:coal_block", 90),
                new MekanismReads.Conversion("mekanism:enriched_carbon", 80));
    }

    @Test
    void 灌注物换料_身上带够的先用_其次身上有的_再其次原版里一件换得少的() {
        ChemicalConversions.Plan nothing = ChemicalConversions.plan("mekanism:carbon", carbon(), Map.of(), 80).orElseThrow();
        assertEquals("minecraft:charcoal", nothing.itemId(), "身上什么都没有：原版、一件换得少，同等时按 ID");
        assertEquals(8, nothing.count());
        assertEquals(4, nothing.alternatives().size());
        ChemicalConversions.Plan someCoal = ChemicalConversions.plan("mekanism:carbon", carbon(),
                Map.of("minecraft:coal", 3), 80).orElseThrow();
        assertEquals("minecraft:coal", someCoal.itemId(), "身上有几块煤：先用身上有的");
        ChemicalConversions.Plan enriched = ChemicalConversions.plan("mekanism:carbon", carbon(),
                Map.of("minecraft:coal", 3, "mekanism:enriched_carbon", 1), 80).orElseThrow();
        assertEquals("mekanism:enriched_carbon", enriched.itemId(), "身上的一件浓缩碳就够：带够的先用");
        assertEquals(1, enriched.count());
        assertEquals(2, ChemicalConversions.plan("mekanism:carbon", carbon(), Map.of(), 15).orElseThrow().count(),
                "15 份要两块，向上取整");
        assertTrue(ChemicalConversions.plan("mekanism:carbon", List.of(), Map.of(), 80).isEmpty());
        assertTrue(ChemicalConversions.describe(nothing, 80).contains("一件换 10，投 8 件"));
    }

    @Test
    void 投换料时扣掉机器里已有的_读不到全投_装着别的照投并说明() {
        ChemicalConversions.Deduction some = ChemicalConversions.deduct("mekanism:carbon", 10, 8,
                Optional.of(Map.of("mekanism:carbon", 55L)));
        assertEquals(5, some.skip(), "55 份够五块煤的量");
        assertEquals(8, ChemicalConversions.deduct("mekanism:carbon", 10, 8,
                Optional.of(Map.of("mekanism:carbon", 500L))).skip(), "最多少投到一件不投");
        ChemicalConversions.Deduction unread = ChemicalConversions.deduct("mekanism:carbon", 10, 8, Optional.empty());
        assertEquals(0, unread.skip());
        assertTrue(unread.note().contains("读不到"), unread.note());
        ChemicalConversions.Deduction other = ChemicalConversions.deduct("mekanism:carbon", 10, 8,
                Optional.of(Map.of("mekanism:redstone", 40L)));
        assertEquals(0, other.skip());
        assertTrue(other.note().contains("mekanism:redstone ×40"), other.note());
        assertEquals("", ChemicalConversions.deduct("mekanism:carbon", 10, 8, Optional.of(Map.of())).note());
    }

    @Test
    void 电解分离器按配方毫桶数备整桶_没有流体输入格的机器不套用() {
        var compat = new MekanismCompat(new StubReads());
        var water = ShownIngredient.of(new ShownStack(ShownStack.Kind.FLUID, "minecraft:water", "水", 2, 1));
        for (var kind : MekanismMachineCatalog.kinds()) {
            var type = new MekanismMachineType(kind, compat, offline(), kind.blocks());
            if (!Set.of("mekanism:electrolytic_separator", "mekanism:basic_fluid_tank").contains(kind.id())) {
                assertTrue(type.bucketInput().isEmpty());
                continue;
            }
            assertEquals(2, type.bucketInput().orElseThrow().slotAt().applyAsInt(BlockPos.ZERO));
            IngredientFeed fill = type.ingredientFeed(BlockPos.ZERO, water, 1002).orElseThrow();
            assertEquals("minecraft:water_bucket", fill.itemId());
            assertEquals(2, fill.count());
            assertEquals(1, type.ingredientFeed(BlockPos.ZERO, water, 1000).orElseThrow().count());
        }
    }

    @Test
    void 冶金灌注机的灌注物用物品投_换不了的化学品给空() {
        StubReads reads = new StubReads();
        reads.conversions.put("mekanism:carbon", List.of(new MekanismReads.Conversion("minecraft:coal", 10),
                new MekanismReads.Conversion("minecraft:coal_block", 90)));
        MekanismMachineCatalog.Kind infuser = MekanismMachineCatalog.kinds().stream()
                .filter(kind -> kind.id().equals("mekanism:metallurgic_infuser")).findFirst().orElseThrow();
        MekanismMachineType type = new MekanismMachineType(infuser, new MekanismCompat(reads), offline(), state -> false);
        ShownIngredient carbon = ShownIngredient.of(new ShownStack(ShownStack.Kind.OTHER, "mekanism:carbon", "碳", 10, 1));
        IngredientFeed feed = type.ingredientFeed(BlockPos.ZERO, carbon, 80).orElseThrow();
        assertEquals("minecraft:coal", feed.itemId());
        assertEquals(8, feed.count());
        assertTrue(feed.note().contains("也能用 minecraft:coal_block"), feed.note());
        ShownIngredient water = ShownIngredient.of(new ShownStack(ShownStack.Kind.OTHER, "mekanism:steam", "蒸汽", 10, 1));
        assertTrue(type.ingredientFeed(BlockPos.ZERO, water, 10).isEmpty());
    }

    @Test
    void 铺线时挨着同种管道与机器不放_别种管道照走_热面不当能量面() {
        assertTrue(PipeNetworkReader.joins("mekanism:basic_universal_cable", "energy"));
        assertTrue(PipeNetworkReader.joins("mekanism:elite_universal_cable", "energy"), "不分等级连成一张网");
        assertFalse(PipeNetworkReader.joins("mekanism:basic_logistical_transporter", "energy"), "线缆和物流管道不相连");
        assertTrue(PipeNetworkReader.joins("mekanism:diversion_transporter", "item"));
        assertFalse(PipeNetworkReader.joins("mekanism:basic_mechanical_pipe", "item"));
        assertTrue(PipeNetworkReader.joins("mekanism:metallurgic_infuser", "energy"), "Mekanism 的机器会被接上");
        assertTrue(PipeNetworkReader.joins("mekanismgenerators:heat_generator", "energy"));
        assertFalse(PipeNetworkReader.joins("minecraft:stone", "energy"));
        Map<Direction, String> heat = new EnumMap<>(Direction.class);
        Map<Direction, String> energy = new EnumMap<>(Direction.class);
        for (Direction side : Direction.values()) {
            heat.put(side, "input");
            energy.put(side, side == Direction.UP ? "input" : "none");
        }
        MekanismReads.SideConfig config = new MekanismReads.SideConfig(Direction.NORTH,
                Map.of("heat", heat, "energy", energy), Map.of());
        List<ExchangePoint> points = SideSettings.points(config, BlockPos.ZERO);
        assertEquals(1, points.size(), "六面热进口都不算能量面，只剩上面那一个能量进口：" + points);
        assertEquals(Direction.UP, points.getFirst().side());
    }

    @Test
    void 分拣器只认一条精确的单物品规则_别的规则算冲突不删_没开过界面读作unknown() {
        MekanismReads.SorterState none = new MekanismReads.SorterState(true, List.of());
        MekanismReads.SorterState exactIron = new MekanismReads.SorterState(false,
                List.of(new MekanismReads.SorterRule(true, "minecraft:iron_ingot", true)));
        MekanismReads.SorterState fuzzyIron = new MekanismReads.SorterState(false,
                List.of(new MekanismReads.SorterRule(true, "minecraft:iron_ingot", false)));
        MekanismReads.SorterState tagRule = new MekanismReads.SorterState(false,
                List.of(new MekanismReads.SorterRule(false, "", false)));
        assertEquals(SorterSettings.Decision.ADD, SorterSettings.decide(none, "minecraft:iron_ingot"));
        assertEquals(SorterSettings.Decision.READY, SorterSettings.decide(exactIron, "minecraft:iron_ingot"));
        assertEquals(SorterSettings.Decision.EDIT, SorterSettings.decide(fuzzyIron, "minecraft:iron_ingot"));
        assertEquals(SorterSettings.Decision.CONFLICT, SorterSettings.decide(exactIron, "minecraft:gold_ingot"));
        assertEquals(SorterSettings.Decision.CONFLICT, SorterSettings.decide(tagRule, "minecraft:iron_ingot"));
        assertEquals("none", SorterSettings.itemValue(none));
        assertEquals("minecraft:iron_ingot", SorterSettings.itemValue(exactIron));
        List<MachineSetting> unseen = SorterSettings.of(Optional.empty());
        assertTrue(unseen.stream().allMatch(setting -> setting.value().equals(SorterSettings.UNKNOWN)));
        List<MachineSetting> seen = SorterSettings.of(Optional.of(none));
        assertEquals("on", seen.stream().filter(setting -> setting.key().equals(SorterSettings.AUTO_EJECT))
                .findFirst().orElseThrow().value());
    }

    @Test
    void 支持自动弹出的介质列入设置项与状态读数_未开界面前读作unknown() {
        MekanismReads.SideConfig clientUnsynced = new MekanismReads.SideConfig(Direction.NORTH,
                Map.of("item", emptySides()), Map.of("item", List.of("none", "input", "output")),
                Set.of("item", "chemical"), Map.of());
        List<MachineSetting> unsynced = SideSettings.of(clientUnsynced);
        MachineSetting itemEject = unsynced.stream().filter(s -> s.key().equals("eject.item")).findFirst().orElseThrow();
        assertEquals(SideSettings.UNKNOWN, itemEject.value());
        assertEquals(List.of("on", "off"), itemEject.choices());
        assertEquals(Optional.of("item"), SideSettings.parseEject("eject.item"));
        assertEquals(Optional.of("chemical"), SideSettings.parseEject("eject.chemical"));
        assertTrue(SideSettings.parseEject("eject.energy").isEmpty(), "能量没有自动弹出开关");
        assertTrue(SideSettings.parseEject("side.north.item").isEmpty());

        MekanismReads.SideConfig serverKnown = new MekanismReads.SideConfig(Direction.NORTH,
                Map.of("item", emptySides()), Map.of(), Set.of("item"), Map.of("item", true));
        MachineSetting knownSetting = SideSettings.of(serverKnown).stream()
                .filter(s -> s.key().equals("eject.item")).findFirst().orElseThrow();
        assertEquals("on", knownSetting.value());
    }

    /**
     * 离线仿一份服务端机器回答：mekanism.machine 的回答由 neoforge 读写实现按 MekanismReplyFields 的登记写，
     * common 的离线测试拿不到那段实现，这里按同一登记的键名仿一份，字段名与客户端折读数的键靠它对齐验证。
     */
    private static JsonObject machineReply(boolean working, Optional<Double> progress,
            Optional<MekanismMachineReads.Energy> energy, List<MekanismMachineReads.Slots> slots) {
        JsonObject out = new JsonObject();
        out.addProperty("found", true);
        out.addProperty("working", working);
        progress.ifPresent(value -> out.addProperty("progress", value));
        energy.ifPresent(buffer -> {
            out.addProperty("energy_stored", buffer.stored());
            out.addProperty("energy_max", buffer.max());
        });
        for (MekanismMachineReads.Slots group : slots) {
            StringBuilder joined = new StringBuilder();
            for (MekanismMachineReads.Stack stack : group.stacks()) {
                if (joined.length() > 0) joined.append("，");
                joined.append(stack.itemId()).append(" ×").append(stack.count());
            }
            out.addProperty("slot_" + group.kind(), joined.toString());
        }
        return out;
    }

    /** 服务端按它自己的写法写一份加工中的机器回答：字段名与客户端折读数的键靠这份回答对齐验证。 */
    private static JsonObject processingReply() {
        return machineReply(true,
                Optional.of(0.4), Optional.of(new MekanismMachineReads.Energy(48_000L, 96_000L)),
                List.of(new MekanismMachineReads.Slots("input",
                                List.of(new MekanismMachineReads.Stack("minecraft:iron_ore", 3))),
                        new MekanismMachineReads.Slots("output", List.of())));
    }

    @Test
    void 服务端答上的机器运行读数折进状态_在不在干活进活动_电量与格内容进读数() {
        MachineState state = MekanismMachineType.composeState(Map.of("facing", "north"),
                new MekanismMachineRuntime.Answer(true, Optional.of(processingReply()), ""), Map.of(),
                false, false, "");
        assertEquals(MachineState.Activity.RUNNING, state.activity());
        assertEquals(0.4, state.progress(), 1e-9);
        assertEquals(48_000L, state.readings().get("energy_stored"));
        assertEquals(96_000L, state.readings().get("energy_max"));
        assertEquals("minecraft:iron_ore ×3", state.readings().get("slots_input"));
        assertEquals("空", state.readings().get("slots_output"), "输出格空着写空，不当成读不到");
        assertFalse(state.readings().containsKey("slots_extra"), "没有这一类格就不写，和空着是两回事");
        assertTrue(state.note().contains("服务端读数"), state.note());
        assertFalse(state.note().contains("打开界面看"), state.note());
    }

    @Test
    void 发电机的附加格读数叫燃料格_说明写明燃料存量读不出() {
        JsonObject reply = machineReply(true,
                Optional.empty(), Optional.of(new MekanismMachineReads.Energy(2_000L, 20_000L)),
                List.of(new MekanismMachineReads.Slots("extra",
                        List.of(new MekanismMachineReads.Stack("minecraft:lava_bucket", 1)))));
        MachineState state = MekanismMachineType.composeState(Map.of("energy_out", "south"),
                new MekanismMachineRuntime.Answer(true, Optional.of(reply), ""), Map.of(), true, true, "");
        assertEquals("minecraft:lava_bucket ×1", state.readings().get("slots_fuel"), "发电机的附加格就是燃料格");
        assertFalse(state.readings().containsKey("slots_extra"));
        assertNull(state.progress(), "发电机没有加工进度");
        assertTrue(state.note().contains("燃料还剩多少读不出"), state.note());
    }

    @Test
    void 服务端没装读数时说明读不到并保留侧面配置_界面开着时格内容顶上_答上了以服务端为准() {
        MachineState none = MekanismMachineType.composeState(Map.of("side_item", "north=output"),
                new MekanismMachineRuntime.Answer(false, Optional.empty(), ""), Map.of(), false, false, "");
        assertEquals(MachineState.Activity.UNKNOWN, none.activity());
        assertEquals("north=output", none.readings().get("side_item"), "侧面配置照给");
        assertTrue(none.note().contains("服务器没装 MaiCraft"), none.note());
        assertFalse(none.note().contains("打开界面看"), none.note());

        Map<String, List<MekanismReads.SlotContent>> menu = Map.of(
                "input", List.of(new MekanismReads.SlotContent("minecraft:iron_ore", 2)),
                "extra", List.of(new MekanismReads.SlotContent("minecraft:bucket", 1)));
        MachineState opened = MekanismMachineType.composeState(Map.of(),
                new MekanismMachineRuntime.Answer(true, Optional.empty(), ""), menu, false, false, "");
        assertEquals("minecraft:iron_ore ×2", opened.readings().get("slots_input"));
        assertEquals("minecraft:bucket ×1", opened.readings().get("slots_extra"));
        assertTrue(opened.note().contains("开着界面读"), opened.note());

        JsonObject idleReply = machineReply(false,
                Optional.empty(), Optional.empty(),
                List.of(new MekanismMachineReads.Slots("output",
                        List.of(new MekanismMachineReads.Stack("minecraft:iron_ingot", 2)))));
        MachineState fromServer = MekanismMachineType.composeState(Map.of(),
                new MekanismMachineRuntime.Answer(true, Optional.of(idleReply), "；这是 6 秒前的读数，正在重读"),
                menu, false, false, "；这是 6 秒前的读数，正在重读");
        assertEquals(MachineState.Activity.IDLE, fromServer.activity());
        assertEquals("minecraft:iron_ingot ×2", fromServer.readings().get("slots_output"),
                "服务端答上的格内容盖过界面读数");
        assertFalse(fromServer.readings().containsKey("slots_input"), "界面读数只在服务端没答上时顶上");
        assertTrue(fromServer.note().contains("6 秒前"), fromServer.note());
    }

    @Test
    void 分离器读取两侧存量和净变化_相同回包与换气不能虚报() {
        long[] now = {0};
        DirectServerReads direct = new DirectServerReads(MekanismCompat.MACHINE_OPERATION::equals, (op, body) -> {
            JsonObject reply = processingReply();
            reply.addProperty("tank_fluid", "minecraft:water");
            reply.addProperty("tank_fluid_stored", 300);
            reply.addProperty("tank_fluid_max", 24000);
            reply.addProperty("chemical_left", now[0] > 8000 ? "test:other" : "mekanism:hydrogen");
            reply.addProperty("chemical_left_stored", 60);
            reply.addProperty("chemical_left_max", 2400);
            reply.addProperty("chemical_right", "mekanism:oxygen");
            reply.addProperty("chemical_right_stored", now[0] == 0 ? 35 : 20);
            reply.addProperty("chemical_right_max", 2400);
            reply.addProperty("eject_chemical", true);
            return reply;
        }, () -> 200L);
        var runtime = new MekanismMachineRuntime(direct, () -> now[0]);
        for (int i = 0; i < 3; i++) {
            runtime.latest(BlockPos.ZERO);
            var measured = runtime.latest(BlockPos.ZERO);
            var values = MekanismMachineRuntime.fold(measured.reply().orElseThrow(), false).readings();
            assertEquals("minecraft:water", values.get("tank_fluid"));
            assertEquals(300L, values.get("tank_fluid_stored"));
            assertEquals("on", values.get("eject_chemical"));
            if (i == 1) {
                assertEquals(-15L, values.get("chemical_right_delta"));
                assertEquals(0L, values.get("chemical_left_delta"));
            } else {
                assertFalse(values.containsKey("chemical_left_delta"));
            }
            var cached = runtime.latest(BlockPos.ZERO);
            assertEquals(values, MekanismMachineRuntime.fold(cached.reply().orElseThrow(), false).readings());
            now[0] += 6000;
        }
    }

    @Test
    void 同坐标换了机器不复用旧答案和存量差() {
        DirectServerReads direct = new DirectServerReads(MekanismCompat.MACHINE_OPERATION::equals, (op, body) -> {
            JsonObject reply = processingReply();
            reply.addProperty("chemical_left", "mekanism:hydrogen");
            reply.addProperty("chemical_left_stored", 60);
            return reply;
        }, () -> 200L);
        var runtime = new MekanismMachineRuntime(direct, () -> 0L);
        for (Object device : List.of(new Object(), new Object())) {
            assertTrue(runtime.latest(BlockPos.ZERO, device).reply().isEmpty());
            var reply = runtime.latest(BlockPos.ZERO, device).reply().orElseThrow();
            assertFalse(reply.has("chemical_left_delta"));
        }
    }

    @Test
    void 机器读数问话答上才折_不是机器或没装读数时如实给空() {
        DirectServerReads direct = new DirectServerReads(MekanismCompat.MACHINE_OPERATION::equals,
                (op, body) -> processingReply(), () -> 200L);
        MekanismMachineRuntime runtime = new MekanismMachineRuntime(direct, () -> 1_000_000L);
        assertTrue(runtime.latest(BlockPos.ZERO).reply().isEmpty(), "问话刚交出去，还没有回答");
        MekanismMachineRuntime.Answer answered = runtime.latest(BlockPos.ZERO);
        assertTrue(answered.available());
        assertTrue(answered.reply().isPresent());
        assertTrue(MekanismMachineRuntime.fold(answered.reply().get(), false).working());
        assertTrue(answered.staleness().isEmpty(), "保质期内的回答标当拍");

        DirectServerReads notMachine = new DirectServerReads(MekanismCompat.MACHINE_OPERATION::equals,
                (op, body) -> {
                    JsonObject none = new JsonObject();
                    none.addProperty("found", false);
                    return none;
                }, () -> 200L);
        MekanismMachineRuntime gone = new MekanismMachineRuntime(notMachine, () -> 1_000_000L);
        gone.latest(BlockPos.ZERO);
        assertTrue(gone.latest(BlockPos.ZERO).reply().isEmpty(), "服务端说这格不是机器时不冒充读数");

        MekanismMachineRuntime off = new MekanismMachineRuntime(ServerReads.NONE, () -> 1_000_000L);
        assertFalse(off.latest(BlockPos.ZERO).available(), "没装读数时问都不问");
    }

    @Test
    void 自动弹出开机器界面追踪同步后切换并写回读数_已对时不再多按() {
        StubReads reads = new StubReads();
        reads.ejectSynced = true;
        reads.openEject.put("item", false);
        FakePlayerContext player = new FakePlayerContext(null);
        player.menu = noOpMenuActions();
        Map<BlockPos, Map<String, Boolean>> seen = new HashMap<>();
        FakeEjectMenu menu = new FakeEjectMenu(player);
        AutoEjectChange turnOn = new AutoEjectChange(new MekanismCompat(reads), servicesWith(player),
                BlockPos.ZERO, "item", "on", Permissions.DEFAULT, seen, (pos, perms) -> instantOpen(menu));

        ActionStatus status = ActionStatus.running();
        for (int t = 1; t <= 20 && status instanceof ActionStatus.Running; t++) {
            status = turnOn.tick(new TestTick(t, player));
        }
        assertEquals(ActionStatus.done(), status);
        assertTrue(reads.trackStarted, "开界面后应开启侧面配置追踪");
        assertTrue(reads.trackStopped, "关界面前应停止侧面配置追踪");
        assertEquals(1, reads.ejectToggles, "从 off 切到 on 应发 1 次切换包");
        assertTrue(menu.closed, "完成后关闭机器界面");
        assertEquals(Boolean.TRUE, seen.get(BlockPos.ZERO).get("item"), "同步后的新状态写回本地读数缓存");

        // 已经是 on 时再次要求 on：开界面同步核实后直接关窗完成，不再发切换包。
        FakeEjectMenu menu2 = new FakeEjectMenu(player);
        AutoEjectChange alreadyOn = new AutoEjectChange(new MekanismCompat(reads), servicesWith(player),
                BlockPos.ZERO, "item", "on", Permissions.DEFAULT, seen, (pos, perms) -> instantOpen(menu2));
        ActionStatus second = ActionStatus.running();
        for (int t = 1; t <= 20 && second instanceof ActionStatus.Running; t++) {
            second = alreadyOn.tick(new TestTick(t, player));
        }
        assertEquals(ActionStatus.done(), second);
        assertEquals(1, reads.ejectToggles, "目标已为 on 时不再发第二次切换");
    }

    private static Map<Direction, String> emptySides() {
        Map<Direction, String> sides = new EnumMap<>(Direction.class);
        for (Direction side : Direction.values()) sides.put(side, "none");
        return sides;
    }

    private static PlayerServices servicesWith(PlayerContext player) {
        Protection nobodyOwns = new Protection((dimension, x, y, z) -> Optional.empty(), List::of,
                name -> Optional.empty(), "self");
        return new PlayerServices(() -> player, (target, permissions) -> null, new Interactions(null),
                itemId -> Optional.empty(), new GearChanges() {
                    @Override public Optional<Action> wear(String itemId, GearSlotName slot) { return Optional.empty(); }
                    @Override public Optional<Action> takeOff(GearSlotName slot) { return Optional.empty(); }
                }, inner -> inner, (request, permissions) -> null, nobodyOwns, itemId -> Set.of(),
                MenuLayouts.VANILLA, new BlockScanService(), ServerReads.NONE, emptyBackpack(), DigToolRule.HELD);
    }

    private static MenuActions noOpMenuActions() {
        return new MenuActions() {
            @Override public boolean hasPendingTransaction() { return false; }
            @Override public boolean ensureWorldVisible(PlayerContext context) { return true; }
            @Override public boolean ensureVisible(PlayerContext context) { return true; }
            @Override public void interactionSubmitted(PlayerContext context) { }
            @Override public PendingMenuAction click(PlayerContext context, int slot, int button, ClickType clickType,
                    MenuConfirmation confirmation, int timeoutTicks) {
                return TestPendingMenuActions.pendingClick(context, slot, timeoutTicks);
            }
            @Override public PendingMenuAction swapInventoryToHotbar(PlayerContext context, int sourceInventorySlot,
                    int hotbarSlot, int timeoutTicks) {
                return TestPendingMenuActions.pendingClick(context, sourceInventorySlot, timeoutTicks);
            }
            @Override public PendingMenuAction placeRecipe(PlayerContext context, RecipeHolder<?> recipe, boolean shift,
                    MenuConfirmation confirmation, int timeoutTicks) {
                return TestPendingMenuActions.pendingClick(context, 0, timeoutTicks);
            }
            @Override public PendingMenuAction close(PlayerContext context, int timeoutTicks) {
                PendingMenuAction p = TestPendingMenuActions.pendingClick(context, 0, timeoutTicks);
                TestPendingMenuActions.finish(p, PendingMenuAction.Status.CONFIRMED_APPLIED, "closed");
                return p;
            }
            @Override public PendingMenuAction closeForTaskBoundary(PlayerContext context, int timeoutTicks,
                    String boundaryReason) {
                return close(context, timeoutTicks);
            }
            @Override public PendingMenuAction poll(PlayerContext context, PendingMenuAction pending) { return pending; }
        };
    }

    private static MenuOpening instantOpen(OpenedMenu menu) {
        return new MenuOpening() {
            @Override public Optional<OpenedMenu> opened() { return Optional.of(menu); }
            @Override public ActionStatus tick(TickContext context) { return ActionStatus.done(); }
            @Override public String describe() { return "假开窗"; }
        };
    }

    private record TestTick(long gameTick, PlayerContext player) implements TickContext { }

    /** 离线假机器菜单：提交模组切换包后若状态匹配即立刻落定为已应用。 */
    private static final class FakeEjectMenu implements OpenedMenu {
        private final PlayerContext player;
        boolean closed;

        FakeEjectMenu(PlayerContext player) {
            this.player = player;
        }

        @Override public Optional<MenuContent.Reading> reading() {
            MenuChannel channel = new MenuChannel() {
                @Override public boolean stillOpen() { return !closed; }
                @Override public boolean cursorCarrying() { return false; }
                @Override public SlotSnapshot cursor() { return SlotSnapshot.empty(); }
                @Override public boolean click(int slot, int button) { return false; }
                @Override public boolean quickMove(int slot) { return false; }
                @Override public boolean selectTradeOffer(int offerIndex) { return false; }
                @Override public void requestClose() { closed = true; }
            };
            MenuSlots slots = new MenuSlots() {
                @Override public String menuTypeId() { return "mekanism:enrichment_chamber"; }
                @Override public int slotCount() { return 0; }
                @Override public boolean playerBacked(int slot) { return false; }
                @Override public int playerInventoryIndex(int slot) { return 0; }
            };
            return Optional.of(new MenuContent.Reading(channel, slots, List.of(), List.of(), List.of(),
                    List.of(), List.of()));
        }

        @Override public boolean busy() { return false; }
        @Override public boolean cursorEmpty() { return true; }
        @Override public SlotSnapshot cursor() { return SlotSnapshot.empty(); }
        @Override public boolean quickMove(int slotId) { return false; }
        @Override public boolean click(int slotId, int button) { return false; }
        @Override public void noteCursorTakenFrom(int slotId) { }

        @Override public Optional<PendingMenuAction> submitModAction(String what, Runnable send,
                MenuConfirmation confirmation, int timeoutTicks) {
            send.run();
            PendingMenuAction pending = TestPendingMenuActions.pendingClick(player, 0, timeoutTicks);
            if (confirmation.observe(player, pending) == MenuConfirmation.Outcome.APPLIED) {
                TestPendingMenuActions.finish(pending, PendingMenuAction.Status.CONFIRMED_APPLIED, "synced");
            }
            return Optional.of(pending);
        }

        @Override public Action closing() {
            return new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    closed = true;
                    return ActionStatus.done();
                }
                @Override public String describe() { return "假关窗"; }
            };
        }

        @Override public void abandon() { closed = true; }
    }

    private static PlayerServices offline() {
        Protection nobodyOwns = new Protection((dimension, x, y, z) -> Optional.empty(), List::of,
                name -> Optional.empty(), "self");
        return new PlayerServices(() -> null, (target, permissions) -> null, new Interactions(null),
                itemId -> Optional.empty(), new GearChanges() {
                    @Override public Optional<Action> wear(String itemId, GearSlotName slot) { return Optional.empty(); }
                    @Override public Optional<Action> takeOff(GearSlotName slot) { return Optional.empty(); }
                }, inner -> inner, (request, permissions) -> null, nobodyOwns, itemId -> Set.of(),
                MenuLayouts.VANILLA, new BlockScanService(), ServerReads.NONE, emptyBackpack(), DigToolRule.HELD);
    }

    /** 背包视图的替身：身上什么都没有，通用机械的测试用不到它。 */
    private static BackpackView emptyBackpack() {
        return new BackpackView() {
            @Override public List<BackpackStack> stacks() { return List.of(); }
            @Override public int usedSlots() { return 0; }
            @Override public int totalSlots() { return 36; }
        };
    }

    private static LoaderEnvironment loader(String version) {
        return new LoaderEnvironment() {
            @Override public String loaderName() { return "test"; }
            @Override public boolean isModLoaded(String modId) { return modId.equals(MekanismCompat.MOD_ID); }
            @Override public Optional<String> modVersion(String modId) {
                return isModLoaded(modId) ? Optional.of(version) : Optional.empty();
            }
            @Override public Path gameDirectory() { return Path.of("."); }
            @Override public Path configDirectory() { return Path.of("."); }
            @Override public boolean isDevelopment() { return true; }
            @Override public FurnaceFuels furnaceFuels() { return stack -> 0; }
        };
    }
}
