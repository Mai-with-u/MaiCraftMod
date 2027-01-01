// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.settle;

import net.minecraft.core.BlockPos;
import org.maiwithu.maicraft.behavior.travel.planning.TravelPlanner;
import org.maiwithu.maicraft.behavior.experience.RouteCost;
import org.maiwithu.maicraft.behavior.experience.ActionCosts;
import org.maiwithu.maicraft.behavior.acquire.mining.DigsStairsDown;
import org.maiwithu.maicraft.behavior.acquire.mining.DigsStairsUp;
import org.maiwithu.maicraft.behavior.lighting.TorchesAlongTheWay;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.WalkReport;
import org.maiwithu.maicraft.behavior.navigation.WalkRun;
import org.maiwithu.maicraft.behavior.navigation.WalkTo;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.behavior.navigation.calc.NavGoal;
import org.maiwithu.maicraft.behavior.permission.ReadsCreatureSituation;
import org.maiwithu.maicraft.behavior.travel.LeashCompanion;
import org.maiwithu.maicraft.behavior.travel.LeashCompanionPacing;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.progress.ProgressTracker;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.ResultDetails;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Next;
import org.maiwithu.maicraft.kernel.task.PhasedTask;
import org.maiwithu.maicraft.kernel.task.TickContext;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.maiwithu.maicraft.behavior.travel.planning.TravelWorldView;
import org.maiwithu.maicraft.behavior.travel.planning.StandableWidening;
import org.maiwithu.maicraft.behavior.travel.planning.SurfaceSegmentPlanner;
import org.maiwithu.maicraft.behavior.travel.planning.TravelDestination;

/**
 * 出行任务：去一个地方。解析目的地 → 交给走到逐刻推进 → 到达或停下时如实结算。
 *
 * <p>到达以走到运行的结论为准（站实落地才算到），出行不另写一套判断。
 * 进展以剩余距离为信号：离目的地更近了才算前进，在原地打转会按卡住收场，
 * 收场说明带上现场——停在哪、离目的地还差多少、许可能不能动土；目标高度够不着时写明高度。
 * 目的地高得一次规划算不收敛时（坑底直上台地这类长爬升），空转要收场前拆出一段爬升：
 * 交往上挖楼梯爬到中途落脚点，再从新落脚点接着算路，拆满还没到就带着已爬到的高度如实收场。
 * 目的地在脚下深处时，下掘靠一路挖天然方块推进：一段走路半途收场、只要这一段真的挖深了，
 * 就从挖到的地方重开一段走路接着算路接着挖；有一段没能更深，带着挖到哪、还差多深如实收场。
 * 深出一次走路接得住的范围、走路又迟迟起步不了时（崖边下探几十级，搜索给不出第一段），
 * 空转要收场前也拆出一段下掘：往下挖台阶到走路接得住的深度，再从那里重新算路。
 * 中途停下分两步：先向走到请求停，等落到安全边界（落地、走完正在跨的一步）才真停，
 * 停下后按取消结算，写明实测停在哪、离目的地还差多远；被生存需求打断时走到运行先把自己停稳，
 * 处理完从原地接着走。路上垫的临时方块逐格进结果，不自动收回；路上捡进背包与从背包用掉的
 * 东西按刻记进变化；泅渡如实记录。
 */
public final class TravelTask extends PhasedTask<TravelTask.Phase> implements TorchesAlongTheWay {

    /** 出行的阶段：在路上、一段爬升（挖楼梯往上爬到中途落脚点）或一段下掘（挖台阶往下挖到走路接得住的深度）。 */
    public enum Phase { WALK, CLIMB, DESCENT }

    /** 连续半分钟离目的地没有更近，就算在原地打转。 */
    private static final long STUCK_AFTER_TICKS = 20L * 30;
    /** 拴绳物品的 ID：手动解绳时解下的拴绳回到角色背包，靠背包多出它来分清解绳与断绳。F 游戏事实。 */
    private static final String LEAD_ITEM = "minecraft:lead";
    /** 剩余距离比上次记进展时至少近这么多（格）才记一次进展：水里来回横跳、干地上厘米级蹭动
     *  每次都能把最优剩余距离压低一丝丝，一丝丝也算进展就会一直重置空转计时，角色在原地拉锯几小时。 */
    private static final double PROGRESS_STEP_BLOCKS = 1.0;

    private final TravelDestination destination;
    private final TerrainPermit permit;
    private final WalkTo walks;
    private final ReadsPlacedBlocks placedBlocks;
    private final TravelProgressListener progressListener;
    /** 往上挖楼梯；连同许可一起给了，长爬升规划不收敛时才拆得出爬升段。没给为 null。 */
    private final DigsStairsUp stairsUp;
    /** 往下挖台阶；连同许可一起给了，长下掘起步没有进展时才拆得出下掘段。没给为 null。 */
    private final DigsStairsDown stairsDown;
    /** 拆下掘段时向往下挖台阶要来的那一段动作；进下掘阶段时开跑。 */
    private Action pendingDescentSegment;
    /** 这次任务的许可：爬升段上每一格动之前都过它。 */
    private final Permissions permissions;
    /** 已经拆出去的爬升段数。 */
    private int climbSegments;
    /** 这段爬升里离目的地最近的一次还差多少级：再近一级以上才算爬升里的进展。 */
    private int bestClimbRemaining = Integer.MAX_VALUE;
    /** 已经拆出去的下掘段数：一段走路半途收场后从原地重开的一段算一段。 */
    private int descentSegments;
    /** 这一段走路出发时的脚位：段末比它挖得更深，才允许再拆一段下掘。 */
    private BlockPos segmentStartFeet;
    /** 这一段下掘里离目的地最近的一次还差多少级：再近一级以上才算下掘里的进展。 */
    private int bestDescentRemaining = Integer.MAX_VALUE;

