// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.create;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

import net.minecraft.world.level.Level;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;

import org.maiwithu.maicraft.behavior.inventory.containers.FeedReport;
import org.maiwithu.maicraft.ability.machine.spi.MachineState;
import org.maiwithu.maicraft.behavior.inventory.hands.SplitsToHand;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.behavior.interaction.HandThenClick;
import org.maiwithu.maicraft.behavior.interaction.StepsInOrder;

/**
 * 机械动力里"放东西的地方"怎么用：置物台手持东西右键顶面放上去手上那一叠（原有的先收回背包），投料时手上先只留要投的件数，空手右键顶面收回；
 * 工作盆空手右键取出盆里的东西。压机、机械手、鼓风机以它们加工处的置物台为投料口与出口，
 * 搅拌器以正下方第二格的工作盆为出口。
 *
 * <p>工作盆、石磨、朝上的锯、粉碎轮中间那一格只收落到上面的东西，右键放不进去：投料是站到旁边把料扔上去，
 * 压机、搅拌器下面是工作盆时扔进那个盆。看得见的才读：台面、盆里、带上画出来的东西。
 */
final class StationHandling {

    /** 顶面的点击框往里收这么多（格）：点在边上容易打到侧面，置物台只认点在顶面上的右键。 */
    private static final double FACE_INSET = 0.15;
    /** 顶面点击框的厚度（格）。 */
    private static final double FACE_DEPTH = 0.02;
    /**
     * 工作盆外壁下半截的高度范围（格）：高于 2/16 底板，低于水平侧面 8/16~16/16 的配方产物过滤框（半径 0.25、中心在 12/16），
     * 四周都能直接点到盆壁且不碰过滤框、不落进顶面中心空腔。类别：游戏事实（BASIN_BLOCK_SHAPE 与 BasinValueBox）。
     */
    private static final double BASIN_WALL_LOW = 2 / 16.0;
    private static final double BASIN_WALL_HIGH = 7 / 16.0;

    private final CreateCompat compat;
    private final PlayerServices services;

    StationHandling(CreateCompat compat, PlayerServices services) {
        this.compat = Objects.requireNonNull(compat, "compat");
        this.services = Objects.requireNonNull(services, "services");
    }

    /** 这一格画出来的东西：台面上的、盆里的、带上的；加工机器看它加工处的那一格。 */
    List<ItemStack> shownAt(CreateMachineCatalog.Work work, Level level, BlockState state, BlockPos at) {
        return switch (work) {
            case DEPOT -> compat.depotItems(level, at).orElse(List.of());
            case BASIN -> compat.basinItems(level, at).orElse(List.of());
            case DRAIN -> compat.drainItems(level, at).orElse(List.of());
            case BELT -> compat.beltItems(level, at).orElse(List.of());
            case PRESS, MIXER, DEPLOYER, SPOUT -> ProcessingSpots.workCell(work, state, at)
                    .map(cell -> itemsAt(level, cell)).orElse(List.of());
            case FAN -> fanDepot(level, state, at).map(cell -> itemsAt(level, cell)).orElse(List.of());
            default -> List.of();
        };
    }

    /**
     * 出口现在有什么：置物台与工作盆就是自己，加工机器是加工处的置物台、工作盆或传送带；
     * 石磨没有画出来的台面，产物留在肚子里的产物格，读同步过来的那一份。
     */
    List<ItemStack> outputAt(CreateMachineCatalog.Work work, Level level, BlockState state, BlockPos at) {
        if (work == CreateMachineCatalog.Work.GRINDER && idOf(state).equals(MILLSTONE)) {
            return compat.millstoneOutput(level, at).orElse(List.of());
        }
        return shownAt(work, level, state, at);
    }

    /** 朝上的锯弹出产物的范围（格）：沿锯条往前弹半格、带一点初速，落地滚不出两格。类别：游戏事实（SawBlockEntity 出料）。 */
    static final int SAW_DROP_REACH = 2;
    /** 粉碎轮漏下产物最多落几格：下面一般是两三格深的坑或接着漏斗，落四格还没到底的不算这台的出口。 */
    static final int CRUSHER_DROP_DEPTH = 4;

