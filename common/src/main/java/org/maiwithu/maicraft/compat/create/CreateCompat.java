// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.create;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

import org.maiwithu.maicraft.behavior.navigation.spi.MovingStructure;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.compat.CompatModule;
import org.maiwithu.maicraft.compat.CompatRegistry;
import org.maiwithu.maicraft.game.player.PlayerContext;

/**
 * 机械动力（Create）的联动入口。角色看机器、用机器、按蓝图装传送带与链条、接动力，要经这里碰模组：
 * 读动力读数与应力网、读传送带与链条输送机、读置物台与工作盆上的东西，每一下都经联动入口包一层，
 * 装的 Create 和编译时用的对不上时整个联动停用，不让 LinkageError 漏出去。
 *
 * <p>交给登记表的：每一种认得的机器、兜住附属模组动力方块的"其他动力方块"、应力网的网络读取器、
 * 扳手（施工清障时拆 Create 的方块）、砂纸打磨与附近的工具箱（拿东西的两条途径）、放置规则（施工放带漏斗、竖直齿轮箱、动力辊）、
 * 移动装置当寻路的障碍、坐电梯、坐火车与挂锁链滑行三种出行方式。
 * 机器类型要走过去、点、换手、缺东西去拿，进世界时由登记表带着联动能用的玩家行为建。
 */
public final class CreateCompat extends CompatModule {

    public static final String MOD_ID = CreateMachineCatalog.MOD_ID;
    /** 向服务端问各趟列车时刻表的只读操作：坐火车的报价经它问（服务端的 CreateServerCompat 回答）。 */
    public static final String TRAINS_OPERATION = "create.trains";

    private final CreateKinetics kinetics;
    private final CreateBelts belts;
    private final CreateChainConveyors chains;
    private final CreateChainRiding chainRiding;
    private final CreateStations stations;
    private final CreateTools tools;
    private final CreateValues values;
    private final CreateSchematics schematics;
    private final CreateFilters filters;
    private final CreateLogistics logistics;
    private final CreateContraptions contraptions;
    private final CreateElevators elevators;
    private final CreateRailways railways;
    private final CreateClipboards clipboards;
    private volatile Supplier<PlayerContext> activeContext = () -> null;

    public CreateCompat(CreateKinetics kinetics, CreateBelts belts, CreateChainConveyors chains,
            CreateChainRiding chainRiding, CreateStations stations, CreateTools tools, CreateValues values,
            CreateSchematics schematics, CreateFilters filters, CreateLogistics logistics, CreateContraptions contraptions,
            CreateElevators elevators, CreateRailways railways, CreateClipboards clipboards) {
        super(MOD_ID, "机械动力");
        this.kinetics = Objects.requireNonNull(kinetics, "kinetics");
        this.belts = Objects.requireNonNull(belts, "belts");
        this.chains = Objects.requireNonNull(chains, "chains");
        this.chainRiding = Objects.requireNonNull(chainRiding, "chainRiding");
        this.stations = Objects.requireNonNull(stations, "stations");
        this.tools = Objects.requireNonNull(tools, "tools");
        this.values = Objects.requireNonNull(values, "values");
        this.schematics = Objects.requireNonNull(schematics, "schematics");
        this.filters = Objects.requireNonNull(filters, "filters");
        this.logistics = Objects.requireNonNull(logistics, "logistics");
        this.contraptions = Objects.requireNonNull(contraptions, "contraptions");
        this.elevators = Objects.requireNonNull(elevators, "elevators");
        this.railways = Objects.requireNonNull(railways, "railways");
        this.clipboards = Objects.requireNonNull(clipboards, "clipboards");
    }

    // 进世界创建各类联动服务时记住当前会话上下文，让仅按坐标或动作调用的方法也能自动透传当前角色。
    PlayerServices remember(PlayerServices services) {
        if (services != null && services.context() != null) {
            activeContext = services.context();
        }
        return services;
    }

    private Player currentPlayer() {
        PlayerContext context = activeContext.get();
        return context == null ? null : context.player();
    }

