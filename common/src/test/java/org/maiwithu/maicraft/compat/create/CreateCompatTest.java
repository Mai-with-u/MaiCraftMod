// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.create;

import org.maiwithu.maicraft.game.interaction.DigToolRule;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import net.minecraft.SharedConstants;
import net.minecraft.world.level.Level;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.kernel.param.ParamSpec;
import org.maiwithu.maicraft.behavior.travel.spi.TravelMode;
import org.maiwithu.maicraft.ability.machine.spi.MachineRole;
import org.maiwithu.maicraft.ability.machine.spi.MachineState;
import org.maiwithu.maicraft.ability.machine.spi.MachineType;
import org.maiwithu.maicraft.ability.machine.spi.NetworkReader;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemSource;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.inventory.hands.GearChanges;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayouts;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.compat.BlockIds;
import org.maiwithu.maicraft.compat.CompatModule;
import org.maiwithu.maicraft.compat.CompatRegistry;
import org.maiwithu.maicraft.compat.SupportedMod;
import org.maiwithu.maicraft.compat.VerifiedVersions;
import org.maiwithu.maicraft.game.loader.LoaderEnvironment;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.GearSlotName;
import org.maiwithu.maicraft.game.serverlink.ServerReads;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.game.world.FurnaceFuels;
import org.maiwithu.maicraft.kernel.knowledge.KnowledgeDocument;
import org.maiwithu.maicraft.kernel.knowledge.KnowledgeSource;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.compat.MachineCatalogEntry;