    /**
     * 产物掉在哪一块（世界坐标）：朝上的锯把锯好的东西沿锯条方向弹出去，落在锯四周两格内；
     * 粉碎轮把碾好的东西从朝下送料的中间那格往下漏，落在它正下方的坑里。石磨的产物留在肚子里，不落地；
     * 锯不朝上、粉碎轮旁边没有朝下送料的中间格时，它们也不加工扔上去的东西，给空。
     */
    static Optional<AABB> dropAreaFor(CreateMachineCatalog.Work work, BlockState state, BlockPos at,
            Function<BlockPos, BlockState> blockAt) {
        return switch (work) {
            case SAW -> facing(state).filter(face -> face == Direction.UP)
                    .map(face -> new AABB(at.getX() - SAW_DROP_REACH, at.getY() - 1, at.getZ() - SAW_DROP_REACH,
                            at.getX() + 1 + SAW_DROP_REACH, at.getY() + 2, at.getZ() + 1 + SAW_DROP_REACH));
            case GRINDER -> idOf(state).equals(CRUSHING_WHEEL) ? crushingGap(at, blockAt).map(spot -> {
                BlockPos gap = spot.cell();
                return new AABB(gap.getX() - 1, gap.getY() - CRUSHER_DROP_DEPTH, gap.getZ() - 1,
                        gap.getX() + 2, gap.getY(), gap.getZ() + 2);
            }) : Optional.empty();
            default -> Optional.empty();
        };
    }

    /**
     * 往这台机器投料的动作：置物台放在自己顶面，压机、机械手、鼓风机放在加工处的置物台上；
     * 工作盆、石磨、朝上的锯、粉碎轮扔上去，压机、搅拌器下面是工作盆时扔进盆里；别的给不出。
     */
    Optional<Action> feed(CreateMachineCatalog.Work work, Level level, BlockState state, BlockPos at,
            String itemId, int count, Permissions permissions) {
        Optional<BlockPos> depot = depotFor(work, level, state, at);
        if (depot.isPresent()) return Optional.of(putOnDepot(level, depot.get(), itemId, count, permissions));
        return tossSpot(work, level, state, at).map(spot -> new TossFeed(services, itemId, count, spot.cell(),
                spot.catchHeight(), permissions));
    }

    /** 这台机器现场接不了投料的原因：锯齿没朝上、加工处缺置物台或工作盆、粉碎轮没摆出双轮夹口。 */
    Optional<String> whyCannotFeed(CreateMachineCatalog.Work work, Level level, BlockState state, BlockPos at) {
        return whyCannotFeed(work, state, at,
                cell -> compat.depotItems(level, cell).isPresent(),
                cell -> compat.basinItems(level, cell).isPresent(),
                cell -> level.isLoaded(cell) && level.getBlockState(cell).isCollisionShapeFullBlock(level, cell),
                level::getBlockState);
    }

    /**
     * 纯函数判断现场摆法为什么接不了散料或台面投喂：区分"朝向或配套台位不对"与"机器本身不收料"，
     * 避免水平放着砍树的动力锯或底下漏放工作盆的搅拌器被误报成"不收这种物品"。
     */
    static Optional<String> whyCannotFeed(CreateMachineCatalog.Work work, BlockState state, BlockPos at,
            Predicate<BlockPos> depotAt, Predicate<BlockPos> basinAt, Predicate<BlockPos> fanBlocks,
            Function<BlockPos, BlockState> blockAt) {
        return switch (work) {
            case SAW -> {
                Optional<Direction> face = facing(state);
                if (face.isPresent() && face.get() != Direction.UP) {
                    Direction dir = face.get();
                    yield Optional.of(dir.getAxis().isHorizontal()
                            ? "锯齿当前朝 " + dir.getName() + "（只砍切正前方的树木与方块），要投喂散料加工需把锯齿朝上（facing=up）"
                            : "锯齿当前朝 down，固定放置时不接散料投喂，要投喂散料加工需把锯齿朝上（facing=up）");
                }
                yield Optional.empty();
            }
            case PRESS -> {
                BlockPos below = at.below(2);
                yield !depotAt.test(below) && !basinAt.test(below)
                        ? Optional.of("正下方第二格（" + below.toShortString() + "）既没有置物台也没有工作盆，没地方放料")
                        : Optional.empty();
            }
            case MIXER -> {
                BlockPos below = at.below(2);
                yield !basinAt.test(below)
                        ? Optional.of("正下方第二格（" + below.toShortString() + "）没有工作盆，没地方放料")
                        : Optional.empty();
            }
            case DEPLOYER -> ProcessingSpots.workCell(work, state, at).filter(depotAt).isEmpty()
                    ? Optional.of("朝向前方第二格没有置物台，没地方放要加工的料")
                    : Optional.empty();
            case SPOUT -> {
                BlockPos below = at.below(2);
                yield !depotAt.test(below)
                        ? Optional.of("正下方第二格（" + below.toShortString() + "）没有置物台，没地方放要注液的东西")
                        : Optional.empty();
            }
            case FAN -> ProcessingSpots.fanDepot(state, at, depotAt, fanBlocks).isEmpty()
                    ? Optional.of("风向六格内没有未被实心方块挡住的置物台，没地方稳住要加工的料")
                    : Optional.empty();
            case GRINDER -> grinderCannotFeed(idOf(state), state, at, blockAt);
            default -> Optional.empty();
        };
    }