    @Override public void contribute(CompatRegistry registry) {
        CreateMachines.contribute(this, registry);
        // 扳手拆机器方块、砂纸打磨与手工涂抹当拿东西的途径：都要走过去、换手、点，进世界时带着玩家行为建。
        registry.dismantleTool(this, services -> new CreateWrench(this, remember(services)));
        registry.itemSource(this, services -> new SandpaperSource(this, remember(services)));
        registry.blockApplications(this, new CreateBlockApplications(this));
        // 附近的工具箱：不用走过去，照轮盘那样把一格挂到快捷栏上。
        registry.itemSource(this, services -> new ToolboxSource(this, remember(services)));
        // 土豆加农炮当远程武器：只交事实，挑、换手、瞄、出手由战斗做。
        registry.rangedWeapon(this, new CreatePotatoCannon(this));
        // 过滤器、属性过滤器写规则：machine_configure 对手上物品设置。
        registry.itemSettings(this, services -> new CreateFilterSettings(this, remember(services)));
        // 剪贴板读写：machine_configure / machine_inspect 对手上物品设置，内容读物品数据组件、写经 Create 自己的编辑包。
        registry.itemSettings(this, services -> new CreateClipboardSettings(clipboards, remember(services)));
        // 库存请求器下单取包裹：拿东西的一条途径，取货口的界面要先证明两侧怎么分。
        registry.itemSource(this, services -> new StockTickerSource(this, remember(services)));
        registry.menuLayout(this, new CreatePickupLayout());
        // 放方块的讲究：带漏斗拿漏斗放、等下面的带子，横着的齿轮箱拿竖直齿轮箱放，动力辊别被抬高一格。
        registry.placementRules(this, new CreatePlacementRules(this));
        // 蓝图桌、蓝图加农炮的界面：证明了两侧怎么分，角色才能往里放空白蓝图、蓝图与火药。
        registry.menuLayout(this, new CreateSchematicLayout());
        // 机器资料：每种机器的加工处、接转动的面、转速门槛与应力，挂到物品资料页的相关资料里。
        registry.knowledgeSource(this, new CreateMachineKnowledge(this));
        // 移动装置当障碍交给寻路：转着的风车整个扫盘、开着的列车与活塞的前方、电梯井都绕开，挡路时先等它过去。
        registry.obstacleSource(this, (level, viewer, region, sink) ->
                movingContraptions(level, viewer, region).forEach(sink::add));
        // 坐电梯当一种出行方式（via=elevator）：呼梯、进轿厢选层、到了出来，要走过去、按按钮。
        registry.travelMode(this, services -> new CreateElevatorMode(this, remember(services)));
        // 坐火车当一种出行方式（via=train）：时刻表只在服务端，经只读操作 create.trains 问。
        registry.serverRead(this, TRAINS_OPERATION, 1);
        registry.travelMode(this, services -> new TrainMode(this, remember(services)));
        // 挂锁链滑行当一种出行方式（via=chain）：挂索、骑乘与下索全靠 Create 客户端的滑行逻辑，
        // 纯服务端读不到挂乘状态，整个方式不登记（给了 via=chain 按取值不存在答）。
        if (chainRiding.readable()) {
            registry.travelMode(this, services -> new ChainRideMode(this, remember(services)));
        }
        // 车站组车、拆车当组装载具的一种办法；给列车写时刻表交给列车长。
        registry.vehicleAssembler(this, services -> new StationAssembly(this, remember(services)));
        registry.trainScheduler(this, services -> new TrainTimetable(this, remember(services)));
        // 跟着的人坐上列车：他那节车厢有空座位就走过去坐上（跟随的同乘）。
        registry.rideAlong(this, services -> new TrainRideAlong(this, remember(services)));
        // 遥控器按键当 vehicle_drive 试按的一种控制件：拿在手里按住几刻再松开，遥控的是什么都行（载具、门、闸）。
        registry.vehicleDriver(this, services -> new RemoteButtons(this, remember(services)));
        // 观察里列出电梯（当前层、楼层表）、车站（站名、有没有车在站）、列车（车名、动没动、空座）。
        registry.modSight(this, new CreateModSight(this));
    }

    /** 这个维度轨道图上的车站；见 {@link CreateRailways#stations}。 */
    public List<CreateRailways.Station> stations(Level level) {
        return call("读车站", () -> railways.stations(level));
    }

    /** 和一个区域沾边的列车车厢；见 {@link CreateRailways#cars}。 */
    public List<CreateRailways.Car> trainCars(Level level, Player viewer, AABB region) {
        return call("读列车车厢", () -> railways.cars(level, viewer, region));
    }

    /** 坐到车厢的座位上；见 {@link CreateRailways#sit}。 */
    public void sitOnTrain(int entityId, BlockPos seat) {
        sitOnTrain(currentPlayer(), entityId, seat);
    }

    /** 带明确目标角色坐到车厢座位上；见 {@link CreateRailways#sit(Player, int, BlockPos)}。 */
    public void sitOnTrain(Player player, int entityId, BlockPos seat) {
        run("坐列车座位", () -> railways.sit(player, entityId, seat));
    }

