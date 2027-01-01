// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.create;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

import org.junit.jupiter.api.Test;

/**
 * 验证机械动力（Create）双端派发与客户端类加载隔离：
 * 确认 {@link CreateCompat} 将所有发包与设置框读取统一经带角色参数的重载派发到底层读写实现，
 * 且除客户端隔离类外全模块不引用任何 Minecraft 客户端类或 Create 客户端专属类。
 */
class CreateDualSideRoutingTest {

    @Test
    void 全部发包与设置框读取均走带角色参数的双端重载() {
        List<String> routed = new ArrayList<>();
        CreateCompat compat = buildRecordingCompat(routed);
        BlockPos pos = new BlockPos(1, 64, 2);

        // 逐项触发机械动力 7 组发包/界面操作与设置框读取，验证均进入带 Player 参数的新重载而非旧无参签名。
        compat.sitOnTrain(7, pos);
        compat.remoteButtons(List.of(0, 4), true);
        compat.assemblyMode(pos, true);
        compat.assembleTrain(pos);
        compat.disassembleTrain(pos);
        compat.writeTimetable(new CreateRailways.Timetable(List.of(), true));
        compat.requestElevatorFloors(9);
        compat.selectElevatorFloor(9, 72);
        compat.glue(pos, pos.above());
        compat.order(pos, Map.of("minecraft:stone", 4), "home");
        compat.setFilterSlot(0, "minecraft:iron_ingot");
        compat.pressFilterButton("deny");
        compat.addAttribute("minecraft:oak_planks", "planks", false);
        compat.clearFilter();
        compat.startUpload("demo.nbt");
        compat.deploy(0, pos, 90);
        compat.pressCannon("play");
        compat.equipFromToolbox(pos, 1, 2);
        compat.valueBoxes(null, pos);
        compat.sendValue(pos, 1, Direction.UP, 0, 16);

        assertEquals(List.of(
                "sit:7", "remote:true", "assembly:true", "assemble", "disassemble", "timetable",
                "reqFloors:9", "selFloor:9:72", "glue", "order:home",
                "filterSlot:0", "filterBtn:deny", "filterAttr:planks", "filterClear",
                "upload:demo.nbt", "deploy:0", "cannon:play", "toolbox:1:2",
                "boxes", "sendValue:16"), routed);
    }

    @Test
    void 公共与服务端可读路径不泄漏客户端类导入() throws IOException {
        assertNoClientImports(Path.of("src/main/java/org/maiwithu/maicraft/compat/create"), Set.of());
        assertNoClientImports(Path.of("../neoforge/src/main/java/org/maiwithu/maicraft/neoforge/compat/create"),
                Set.of("CreateClientOnly.java"));
    }

    private static void assertNoClientImports(Path root, Set<String> allowedClientOnlyFiles) throws IOException {
        assertTrue(Files.isDirectory(root), "缺少源码目录：" + root);
        try (Stream<Path> walk = Files.walk(root)) {
            List<Path> files = walk.filter(path -> path.toString().endsWith(".java")).toList();
            assertFalse(files.isEmpty(), "目录下未找到 Java 源文件：" + root);
            for (Path file : files) {
                if (allowedClientOnlyFiles.contains(file.getFileName().toString())) continue;
                String text = Files.readString(file);
                assertFalse(text.contains("import net.minecraft.client."),
                        file.getFileName() + " 不得直接导入 net.minecraft.client.*");
                assertFalse(text.contains("import com.simibubi.create.CreateClient;"),
                        file.getFileName() + " 不得直接导入 CreateClient");
                assertFalse(text.contains("ClientSchematicLoader"),
                        file.getFileName() + " 不得直接引用 ClientSchematicLoader");
                assertFalse(text.contains("Minecraft.getInstance"),
                        file.getFileName() + " 不得直接调用 Minecraft.getInstance");
            }
        }
    }