    /** 扔料的落点：收料的那一格，东西落到离它底面多高就被接住。 */
    record TossSpot(BlockPos cell, double catchHeight) {
    }

    /** 工作盆盆沿的高度：掉落物碰到盆沿就算落进盆了。类别：游戏事实（BASIN_COLLISION_SHAPE）。 */
    static final double BASIN_RIM = 13 / 16.0;
    /** 分液池顶面的高度：落在上面的东西被收进去。类别：游戏事实（ItemDrainBlock 的 CASING_13PX）。 */
    static final double DRAIN_TOP = 13 / 16.0;
    /** 朝上的锯面高度。类别：游戏事实（CASING_12PX）。 */
    static final double SAW_TOP = 12 / 16.0;
    /** 石磨外圈台面的高度：落到中间磨盘顶上或外圈台面上都收。类别：游戏事实（MILLSTONE 外形）。 */
    static final double MILLSTONE_RIM = 6 / 16.0;
    /** 粉碎轮两只轮子中间那一格的方块。 */
    static final String CRUSHING_GAP = "create:crushing_wheel_controller";
    private static final String CRUSHING_WHEEL = "create:crushing_wheel";
    private static final String MILLSTONE = "create:millstone";

    // 这台机器的扔料落点；工作盆读不读得到、方块长什么样从现场问。
    private Optional<TossSpot> tossSpot(CreateMachineCatalog.Work work, Level level, BlockState state,
            BlockPos at) {
        return spotFor(work, state, at, cell -> compat.basinItems(level, cell).isPresent(), level::getBlockState);
    }

    /**
     * 扔料扔到哪：工作盆扔进自己；压机、搅拌器下方第二格是工作盆时扔进那个盆；锯朝上时扔到锯面上；
     * 石磨扔到顶上；粉碎轮扔进旁边那一格朝下送料的中间格，东西一落进格子就被卷进去。
     * 锯不朝上、粉碎轮旁边没有朝下送料的中间格时给不出。
     */
    static Optional<TossSpot> spotFor(CreateMachineCatalog.Work work, BlockState state, BlockPos at,
            Predicate<BlockPos> basinAt, Function<BlockPos, BlockState> blockAt) {
        return switch (work) {
            case BASIN -> basinAt.test(at) ? Optional.of(new TossSpot(at, BASIN_RIM)) : Optional.empty();
            case DRAIN -> Optional.of(new TossSpot(at, DRAIN_TOP));
            case PRESS, MIXER -> ProcessingSpots.workCell(work, state, at).filter(basinAt)
                    .map(cell -> new TossSpot(cell, BASIN_RIM));
            case SAW -> facing(state).filter(face -> face == Direction.UP).map(face -> new TossSpot(at, SAW_TOP));
            case GRINDER -> grinderSpotFor(idOf(state), state, at, blockAt);
            default -> Optional.empty();
        };
    }

    // 区分单只粉碎轮、粉碎轮夹口与普通石磨的不可投喂原因。
    static Optional<String> grinderCannotFeed(String id, BlockState state, BlockPos at,
            Function<BlockPos, BlockState> blockAt) {
        if (id.equals(CRUSHING_WHEEL) && crushingGap(at, blockAt).isEmpty()) {
            return Optional.of("旁边没有朝下送料的双轮夹口（需要两只粉碎轮隔一格相对往里转）");
        }
        if (id.equals(CRUSHING_GAP) && facing(state).filter(face -> face == Direction.DOWN).isEmpty()) {
            return Optional.of("粉碎轮夹口不是朝下送料的，不能从上方扔料进去");
        }
        return Optional.empty();
    }