    /** 遥控器每个键绑的频率；见 {@link CreateTools#remoteFrequencies}。 */
    List<List<ItemStack>> remoteFrequencies(ItemStack controller) {
        return call("读遥控器绑的频率", () -> tools.remoteFrequencies(controller));
    }

    /** 无线红石能连多远；见 {@link CreateTools#linkRange}。 */
    int linkRange() {
        return call("读无线红石的距离", tools::linkRange);
    }

    /** 按下或松开遥控器的按键；见 {@link CreateTools#remoteButtons}。 */
    void remoteButtons(List<Integer> buttons, boolean press) {
        remoteButtons(currentPlayer(), buttons, press);
    }

    /** 带明确目标角色按下或松开遥控器按键；见 {@link CreateTools#remoteButtons(Player, List, boolean)}。 */
    void remoteButtons(Player player, List<Integer> buttons, boolean press) {
        run(press ? "按下遥控器的键" : "松开遥控器的键", () -> tools.remoteButtons(player, buttons, press));
    }

    /** 车站的组车状态；见 {@link CreateRailways#station}。 */
    CreateRailways.StationState station(Level level, BlockPos pos) {
        return call("读车站的组车状态", () -> railways.station(level, pos));
    }

    /** 切车站的组车模式；见 {@link CreateRailways#assemblyMode}。 */
    void assemblyMode(BlockPos pos, boolean on) {
        assemblyMode(currentPlayer(), pos, on);
    }

    /** 带明确目标角色切车站组车模式；见 {@link CreateRailways#assemblyMode(Player, BlockPos, boolean)}。 */
    void assemblyMode(Player player, BlockPos pos, boolean on) {
        run("切车站的组车模式", () -> railways.assemblyMode(player, pos, on));
    }

    /** 按组车；见 {@link CreateRailways#assembleTrain}。 */
    void assembleTrain(BlockPos pos) {
        assembleTrain(currentPlayer(), pos);
    }

    /** 带明确目标角色按组车；见 {@link CreateRailways#assembleTrain(Player, BlockPos)}。 */
    void assembleTrain(Player player, BlockPos pos) {
        run("车站组车", () -> railways.assembleTrain(player, pos));
    }

    /** 按拆车；见 {@link CreateRailways#disassembleTrain}。 */
    void disassembleTrain(BlockPos pos) {
        disassembleTrain(currentPlayer(), pos);
    }

    /** 带明确目标角色按拆车；见 {@link CreateRailways#disassembleTrain(Player, BlockPos)}。 */
    void disassembleTrain(Player player, BlockPos pos) {
        run("车站拆车", () -> railways.disassembleTrain(player, pos));
    }

    /** 操纵台座位上的生物；见 {@link CreateRailways#conductors}。 */
    List<Integer> conductors(Level level, int carEntityId) {
        return call("读列车长", () -> railways.conductors(level, carEntityId));
    }

    /** 主手那张时刻表；见 {@link CreateRailways#heldTimetable}。 */
    CreateRailways.Timetable heldTimetable(Player player) {
        return call("读手里的时刻表", () -> railways.heldTimetable(player));
    }

    /** 写主手那张时刻表；见 {@link CreateRailways#writeTimetable}。 */
    void writeTimetable(CreateRailways.Timetable timetable) {
        writeTimetable(currentPlayer(), timetable);
    }

    /** 带明确目标角色写主手时刻表；见 {@link CreateRailways#writeTimetable(Player, CreateRailways.Timetable)}。 */
    void writeTimetable(Player player, CreateRailways.Timetable timetable) {
        run("写时刻表", () -> railways.writeTimetable(player, timetable));
    }

    /** 和一个区域沾边的电梯；见 {@link CreateElevators#elevators}。 */
    public List<CreateElevators.Elevator> elevators(Level level, Player viewer, AABB region) {
        return call("读电梯", () -> elevators.elevators(level, viewer, region));
    }

    /** 按轿厢实体编号读一台电梯；见 {@link CreateElevators#elevator}。 */
    public Optional<CreateElevators.Elevator> elevator(Level level, Player viewer, int entityId) {
        return call("读电梯", () -> elevators.elevator(level, viewer, entityId));
    }

    /** 要一次楼层表；见 {@link CreateElevators#requestFloors}。 */
    public void requestElevatorFloors(int entityId) {
        requestElevatorFloors(currentPlayer(), entityId);
    }

    /** 带明确目标角色要一次楼层表；见 {@link CreateElevators#requestFloors(Player, int)}。 */
    public void requestElevatorFloors(Player player, int entityId) {
        run("要电梯楼层表", () -> elevators.requestFloors(player, entityId));
    }