    /** 读地表高度与角色在哪：远程出行按地表一段一段走；没有为 null（只按目的地走一整段）。 */
    private final TravelWorldView world;
    /** 这一段走的是地表的一小段（不是目的地本身）。 */
    private boolean onSurfaceSegment;
    /** 地表小段接连走不通了几次；到上限就不再分段，按目的地直接走。 */
    private int surfaceSegmentFailures;

    private WalkRun walk;
    /** 换段重开走路时指定这一程的目标：拴绳绕行、倒退接上之后重开的那段用它；常规出发为 null。
     *  走到运行只在 startWalk 里创建：牵行途中要换一趟新的，把目标记在这里、经换阶段走回 startWalk，
     *  让新的走到同时成为任务当前动作——不这样做的话，字段里挂了新运行、基类还在逐刻推进旧运行，
     *  旧运行报的"做完"与新运行的"正在算路"拼在一起，会冒出"报了做完但没到达"的内部错误。 */
    private NavGoal restartSegmentGoal;
    private TravelSettlement settlement;
    private boolean stopRequested;
    private boolean crossedWater;
    private double bestRemaining = Double.MAX_VALUE;
    /** 离目的地没近时按路线站上、挖开、垫下新格也算进展；先往远处挖的正经路线不被当成原地打转。 */
    private final DetourProgress detour = new DetourProgress();
    /** 最近一刻身体所在的方块格：空转收尾与取消结算都从这里取现场。 */
    private BlockPos lastFeet;
    private final TravelBlockChanges blocks = new TravelBlockChanges();
    private final ActionCosts costs;
    private RouteCost route;
    private int activeTicks;
    /** 背包记账：逐刻比较份数、记下捡到与用掉，并给牵行分出手动解绳与断绳。 */
    private final TravelBagLedger bagLedger = new TravelBagLedger();

    /** 拴绳牵行现场：起步认随行实体、逐刻追拴绳连接、记每只的收场账；没接上为 null，这层不启用。 */
    private final LeashFollow leashFollow;
    /** 正在停步等随行实体：进等待时向走到请求停一次，恢复时把同一趟运行续上。 */
    private boolean leashWaiting;
    /** 随行实体没有可走路径，正沿走过的路倒退回去接它；恢复后按原地重算路线继续去目的地。 */
    private boolean leashBacktracking;
    /** 恢复后走的是绕行落脚点而不是目的地；走到落脚点就换回原目的地继续走。 */
    private boolean leashDetouring;
    /**
     * @param destination 已经解析好的目的地：能力做决定时用 {@link DestinationResolver} 解析，
     *                    说不清就向 LLM 提问、已经站在那里就直接结束，都不用开这个任务
     * @param maxSeconds  最多走多久（秒）；不超过 0 表示不设时限
     * @param permit      这次被允许动多少地形（能不能挖路垫路）
     */
    public TravelTask(TravelDestination destination, int maxSeconds, TerrainPermit permit,
            WalkTo walks, ReadsPlacedBlocks placedBlocks, TravelProgressListener progressListener) {
        this(destination, maxSeconds, permit, walks, placedBlocks, progressListener, null);
    }

    /** @param world 读地表高度与角色位置：给了就把远程出行分成地表上的一小段一小段 */
    public TravelTask(TravelDestination destination, int maxSeconds, TerrainPermit permit,
            WalkTo walks, ReadsPlacedBlocks placedBlocks, TravelProgressListener progressListener,
            TravelWorldView world) {
        this(destination, maxSeconds, permit, walks, placedBlocks, progressListener, world, null, null, null);
    }

    /**
     * @param world       读地表高度与角色位置；给了就把远程出行分成地表上的一小段一小段
     * @param stairsUp    往上挖楼梯；连同下面的许可一起给了，长爬升规划不收敛时才拆得出爬升段
     * @param stairsDown  往下挖台阶；连同下面的许可一起给了，长下掘起步没有进展时才拆得出下掘段
     * @param permissions 这次任务的许可：爬升段与下掘段上每一格动之前都过它
     */
    public TravelTask(TravelDestination destination, int maxSeconds, TerrainPermit permit,
            WalkTo walks, ReadsPlacedBlocks placedBlocks, TravelProgressListener progressListener,
            TravelWorldView world, DigsStairsUp stairsUp, DigsStairsDown stairsDown, Permissions permissions) {
        this(destination, maxSeconds, permit, walks, placedBlocks, progressListener, world, stairsUp, stairsDown,
                permissions, null);
    }

    /**
     * @param leashFacts 生物处境读取：出发前扫"我牵着谁"，之后逐刻追拴绳连接；为 null 时不认随行实体
     */
    public TravelTask(TravelDestination destination, int maxSeconds, TerrainPermit permit,
            WalkTo walks, ReadsPlacedBlocks placedBlocks, TravelProgressListener progressListener,
            TravelWorldView world, DigsStairsUp stairsUp, DigsStairsDown stairsDown, Permissions permissions,
            ReadsCreatureSituation leashFacts) {
        this(destination, maxSeconds, permit, walks, placedBlocks, progressListener, world, stairsUp, stairsDown,
                permissions, leashFacts, null);
    }