    // 单只粉碎轮转交相邻且朝下送料的夹口；夹口本身只收朝下送料；石磨从顶面外圈台面进料。
    static Optional<TossSpot> grinderSpotFor(String id, BlockState state, BlockPos at,
            Function<BlockPos, BlockState> blockAt) {
        if (id.equals(CRUSHING_WHEEL)) return crushingGap(at, blockAt);
        if (id.equals(CRUSHING_GAP)) {
            return facing(state).filter(face -> face == Direction.DOWN).map(face -> new TossSpot(at, 1.0));
        }
        return Optional.of(new TossSpot(at, MILLSTONE_RIM));
    }

    // 粉碎轮：两只轮子隔一格摆，中间那一格朝下送料时从它顶上扔进去；朝别的方向送料的扔不进去。
    private static Optional<TossSpot> crushingGap(BlockPos wheel, Function<BlockPos, BlockState> blockAt) {
        for (Direction side : Direction.Plane.HORIZONTAL) {
            BlockPos gap = wheel.relative(side);
            BlockState there = blockAt.apply(gap);
            if (there != null && idOf(there).equals(CRUSHING_GAP)
                    && facing(there).filter(face -> face == Direction.DOWN).isPresent()) {
                return Optional.of(new TossSpot(gap, 1.0));
            }
        }
        return Optional.empty();
    }

    private static Optional<Direction> facing(BlockState state) {
        return state.hasProperty(BlockStateProperties.FACING)
                ? Optional.of(state.getValue(BlockStateProperties.FACING)) : Optional.empty();
    }

    private static String idOf(BlockState state) {
        return BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
    }

    /** 从出口取东西的动作：置物台空手右键顶面；工作盆（搅拌器下方那个也算）、石磨空手右键；别的给不出。 */
    Optional<Action> take(CreateMachineCatalog.Work work, Level level, BlockState state, BlockPos at,
            Permissions permissions) {
        Optional<BlockPos> depot = depotFor(work, level, state, at);
        if (depot.isPresent()) {
            return Optional.of(emptyHandTake(level, depot.get(), "从置物台取回东西",
                    () -> compat.depotItems(level, depot.get()).orElse(List.of()), permissions));
        }
        // 分液池：倒空的那一件留在上面，空手右键取回。
        if (work == CreateMachineCatalog.Work.DRAIN && compat.drainItems(level, at).isPresent()) {
            return Optional.of(emptyHandTake(level, at, "从分液池取回东西",
                    () -> compat.drainItems(level, at).orElse(List.of()), permissions));
        }
        // 石磨：产物格里有东西时空手右键把它们全拿出来；产物格空着时空手右键会把还没磨的原料退出来，所以出了东西才点。
        if (work == CreateMachineCatalog.Work.GRINDER && idOf(state).equals(MILLSTONE)
                && !compat.millstoneOutput(level, at).orElse(List.of()).isEmpty()) {
            return Optional.of(emptyHandTake(level, at, "从石磨里拿出磨好的东西",
                    () -> compat.millstoneOutput(level, at).orElse(List.of()), permissions));
        }
        Optional<BlockPos> basin = basinFor(work, state, at).filter(cell -> compat.basinItems(level, cell).isPresent());
        // 工作盆顶面中心是空腔、侧面上半截挂着配方产物过滤框：空手取物专门瞄准外壁下半截，既不落空也不被过滤框拦走。
        return basin.map(cell -> emptyHandTakeAt(cell, basinLowerWall(cell), "从工作盆取出东西",
                () -> compat.basinItems(level, cell).orElse(List.of()), permissions));
    }

    /** 库存请求器的状态：上次读到的现货摘要与多久以前读的；现货是放在网络里的东西，制作预览不算。 */
    MachineState stockState(Level level, BlockPos at) {
        Optional<CreateStations.StockSnapshot> snapshot = compat.stock(level, at);
        if (snapshot.isEmpty()) return MachineState.unknown("这一格读不到库存请求器");
        List<MachineState.Shown> shown = snapshot.get().entries().stream()
                .map(entry -> new MachineState.Shown(entry.itemId(), (int) Math.min(Integer.MAX_VALUE, entry.count())))
                .toList();
        String note = shown.isEmpty()
                ? "库存请求器还没读到现货：打开它的界面会向物流网络要一份"
                : "上次读到的现货，" + snapshot.get().ticksSinceUpdate() / 20 + " 秒前";
        return CreateReadings.still(shown, note);
    }