    /** 在控制器上选层；见 {@link CreateElevators#selectFloor}。 */
    public void selectElevatorFloor(int entityId, int contactY) {
        selectElevatorFloor(currentPlayer(), entityId, contactY);
    }

    /** 带明确目标角色选层；见 {@link CreateElevators#selectFloor(Player, int, int)}。 */
    public void selectElevatorFloor(Player player, int entityId, int contactY) {
        run("给电梯选层", () -> elevators.selectFloor(player, entityId, contactY));
    }

    /** 和一个区域沾边的移动装置；见 {@link CreateContraptions#near}。 */
    public List<MovingStructure> movingContraptions(Level level, Player viewer, AABB region) {
        return call("读移动装置", () -> contraptions.near(level, viewer, region));
    }

    /** 一格动力方块的读数；见 {@link CreateKinetics#reading}。 */
    public Optional<CreateKinetics.Reading> kineticReading(Level level, BlockPos at) {
        return call("读动力读数", () -> kinetics.reading(level, at));
    }

    /** 是不是动力方块；见 {@link CreateKinetics#kinetic}。 */
    public boolean kinetic(BlockState state) {
        return call("认动力方块", () -> kinetics.kinetic(state));
    }

    /** 是不是自己发出转动的动力源；见 {@link CreateKinetics#generator}。 */
    public boolean generator(BlockState state) {
        return call("认动力源", () -> kinetics.generator(state));
    }

    /** 哪几面伸着轴；见 {@link CreateKinetics#shaftFaces}。 */
    public Set<Direction> shaftFaces(Level level, BlockPos at, BlockState state) {
        return call("读方块哪几面接轴", () -> kinetics.shaftFaces(level, at, state));
    }

    /** 每转吃多少应力；见 {@link CreateKinetics#stressImpact}。 */
    public double stressImpact(Block block) {
        return call("读应力影响", () -> kinetics.stressImpact(block));
    }

    /** 每转给多少应力容量；见 {@link CreateKinetics#stressCapacity}。 */
    public double stressCapacity(Block block) {
        return call("读应力容量", () -> kinetics.stressCapacity(block));
    }

    /** 动力源自己转多快；见 {@link CreateKinetics#generatedSpeed}。 */
    public Optional<Integer> generatedSpeed(Block block) {
        return call("读动力源转速", () -> kinetics.generatedSpeed(block));
    }

    /** 干活要的最低转速；见 {@link CreateKinetics#minimumSpeed}。 */
    public Optional<Double> minimumSpeed(BlockState state) {
        return call("读干活要的转速", () -> kinetics.minimumSpeed(state));
    }

    /** 一格传送带的读数；见 {@link CreateBelts#segment}。 */
    public Optional<CreateBelts.Segment> beltSegment(Level level, BlockPos at) {
        return call("读传送带", () -> belts.segment(level, at));
    }

    /** 手里的传送带记着的第一根轴；见 {@link CreateBelts#firstShaft}。 */
    public Optional<BlockPos> beltFirstShaft(ItemStack held) {
        return call("读传送带物品记着的第一根轴", () -> belts.firstShaft(held));
    }

    /** 两根轴之间能不能连传送带；见 {@link CreateBelts#canConnect}。 */
    public boolean beltCanConnect(Level level, BlockPos first, BlockPos second) {
        return call("核对两根轴能不能连传送带", () -> belts.canConnect(level, first, second));
    }

    /** 传送带最长几格；见 {@link CreateBelts#maxLength}。 */
    public int beltMaxLength() {
        return call("读传送带最长几格", belts::maxLength);
    }

    /** 这一格是不是 Create 的轴；见 {@link CreateBelts#shaft}。 */
    public boolean shaftAt(Level level, BlockPos at) {
        return call("认轴", () -> belts.shaft(level, at));
    }

    /** 链条输送机连着哪几台；见 {@link CreateChainConveyors#connections}。 */
    public Optional<Set<BlockPos>> chainConnections(Level level, BlockPos at) {
        return call("读链条输送机的连接", () -> chains.connections(level, at));
    }

    /** 连一条链要几根锁链；见 {@link CreateChainConveyors#chainCost}。 */
    public int chainCost(BlockPos delta) {
        return call("算一条链要几根锁链", () -> chains.chainCost(delta));
    }

    /** 一条链最长几格；见 {@link CreateChainConveyors#maxLength}。 */
    public int chainMaxLength() {
        return call("读链条最长几格", chains::maxLength);
    }

    /** 一台链条输送机最多连几条；见 {@link CreateChainConveyors#maxConnections}。 */
    public int chainMaxConnections() {
        return call("读链条输送机最多连几条", chains::maxConnections);
    }