    /** 单独步行时自己计时。作为换交通行程的一段时，由这趟行程统一核实成败。 */
    public TravelTask(TravelDestination destination, int maxSeconds, TerrainPermit permit,
            WalkTo walks, ReadsPlacedBlocks placedBlocks, TravelProgressListener progressListener,
            TravelWorldView world, DigsStairsUp stairsUp, DigsStairsDown stairsDown, Permissions permissions,
            ReadsCreatureSituation leashFacts, ActionCosts costs) {
        super("出行", Phase.WALK, new ProgressTracker(STUCK_AFTER_TICKS,
                maxSeconds > 0 ? maxSeconds * 20L : Long.MAX_VALUE));
        this.costs = costs;
        this.world = world;
        this.destination = destination;
        this.permit = permit;
        this.walks = walks;
        this.placedBlocks = placedBlocks;
        this.progressListener = progressListener;
        this.stairsUp = stairsUp;
        this.stairsDown = stairsDown;
        this.permissions = permissions;
        this.leashFollow = leashFacts == null ? null : new LeashFollow(leashFacts);
    }

    /** 请求中途停下：先向走到请求，落到安全边界才真停，随后按取消结算。 */
    public void requestStop() {
        stopRequested = true;
    }

    @Override
    protected Action enter(Phase phase) {
        // 爬升段交往上挖楼梯：爬到离目的地近到一次规划接得住就停，剩下的交回走路重新算。
        if (phase == Phase.CLIMB) {
            return stairsUp.digUp(ClimbSegments.stopWhenClose(destination), permissions, records());
        }
        // 下掘段交往下挖台阶：挖到离目的地近到走路接得住就停，一格没挖也要不到了就按拆段如实收场。
        if (phase == Phase.DESCENT) {
            return pendingDescentSegment;
        }
        return startWalk();
    }

    /** 把目的地编译成导航目标交给走到；出行不碰寻路内部。 */
    private WalkRun startWalk() {
        // 出发前认一次"我牵着谁"：判据是拴绳连接（拴绳者是本人），不看主手物品是不是拴绳。
        if (leashFollow != null) {
            leashFollow.begin();
            if (leashFollow.active()) {
                recordProgress("牵着 " + leashFollow.describeCompanions() + " 赶路，照着它的脚步走");
            }
        }
        // 每一段走路从当前站的地方起算：段末有没有比段首挖得更深，是下掘分段要不要再拆的依据。
        segmentStartFeet = lastFeet;
        // 出行没有途中要保护的方块：目的地是去站的地方，不是要去动的东西。
        NavGoal segment;
        if (restartSegmentGoal != null) {
            // 换段重开（牵行绕行、倒退接上之后）：目标由换段处指定，onSurfaceSegment 也是它维护好的，这里只管用。
            segment = restartSegmentGoal;
            restartSegmentGoal = null;
        } else {
            segment = surfaceSegment();
            onSurfaceSegment = segment != null;
        }
        walk = walks.start(GoalCompiler.of(segment != null ? segment : destination.navGoal()),
                permit);
        return walk;
    }

    // 远程出行一段一段沿地表走：分段的目标与落点由地表分段判断给出，这里只管接上与计数。
    private NavGoal surfaceSegment() {
        WorldPosition here = world == null ? null : world.currentSpot();
        return SurfaceSegmentPlanner.nextSegment(world, destination, here, surfaceSegmentFailures);
    }

    @Override
    protected Next<Phase> tick(Phase phase, TickContext context) {
        if (costs != null && activeTicks++ == 0 && world != null) {
            route = TravelPlanner.walk(world.currentSpot(), destination);
        }
        Next<Phase> next = switch (phase) {
            case CLIMB -> tickClimb(context);
            case DESCENT -> tickDescent(context);
            default -> tickWalk(context);
        };
        if (next instanceof Next.Fail<Phase>) learned(false);
        if (next instanceof Next.Done<Phase> done && done.result().status() == TaskResult.Status.DONE) learned(true);
        return next;
    }

    private void learned(boolean arrived) {
        if (route != null && !stopRequested && !stopping()) route.finish(costs, activeTicks, !arrived);
    }

    private Next<Phase> tickWalk(TickContext context) {
        if (stopRequested) {
            return tickStopping(context);
        }
        ActionStatus status = runAction(context);
        WalkReport report = walk.report();
        observe(context, report);
        // 手里牵着随行实体时先问同行判断：控速、停步等待、提前收场都照它的结论动手。
        Next<Phase> paced = paceCompanions(context);
        if (paced != null) return paced;
        // 停稳了看停下原因：自己叫的停（收尾、取消）落地停稳了站着等外层结算；
        // 被暂停、被让路的停让同一趟运行从原地接着走，不收掉重开一趟丢掉垫块与障碍记忆。
        if (report.state() == WalkReport.State.STOPPED) {
            if (report.stopCause() == WalkReport.StopCause.REQUESTED) return Next.stay();
            // 地表小段被停下过：按现在站的地方重新截一段落点，带着新目标接着走，不朝身后的旧落点往回走；
            // 截不出（那一列没加载、或已经离得近了）就按目的地直接走，与分段走不通时的改法一致。
            if (onSurfaceSegment) {
                NavGoal refreshed = surfaceSegment();
                walk.resumeWith(GoalCompiler.of(
                        refreshed != null ? refreshed : destination.navGoal()));
            } else {
                walk.resume();
            }
            recordProgress("从原地接着走");
            return Next.stay();
        }
        if (onSurfaceSegment && !(status instanceof ActionStatus.Running)) {
            // 地表的一小段走完了：接着从这里往目的地方向再定一段；这一段走不通就记一次，接连不行改成直接走。
            if (status instanceof ActionStatus.Failed failed) {
                surfaceSegmentFailures++;
                recordAttempt("沿地表走一段", failed.problem().message());
            } else {
                surfaceSegmentFailures = 0;
                recordProgress("沿地表走完一段");
            }
            return Next.go(Phase.WALK, "沿地表接着往目的地方向走");
        }
        return switch (status) {
            case ActionStatus.Running running -> Next.stay();
            case ActionStatus.Done done -> settleArrival(report);
            case ActionStatus.Failed failed -> afterWalkFailed(failed.problem());
        };
    }