/** 机械动力的联动入口：装了、版本对就交出目录里每种机器、兜底的两种与应力网读取器；认方块按方块对象比。 */
class CreateCompatTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void 装了对的版本就交出全部机器类型与应力网读取器() {
        CompatRegistry registry = CompatRegistry.load(List.of(supported()), loaderWith("6.0.11"));
        List<MachineType> types = registry.machineTypes(offlineServices());
        // 机械动力目录每种 + 兜底两种；注册表还始终登记原版炉子两条与带界面存取容器四条，不进模组账。
        assertEquals(CreateMachineCatalog.kinds().size() + 2 + 2 + 4, types.size());
        List<NetworkReader> readers = registry.networkReaders(offlineServices());
        assertEquals(1, readers.size());
        assertEquals("kinetic", readers.getFirst().kind().id());
        assertTrue(types.stream().anyMatch(type -> type.id().equals("create:mechanical_press")
                && type.role() == MachineRole.PROCESSING));
        // 石磨读它肚子里同步过来的产物格、压机读下面的置物台与工作盆，出口都看得见；
        // 锯做好的东西掉在地上，落在哪一块要在世界里看锯朝哪，不在世界里给不出。
        assertTrue(types.stream().filter(type -> type.id().equals("create:millstone")).findFirst().orElseThrow()
                .outputVisible(BlockPos.ZERO));
        assertTrue(types.stream().filter(type -> type.id().equals("create:mechanical_press")).findFirst().orElseThrow()
                .outputVisible(BlockPos.ZERO));
        assertTrue(types.stream().filter(type -> type.id().equals("create:mechanical_saw")).findFirst().orElseThrow()
                .dropArea(BlockPos.ZERO).isEmpty());
    }

    @Test
    void 扳手_砂纸打磨与工具箱也交给登记表() {
        CompatRegistry registry = CompatRegistry.load(List.of(supported()), loaderWith("6.0.11"));
        assertEquals(1, registry.dismantleTools(offlineServices()).size());
        List<ItemSource> sources = registry.itemSources(offlineServices());
        assertEquals(List.of("sandpaper", "toolbox", "stock_ticker"), sources.stream().map(source -> source.via().name()).toList());
    }

    @Test
    void 登记坐电梯这种出行方式与移动装置障碍() {
        CompatRegistry registry = CompatRegistry.load(List.of(supported()), loaderWith("6.0.11"));
        List<TravelMode> modes = registry.travelModes(offlineServices());
        assertEquals(List.of("elevator", "train", "chain"), modes.stream().map(mode -> mode.via().name()).toList());
        assertEquals(List.of("floor"), modes.getFirst().options().stream().map(ParamSpec::name).toList());
        assertEquals(1, registry.obstacleSources().size());
    }

    @Test
    void 读不到挂乘状态时不登记锁链滑行() {
        // 滑行逻辑只在 Create 客户端存在：纯服务端读不到挂乘状态，via 里就不出现 chain。
        CompatRegistry registry = CompatRegistry.load(List.of(supported(false)), loaderWith("6.0.11"));
        List<TravelMode> modes = registry.travelModes(offlineServices());
        assertEquals(List.of("elevator", "train"), modes.stream().map(mode -> mode.via().name()).toList());
    }

    @Test
    void 砂纸报价按产物找配方_磨几次要几张砂纸写进风险() {
        CreateTools.Polishing quartz = new CreateTools.Polishing(List.of("create:rose_quartz"),
                "create:polished_rose_quartz", 1);
        assertTrue(SandpaperSource.recipeFor(WantedItem.ofItem("create:polished_rose_quartz"), List.of(quartz))
                .isPresent());
        assertTrue(SandpaperSource.recipeFor(WantedItem.ofItem("minecraft:stone"), List.of(quartz)).isEmpty());
        SourceQuote.Offer offer = (SourceQuote.Offer) SandpaperSource.offerFor(quartz, 10);
        assertEquals(10, offer.obtainableCount());
        assertTrue(offer.risk().contains("2 张砂纸"), offer.risk());
        assertEquals("create:rose_quartz", offer.hint());
        // 一次出两件的配方，要五件磨三次就够。
        assertEquals(3, SandpaperSource.roundsFor(new CreateTools.Polishing(List.of("a:b"), "a:c", 2), 5));
    }

    @Test
    void 机器资料挂到物品页_压机那一篇写着加工处在正下方第二格() {
        CompatRegistry registry = CompatRegistry.load(List.of(supported()), loaderWith("6.0.11"));
        KnowledgeSource knowledge = registry.knowledgeSources().getFirst();
        List<KnowledgeDocument.Entry> about = knowledge.entriesAbout("create:mechanical_press");
        assertEquals(1, about.size());
        KnowledgeDocument page = knowledge.read(about.getFirst().uri());
        assertTrue(page.text().contains("正下方第二格"), page.text());
        assertTrue(knowledge.read(CreateMachineKnowledge.INDEX).text().contains("链条输送机"));
        assertTrue(knowledge.entriesAbout("minecraft:stone").isEmpty());
    }

    @Test
    void 版本不在验证过的范围就什么都不交() {
        CompatRegistry registry = CompatRegistry.load(List.of(supported()), loaderWith("6.1.0"));
        // 机械动力的机器类型一条不交；注册表里只剩始终登记的原版炉子（熔炉、烟熏炉），它们不进模组账。
        assertTrue(registry.machineTypes(offlineServices()).stream()
                .allMatch(type -> type.id().startsWith("minecraft:")),
                "版本不对时只交原版炉子，不交机械动力的机器");
        assertTrue(registry.networkReaders(offlineServices()).isEmpty());
    }

    @Test
    void 目录里每种方块只出现在一行里() {
        Set<String> seen = new HashSet<>();
        for (CreateMachineCatalog.Kind kind : CreateMachineCatalog.kinds()) {
            // 机械动力自己的方块带 create: 前缀；载具部件（Simulated 一套）用它们自己的命名空间。
            assertTrue(kind.id().matches("(create|simulated|aeronautics|offroad):.+"), kind.id());
            assertFalse(kind.id().equals("simulated:throttle_lever"), "油门拉杆已归 Simulated 独立机器类型");
            assertFalse(kind.id().equals("simulated:steering_wheel"), "舵轮已归 Simulated 独立机器类型");
            for (String block : kind.blocks()) {
                assertTrue(seen.add(block), "方块出现在两行里：" + block);
            }
        }
    }

    @Test
    void 认方块按目录那一行的方块_兜底的只认动力方块() {
        CreateCompat compat = compat(true);
        CreateMachineCatalog.Kind stoneMill = new CreateMachineCatalog.Kind(
                new MachineCatalogEntry("create:test_mill", "测试磨", MachineRole.PROCESSING,
                        List.of("minecraft:stone")), CreateMachineCatalog.Work.TURNING);
        Set<Block> blocks = BlockIds.blocksOf(stoneMill.blocks());
        CreateMachineType listed = new CreateMachineType(stoneMill, compat, offlineServices(),
                state -> blocks.contains(state.getBlock()), new StationHandling(compat, offlineServices()),
                Optional.empty());
        assertTrue(listed.covers(Blocks.STONE.defaultBlockState()));
        assertFalse(listed.covers(Blocks.DIRT.defaultBlockState()));
        // 不在世界里时状态如实说读不到，不猜。
        assertEquals(MachineState.Activity.UNKNOWN, listed.state(new BlockPos(0, 64, 0)).activity());
        assertTrue(BlockIds.blocksOf(List.of("create:no_such_block", "not a key")).isEmpty());
    }

    @Test
    void 装了对的版本就交出手工涂抹配方途径() {
        CompatRegistry registry = CompatRegistry.load(List.of(supported()), loaderWith("6.0.11"));
        assertEquals(1, registry.blockApplications().size());
        assertEquals("item_application", registry.blockApplications().getFirst().via().name());
    }

    private static SupportedMod<CompatModule> supported() {
        return supported(true);
    }

    private static SupportedMod<CompatModule> supported(boolean chainRidingReadable) {
        return new SupportedMod<>(CreateCompat.MOD_ID, "机械动力", new VerifiedVersions("6.0.11", "6.1"),
                () -> compat(chainRidingReadable));
    }

    /** 读写实现的替身：哪一格都不是动力方块，什么都读不到；这里只看联动入口交了什么、怎么认方块。 */
    private static CreateCompat compat(boolean chainRidingReadable) {
        CreateKinetics kinetics = new CreateKinetics() {
            @Override public Optional<Reading> reading(Level level, BlockPos at) { return Optional.empty(); }
            @Override public boolean kinetic(BlockState state) { return false; }
            @Override public boolean generator(BlockState state) { return false; }
            @Override public Set<Direction> shaftFaces(Level level, BlockPos at, BlockState state) {
                return Set.of();
            }
            @Override public double stressImpact(Block block) { return 0; }
            @Override public double stressCapacity(Block block) { return 0; }
            @Override public Optional<Integer> generatedSpeed(Block block) { return Optional.empty(); }
            @Override public Optional<Double> minimumSpeed(BlockState state) { return Optional.empty(); }
        };
        CreateBelts belts = new CreateBelts() {
            @Override public Optional<Segment> segment(Level level, BlockPos at) { return Optional.empty(); }
            @Override public Optional<BlockPos> firstShaft(ItemStack held) { return Optional.empty(); }
            @Override public boolean canConnect(Level level, BlockPos first, BlockPos second) { return false; }
            @Override public int maxLength() { return 20; }
            @Override public boolean shaft(Level level, BlockPos at) { return false; }
        };
        CreateChainConveyors chains = new CreateChainConveyors() {
            @Override public Optional<Set<BlockPos>> connections(Level level, BlockPos at) {
                return Optional.empty();
            }
            @Override public int chainCost(BlockPos delta) { return 1; }
            @Override public int maxLength() { return 32; }
            @Override public int maxConnections() { return 4; }
            @Override public Optional<ConnectionGeometry> connectionGeometry(Level level, BlockPos at, BlockPos relative) {
                return Optional.empty();
            }
        };
        CreateStations stations = new CreateStations() {
            @Override public Optional<List<ItemStack>> depotItems(Level level, BlockPos at) {
                return Optional.empty();
            }
            @Override public Optional<List<ItemStack>> basinItems(Level level, BlockPos at) {
                return Optional.empty();
            }
            @Override public Optional<List<ItemStack>> drainItems(Level level, BlockPos at) {
                return Optional.empty();
            }
            @Override public Optional<List<ItemStack>> beltItems(Level level, BlockPos at) {
                return Optional.empty();
            }
            @Override public Optional<StockSnapshot> stock(Level level, BlockPos at) { return Optional.empty(); }
            @Override public Optional<DeployerReading> deployer(Level level, BlockPos at) { return Optional.empty(); }
            @Override public List<FluidReading> fluids(Level level, BlockPos at) { return List.of(); }
            @Override public Optional<String> shownText(Level level, BlockPos at) { return Optional.empty(); }
            @Override public Optional<LinkReading> link(Level level, BlockPos at) { return Optional.empty(); }
            @Override public Optional<Boolean> moving(Level level, BlockPos at) { return Optional.empty(); }
            @Override public Optional<CrafterReading> crafter(Level level, BlockPos at) { return Optional.empty(); }
            @Override public List<ArmPoint> armPoints(Level level, BlockPos at) { return List.of(); }
            @Override public int armRange() { return 5; }
            @Override public boolean craftersConnected(Level level, BlockPos first, BlockPos second) { return false; }
            @Override public List<Direction> crafterLinkFaces(Level level, BlockPos at, Direction toward) {
                return List.of();
            }
        };
        CreateTools tools = new CreateTools() {
            @Override public boolean wrenchable(BlockState state) { return false; }
            @Override public List<Polishing> polishing(Level level) { return List.of(); }
            @Override public void glue(BlockPos from, BlockPos to) { }
            @Override public boolean glued(Level level, BlockPos from, BlockPos to) { return false; }
            @Override public List<AABB> glueBoxes(Level level, AABB area) { return List.of(); }
            @Override public Optional<Direction> bearingFacing(BlockState state) { return Optional.empty(); }
            @Override public boolean track(BlockState state) { return false; }
            @Override public Optional<BlockPos> trackStart(ItemStack held) { return Optional.empty(); }
            @Override public boolean trackConnected(Level level, BlockPos from, BlockPos to) { return false; }
            @Override public List<Toolbox> toolboxes(Level level, Player player) { return List.of(); }
            @Override public int toolboxRange() { return 10; }
            @Override public void equipFromToolbox(BlockPos box, int compartment, int hotbarSlot) { }
            @Override public Optional<PotatoAmmo> potatoAmmo(Player player, ItemStack ammo) { return Optional.empty(); }
            @Override public void remoteButtons(List<Integer> buttons, boolean press) { }
            @Override public List<List<ItemStack>> remoteFrequencies(ItemStack controller) { return List.of(); }
            @Override public int linkRange() { return 256; }
        };
        CreateValues values = new CreateValues() {
            @Override public Boxes boxes(Level level, BlockPos at) { return new Boxes(List.of(), List.of()); }
            @Override public void sendValue(BlockPos at, int netId, Direction side, int row, int value) { }
        };
        CreateSchematics schematics = new CreateSchematics() {
            @Override public Optional<String> uploadProblem(String file) { return Optional.empty(); }
            @Override public void startUpload(String file) { }
            @Override public Optional<String> schematicFile(ItemStack stack) { return Optional.empty(); }
            @Override public Optional<Placement> placement(ItemStack stack) { return Optional.empty(); }
            @Override public void deploy(int slot, BlockPos anchor, int rotation) { }
            @Override public Optional<CannonReading> cannon(Level level, BlockPos at) { return Optional.empty(); }
            @Override public void pressCannon(String button) { }
            @Override public Optional<Float> uploading(Level level, BlockPos at) { return Optional.empty(); }
        };
        CreateFilters filters = new CreateFilters() {
            @Override public Optional<FilterRules> filter(ItemStack stack) { return Optional.empty(); }
            @Override public Optional<AttributeRules> attributeFilter(ItemStack stack) { return Optional.empty(); }
            @Override public boolean filterMenuOpen(Player player) { return false; }
            @Override public void setFilterSlot(int slot, String itemId) { }
            @Override public void pressFilterButton(String button) { }
            @Override public Optional<List<String>> addAttribute(String sampleItem, String fragment, boolean inverted) {
                return Optional.empty();
            }
            @Override public void clearFilter() { }
        };
        CreateLogistics logistics = new CreateLogistics() {
            @Override public List<Ticker> tickers(Level level, BlockPos center, int radius) { return List.of(); }
            @Override public List<Pickup> pickups(Level level, BlockPos center, int radius) { return List.of(); }
            @Override public Optional<Parcel> parcel(ItemStack stack) { return Optional.empty(); }
            @Override public boolean requestMenuOpen(Player player) { return false; }
            @Override public void order(BlockPos ticker, Map<String, Integer> items, String address) { }
        };
        CreateElevators elevators = new CreateElevators() {
            @Override public List<Elevator> elevators(Level level, Player viewer, AABB region) { return List.of(); }
            @Override public Optional<Elevator> elevator(Level level, Player viewer, int entityId) { return Optional.empty(); }
            @Override public void requestFloors(int entityId) { }
            @Override public void selectFloor(int entityId, int contactY) { }
        };
        return new CreateCompat(kinetics, belts, chains, chainRiding(chainRidingReadable), stations, tools, values,
                schematics, filters, logistics, (level, viewer, region) -> List.of(), elevators, new CreateRailways() {
                    @Override public List<Station> stations(Level level) { return List.of(); }
                    @Override public List<Car> cars(Level level, Player viewer, AABB region) { return List.of(); }
                    @Override public void sit(int entityId, BlockPos seat) { }
                    @Override public StationState station(Level level, BlockPos pos) { return null; }
                    @Override public void assemblyMode(BlockPos pos, boolean on) { }
                    @Override public void assembleTrain(BlockPos pos) { }
                    @Override public void disassembleTrain(BlockPos pos) { }
                    @Override public List<Integer> conductors(Level level, int carEntityId) { return List.of(); }
                    @Override public Timetable heldTimetable(Player player) { return null; }
                    @Override public void writeTimetable(Timetable timetable) { }
                }, new CreateClipboards() {
                    @Override public Optional<Content> content(ItemStack stack) { return Optional.empty(); }
                    @Override public void submitEdit(Player player, int hotbarSlot, Content content) { }
                });
    }

    /** 不在世界里的玩家行为：角色为空，靠近与交互都碰不到；只够建出机器类型、回答"读不到"。 */
    /** 挂锁链滑行状态的替身：readable 决定要不要登记这个方式，其余一律没挂、没选中、手里不能挂。 */
    private static CreateChainRiding chainRiding(boolean readable) {
        return new CreateChainRiding() {
            @Override public boolean readable() { return readable; }
            @Override public Optional<Hang> riding() { return Optional.empty(); }
            @Override public Optional<Hang> selected() { return Optional.empty(); }
            @Override public boolean holdsRideable(Player player) { return false; }
        };
    }

    static PlayerServices offlineServices() {
        Protection nobodyOwns = new Protection((dimension, x, y, z) -> Optional.empty(), List::of,
                name -> Optional.empty(), "self");
        return new PlayerServices(() -> null, (target, permissions) -> null, new Interactions(null),
                itemId -> Optional.empty(), new NoGear(), inner -> inner, (request, permissions) -> null, nobodyOwns,
                itemId -> Set.of(), MenuLayouts.VANILLA, new BlockScanService(), ServerReads.NONE, emptyBackpack(), DigToolRule.HELD);
    }

    /** 背包视图的替身：身上什么都没有，Create 的测试用不到它。 */
    private static BackpackView emptyBackpack() {
        return new BackpackView() {
            @Override public List<BackpackStack> stacks() { return List.of(); }
            @Override public int usedSlots() { return 0; }
            @Override public int totalSlots() { return 36; }
        };
    }

    private static LoaderEnvironment loaderWith(String version) {
        return new LoaderEnvironment() {
            @Override public String loaderName() { return "test"; }
            @Override public boolean isModLoaded(String modId) { return modId.equals(CreateCompat.MOD_ID); }
            @Override public Optional<String> modVersion(String modId) {
                return isModLoaded(modId) ? Optional.of(version) : Optional.empty();
            }
            @Override public Path gameDirectory() { return Path.of("."); }
            @Override public Path configDirectory() { return Path.of("."); }
            @Override public boolean isDevelopment() { return true; }
            @Override public FurnaceFuels furnaceFuels() { return stack -> 0; }
        };
    }

    /** 换不了装备的替身。 */
    private static final class NoGear implements GearChanges {
        @Override public Optional<Action> wear(String itemId, GearSlotName slot) {
            return Optional.empty();
        }

        @Override public Optional<Action> takeOff(GearSlotName slot) {
            return Optional.empty();
        }
    }
}