    /** 清掉接线起点时 Create 说的那句话；见 {@link CreateChainConveyors#selectionClearedText}。 */
    public String chainSelectionClearedText() {
        return call("读清掉接线起点时的提示", chains::selectionClearedText);
    }

    /** 一条连接的连线几何；见 {@link CreateChainConveyors#connectionGeometry}。 */
    public Optional<CreateChainConveyors.ConnectionGeometry> chainGeometry(Level level, BlockPos at, BlockPos relative) {
        return call("读链条的连线几何", () -> chains.connectionGeometry(level, at, relative));
    }

    /** 角色此刻挂在锁链上吗；见 {@link CreateChainRiding#riding}。 */
    public Optional<CreateChainRiding.Hang> chainRiding() {
        return call("读挂乘状态", chainRiding::riding);
    }

    /** 准星此刻对着哪段锁链；见 {@link CreateChainRiding#selected}。 */
    public Optional<CreateChainRiding.Hang> chainSelected() {
        return call("读准星选中的锁链段", chainRiding::selected);
    }

    /** 重算这些传动轮的锁链形状、续期选中缓存；见 {@link CreateChainRiding#refreshSelectionCache}。 */
    public void refreshSelectionCache(List<BlockPos> conveyors) {
        run("续期锁链选中缓存", () -> chainRiding.refreshSelectionCache(conveyors));
    }

    /** 手里的东西能不能挂锁链；见 {@link CreateChainRiding#holdsRideable}。 */
    public boolean holdingChainRideable(Player player) {
        return call("认手里的挂锁链物品", () -> chainRiding.holdsRideable(player));
    }

    /** 置物台上的东西；见 {@link CreateStations#depotItems}。 */
    public Optional<List<ItemStack>> depotItems(Level level, BlockPos at) {
        return call("读置物台上的东西", () -> stations.depotItems(level, at));
    }

    /** 工作盆里的东西；见 {@link CreateStations#basinItems}。 */
    public Optional<List<ItemStack>> basinItems(Level level, BlockPos at) {
        return call("读工作盆里的东西", () -> stations.basinItems(level, at));
    }

    /** 传送带上在送的东西；见 {@link CreateStations#beltItems}。 */
    public Optional<List<ItemStack>> beltItems(Level level, BlockPos at) {
        return call("读传送带上的东西", () -> stations.beltItems(level, at));
    }

    /** 扳手点这一面转出来的样子；见 {@link CreateTools#wrenched}。 */
    public Optional<BlockState> wrenched(BlockState state, Direction face) {
        return call("算扳手转出来的样子", () -> tools.wrenched(state, face));
    }

    /** 能不能用扳手整块拆下；见 {@link CreateTools#wrenchable}。 */
    public boolean wrenchable(BlockState state) {
        return call("认扳手拆得下的方块", () -> tools.wrenchable(state));
    }

    /** 砂纸打磨的配方；见 {@link CreateTools#polishing}。 */
    public List<CreateTools.Polishing> polishing(Level level) {
        return call("读砂纸打磨的配方", () -> tools.polishing(level));
    }

    /** 手工涂抹的配方；见 {@link CreateTools#itemApplications}。 */
    public List<CreateTools.ItemApplication> itemApplications(Level level) {
        return call("读手工涂抹的配方", () -> tools.itemApplications(level));
    }

    /** 用强力胶粘一片；见 {@link CreateTools#glue}。 */
    public void glue(BlockPos from, BlockPos to) {
        glue(currentPlayer(), from, to);
    }

    /** 带明确目标角色用强力胶粘一片；见 {@link CreateTools#glue(Player, BlockPos, BlockPos)}。 */
    public void glue(Player player, BlockPos from, BlockPos to) {
        run("用强力胶粘一片", () -> tools.glue(player, from, to));
    }

    /** 那一片粘上没有；见 {@link CreateTools#glued}。 */
    public boolean glued(Level level, BlockPos from, BlockPos to) {
        return call("读强力胶", () -> tools.glued(level, from, to));
    }

    /** 这一格是不是轴承、朝哪；见 {@link CreateTools#bearingFacing}。 */
    public Optional<Direction> bearingFacing(BlockState state) {
        return call("认轴承", () -> tools.bearingFacing(state));
    }

    /** 这片范围附近的强力胶各框住哪；见 {@link CreateTools#glueBoxes}。 */
    public List<AABB> glueBoxes(Level level, AABB area) {
        return call("读强力胶", () -> tools.glueBoxes(level, area));
    }