    /** 这段走路失败了：目的地还高得远、许能动土就先拆一段爬升再重新算路；
     *  目的地在脚下深处、这一段真的往下挖深了，就从挖到的地方重开一段走路接着去；
     *  身体已经站在目的地附近能站的一圈里，就按放宽的容差结算到达；不然如实失败。 */
    private Next<Phase> afterWalkFailed(Problem problem) {
        if (maySplitSegment()) {
            return Next.go(Phase.CLIMB, "一次算不出整条路，先挖楼梯爬一段");
        }
        if (mayRetryDescentSegment()) {
            descentSegments++;
            return Next.go(Phase.WALK, "这一段没走完，从挖到的地方重新算路接着去");
        }
        Next<Phase> arrivedNearby = settleOnWidenedTolerance();
        if (arrivedNearby != null) return arrivedNearby;
        return failWithJourney(problem);
    }

    /** 要不要再拆一段下掘：许能动土、还没拆满、目的地确实还在脚下，而且这一段比出发时挖得更深。 */
    private boolean mayRetryDescentSegment() {
        return mayDig() && descentSegments < ClimbSegments.MAX_SEGMENTS
                && segmentStartFeet != null && lastFeet != null
                && DescentSegments.needsSegment(destination, lastFeet)
                && DescentSegments.segmentDugDeeper(segmentStartFeet, lastFeet);
    }

    /** 推进一段爬升：挖楼梯逐刻往上走，爬到哪、离目的地还差几级如实记账；爬完或爬不动都交回走路重新算路。 */
    private Next<Phase> tickClimb(TickContext context) {
        if (stopRequested) {
            // 中途叫停：先交回走路，下一步的停下流程照旧走走到那套，不在崖壁的楼梯上另写一套停下。
            return Next.go(Phase.WALK, "叫停了，先回到走路再停");
        }
        ActionStatus status = runAction(context);
        noteClimbSpot();
        if (status instanceof ActionStatus.Running) return Next.stay();
        climbSegments++;
        if (status instanceof ActionStatus.Failed failed) {
            // 楼梯挖不下去（挨着液体、头顶压着会掉的方块、几个方向都不行）：记下经过，从现在站的地方接着走路。
            recordAttempt("挖楼梯爬一段", failed.problem().message());
        } else {
            recordProgress("爬升段爬到 " + TravelProgress.spot(lastFeet));
        }
        return Next.go(Phase.WALK, "从爬升落脚点重新算路");
    }

    /** 爬升这一刻的现场：人爬到哪了；离目的地再近一级以上才算进展，空转计时据此刷新。 */
    private void noteClimbSpot() {
        if (world == null) return;
        WorldPosition spot = world.currentSpot();
        if (spot == null) return;
        BlockPos feet = new BlockPos(spot.x(), spot.y(), spot.z());
        lastFeet = feet;
        int left = ClimbSegments.remaining(destination, feet);
        if (bestClimbRemaining - left >= 1) {
            bestClimbRemaining = left;
            recordProgress("爬升段：离目的地还高 " + left + " 级");
        }
        progressListener.onTravelProgress(new TravelProgress("挖楼梯爬升", feet, RemainingDistance.from(destination, lastFeet), crossedWater));
    }

    /** 要不要拆一段爬升：接得上挖楼梯、许能动土、还没拆满、目的地确实还高出一次规划盖得住的范围。 */
    private boolean maySplitSegment() {
        return stairsUp != null && mayDig() && climbSegments < ClimbSegments.MAX_SEGMENTS
                && lastFeet != null && ClimbSegments.needsSegment(destination, lastFeet);
    }

    /** 推进一段下掘：挖台阶逐刻往下走，挖到哪、离目的地还差几级如实记账；挖完或挖不动都交回走路重新算路。 */
    private Next<Phase> tickDescent(TickContext context) {
        if (stopRequested) {
            // 中途叫停：先交回走路，下一步的停下流程照旧走走到那套，不在楼梯井里另写一套停下。
            return Next.go(Phase.WALK, "叫停了，先回到走路再停");
        }
        ActionStatus status = runAction(context);
        noteDescentSpot();
        if (status instanceof ActionStatus.Running) return Next.stay();
        descentSegments++;
        if (status instanceof ActionStatus.Failed failed) {
            // 台阶挖不下去（挨着液体、几个方向都不行、脚下垫不了）：记下经过，从现在站的地方接着走路。
            recordAttempt("挖台阶下掘一段", failed.problem().message());
        } else {
            recordProgress("下掘段挖到 " + TravelProgress.spot(lastFeet));
        }
        return Next.go(Phase.WALK, "从下掘落脚点重新算路");
    }

    /** 下掘这一刻的现场：人挖到哪了；离目的地再近一级以上才算进展，空转计时据此刷新。 */
    private void noteDescentSpot() {
        if (world == null) return;
        WorldPosition spot = world.currentSpot();
        if (spot == null) return;
        BlockPos feet = new BlockPos(spot.x(), spot.y(), spot.z());
        lastFeet = feet;
        int left = DescentSegments.remaining(destination, feet);
        if (bestDescentRemaining - left >= 1) {
            bestDescentRemaining = left;
            recordProgress("下掘段：离目的地还深 " + left + " 格");
        }
        progressListener.onTravelProgress(new TravelProgress("挖台阶下掘", feet, RemainingDistance.from(destination, lastFeet), crossedWater));
    }

