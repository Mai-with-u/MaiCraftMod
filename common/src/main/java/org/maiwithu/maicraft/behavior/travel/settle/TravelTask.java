// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.settle;

import net.minecraft.core.BlockPos;
import org.maiwithu.maicraft.behavior.acquire.mining.DigsStairsDown;
import org.maiwithu.maicraft.behavior.acquire.mining.DigsStairsUp;
import org.maiwithu.maicraft.behavior.lighting.TorchesAlongTheWay;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.WalkReport;
import org.maiwithu.maicraft.behavior.navigation.WalkRun;
import org.maiwithu.maicraft.behavior.navigation.WalkTo;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.behavior.navigation.calc.NavGoal;
import org.maiwithu.maicraft.behavior.navigation.calc.StandingDry;
import org.maiwithu.maicraft.behavior.permission.ReadsCreatureSituation;
import org.maiwithu.maicraft.behavior.travel.LeashCompanion;
import org.maiwithu.maicraft.behavior.travel.LeashCompanionPacing;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.progress.ProgressTracker;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.ResultDetails;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Next;
import org.maiwithu.maicraft.kernel.task.PhasedTask;
import org.maiwithu.maicraft.kernel.task.TickContext;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import org.maiwithu.maicraft.behavior.travel.planning.TravelWorldView;
import org.maiwithu.maicraft.behavior.travel.planning.StandableWidening;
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
    private Action pendingDescentLeg;
    /** 这次任务的许可：爬升段上每一格动之前都过它。 */
    private final Permissions permissions;
    /** 已经拆出去的爬升段数。 */
    private int climbLegs;
    /** 这段爬升里离目的地最近的一次还差多少级：再近一级以上才算爬升里的进展。 */
    private int bestClimbRemaining = Integer.MAX_VALUE;
    /** 已经拆出去的下掘段数：一段走路半途收场后从原地重开的一段算一段。 */
    private int descentLegs;
    /** 这一段走路出发时的脚位：段末比它挖得更深，才允许再拆一段下掘。 */
    private BlockPos legStartFeet;
    /** 这一段下掘里离目的地最近的一次还差多少级：再近一级以上才算下掘里的进展。 */
    private int bestDescentRemaining = Integer.MAX_VALUE;

    /** 读地表高度与角色在哪：远程出行按地表一段一段走；没有为 null（只按目的地走一整段）。 */
    private final TravelWorldView world;
    /** 这一段走的是地表的一小段（不是目的地本身）。 */
    private boolean onSurfaceLeg;
    /** 地表小段接连走不通了几次；到上限就不再分段，按目的地直接走。 */
    private int surfaceLegFailures;

    private WalkRun walk;
    private TravelSettlement settlement;
    private boolean stopRequested;
    private boolean crossedWater;
    private double bestRemaining = Double.MAX_VALUE;
    /** 离目的地没近时按路线站上、挖开、垫下新格也算进展；先往远处挖的正经路线不被当成原地打转。 */
    private final DetourProgress detour = new DetourProgress();
    /** 最近一刻身体所在的方块格：空转收尾与取消结算都从这里取现场。 */
    private BlockPos lastFeet;
    /** 垫块记账的光标：跟着当前走到运行走，换段重新记。 */
    private WalkRun placementsRecordedFor;
    private int recordedPlacements;
    /** 这段走到里已经记进变化的挖掉方块数。 */
    private int recordedBreaks;
    /** 上一刻的背包份数：与这一刻比，多出的是路上捡的，少掉的是路上用掉的。 */
    private Map<String, Integer> bagLastTick;

    /** 拴绳牵行现场：起步认随行实体、逐刻追拴绳连接、记每只的收场账；没接上为 null，这层不启用。 */
    private final LeashFollow leashFollow;
    /** 不为 null 时按它的结论提前收场：停稳就结算，不等外部取消，也不走到终点才暴露。 */
    private LeashCompanionPacing.Finish leashAbort;
    /** 正在停步等随行实体：进等待时向走到请求停一次，恢复时把同一趟运行续上。 */
    private boolean leashWaiting;
    /** 上一刻背包里的拴绳份数：这一刻多出来了就是手动解绳，分得清解绳与断绳。 */
    private int leadBeforeThisTick;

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
        super("出行", Phase.WALK, new ProgressTracker(STUCK_AFTER_TICKS,
                maxSeconds > 0 ? maxSeconds * 20L : Long.MAX_VALUE));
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
            return pendingDescentLeg;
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
        legStartFeet = lastFeet;
        // 出行没有途中要保护的方块：目的地是去站的地方，不是要去动的东西。
        NavGoal leg = surfaceLeg();
        onSurfaceLeg = leg != null;
        walk = walks.start(GoalCompiler.of(leg != null ? leg : destination.navGoal()),
                permit);
        return walk;
    }

    /** 远了才分段：离目的地这么远（格）以上。 */
    private static final double SURFACE_LEG_FROM = 96;
    /** 每段往目的地方向走这么远（格），落在那一列的地表上。 */
    private static final double SURFACE_LEG = 48;
    /** 到了那一段落点附近这么近（格）就算走完这段。 */
    private static final double SURFACE_LEG_RADIUS = 4;
    /** 地表小段接连走不通这么多次就不再分段。 */
    private static final int SURFACE_LEG_GIVE_UP = 3;

    // 远程出行一段一段沿地表走：寻路对着几百格外的一柱列算，山地里常钻进洞里绕圈子（实机 1000 格往北，
    // 在地下绕了几分钟才走了两百多格）。真人赶远路是在地面上朝那个方向跑，看见坎就绕。
    // 往目的地方向 48 格那一列的地表当这一段的落点；那一列没加载、读不到地表就按目的地直接走。
    private NavGoal surfaceLeg() {
        if (world == null || surfaceLegFailures >= SURFACE_LEG_GIVE_UP) return null;
        WorldPosition here = world.currentSpot();
        if (here == null) return null;
        BlockPos aim = destination.aimFrom(new BlockPos(here.x(), here.y(), here.z()));
        double dx = aim.getX() - here.x();
        double dz = aim.getZ() - here.z();
        double distance = Math.hypot(dx, dz);
        if (distance < SURFACE_LEG_FROM) return null;
        int x = here.x() + (int) Math.round(dx / distance * SURFACE_LEG);
        int z = here.z() + (int) Math.round(dz / distance * SURFACE_LEG);
        OptionalInt y = world.surfaceFeet(x, z);
        // 地表小段的落点同样要站在干地上：水里漂到不算走完这段，不然一段落进水里，
        // 下一段从水里出发，与乘船腿的干地出发点互相矛盾。
        return y.isEmpty() ? null
                : new StandingDry(NavGoal.near(new BlockPos(x, y.getAsInt(), z), SURFACE_LEG_RADIUS));
    }

    @Override
    protected Next<Phase> tick(Phase phase, TickContext context) {
        return switch (phase) {
            case CLIMB -> tickClimb(context);
            case DESCENT -> tickDescent(context);
            default -> tickWalk(context);
        };
    }

    private Next<Phase> tickWalk(TickContext context) {
        if (stopRequested) {
            return tickStopping(context);
        }
        if (leashAbort != null) {
            return tickLeashAbort(context);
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
            if (onSurfaceLeg) {
                NavGoal refreshed = surfaceLeg();
                walk.resumeWith(GoalCompiler.of(
                        refreshed != null ? refreshed : destination.navGoal()));
            } else {
                walk.resume();
            }
            recordProgress("从原地接着走");
            return Next.stay();
        }
        if (onSurfaceLeg && !(status instanceof ActionStatus.Running)) {
            // 地表的一小段走完了：接着从这里往目的地方向再定一段；这一段走不通就记一次，接连不行改成直接走。
            if (status instanceof ActionStatus.Failed failed) {
                surfaceLegFailures++;
                recordAttempt("沿地表走一段", failed.problem().message());
            } else {
                surfaceLegFailures = 0;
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
        if (maySplitLeg()) {
            return Next.go(Phase.CLIMB, "一次算不出整条路，先挖楼梯爬一段");
        }
        if (mayRetryDescentLeg()) {
            descentLegs++;
            return Next.go(Phase.WALK, "这一段没走完，从挖到的地方重新算路接着去");
        }
        Next<Phase> arrivedNearby = settleOnWidenedTolerance();
        if (arrivedNearby != null) return arrivedNearby;
        return failWithJourney(problem);
    }

    /** 要不要再拆一段下掘：许能动土、还没拆满、目的地确实还在脚下，而且这一段比出发时挖得更深。 */
    private boolean mayRetryDescentLeg() {
        return mayDig() && descentLegs < ClimbSegments.MAX_LEGS
                && legStartFeet != null && lastFeet != null
                && DescentSegments.needsLeg(destination, lastFeet)
                && DescentSegments.legDugDeeper(legStartFeet, lastFeet);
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
        climbLegs++;
        if (status instanceof ActionStatus.Failed failed) {
            // 楼梯挖不下去（挨着液体、头顶压着会掉的方块、几个方向都不行）：记下经过，从现在站的地方接着走路。
            recordAttempt("挖楼梯爬一段", failed.problem().message());
        } else {
            recordProgress("爬升段爬到 " + shortSpot(lastFeet));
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
        progressListener.onTravelProgress(new TravelProgress("挖楼梯爬升", feet, remainingFromHere(), crossedWater));
    }

    /** 要不要拆一段爬升：接得上挖楼梯、许能动土、还没拆满、目的地确实还高出一次规划盖得住的范围。 */
    private boolean maySplitLeg() {
        return stairsUp != null && mayDig() && climbLegs < ClimbSegments.MAX_LEGS
                && lastFeet != null && ClimbSegments.needsLeg(destination, lastFeet);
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
        descentLegs++;
        if (status instanceof ActionStatus.Failed failed) {
            // 台阶挖不下去（挨着液体、几个方向都不行、脚下垫不了）：记下经过，从现在站的地方接着走路。
            recordAttempt("挖台阶下掘一段", failed.problem().message());
        } else {
            recordProgress("下掘段挖到 " + shortSpot(lastFeet));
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
        progressListener.onTravelProgress(new TravelProgress("挖台阶下掘", feet, remainingFromHere(), crossedWater));
    }

    /** 要不要空转收场前拆一段下掘：接得上往下挖台阶、许能动土、还没拆满、目的地深出一次走路接得住的范围。 */
    private boolean mayBootDescentLeg() {
        return stairsDown != null && mayDig() && descentLegs < ClimbSegments.MAX_LEGS
                && lastFeet != null && DescentSegments.needsBootLeg(destination, lastFeet);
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
            buildSettlement(lastFeet, false, remainingFromHere());
            return Next.done(TaskResult.cancelled("出行：中途停下，停在 " + shortSpot(lastFeet)
                    + "，离目的地还" + (settlement.remaining() == null ? "远近未知" : "剩 " + settlement.remaining().describe())));
        }
        return Next.stay();
    }


    /** 手里牵着随行实体时的每刻同行判断与动手：控速走疾跑通道，停步等待与提前收场照结论执行。
     *  不牵行（没扫到、全解了绳）返回 null，照普通出行走。 */
    private Next<Phase> paceCompanions(TickContext context) {
        if (leashFollow == null || !leashFollow.active()) return null;
        LeashFollow.Step step = leashFollow.pace(context.gameTick(), leadGainedThisTick(context));
        step.notes().forEach(this::recordProgress);
        if (!step.active()) {
            // 随行实体一个不剩（都解了绳或没了）：回到普通 travel，不再控速，同段行程接着走。
            if (walk.report().state() == WalkReport.State.STOPPED
                    && walk.report().stopCause() == WalkReport.StopCause.REQUESTED) {
                walk.resume();
            }
            leashWaiting = false;
            return null;
        }
        LeashCompanionPacing.Conclusion conclusion = step.conclusion();
        if (conclusion.finish().isPresent()) {
            // 提前收场：停步，不再继续走，不等外部取消，也不走到终点才暴露。
            leashAbort = conclusion.finish().get();
            return Next.stay();
        }
        if (conclusion.move() == LeashCompanionPacing.Move.WAIT) {
            // 任一只超过停步线：站在原地等；等待计入进度跟踪，不算"剩余距离不缩短"的卡住。
            if (!leashWaiting) {
                leashWaiting = true;
                walk.stop();
            }
            return Next.stay();
        }
        // 接着走：从停步恢复时同一趟运行续上，同一段行程不清零重算；疾跑开关照结论放开或收起。
        leashWaiting = false;
        WalkReport report = walk.report();
        if (report.state() == WalkReport.State.STOPPED && report.stopCause() == WalkReport.StopCause.REQUESTED) {
            walk.resume();
        }
        walk.allowSprint(conclusion.sprint());
        return null;
    }

    /** 这一刻背包里比上一刻多没多出拴绳：手动解绳时解下的拴绳回到角色身上。
     *  基线取背包记账在记这一刻之前留的上一刻份数——观察在同行判断之前跑，bagLastTick 已是这一刻的。 */
    private boolean leadGainedThisTick(TickContext context) {
        if (context.player() == null || context.player().backpack() == null) return false;
        int nowLeads = 0;
        for (BackpackStack stack : context.player().backpack().stacks()) {
            if (LEAD_ITEM.equals(stack.itemId())) {
                nowLeads += stack.count();
            }
        }
        return nowLeads > leadBeforeThisTick;
    }

    /** 提前收场的停下：先请求停，逐刻推进走到落到安全边界，停稳后按"没走到"结算并写清牵行现场。 */
    private Next<Phase> tickLeashAbort(TickContext context) {
        boolean settled = walk.stop();
        ActionStatus status = runAction(context);
        WalkReport report = walk.report();
        observe(context, report);
        if (settled || report.state() == WalkReport.State.STOPPED
                || status instanceof ActionStatus.Failed) {
            // 掉队的按掉队报，还在牵着没掉队的报"行程停下时还在牵着"：绳没断，不冒充连接消失。
            leashFollow.markAbort(leashAbort);
            buildSettlement(lastFeet, false, remainingFromHere());
            String outLine = String.join("、", leashAbort.stillOut().stream()
                    .map(out -> out.type() + "（掉队，最后在 " + out.at() + "）").toList());
            return Next.fail(Problem.of(Problem.Kind.UNREACHABLE,
                    "牵着随行实体走不下去，提前停下：" + outLine + "；停在 " + shortSpot(lastFeet)
                            + "，离目的地还" + (settlement.remaining() == null ? "远近未知"
                            : "剩 " + settlement.remaining().describe()),
                    "回去看它，或把拴绳解了再重新下达 travel"));
        }
        return Next.stay();
    }

    private Next<Phase> settleArrival(WalkReport report) {
        if (report.state() != WalkReport.State.ARRIVED || report.feet() == null) {
            // 走到报了做完但身体没到位：到达以走到运行的结论为准，结论不对就不能冒充到达。
            return failWithJourney(Problem.of(Problem.Kind.INTERNAL_ERROR,
                    "走到报了做完，但到达情况不是到达：" + report.state()));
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
        return Next.done(TaskResult.done("出行：走到了目的地，实测位置 " + shortSpot(lastFeet) + water + knot));
    }

    private Next<Phase> failWithJourney(Problem problem) {
        buildSettlement(lastFeet, false, remainingFromHere());
        // 拆过下掘段的收场带挖到哪、还差多深；只拆过爬升段的由空转收尾那边带，不在这里重复包一层。
        Problem judged = descentLegs > 0 && lastFeet != null
                ? DescentSegments.stillShort(destination, lastFeet, descentLegs, problem)
                : problem;
        return Next.fail(withHazardsNearDestination(judged));
    }

    // 走不通收场（没有路线、卡住）时点名目的地旁边因为危险没踩的格（门口那堆点着的营火这类），
    // 游戏 Agent 才知道先灭火、绕开还是换目的地；程序出错不是地形问题，不点名。
    // 只给 x/z 的目的地高度不知道，不读；没有出行世界读取接口（离线替身）时照原样。
    private Problem withHazardsNearDestination(Problem problem) {
        if (problem == null || world == null || !destination.heightConfirmed()) return problem;
        if (problem.kind() != Problem.Kind.UNREACHABLE && problem.kind() != Problem.Kind.STUCK) return problem;
        BlockPos center = destination.center();
        return DestinationHazards.describe(center, world.hazardsNear(center, DestinationHazards.RADIUS))
                .map(line -> Problem.of(problem.kind(), problem.message() + "；" + line,
                        DestinationHazards.suggestion(problem.suggestion())))
                .orElse(problem);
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
        if (climbLegs > 0 && lastFeet != null) {
            wrapped = ClimbSegments.stillShort(destination, lastFeet, climbLegs, underlying);
        } else if (descentLegs > 0 && lastFeet != null) {
            wrapped = DescentSegments.stillShort(destination, lastFeet, descentLegs, underlying);
        } else {
            wrapped = underlying;
        }
        return withHazardsNearDestination(withDetourSpent(wrapped));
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
        if (maySplitLeg()) return Next.go(Phase.CLIMB, "长时间没有走近，先挖楼梯爬一段");
        if (mayBootDescentLeg()) {
            Optional<Action> leg = stairsDown.digDown(DescentSegments.stopWhenClose(destination),
                    DescentSegments.remaining(destination, lastFeet) * 3, permissions, records());
            // 往下挖台阶没接上就照旧收场，不把"没有这一段"当成已经挖过了。
            if (leg.isEmpty()) return null;
            pendingDescentLeg = leg.get();
            return Next.go(Phase.DESCENT, "长时间没有走近，先挖台阶往下走一段");
        }
        Next<Phase> arrivedNearby = settleOnWidenedTolerance();
        if (arrivedNearby != null) return arrivedNearby;
        return null;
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
                + "目的地那一格站不上，按放宽的容差停在了附近：实测位置 " + shortSpot(lastFeet) + water));
    }

    /** 记录这一刻的行程观察：泅渡、剩余距离、逐刻进展，垫块与背包的变化逐刻记账。 */
    private void observe(TickContext context, WalkReport report) {
        crossedWater = crossedWater || report.crossedWater();
        if (report.feet() != null) {
            lastFeet = report.feet();
            // 头一段还没报过位置就先动了身：这一段的深浅从第一次报到的脚位起算。
            if (legStartFeet == null) {
                legStartFeet = report.feet();
            }
        }
        recordPlacementsSoFar();
        noteBackpack(context);
        RemainingDistance remaining = remainingFromHere();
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
                describeStage(report), report.feet(), remaining, crossedWater));
    }

    // 高度核实过的目的地，往上爬、往下挖也是在靠近：原先只量水平，下竖井挖了 15 格也被当成三十秒没进展判卡住。
    // 只给 x/z 的目的地高度是占位，仍只量水平。
    private double progressGap(RemainingDistance remaining) {
        return destination.heightConfirmed()
                ? remaining.horizontalBlocks() + Math.abs(remaining.verticalBlocks())
                : remaining.horizontalBlocks();
    }

    /** 路上垫的临时方块逐刻记进变化：取消或空转收场时也已经记下，不用等到结算那一刻。 */
    private void recordPlacementsSoFar() {
        if (placementsRecordedFor != walk) {
            placementsRecordedFor = walk;
            recordedPlacements = 0;
            recordedBreaks = 0;
        }
        List<BlockPos> placed = placedBlocks.placedDuringCurrentWalk();
        for (int i = recordedPlacements; i < placed.size(); i++) {
            BlockPos cell = placed.get(i);
            detour.placed(cell);
            // 垫路用的临时方块先不自动收回；要不要拆由玩家看了结果再决定。
            recordChange(new Change(Change.Kind.BLOCK_PLACED, cell.toShortString(), 1,
                    "垫路用的临时方块，没有自动收回"));
        }
        recordedPlacements = placed.size();
        // 开路挖掉的方块也进变化：挖了哪几格要说清，none 许可下根本不该有这一路。
        List<String> dug = placedBlocks.brokenDuringCurrentWalk();
        for (int i = recordedBreaks; i < dug.size(); i++) {
            detour.dug(dug.get(i));
            recordChange(new Change(Change.Kind.BLOCK_BROKEN, dug.get(i), 1, placedBlocks.breakNote(dug.get(i))));
        }
        recordedBreaks = dug.size();
    }

    /** 背包每刻记一份份数：与上一刻比，多出来的是路上捡的，少下去的是路上用掉的，都进变化。 */
    private void noteBackpack(TickContext context) {
        if (context.player() == null || context.player().backpack() == null) {
            return;
        }
        Map<String, Integer> now = new HashMap<>();
        for (BackpackStack stack : context.player().backpack().stacks()) {
            now.merge(stack.itemId(), stack.count(), Integer::sum);
        }
        // 记这一刻之前先留一份拴绳的上一刻份数：同行判断在这之后跑，靠它分清手动解绳与断绳。
        leadBeforeThisTick = bagLastTick == null ? 0 : bagLastTick.getOrDefault(LEAD_ITEM, 0);
        if (bagLastTick != null) {
            for (Change change : bagChanges(bagLastTick, now)) {
                recordChange(change);
            }
        }
        bagLastTick = now;
    }

    /** 纯函数：背包两份份数快照的差——多出的算捡到，少掉的算用掉，测试直接喂快照。 */
    static List<Change> bagChanges(Map<String, Integer> before, Map<String, Integer> after) {
        List<Change> changes = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : after.entrySet()) {
            int gained = entry.getValue() - before.getOrDefault(entry.getKey(), 0);
            if (gained > 0) {
                changes.add(new Change(Change.Kind.ITEM_GAINED, entry.getKey(), gained,
                        "路上顺带捡进背包"));
            }
        }
        for (Map.Entry<String, Integer> entry : before.entrySet()) {
            int consumed = entry.getValue() - after.getOrDefault(entry.getKey(), 0);
            if (consumed > 0) {
                changes.add(new Change(Change.Kind.ITEM_CONSUMED, entry.getKey(), consumed,
                        "出行期间从背包用掉（垫路、吃喝等）"));
            }
        }
        return changes;
    }

    private RemainingDistance remainingFromHere() {
        return destination == null || lastFeet == null
                ? null
                // 只给 x/z 的目的地按脚下这层量，结果里的高低差才不会拿占位的 y=0 来算。
                : RemainingDistance.measure(lastFeet, destination.aimFrom(lastFeet));
    }

    private String describeStage(WalkReport report) {
        return switch (report.state()) {
            case PLANNING -> "正在算路";
            case ON_THE_WAY -> stopRequested ? "正在安全停下" : "在路上";
            case ARRIVED -> "到达";
            case STOPPED -> "已停下";
            case FAILED -> "走不过去";
        };
    }

    /** 结算行程：垫过的方块、落地救援与卡坑脱困的经过进细节；走到没走到分开写，不混在一起。 */
    private void buildSettlement(BlockPos feet, boolean arrived, RemainingDistance remaining) {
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
                        : arrived ? leashFollow.reportsFor(LeashCompanion.Ending.ARRIVED)
                        : leashFollow.reportsFor(LeashCompanion.Ending.STILL_TETHERED));
    }

    /** 这次行程的结算；取消、空转这类没走到结算步的收场到这里按"停下、没到"补结一次，
     *  结果才带停在哪、差多远、垫了什么。还没迈出步子（没有身体位置）时无账可结。 */
    private TravelSettlement settlement() {
        if (settlement == null && lastFeet != null) {
            buildSettlement(lastFeet, false, remainingFromHere());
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
            return List.of("停在 " + shortSpot(lastFeet)
                    + "，还没走到目的地：差 " + done.remaining().describe());
        }
        return List.of();
    }

    @Override
    protected String describePhase(Phase value) {
        if (value == Phase.CLIMB) return "在路上：挖楼梯爬一段，去" + destination.describe();
        if (value == Phase.DESCENT) return "在路上：挖台阶往下走一段，去" + destination.describe();
        if (value == Phase.WALK && leashFollow != null && leashFollow.waiting()) {
            return "在路上：停步等着随行实体跟上，去" + destination.describe();
        }
        return stopRequested ? "正在安全停下" : "在路上：去" + destination.describe();
    }

    private String shortSpot(BlockPos feet) {
        return feet == null ? "未知" : "(" + feet.getX() + ", " + feet.getY() + ", " + feet.getZ() + ")";
    }

    /** 本来就在挪地方：被临时任务带离原地后从新地点接着走。 */
    @Override
    public boolean resumesAnywhere() {
        return true;
    }
}