    /** 附近的库存请求器；见 {@link CreateLogistics#tickers}。 */
    public List<CreateLogistics.Ticker> tickers(Level level, BlockPos center, int radius) {
        return call("读库存请求器", () -> logistics.tickers(level, center, radius));
    }

    /** 附近的包裹端口；见 {@link CreateLogistics#pickups}。 */
    public List<CreateLogistics.Pickup> pickups(Level level, BlockPos center, int radius) {
        return call("读包裹端口", () -> logistics.pickups(level, center, radius));
    }

    /** 一件包裹里装着什么；见 {@link CreateLogistics#parcel}。 */
    public Optional<CreateLogistics.Parcel> parcel(ItemStack stack) {
        return call("读包裹", () -> logistics.parcel(stack));
    }

    /** 开着的是不是请求界面；见 {@link CreateLogistics#requestMenuOpen}。 */
    public boolean requestMenuOpen(Player player) {
        return call("看请求界面", () -> logistics.requestMenuOpen(player));
    }

    /** 在请求界面里下单；见 {@link CreateLogistics#order}。 */
    public void order(BlockPos ticker, Map<String, Integer> items, String address) {
        order(currentPlayer(), ticker, items, address);
    }

    /** 带明确目标角色在请求界面里下单；见 {@link CreateLogistics#order(Player, BlockPos, Map, String)}。 */
    public void order(Player player, BlockPos ticker, Map<String, Integer> items, String address) {
        run("下单", () -> logistics.order(player, ticker, items, address));
    }

    /** 列表过滤器的规则；见 {@link CreateFilters#filter}。 */
    public Optional<CreateFilters.FilterRules> filterRules(ItemStack stack) {
        return call("读过滤器", () -> filters.filter(stack));
    }

    /** 属性过滤器的规则；见 {@link CreateFilters#attributeFilter}。 */
    public Optional<CreateFilters.AttributeRules> attributeRules(ItemStack stack) {
        return call("读属性过滤器", () -> filters.attributeFilter(stack));
    }

    /** 开着的是不是过滤器界面；见 {@link CreateFilters#filterMenuOpen}。 */
    public boolean filterMenuOpen(Player player) {
        return call("看过滤器界面", () -> filters.filterMenuOpen(player));
    }

    /** 过滤器的一格设成什么；见 {@link CreateFilters#setFilterSlot}。 */
    public void setFilterSlot(int slot, String itemId) {
        setFilterSlot(currentPlayer(), slot, itemId);
    }

    /** 带明确目标角色设置过滤器的一格；见 {@link CreateFilters#setFilterSlot(Player, int, String)}。 */
    public void setFilterSlot(Player player, int slot, String itemId) {
        run("设过滤器的格", () -> filters.setFilterSlot(player, slot, itemId));
    }

    /** 按过滤器界面的按钮；见 {@link CreateFilters#pressFilterButton}。 */
    public void pressFilterButton(String button) {
        pressFilterButton(currentPlayer(), button);
    }

    /** 带明确目标角色按过滤器界面的按钮；见 {@link CreateFilters#pressFilterButton(Player, String)}。 */
    public void pressFilterButton(Player player, String button) {
        run("按过滤器的按钮", () -> filters.pressFilterButton(player, button));
    }

    /** 给属性过滤器加一条；见 {@link CreateFilters#addAttribute}。 */
    public Optional<List<String>> addAttribute(String sampleItem, String fragment, boolean inverted) {
        return addAttribute(currentPlayer(), sampleItem, fragment, inverted);
    }

    /** 带明确目标角色给属性过滤器加一条；见 {@link CreateFilters#addAttribute(Player, String, String, boolean)}。 */
    public Optional<List<String>> addAttribute(Player player, String sampleItem, String fragment, boolean inverted) {
        return call("加属性", () -> filters.addAttribute(player, sampleItem, fragment, inverted));
    }

    /** 一只剪贴板现在的内容；见 {@link CreateClipboards#content}。 */
    public Optional<CreateClipboards.Content> clipboardContent(ItemStack stack) {
        return call("读剪贴板", () -> clipboards.content(stack));
    }

    /** 把一份内容写回手上那只剪贴板，null 是清空；见 {@link CreateClipboards#submitEdit}。 */
    public void submitClipboardEdit(Player player, int hotbarSlot, CreateClipboards.Content content) {
        run(content == null ? "清空剪贴板" : "写剪贴板",
                () -> clipboards.submitEdit(player, hotbarSlot, content));
    }

    /** 清空过滤器；见 {@link CreateFilters#clearFilter}。 */
    public void clearFilter() {
        clearFilter(currentPlayer());
    }