    /** 要不要空转收场前拆一段下掘：接得上往下挖台阶、许能动土、还没拆满、目的地深出一次走路接得住的范围。 */
    private boolean mayBootDescentSegment() {
        return stairsDown != null && mayDig() && descentSegments < ClimbSegments.MAX_SEGMENTS
                && lastFeet != null && DescentSegments.needsBootSegment(destination, lastFeet);
    }

    /** 挖楼梯要能挖天然方块：只许垫临时方块（temporary）不算。 */
    private boolean mayDig() {
        return permissions != null && (permissions.changeBlocks() == Permissions.BlockChanges.NATURAL
                || permissions.changeBlocks() == Permissions.BlockChanges.ANY);
    }

    /** 中途停下：先请求停，继续逐刻推进走到让它落到安全边界，停稳后按取消结算。 */
    private Next<Phase> tickStopping(TickContext context) {
        boolean settled = walk.stop();
        ActionStatus status = runAction(context);
        WalkReport report = walk.report();
        observe(context, report);
        // 走不动了也算停下了：取消结算如实交代停在哪，不把停不下来说成失败。
        if (settled || report.state() == WalkReport.State.STOPPED
                || status instanceof ActionStatus.Failed) {
            buildSettlement(lastFeet, false, RemainingDistance.from(destination, lastFeet));
            return Next.done(TaskResult.cancelled("出行：中途停下，停在 " + TravelProgress.spot(lastFeet)
                    + "，离目的地还" + (settlement.remaining() == null ? "远近未知" : "剩 " + settlement.remaining().describe())));
        }
        return Next.stay();
    }


    /** 手里牵着随行实体时的每刻同行判断与动手：改走疾跑通道、按下一步预测收步或接着走；
     *  收步与恢复都留在同一趟出行里，不按固定时间结束、不把等待交回模型。不牵行时返回 null，照普通出行走。 */
    private Next<Phase> paceCompanions(TickContext context) {
        if (leashFollow == null) return null;
        if (!leashFollow.active()) {
            if (leashBacktracking) {
                Next<Phase> restored = restoreForwardGoal();
                if (restored != null) return restored;
                if (walk.report().state() == WalkReport.State.FAILED) leashWaiting = false;
            }
            if (leashWaiting) {
                // 随行实体刚全没了，但上几刻为等它请求过停步：走到停稳后把同一趟运行续上，不把它留在半路。
                if (stillStoppingForLeash()) return Next.stay();
            }
            return null;
        }
        double[] next = LeashGuide.nextHolderSpot(world, context.player(), lastFeet, destination.center());
        LeashFollow.Step step = leashFollow.pace(
                bagLedger.leadGained(context.player(), LEAD_ITEM), next[0], next[1], next[2]);
        step.notes().forEach(this::recordProgress);
        if (!step.active()) {
            // 随行实体一个不剩（都解了绳或没了）：回到普通 travel，不再控速，同段行程接着走。
            if (leashBacktracking) {
                Next<Phase> restored = restoreForwardGoal();
                if (restored != null) return restored;
                if (walk.report().state() == WalkReport.State.FAILED) leashWaiting = false;
            }
            if (leashWaiting && stillStoppingForLeash()) return Next.stay();
            return null;
        }
        LeashCompanionPacing.Conclusion conclusion = step.conclusion();
        WalkReport report = walk.report();
        if (leashDetouring && report.state() == WalkReport.State.ARRIVED) {
            leashDetouring = false;
            // 绕行落脚点走到了：经换阶段重开一段走路去原目的地，让新的走到同时成为任务当前动作。
            restartSegmentGoal = forwardSegment();
            return Next.go(Phase.WALK, "绕行落脚点走到了，接着去目的地");
        }
        boolean arrived = report.state() == WalkReport.State.ARRIVED && !leashBacktracking;
        if (conclusion.move() == LeashCompanionPacing.Move.WAIT) {
            return holdForLeash(context, conclusion, report, arrived);
        }
        if (leashBacktracking && report.state() == WalkReport.State.FAILED) return failLeashUnreachable();
        if (arrived && !conclusion.gathered()) {
            // 人已经到目的地，但随行实体还没收拢到恢复线以内：先站着等它，不把没到身边的写成"跟随到达"。
            recordProgress("走到目的地了，等随行实体收拢到身边");
            LeashGuide.faceFarthest(context.player(), leashFollow.tracked());
            return Next.stay();
        }
        // 接着走：从停步恢复时同一趟运行续上，同一段行程不清零重算；疾跑开关照结论放开或收起。
        if (leashBacktracking) {
            Next<Phase> restored = restoreForwardGoal();
            if (restored != null) return restored;
            report = walk.report();
        }
        leashWaiting = false;
        if (report.state() == WalkReport.State.STOPPED && report.stopCause() == WalkReport.StopCause.REQUESTED) {
            walk.resume();
        }
        walk.allowSprint(conclusion.sprint());
        return null;
    }