    /**
     * 改机械手一项设置的动作：手里拿什么是手持那样东西（或空着手）右键它前端那一截，模式是拿扳手右键前端那一截；
     * 前端以外点下去不是交换、扳手是转方向，所以只点前端。键不认、值不合给空；身上没有要给它的东西时按缺东西失败。
     */
    Optional<Action> changeDeployer(BlockState state, BlockPos at, String key, String value, Permissions permissions) {
        Optional<Direction> face = facing(state);
        if (face.isEmpty()) return Optional.empty();
        AABB front = DeployerSettings.front(at, face.get());
        if (key.equals(DeployerSettings.HELD)) {
            boolean empty = value.equals(DeployerSettings.EMPTY);
            return Optional.of(new HandThenClick(services, "把机械手手里换成 " + value, at, front, permissions,
                    () -> empty ? (mainhandEmpty() ? Optional.empty() : services.toMainhand().emptyMainhand())
                            : holding(value) ? Optional.empty()
                            : services.toMainhand().moveToMainhand(value).or(() -> Optional.of(needItem(value))),
                    () -> context -> compat.deployer(context.gameLevel(), at)
                            .filter(reading -> DeployerSettings.heldValue(reading.held()).equals(value)).isPresent()
                            ? InteractionConfirmation.Outcome.APPLIED : InteractionConfirmation.Outcome.PENDING));
        }
        if (key.equals(DeployerSettings.MODE) && (value.equals("use") || value.equals("punch"))) {
            return Optional.of(new HandThenClick(services, "用扳手把机械手换成 " + value, at, front, permissions,
                    () -> holding(DeployerSettings.WRENCH) ? Optional.empty()
                            : services.toMainhand().moveToMainhand(DeployerSettings.WRENCH)
                                    .or(() -> Optional.of(needItem(DeployerSettings.WRENCH))),
                    () -> context -> compat.deployer(context.gameLevel(), at)
                            .filter(reading -> reading.mode().equals(value)).isPresent()
                            ? InteractionConfirmation.Outcome.APPLIED : InteractionConfirmation.Outcome.PENDING));
        }
        return Optional.empty();
    }

    /**
     * 改机械合成器一项设置的动作：格里放什么是手持料（或空着手）右键正面，格里已有别的先空着手取出再放；
     * 箭头是拿扳手右键正面，一下转一格，读回与再转由 machine_configure 做。键不认给空。
     */
    Optional<Action> changeCrafter(Level level, BlockPos at, String key, String value, Permissions permissions) {
        Optional<CreateStations.CrafterReading> reading = compat.crafter(level, at);
        if (reading.isEmpty()) return Optional.empty();
        AABB front = CrafterSettings.front(at, reading.get().facing());
        if (key.equals(CrafterSettings.POINTING)) {
            return Optional.of(new HandThenClick(services, "用扳手转机械合成器的箭头", at, front, permissions,
                    () -> holding(DeployerSettings.WRENCH) ? Optional.empty()
                            : services.toMainhand().moveToMainhand(DeployerSettings.WRENCH)
                                    .or(() -> Optional.of(needItem(DeployerSettings.WRENCH))),
                    () -> {
                        String before = compat.crafter(level, at).map(CreateStations.CrafterReading::pointing).orElse("");
                        return context -> compat.crafter(context.gameLevel(), at)
                                .filter(now -> !now.pointing().equals(before)).isPresent()
                                ? InteractionConfirmation.Outcome.APPLIED : InteractionConfirmation.Outcome.PENDING;
                    }));
        }
        if (!key.equals(CrafterSettings.SLOT)) return Optional.empty();
        List<StepsInOrder.Step> steps = new ArrayList<>();
        // 格里已有东西（不论是不是要的）先空着手取出：手里拿着别的东西点下去 Create 不收也不换。
        if (!reading.get().slot().isEmpty()) {
            steps.add(new StepsInOrder.Step("空着手取出格里的东西", () -> new HandThenClick(services,
                    "从机械合成器取出东西", at, front, permissions,
                    () -> mainhandEmpty() ? Optional.empty() : services.toMainhand().emptyMainhand(),
                    () -> context -> compat.crafter(context.gameLevel(), at).filter(now -> now.slot().isEmpty()).isPresent()
                            ? InteractionConfirmation.Outcome.APPLIED : InteractionConfirmation.Outcome.PENDING)));
        }
        if (!value.equals(CrafterSettings.EMPTY)) {
            steps.add(new StepsInOrder.Step("手持 " + value + " 放进格里", () -> new HandThenClick(services,
                    "把 " + value + " 放进机械合成器", at, front, permissions,
                    () -> holding(value) ? Optional.empty()
                            : services.toMainhand().moveToMainhand(value).or(() -> Optional.of(needItem(value))),
                    () -> context -> compat.crafter(context.gameLevel(), at)
                            .filter(now -> CrafterSettings.slotValue(now.slot()).equals(value)).isPresent()
                            ? InteractionConfirmation.Outcome.APPLIED : InteractionConfirmation.Outcome.PENDING)));
        }
        return Optional.of(new StepsInOrder("把机械合成器格里换成 " + value, steps));
    }