    /** 带明确目标角色清空过滤器；见 {@link CreateFilters#clearFilter(Player)}。 */
    public void clearFilter(Player player) {
        run("清空过滤器", () -> filters.clearFilter(player));
    }

    /** 蓝图文件能不能传；见 {@link CreateSchematics#uploadProblem}。 */
    public Optional<String> uploadProblem(String file) {
        return call("看蓝图文件", () -> schematics.uploadProblem(file));
    }

    /** 照蓝图桌的上传按钮开传；见 {@link CreateSchematics#startUpload}。 */
    public void startUpload(String file) {
        startUpload(currentPlayer(), file);
    }

    /** 带明确目标角色开传蓝图；见 {@link CreateSchematics#startUpload(Player, String)}。 */
    public void startUpload(Player player, String file) {
        run("上传蓝图", () -> schematics.startUpload(player, file));
    }

    /** 这件蓝图写的是哪份文件；见 {@link CreateSchematics#schematicFile}。 */
    public Optional<String> schematicFile(ItemStack stack) {
        return call("读蓝图文件名", () -> schematics.schematicFile(stack));
    }

    /** 这件蓝图摆在哪；见 {@link CreateSchematics#placement}。 */
    public Optional<CreateSchematics.Placement> placement(ItemStack stack) {
        return call("读蓝图位置", () -> schematics.placement(stack));
    }

    /** 把背包里的蓝图摆到一处；见 {@link CreateSchematics#deploy}。 */
    public void deploy(int slot, BlockPos anchor, int rotation) {
        deploy(currentPlayer(), slot, anchor, rotation);
    }

    /** 带明确目标角色把背包里的蓝图摆到一处；见 {@link CreateSchematics#deploy(Player, int, BlockPos, int)}。 */
    public void deploy(Player player, int slot, BlockPos anchor, int rotation) {
        run("摆蓝图", () -> schematics.deploy(player, slot, anchor, rotation));
    }

    /** 蓝图加农炮的读数；见 {@link CreateSchematics#cannon}。 */
    public Optional<CreateSchematics.CannonReading> cannon(Level level, BlockPos at) {
        return call("读蓝图加农炮", () -> schematics.cannon(level, at));
    }

    /** 按加农炮界面上的按钮；见 {@link CreateSchematics#pressCannon}。 */
    public void pressCannon(String button) {
        pressCannon(currentPlayer(), button);
    }

    /** 带明确目标角色按加农炮界面上的按钮；见 {@link CreateSchematics#pressCannon(Player, String)}。 */
    public void pressCannon(Player player, String button) {
        run("按加农炮的按钮", () -> schematics.pressCannon(player, button));
    }

    /** 蓝图桌在传时传了多少；见 {@link CreateSchematics#uploading}。 */
    public Optional<Float> uploading(Level level, BlockPos at) {
        return call("读蓝图桌", () -> schematics.uploading(level, at));
    }

    /** 够得着的工具箱；见 {@link CreateTools#toolboxes}。 */
    public List<CreateTools.Toolbox> toolboxes(Level level, Player player) {
        return call("读附近的工具箱", () -> tools.toolboxes(level, player));
    }

    /** 工具箱够得着的范围；见 {@link CreateTools#toolboxRange}。 */
    public int toolboxRange() {
        return call("读工具箱范围", tools::toolboxRange);
    }

    /** 把工具箱一格挂到快捷栏；见 {@link CreateTools#equipFromToolbox}。 */
    public void equipFromToolbox(BlockPos box, int compartment, int hotbarSlot) {
        equipFromToolbox(currentPlayer(), box, compartment, hotbarSlot);
    }

    /** 带明确目标角色把工具箱一格挂到快捷栏；见 {@link CreateTools#equipFromToolbox(Player, BlockPos, int, int)}。 */
    public void equipFromToolbox(Player player, BlockPos box, int compartment, int hotbarSlot) {
        run("从工具箱挂到快捷栏", () -> tools.equipFromToolbox(player, box, compartment, hotbarSlot));
    }

    /** 土豆加农炮能不能打这件；见 {@link CreateTools#potatoAmmo}。 */
    public Optional<CreateTools.PotatoAmmo> potatoAmmo(Player player, ItemStack ammo) {
        return call("读土豆加农炮弹药", () -> tools.potatoAmmo(player, ammo));
    }

    /** 是不是轨道；见 {@link CreateTools#track}。 */
    public boolean track(BlockState state) {
        return call("认轨道", () -> tools.track(state));
    }

    /** 手里轨道记着的起点；见 {@link CreateTools#trackStart}。 */
    public Optional<BlockPos> trackStart(ItemStack held) {
        return call("读轨道起点", () -> tools.trackStart(held));
    }