    /** 收步等随行实体：预测不通过时停下；被挡住就退回去接它，接到仍无路可走时按走不下去收场。 */
    private Next<Phase> holdForLeash(TickContext context, LeashCompanionPacing.Conclusion conclusion,
            WalkReport report, boolean arrived) {
        if (!arrived) {
            if (leashBacktracking) {
                if (report.state() == WalkReport.State.FAILED
                        || report.state() == WalkReport.State.ARRIVED
                                && !LeashGuide.waitingOnWaterOrPanic(leashFollow.tracked())) {
                    return failLeashUnreachable();
                }
            } else if (!leashWaiting) {
                leashWaiting = true;
                walk.stop();
            } else if (conclusion.retreat() && report.state() == WalkReport.State.STOPPED
                    && report.stopCause() == WalkReport.StopCause.REQUESTED) {
                startBacktrack();
            } else if (report.state() == WalkReport.State.FAILED) {
                leashWaiting = false;
                return null;
            }
        } else if (conclusion.retreat() && !LeashGuide.waitingOnWaterOrPanic(leashFollow.tracked())) return null;
        // 等待也算出行正在推进，不让通用卡住计时把这段等待判成原地打转。
        recordProgress(arrived ? "走到目的地了，等随行实体收拢到身边"
                : leashBacktracking ? "倒退回去接随行实体" : "停步等随行实体跟上");
        if (!leashBacktracking || report.state() == WalkReport.State.ARRIVED) {
            LeashGuide.faceFarthest(context.player(), leashFollow.tracked());
        }
        return Next.stay();
    }

    /** 停步等待结束后把同一趟走到续上；还在停步收尾时返回真，先不让普通流程插手。 */
    private boolean stillStoppingForLeash() {
        WalkReport stopped = walk.report();
        if (stopped.state() != WalkReport.State.STOPPED) return true;
        if (stopped.stopCause() == WalkReport.StopCause.REQUESTED) {
            if (walk.resume()) leashWaiting = false;
        } else {
            leashWaiting = false;
        }
        return false;
    }

    /** 随行实体没有可走路径时倒退到它身边：同一趟走到换目标重算，路线按已有许可清障/垫路。 */
    private boolean startBacktrack() {
        LeashCompanion far = LeashCompanion.farthest(leashFollow.tracked()).orElse(null);
        if (far == null) return false;
        if (!walk.retarget(GoalCompiler.of(LeashGuide.retreatGoal(far))) || !walk.resume()) return false;
        leashBacktracking = true;
        recordProgress("随行实体没有可走的路，沿安全路退回去接它");
        return true;
    }

    /** 恢复后从当前站的位置重新算路去原目的地；走到倒退目标已经报到达时经换阶段另开一段，仍算同一趟出行。
     *  返回要交给任务走向的那一步；接不上（沿用手里这趟继续牵行判断）返回 null。 */
    private Next<Phase> restoreForwardGoal() {
        leashBacktracking = false;
        NavGoal segment = forwardSegment();
        NavGoal detour = lastFeet == null || !leashFollow.active() ? null
                : LeashGuide.detourGoal(world, lastFeet, destination.aimFrom(lastFeet), leashFollow);
        leashDetouring = detour != null;
        if (detour != null) {
            segment = detour;
            recordProgress("换成随行实体能走的路绕一下");
        }
        WalkReport current = walk.report();
        leashWaiting = false;
        if (walk.retarget(GoalCompiler.of(segment))) {
            if (current.state() == WalkReport.State.STOPPED
                    && current.stopCause() == WalkReport.StopCause.REQUESTED) {
                walk.resume();
            }
            recordProgress("随行实体能跟上了，重新算路接着去目的地");
            return null;
        }
        if (current.state() == WalkReport.State.ARRIVED) {
            // 倒退目标已经走到、这趟运行已是终态接不上换目标：把目标记下来经换阶段重开一段走路，
            // 让新的走到同时成为任务当前动作；不走阶段的话，字段换了新运行而基类还在逐刻推进旧的终态运行，
            // 旧运行报的"做完"会跟新运行的"正在算路"拼在一起，冒出"报了做完但没到达"的内部错误。
            restartSegmentGoal = segment;
            recordProgress("随行实体能跟上了，重新算路接着去目的地");
            return Next.go(Phase.WALK, "随行实体能跟上了，重新算路接着去目的地");
        }
        return null;
    }

    /** 原目的地这一程的导航目标：远路仍沿地表分段，否则直接去目的地。 */
    private NavGoal forwardSegment() {
        NavGoal segment = onSurfaceSegment ? surfaceSegment() : null;
        if (segment != null) return segment;
        onSurfaceSegment = false;
        return destination.navGoal();
    }

    /** 走不下去的终态：退回去接它仍无路可走，按没走到收场并逐只写清随行实体最后在哪。 */
    private Next<Phase> failLeashUnreachable() {
        leashBacktracking = false;
        leashWaiting = false;
        buildSettlement(lastFeet, false, RemainingDistance.from(destination, lastFeet), LeashCompanion.Ending.LEFT_BEHIND);
        return Next.fail(LeashGuide.unreachableProblem(lastFeet, leashFollow.tracked()));
    }

    private Next<Phase> settleArrival(WalkReport report) {
        if (report.state() != WalkReport.State.ARRIVED || report.feet() == null) {
            // 走到报了做完但身体没到位：到达以走到运行的结论为准，结论不对就不能冒充到达。
            // 正常推进到不了这里（动作状态与走到情况同源）；真出现时带上停在哪，按没走到如实收场。
            return failWithJourney(Problem.of(Problem.Kind.INTERNAL_ERROR,
                    "走到报了做完，但到达情况不是到达：" + report.state()
                            + (lastFeet == null ? "" : "，停在 " + TravelProgress.spot(lastFeet))));
        }
        buildSettlement(lastFeet, true, null);
        String water = crossedWater ? "，途中泅渡过水" : "";
        // 到达与牵行分开：角色站进容差是到达，随行实体跟没跟上在结果细节里逐只写，不合并成一句成功。
        String knot = leashFollow == null || leashFollow.knotNote() == null ? "" : "；" + leashFollow.knotNote();
        // 目的地不是玩家指的那一格（开阔水挪到了岸格）时，结果写明落到了哪、偏了几格，不冒充站在了原目标上。
        String detour = destination.arrivalNote();
        if (detour != null) {
            return Next.done(TaskResult.done("出行：" + detour + water + knot));
        }
        // 措辞跟着实测差值走：进了判断阈值才说"走到了目的地"，停在容差圈里差得更多就写明差几格。
        return Next.done(TaskResult.done("出行：" + destination.arrivalPhrase(lastFeet)
                + "，实测位置 " + TravelProgress.spot(lastFeet) + water + knot));
    }