    // 身上没有这样东西：换手这一步直接按缺东西失败，不拿着别的东西去点。
    private static Action needItem(String itemId) {
        return new Action() {
            @Override public ActionStatus tick(TickContext context) {
                return ActionStatus.failed(Problem.of(Problem.Kind.NEED_ITEM, "身上没有 " + itemId));
            }

            @Override public String describe() {
                return "身上没有 " + itemId;
            }
        };
    }

    // 加工处的那一格放着置物台时它就是投料口与出口；置物台自己就是自己。
    private Optional<BlockPos> depotFor(CreateMachineCatalog.Work work, Level level, BlockState state,
            BlockPos at) {
        Optional<BlockPos> cell = switch (work) {
            case DEPOT -> Optional.of(at);
            case PRESS, DEPLOYER, SPOUT -> ProcessingSpots.workCell(work, state, at);
            case FAN -> fanDepot(level, state, at);
            default -> Optional.empty();
        };
        return cell.filter(spot -> compat.depotItems(level, spot).isPresent());
    }

    // 鼓风机的置物台在风里：前方第一格多半放着水、岩浆或火，沿风向往前找第一台置物台，挡风的实心方块为止。
    private Optional<BlockPos> fanDepot(Level level, BlockState state, BlockPos at) {
        return ProcessingSpots.fanDepot(state, at, cell -> compat.depotItems(level, cell).isPresent(),
                cell -> level.isLoaded(cell) && level.getBlockState(cell).isCollisionShapeFullBlock(level, cell));
    }

    private static Optional<BlockPos> basinFor(CreateMachineCatalog.Work work, BlockState state, BlockPos at) {
        return switch (work) {
            case BASIN -> Optional.of(at);
            case MIXER, PRESS -> ProcessingSpots.workCell(work, state, at);
            default -> Optional.empty();
        };
    }

    // 一格里看得见的东西：置物台、工作盆、传送带按这个顺序认。
    private List<ItemStack> itemsAt(Level level, BlockPos cell) {
        return compat.depotItems(level, cell)
                .or(() -> compat.basinItems(level, cell))
                .or(() -> compat.beltItems(level, cell))
                .orElse(List.of());
    }

    // 放上置物台：先把这样东西换到主手、主手只留要投的件数（多放的会被压机、机械手一起加工掉），
    // 走到看得见顶面的地方，对准顶面右键；台上出现了这样东西、手上那叠不在了才算放上去
    // （原生会先把台上原有的收回背包，再放手上这一整叠）。做完按台上实际的件数记。
    private Action putOnDepot(Level level, BlockPos depot, String itemId, int count, Permissions permissions) {
        Action place = new HandThenClick(services, "把 " + itemId + " ×" + count + " 放上置物台", depot,
                topFace(level, depot), permissions,
                () -> Optional.of(new StepsInOrder("备好 " + count + " 件 " + itemId, List.of(
                        new StepsInOrder.Step("换到主手", () -> holding(itemId) ? null
                                : services.toMainhand().moveToMainhand(itemId).orElse(null)),
                        new StepsInOrder.Step("主手只留 " + count + " 件", () -> new SplitsToHand(count))))),
                () -> context -> {
                    boolean onDepot = compat.depotItems(context.gameLevel(), depot).orElse(List.of()).stream()
                            .anyMatch(stack -> idOf(stack).equals(itemId));
                    boolean leftHand = !idOf(context.player().getMainHandItem()).equals(itemId);
                    return onDepot && leftHand ? InteractionConfirmation.Outcome.APPLIED
                            : InteractionConfirmation.Outcome.PENDING;
                });
        return new DepotFeed(place, itemId, count, () -> compat.depotItems(level, depot).orElse(List.of()).stream()
                .filter(stack -> idOf(stack).equals(itemId)).mapToInt(ItemStack::getCount).sum());
    }