    /** 两格轨道之间铺上没有；见 {@link CreateTools#trackConnected}。 */
    public boolean trackConnected(Level level, BlockPos from, BlockPos to) {
        return call("读铺轨", () -> tools.trackConnected(level, from, to));
    }

    /** 库存请求器读到的现货；见 {@link CreateStations#stock}。 */
    public Optional<CreateStations.StockSnapshot> stock(Level level, BlockPos at) {
        return call("读库存请求器的现货", () -> stations.stock(level, at));
    }

    /** 这一格方块上的设置框；见 {@link CreateValues#boxes}。 */
    public CreateValues.Boxes valueBoxes(Level level, BlockPos at) {
        return valueBoxes(level, currentPlayer(), at);
    }

    /** 带明确目标角色读取方块上的设置框；见 {@link CreateValues#boxes(Level, Player, BlockPos)}。 */
    public CreateValues.Boxes valueBoxes(Level level, Player player, BlockPos at) {
        return call("读设置框", () -> values.boxes(level, player, at));
    }

    /** 改一个数值或选项；见 {@link CreateValues#sendValue}。 */
    public void sendValue(BlockPos at, int netId, Direction side, int row, int value) {
        sendValue(currentPlayer(), at, netId, side, row, value);
    }

    /** 带明确目标角色改一个数值或选项；见 {@link CreateValues#sendValue(Player, BlockPos, int, Direction, int, int)}。 */
    public void sendValue(Player player, BlockPos at, int netId, Direction side, int row, int value) {
        run("改设置框的值", () -> values.sendValue(player, at, netId, side, row, value));
    }

    /** 机械合成器的读数；见 {@link CreateStations#crafter}。 */
    public Optional<CreateStations.CrafterReading> crafter(Level level, BlockPos at) {
        return call("读机械合成器", () -> stations.crafter(level, at));
    }

    /** 两台机械合成器的入口连没连；见 {@link CreateStations#craftersConnected}。 */
    public boolean craftersConnected(Level level, BlockPos first, BlockPos second) {
        return call("读机械合成器的入口", () -> stations.craftersConnected(level, first, second));
    }

    /** 连两台机械合成器能点哪几面；见 {@link CreateStations#crafterLinkFaces}。 */
    public List<Direction> crafterLinkFaces(Level level, BlockPos at, Direction toward) {
        return call("找机械合成器能连的面", () -> stations.crafterLinkFaces(level, at, toward));
    }

    /** 机械臂记着的取放点；见 {@link CreateStations#armPoints}。 */
    public List<CreateStations.ArmPoint> armPoints(Level level, BlockPos at) {
        return call("读机械臂的取放点", () -> stations.armPoints(level, at));
    }

    /** 机械臂取放点离它最远多远；见 {@link CreateStations#armRange}。 */
    public int armRange() {
        return call("读机械臂的范围", stations::armRange);
    }

    /** 这一格里装着的流体；见 {@link CreateStations#fluids}。 */
    public List<CreateStations.FluidReading> fluids(Level level, BlockPos at) {
        return call("读流体", () -> stations.fluids(level, at));
    }

    /** 显示面上的字；见 {@link CreateStations#shownText}。 */
    public Optional<String> shownText(Level level, BlockPos at) {
        return call("读显示面", () -> stations.shownText(level, at));
    }

    /** 无线红石信号终端的读数；见 {@link CreateStations#link}。 */
    public Optional<CreateStations.LinkReading> link(Level level, BlockPos at) {
        return call("读无线红石", () -> stations.link(level, at));
    }

    /** 装置在不在动；见 {@link CreateStations#moving}。 */
    public Optional<Boolean> moving(Level level, BlockPos at) {
        return call("读装置", () -> stations.moving(level, at));
    }

    /** 石磨产物格里磨好的东西；见 {@link CreateStations#millstoneOutput}。 */
    public Optional<List<ItemStack>> millstoneOutput(Level level, BlockPos at) {
        return call("读石磨的产物格", () -> stations.millstoneOutput(level, at));
    }

    /** 分液池上的那一件；见 {@link CreateStations#drainItems}。 */
    public Optional<List<ItemStack>> drainItems(Level level, BlockPos at) {
        return call("读分液池", () -> stations.drainItems(level, at));
    }

    /** 机械手手里拿着什么与模式；见 {@link CreateStations#deployer}。 */
    public Optional<CreateStations.DeployerReading> deployer(Level level, BlockPos at) {
        return call("读机械手", () -> stations.deployer(level, at));
    }
}