    private Next<Phase> failWithJourney(Problem problem) {
        buildSettlement(lastFeet, false, RemainingDistance.from(destination, lastFeet));
        // 拆过下掘段的收场带挖到哪、还差多深；只拆过爬升段的由空转收尾那边带，不在这里重复包一层。
        Problem judged = descentSegments > 0 && lastFeet != null
                ? DescentSegments.stillShort(destination, lastFeet, descentSegments, problem)
                : problem;
        return Next.fail(DestinationHazards.withHazards(judged, destination.center(), destination.heightConfirmed(), world));
    }

    /** 空转满时限的收尾：换成本领域的现场说明，只给不出更好解释时沿用进度跟踪的通用说法；
     *  拆过爬升段还是到不了时，说明带上拆了几段、爬到多高。 */
    @Override
    protected Problem noProgressProblem(ProgressTracker.Status status) {
        Problem generic = super.noProgressProblem(status);
        String lastProgress = status instanceof ProgressTracker.Status.Stuck stuck
                ? stuck.lastProgress() : "开始";
        long idleTicks = switch (status) {
            case ProgressTracker.Status.Stuck stuck -> stuck.idleTicks();
            case ProgressTracker.Status.TimedOut timedOut -> timedOut.activeTicks();
            default -> 0;
        };
        Problem judged = TravelStuckCheck.judge(destination, permit, lastFeet, lastProgress, idleTicks);
        Problem underlying = judged == null ? generic : judged;
        // 拆段的包装只转述下一层的结论句，危险格要在包完之后接在最外层，不然被截掉。
        Problem wrapped;
        if (climbSegments > 0 && lastFeet != null) {
            wrapped = ClimbSegments.stillShort(destination, lastFeet, climbSegments, underlying);
        } else if (descentSegments > 0 && lastFeet != null) {
            wrapped = DescentSegments.stillShort(destination, lastFeet, descentSegments, underlying);
        } else {
            wrapped = underlying;
        }
        return DestinationHazards.withHazards(withDetourSpent(wrapped), destination.center(), destination.heightConfirmed(), world);
    }

    // 绕路额度用完才收的场：说清离上次变近多久、这期间挖开几格、站上几个新格，不让人以为一直站着没动。
    private Problem withDetourSpent(Problem problem) {
        return detour.summary()
                .map(line -> Problem.of(problem.kind(), problem.message() + "；" + line, problem.suggestion()))
                .orElse(problem);
    }

    /** 空转要收场前问一次：目的地还高得远、许能动土就先爬一段再接着走；深得走路起步不了、许能动土
     *  就先挖台阶往下走一段；身体已经站在目的地附近能站的一圈里就按放宽的容差结算到达；都不接得上才判死。 */
    @Override
    protected Next<Phase> beforeGivingUp(Problem problem) {
        if (stopRequested) return null;
        if (maySplitSegment()) return Next.go(Phase.CLIMB, "长时间没有走近，先挖楼梯爬一段");
        if (mayBootDescentSegment()) {
            Optional<Action> segment = stairsDown.digDown(DescentSegments.stopWhenClose(destination),
                    DescentSegments.remaining(destination, lastFeet) * 3, permissions, records());
            // 往下挖台阶没接上就照旧收场，不把"没有这一段"当成已经挖过了。
            if (segment.isEmpty()) {
                learned(false);
                return null;
            }
            pendingDescentSegment = segment.get();
            return Next.go(Phase.DESCENT, "长时间没有走近，先挖台阶往下走一段");
        }
        Next<Phase> arrivedNearby = settleOnWidenedTolerance();
        learned(arrivedNearby instanceof Next.Done<Phase>);
        return arrivedNearby;
    }

    /** 身体已经站在目的地附近能站的一圈里：把容差放宽到那一圈按到达结算，与此刻重新下达同一位置
     *  会得出的结论一致——能站的格子常是一路挖开造出来的，下达那一刻判不了，收场时重看现场才不出现
     *  同一位置先判走不到、重发一次又判到了的口径不一致。放宽盖不住脚下（还在够不着的深度）时不结算，
     *  照原来的路走：要么接着挖，要么如实收场带差多远。 */
    private Next<Phase> settleOnWidenedTolerance() {
        if (world == null || !destination.heightConfirmed() || lastFeet == null) return null;
        TravelDestination widened = StandableWidening.widen(destination, (x, y, z) -> world.standable(x, y, z));
        if (widened.radius() <= destination.radius()) return null;
        if (!world.standable(lastFeet.getX(), lastFeet.getY(), lastFeet.getZ()) || world.inWater()) return null;
        if (!widened.navGoal().isAt(lastFeet)) return null;
        buildSettlement(lastFeet, true, null);
        String water = crossedWater ? "，途中泅渡过水" : "";
        String detour = destination.arrivalNote();
        return Next.done(TaskResult.done("出行：" + (detour != null ? detour + "；" : "")
                + "目的地那一格站不上，按放宽的容差停在目标附近 " + destination.measuredBlocksOff(lastFeet)
                + " 格：实测位置 " + TravelProgress.spot(lastFeet) + water));
    }