    private static CreateCompat buildRecordingCompat(List<String> routed) {
        CreateKinetics kinetics = new CreateKinetics() {
            @Override public Optional<Reading> reading(Level level, BlockPos at) { return Optional.empty(); }
            @Override public boolean kinetic(BlockState state) { return false; }
            @Override public boolean generator(BlockState state) { return false; }
            @Override public Set<Direction> shaftFaces(Level level, BlockPos at, BlockState state) { return Set.of(); }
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
        CreateChainRiding chainRiding = new CreateChainRiding() {
            @Override public boolean readable() { return false; }
            @Override public Optional<Hang> riding() { return Optional.empty(); }
            @Override public Optional<Hang> selected() { return Optional.empty(); }
            @Override public boolean holdsRideable(Player player) { return false; }
        };
        CreateChainConveyors chains = new CreateChainConveyors() {
            @Override public Optional<Set<BlockPos>> connections(Level level, BlockPos at) { return Optional.empty(); }
            @Override public int chainCost(BlockPos delta) { return 1; }
            @Override public int maxLength() { return 32; }
            @Override public int maxConnections() { return 4; }
            @Override public Optional<ConnectionGeometry> connectionGeometry(Level level, BlockPos at, BlockPos relative) {
                return Optional.empty();
            }
        };
        CreateStations stations = new CreateStations() {
            @Override public Optional<List<ItemStack>> depotItems(Level level, BlockPos at) { return Optional.empty(); }
            @Override public Optional<List<ItemStack>> basinItems(Level level, BlockPos at) { return Optional.empty(); }
            @Override public Optional<List<ItemStack>> drainItems(Level level, BlockPos at) { return Optional.empty(); }
            @Override public Optional<List<ItemStack>> beltItems(Level level, BlockPos at) { return Optional.empty(); }
            @Override public Optional<StockSnapshot> stock(Level level, BlockPos at) { return Optional.empty(); }
            @Override public List<FluidReading> fluids(Level level, BlockPos at) { return List.of(); }
            @Override public Optional<String> shownText(Level level, BlockPos at) { return Optional.empty(); }
            @Override public Optional<LinkReading> link(Level level, BlockPos at) { return Optional.empty(); }
            @Override public Optional<Boolean> moving(Level level, BlockPos at) { return Optional.empty(); }
            @Override public Optional<CrafterReading> crafter(Level level, BlockPos at) { return Optional.empty(); }
            @Override public boolean craftersConnected(Level level, BlockPos first, BlockPos second) { return false; }
            @Override public List<Direction> crafterLinkFaces(Level level, BlockPos at, Direction toward) { return List.of(); }
            @Override public List<ArmPoint> armPoints(Level level, BlockPos at) { return List.of(); }
            @Override public int armRange() { return 5; }
            @Override public Optional<DeployerReading> deployer(Level level, BlockPos at) { return Optional.empty(); }
        };
        return new CreateCompat(kinetics, belts, chains, chainRiding, stations,
                recordingTools(routed), recordingValues(routed), recordingSchematics(routed),
                recordingFilters(routed), recordingLogistics(routed),
                (level, viewer, region) -> List.of(),
                recordingElevators(routed), recordingRailways(routed), recordingClipboards(routed));
    }

    private static CreateTools recordingTools(List<String> routed) {
        return new CreateTools() {
            @Override public boolean wrenchable(BlockState state) { return false; }
            @Override public List<Polishing> polishing(Level level) { return List.of(); }
            @Override public void glue(BlockPos from, BlockPos to) { routed.add("legacyGlue"); }
            @Override public void glue(Player player, BlockPos from, BlockPos to) { routed.add("glue"); }
            @Override public boolean glued(Level level, BlockPos from, BlockPos to) { return false; }
            @Override public Optional<Direction> bearingFacing(BlockState state) { return Optional.empty(); }
            @Override public List<AABB> glueBoxes(Level level, AABB area) { return List.of(); }
            @Override public boolean track(BlockState state) { return false; }
            @Override public Optional<BlockPos> trackStart(ItemStack held) { return Optional.empty(); }
            @Override public boolean trackConnected(Level level, BlockPos from, BlockPos to) { return false; }
            @Override public List<Toolbox> toolboxes(Level level, Player player) { return List.of(); }
            @Override public int toolboxRange() { return 10; }
            @Override public void equipFromToolbox(BlockPos box, int c, int h) { routed.add("legacyToolbox"); }
            @Override public void equipFromToolbox(Player p, BlockPos box, int c, int h) { routed.add("toolbox:" + c + ":" + h); }
            @Override public Optional<PotatoAmmo> potatoAmmo(Player player, ItemStack ammo) { return Optional.empty(); }
            @Override public void remoteButtons(List<Integer> buttons, boolean press) { routed.add("legacyRemote"); }
            @Override public void remoteButtons(Player p, List<Integer> buttons, boolean press) { routed.add("remote:" + press); }
            @Override public List<List<ItemStack>> remoteFrequencies(ItemStack controller) { return List.of(); }
            @Override public int linkRange() { return 256; }
        };
    }

    private static CreateValues recordingValues(List<String> routed) {
        return new CreateValues() {
            @Override public Boxes boxes(Level level, BlockPos at) { routed.add("legacyBoxes"); return Boxes.none(); }
            @Override public Boxes boxes(Level level, Player p, BlockPos at) { routed.add("boxes"); return Boxes.none(); }
            @Override public void sendValue(BlockPos at, int netId, Direction side, int row, int v) { routed.add("legacyValue"); }
            @Override public void sendValue(Player p, BlockPos at, int netId, Direction side, int row, int v) {
                routed.add("sendValue:" + v);
            }
        };
    }

    private static CreateSchematics recordingSchematics(List<String> routed) {
        return new CreateSchematics() {
            @Override public Optional<String> uploadProblem(String file) { return Optional.empty(); }
            @Override public void startUpload(String file) { routed.add("legacyUpload"); }
            @Override public void startUpload(Player p, String file) { routed.add("upload:" + file); }
            @Override public Optional<String> schematicFile(ItemStack stack) { return Optional.empty(); }
            @Override public Optional<Placement> placement(ItemStack stack) { return Optional.empty(); }
            @Override public void deploy(int slot, BlockPos anchor, int rot) { routed.add("legacyDeploy"); }
            @Override public void deploy(Player p, int slot, BlockPos anchor, int rot) { routed.add("deploy:" + slot); }
            @Override public Optional<CannonReading> cannon(Level level, BlockPos at) { return Optional.empty(); }
            @Override public void pressCannon(String button) { routed.add("legacyCannon"); }
            @Override public void pressCannon(Player p, String button) { routed.add("cannon:" + button); }
            @Override public Optional<Float> uploading(Level level, BlockPos at) { return Optional.empty(); }
        };
    }

    private static CreateFilters recordingFilters(List<String> routed) {
        return new CreateFilters() {
            @Override public Optional<FilterRules> filter(ItemStack stack) { return Optional.empty(); }
            @Override public Optional<AttributeRules> attributeFilter(ItemStack stack) { return Optional.empty(); }
            @Override public boolean filterMenuOpen(Player player) { return false; }
            @Override public void setFilterSlot(int slot, String id) { routed.add("legacyFilterSlot"); }
            @Override public void setFilterSlot(Player p, int slot, String id) { routed.add("filterSlot:" + slot); }
            @Override public void pressFilterButton(String btn) { routed.add("legacyFilterBtn"); }
            @Override public void pressFilterButton(Player p, String btn) { routed.add("filterBtn:" + btn); }
            @Override public Optional<List<String>> addAttribute(String s, String f, boolean inv) { return Optional.empty(); }
            @Override public Optional<List<String>> addAttribute(Player p, String s, String f, boolean inv) {
                routed.add("filterAttr:" + f);
                return Optional.empty();
            }
            @Override public void clearFilter() { routed.add("legacyFilterClear"); }
            @Override public void clearFilter(Player p) { routed.add("filterClear"); }
        };
    }

    private static CreateClipboards recordingClipboards(List<String> routed) {
        return new CreateClipboards() {
            @Override public Optional<Content> content(ItemStack stack) { return Optional.empty(); }
            @Override public void submitEdit(Player p, int hotbarSlot, Content content) {
                routed.add("clipboardEdit:" + hotbarSlot);
            }
        };
    }

    private static CreateLogistics recordingLogistics(List<String> routed) {
        return new CreateLogistics() {
            @Override public List<Ticker> tickers(Level level, BlockPos center, int radius) { return List.of(); }
            @Override public List<Pickup> pickups(Level level, BlockPos center, int radius) { return List.of(); }
            @Override public Optional<Parcel> parcel(ItemStack stack) { return Optional.empty(); }
            @Override public boolean requestMenuOpen(Player player) { return false; }
            @Override public void order(BlockPos t, Map<String, Integer> items, String addr) { routed.add("legacyOrder"); }
            @Override public void order(Player p, BlockPos t, Map<String, Integer> items, String addr) { routed.add("order:" + addr); }
        };
    }

    private static CreateElevators recordingElevators(List<String> routed) {
        return new CreateElevators() {
            @Override public List<Elevator> elevators(Level level, Player viewer, AABB region) { return List.of(); }
            @Override public Optional<Elevator> elevator(Level level, Player viewer, int entityId) { return Optional.empty(); }
            @Override public void requestFloors(int id) { routed.add("legacyReqFloors"); }
            @Override public void requestFloors(Player p, int id) { routed.add("reqFloors:" + id); }
            @Override public void selectFloor(int id, int y) { routed.add("legacySelFloor"); }
            @Override public void selectFloor(Player p, int id, int y) { routed.add("selFloor:" + id + ":" + y); }
        };
    }

    private static CreateRailways recordingRailways(List<String> routed) {
        return new CreateRailways() {
            @Override public List<Station> stations(Level level) { return List.of(); }
            @Override public List<Car> cars(Level level, Player viewer, AABB region) { return List.of(); }
            @Override public void sit(int id, BlockPos seat) { routed.add("legacySit"); }
            @Override public void sit(Player p, int id, BlockPos seat) { routed.add("sit:" + id); }
            @Override public StationState station(Level level, BlockPos pos) { return null; }
            @Override public void assemblyMode(BlockPos pos, boolean on) { routed.add("legacyAssembly"); }
            @Override public void assemblyMode(Player p, BlockPos pos, boolean on) { routed.add("assembly:" + on); }
            @Override public void assembleTrain(BlockPos pos) { routed.add("legacyAssemble"); }
            @Override public void assembleTrain(Player p, BlockPos pos) { routed.add("assemble"); }
            @Override public void disassembleTrain(BlockPos pos) { routed.add("legacyDisassemble"); }
            @Override public void disassembleTrain(Player p, BlockPos pos) { routed.add("disassemble"); }
            @Override public List<Integer> conductors(Level level, int carEntityId) { return List.of(); }
            @Override public Timetable heldTimetable(Player player) { return null; }
            @Override public void writeTimetable(Timetable t) { routed.add("legacyTimetable"); }
            @Override public void writeTimetable(Player p, Timetable t) { routed.add("timetable"); }
        };
    }
}