    /** 放上置物台的投料：放好后读台上这样东西有几件，按台上的件数记（置物台一次只放得下手上那一叠）。 */
    private static final class DepotFeed implements Action, FeedReport {

        private final Action place;
        private final String itemId;
        private final int asked;
        private final IntSupplier onDepot;
        private int delivered;

        DepotFeed(Action place, String itemId, int asked, IntSupplier onDepot) {
            this.place = place;
            this.itemId = itemId;
            this.asked = asked;
            this.onDepot = onDepot;
        }

        @Override public ActionStatus tick(TickContext context) {
            ActionStatus status = place.tick(context);
            if (status instanceof ActionStatus.Done) delivered = Math.min(asked, onDepot.getAsInt());
            return status;
        }

        @Override public int delivered() {
            return delivered;
        }

        @Override public List<String> notes() {
            return delivered < asked ? List.of("置物台上放了 " + delivered + " 件 " + itemId + "，要的是 " + asked
                    + " 件：一次只放得下手上那一叠") : List.of();
        }

        @Override public void pause() {
            place.pause();
        }

        @Override public void close() {
            place.close();
        }

        @Override public Interruptibility interruptibility() {
            return place.interruptibility();
        }

        @Override public String describe() {
            return place.describe();
        }
    }

    // 空手取：先腾空手（手里拿着东西右键就成了放），走过去对准顶面右键；那一格的东西少了才算取到。
    private Action emptyHandTake(Level level, BlockPos cell, String what,
            Supplier<List<ItemStack>> contents, Permissions permissions) {
        return emptyHandTakeAt(cell, topFace(level, cell), what, contents, permissions);
    }

    // 空手对准指定部件框右键取回物品：那一格同步过来的存货件数减少才算取成。
    private Action emptyHandTakeAt(BlockPos cell, AABB targetBox, String what,
            Supplier<List<ItemStack>> contents, Permissions permissions) {
        return new HandThenClick(services, what, cell, targetBox, permissions,
                () -> mainhandEmpty() ? Optional.empty() : services.toMainhand().emptyMainhand(),
                () -> {
                    int before = total(contents.get());
                    return context -> total(contents.get()) < before ? InteractionConfirmation.Outcome.APPLIED
                            : InteractionConfirmation.Outcome.PENDING;
                });
    }

    /**
     * 一格方块顶面的点击框（世界坐标）：贴着方块形状最高处，四边往里收一点。
     * 置物台、分液池都比一整格矮，点在整格顶上会打空。
     */
    static AABB topFace(Level level, BlockPos at) {
        VoxelShape shape = level.getBlockState(at).getShape(level, at);
        double top = shape.isEmpty() ? 1.0 : shape.max(Direction.Axis.Y);
        return new AABB(at.getX() + FACE_INSET, at.getY() + top - FACE_DEPTH, at.getZ() + FACE_INSET,
                at.getX() + 1 - FACE_INSET, at.getY() + top, at.getZ() + 1 - FACE_INSET);
    }

    /**
     * 工作盆空手取物的点击框（世界坐标）：取四壁下半截（Y 在 2/16 到 7/16 之间），
     * 避开顶面中心 12/16 宽的空洞和水平侧面上半截（Y 在 8/16 到 16/16）的配方产物过滤框，也不必按潜行。
     */
    static AABB basinLowerWall(BlockPos at) {
        return new AABB(at.getX(), at.getY() + BASIN_WALL_LOW, at.getZ(),
                at.getX() + 1.0, at.getY() + BASIN_WALL_HIGH, at.getZ() + 1.0);
    }

    private boolean holding(String itemId) {
        PlayerContext current = services.context().get();
        return current != null && current.player() != null
                && idOf(current.player().getMainHandItem()).equals(itemId);
    }

    private boolean mainhandEmpty() {
        PlayerContext current = services.context().get();
        return current != null && current.player() != null && current.player().getMainHandItem().isEmpty();
    }

    private static int total(List<ItemStack> stacks) {
        return stacks.stream().mapToInt(ItemStack::getCount).sum();
    }

    private static String idOf(ItemStack stack) {
        return stack.isEmpty() ? "" : BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }
}