    /** 记录这一刻的行程观察：泅渡、剩余距离、逐刻进展，垫块与背包的变化逐刻记账。 */
    private void observe(TickContext context, WalkReport report) {
        crossedWater = crossedWater || report.crossedWater();
        if (report.feet() != null) {
            lastFeet = report.feet();
            // 头一段还没报过位置就先动了身：这一段的深浅从第一次报到的脚位起算。
            if (segmentStartFeet == null) {
                segmentStartFeet = report.feet();
            }
        }
        blocks.observe(walk, placedBlocks, detour, this::recordChange);
        bagLedger.observe(context.player(), LEAD_ITEM, this::recordChange);
        RemainingDistance remaining = RemainingDistance.from(destination, lastFeet);
        if (remaining != null && progressGap(remaining) < bestRemaining - PROGRESS_STEP_BLOCKS) {
            // 剩余距离是进展信号：比上次记进展时真近了一格以上才算前进，原地蹭动攒不出来的
            // 就不再刷新，站着不动或来回横跳早晚被判卡住。
            bestRemaining = progressGap(remaining);
            detour.closer(report.feet());
            recordProgress("离目的地还剩 " + remaining.describe());
        } else if (remaining != null) {
            // 离目的地没近，但按路线站上、挖开、垫下了这一趟没碰过的格：往下挖、在墙底下打洞的正经绕路也在往前走；
            // 离上次变近满 2 分钟就不再认，只看距离。
            detour.advanced(report.feet(), progressGap(remaining), bestRemaining).ifPresent(this::recordProgress);
        }
        progressListener.onTravelProgress(new TravelProgress(
                TravelProgress.stageOf(report, stopRequested, leashFollow != null && leashFollow.waiting()),
                report.feet(), remaining, crossedWater));
    }

    // 高度核实过的目的地，往上爬、往下挖也是在靠近：原先只量水平，下竖井挖了 15 格也被当成三十秒没进展判卡住。
    // 只给 x/z 的目的地高度是占位，仍只量水平。
    private double progressGap(RemainingDistance remaining) {
        return destination.heightConfirmed()
                ? remaining.horizontalBlocks() + Math.abs(remaining.verticalBlocks())
                : remaining.horizontalBlocks();
    }

    /** 结算行程：垫过的方块、落地救援与卡坑脱困的经过进细节；走到没走到分开写，不混在一起。 */
    private void buildSettlement(BlockPos feet, boolean arrived, RemainingDistance remaining) {
        buildSettlement(feet, arrived, remaining,
                arrived ? LeashCompanion.Ending.ARRIVED : LeashCompanion.Ending.STILL_TETHERED);
    }

    /** 结算行程，并指定还牵在手里的随行实体按哪种结束原因记（跟随到达、走不下去或行程停下时还在牵着）。 */
    private void buildSettlement(BlockPos feet, boolean arrived, RemainingDistance remaining,
            LeashCompanion.Ending trackedEnding) {
        List<String> placed = new ArrayList<>();
        for (BlockPos cell : placedBlocks.placedDuringCurrentWalk()) {
            placed.add(cell.toShortString());
        }
        WorldPosition arrivedAt = arrived && feet != null
                ? new WorldPosition(feet.getX(), feet.getY(), feet.getZ(), destination.position().dimension())
                : null;
        // 落地救援的经过原样带上：放了什么、收没收回、掉没掉血，LLM 据此决定要不要回去收拾。
        // 卡坑自动脱困的经过也带上：没等许可动了哪些地形，LLM 知道这次为什么多了垫块、少了土。
        // 随行实体逐只一行：到达时还在牵的按跟随到达写，别的原因停下的按各自现场写。
        settlement = new TravelSettlement(arrivedAt, arrived ? null : remaining, placed,
                placedBlocks.landingsDuringCurrentWalk(), placedBlocks.trapEscapesDuringCurrentWalk(), crossedWater,
                placedBlocks.othersBlocksBrokenDuringCurrentWalk(),
                leashFollow == null ? List.of()
                        : arrived ? leashFollow.arrivalReports() : leashFollow.reportsFor(trackedEnding));
    }

    /** 这次行程的结算；取消、空转这类没走到结算步的收场到这里按"停下、没到"补结一次，
     *  结果才带停在哪、差多远、垫了什么。还没迈出步子（没有身体位置）时无账可结。 */
    private TravelSettlement settlement() {
        if (settlement == null && lastFeet != null) {
            buildSettlement(lastFeet, false, RemainingDistance.from(destination, lastFeet));
        }
        return settlement;
    }

    @Override
    protected ResultDetails details() {
        return settlement() == null ? ResultDetails.NONE : settlement();
    }

    @Override
    protected List<String> remaining() {
        TravelSettlement done = settlement();
        if (done != null && done.remaining() != null) {
            return List.of("停在 " + TravelProgress.spot(lastFeet)
                    + "，还没走到目的地：差 " + done.remaining().describe());
        }
        return List.of();
    }

    @Override
    protected String describePhase(Phase value) {
        return TravelProgress.phaseOf(value, stopRequested,
                leashFollow != null && leashFollow.waiting(), destination.describe());
    }

    /** 本来就在挪地方：被临时任务带离原地后从新地点接着走。 */
    @Override
    public boolean resumesAnywhere() {
        return true;
    }
}
