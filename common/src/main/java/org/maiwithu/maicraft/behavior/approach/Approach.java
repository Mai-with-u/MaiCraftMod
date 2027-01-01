// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.approach;

import net.minecraft.core.BlockPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.WalkReport;
import org.maiwithu.maicraft.behavior.navigation.WalkRun;
import org.maiwithu.maicraft.behavior.navigation.WalkTo;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Attempt;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.ReasonCounts;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TaskRecords;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 靠近动作：把角色带到一个对目标够得着、看得见、站得稳的位置。
 *
 * <p>走到第一个候选站位，到了再核对；核对不过就换下一个候选。
 * 候选用尽而许可允许改方块时，请站位补救挖开遮挡、垫一块或挖进埋着的站位，作最后一次尝试；
 * 补救完人可能还在往下掉，落地了再核对。
 * 要挖的方块就在脚下、旁边一格都站不了时，就地挖不算到不了，下面是什么随任务结果交代。
 * 仍不成功按"到不了"结束，问题里带着试过几个站位、各自败在哪一项；
 * 换站位的过程是本动作的内部事务，不作为独立失败上报。
 * 某个站位走不通、原因是"从这里到不了"（连续算路没有路线、算路引擎定案没有路、水下换气几次都没靠近）时，不再一个个空算：
 * 剩下的站位合成一个目标再算一次，这次也不行就记下"从这里到不了"按到不了收场；站位耗尽的放弃也记同一条记忆；
 * 同一个目标运行里、起点 8 格内再要靠近同一个对象，直接按这条记忆收场。
 * 带蓝图声明范围的靠近例外：高处站位的脚下是自己这次要砌的东西时，走不通一个不整批砍、挨个试，
 * 收场也不写这条记忆——旁边新放方块走法就可能变，重不重试由调用方按现场清。
 *
 * <p>每刻只推进一步：挑候选、走一段、核对或补救各占一刻，世界在变，晚一刻再核对没有坏处。
 */
public final class Approach implements Action {

    private static final Logger LOG = LoggerFactory.getLogger(Approach.class);

    /**
     * 靠近局部站位时的半截路止损上限（8 秒）：与执行段单步自愈错开，又显著短于长途出行的 30 秒容忍，
     * 使高处/隔断站位的单趟或合并重算都能快速收场。
     */
    static final int LOCAL_PARTIAL_ROUTE_LIMIT_TICKS = 160;
    /** 构造方未显式传入总走步上限时的默认值：完好整路不设硬时长限制，避免误杀中远距找床、翻箱与采矿。 */
    static final long UNBOUNDED_WALK_BUDGET = Long.MAX_VALUE;

    /** 动作内部的推进位置：先确认原地，再逐个候选走过去（三格内平地先试直走），最后才补救。 */
    private enum Stage { CHECK_HERE, NEXT_SPOT, SHORT_WALK, WALKING, OPENING }

    private final ApproachTarget target;
    private final ReachRules reach;
    private final ApproachWorldView world;
    private final WalkCost walking;
    private final ProtectedCells guarded;
    private final WalkTo walks;
    /** 短途直走的接口：三格内平地换站位不走寻路，直接按键走过去。 */
    private final StraightWalks strolls;
    private final TerrainPermit permit;
    private final StandOpener opener;
    private final Permissions permissions;
    /** 发起方的记账口：就地挖这类要跟着任务结果走的事实记在这里；null 表示不需要记。 */
    private final TaskRecords records;
    /** 记得的"从这里到不了"：跨越一次次靠近，同一个目标运行里有效。 */
    private final UnreachableFromHere unreachable;
    /** 这次任务声明要动的格（蓝图声明范围）：高处站位的脚下在里面时，走不通一个不整批砍，挨个试。 */
    private final DeclaredCells declared;
    /** 脚下在声明范围里的高处站位这次走通过不成：走过一次，收场就不写"从这里到不了"——旁边新放方块走法就变了。 */
    private boolean declaredHighSpotFailed;
    /** 调用方按需指定的走向站位总预算（刻）；默认 {@link #UNBOUNDED_WALK_BUDGET} 不设总时长硬上限。 */
    private final long walkBudgetTicks;
    /** 本次靠近各站位尝试的确认观测：只在真实推进后留档，排序按同档经验重排。 */
    private final ApproachExperience observations;
    /** 这次靠近从哪出发：记"从这里到不了"时按它算同一片起点。 */
    private BlockPos start;
    /** 正在走的是剩下几个站位合起来的那一趟；没有为 0。 */
    private int merged;
    /** 合起来再算过一次了：一次靠近只合一次。 */
    private boolean mergeTried;

    /** 手上这一趟走向站位；没有在路上的一趟时为 null。暂停与停稳都由走到运行自己记，这里只读它的情况。 */
    private WalkRun walk;
    /** 手上这一趟的直走；没有在直走时为 null。直走不持有走路运行，被停就整趟作废。 */
    private Action stroll;
    /** 本次靠近已累计在走向站位上推进了多少刻（仅计非收尾的走步推进刻，暂停不计）。 */
    private int walkTicks;

    private Stage stage = Stage.CHECK_HERE;
    private final Deque<StandSpot> pending = new ArrayDeque<>();
    private final List<RejectedSpot> rejected = new ArrayList<>();
    private final List<Attempt> tried = new ArrayList<>();
    private Action rescueAction;
    private StandSpot current;
    private Problem finalProblem;

    /**
     * @param target      要靠近并对它做事的目标
     * @param reach       这次用的距离数值，由游戏接口层在读角色属性后给出
     * @param world       世界与角色的只读视图
     * @param walking     走过去的代价查询；寻路没接上时传按直线距离回答的实现
     * @param guarded     受保护格判断；许可与保护模型没接上时传永远回答否的实现
     * @param walks       出行轨的走到入口，站位这一趟由它上路
     * @param strolls     短途直走的接口，三格内平地换站位由它发起；判不过的站位仍走走到
     * @param permit      这次任务许可折算出的地形许可，路上能动多少地形按它来
     * @param opener      站位补救；交互轨没接上之前传 null，等于不挖不垫
     * @param permissions 这次的许可，决定最后手段能不能用
     * @param records     发起任务的记账口，就地挖的说明记进任务结果；不需要时传 null
     * @param unreachable 记得的"从这里到不了"，各次靠近共用一份
     */
    public Approach(ApproachTarget target, ReachRules reach, ApproachWorldView world,
                    WalkCost walking, ProtectedCells guarded, WalkTo walks, StraightWalks strolls,
                    TerrainPermit permit, StandOpener opener, Permissions permissions, TaskRecords records,
                    UnreachableFromHere unreachable) {
        this(target, reach, world, walking, guarded, walks, strolls, permit, opener, permissions, records,
                unreachable, at -> false, UNBOUNDED_WALK_BUDGET, AttemptCollector.disabled());
    }

    /** 带可选走步总预算的构造器：挂了外层超时（如施工）的调用方传入略短于外层的预算，让靠近提前收场落缓存。 */
    public Approach(ApproachTarget target, ReachRules reach, ApproachWorldView world,
                    WalkCost walking, ProtectedCells guarded, WalkTo walks, StraightWalks strolls,
                    TerrainPermit permit, StandOpener opener, Permissions permissions, TaskRecords records,
                    UnreachableFromHere unreachable, long walkBudgetTicks) {
        this(target, reach, world, walking, guarded, walks, strolls, permit, opener, permissions, records,
                unreachable, at -> false, walkBudgetTicks, AttemptCollector.disabled());
    }

    /** 不带蓝图声明范围与站立经验收集入口的构造器：保留给只测原顺序的离线替身。 */
    public Approach(ApproachTarget target, ReachRules reach, ApproachWorldView world,
                    WalkCost walking, ProtectedCells guarded, WalkTo walks, StraightWalks strolls,
                    TerrainPermit permit, StandOpener opener, Permissions permissions, TaskRecords records,
                    UnreachableFromHere unreachable, long walkBudgetTicks, AttemptCollector attempts) {
        this(target, reach, world, walking, guarded, walks, strolls, permit, opener, permissions, records,
                unreachable, at -> false, walkBudgetTicks, attempts);
    }

    /**
     * 生产路径的完整构造器。
     *
     * @param declared 这次任务声明要动的格（蓝图声明范围）；高处站位的脚下在里面时走不通一个不整批砍，
     *                 也不把收场写进"从这里到不了"——旁边新放方块走法就变了。没有声明范围的调用方传 null，按空集算
     */
    public Approach(ApproachTarget target, ReachRules reach, ApproachWorldView world,
                    WalkCost walking, ProtectedCells guarded, WalkTo walks, StraightWalks strolls,
                    TerrainPermit permit, StandOpener opener, Permissions permissions, TaskRecords records,
                    UnreachableFromHere unreachable, DeclaredCells declared, long walkBudgetTicks,
                    AttemptCollector attempts) {
        this.target = target;
        this.reach = reach;
        this.world = world;
        this.walking = walking;
        this.guarded = guarded;
        this.walks = walks;
        this.strolls = strolls;
        this.permit = permit;
        this.opener = opener;
        this.permissions = permissions;
        this.records = records;
        this.unreachable = unreachable;
        this.declared = declared != null ? declared : at -> false;
        this.walkBudgetTicks = walkBudgetTicks <= 0 ? UNBOUNDED_WALK_BUDGET : walkBudgetTicks;
        this.observations = new ApproachExperience(attempts);
    }

    @Override public ActionStatus tick(TickContext context) {
        observations.advance(context.gameTick());
        return switch (stage) {
            // 第一次推进先看脚下：目标就在身边时一步都不用走。
            case CHECK_HERE -> checkHere(context.gameTick());
            case NEXT_SPOT -> takeNextSpot(context);
            case SHORT_WALK -> strollStep(context);
            case WALKING -> walkStep(context);
            case OPENING -> openStep(context);
        };
    }

    /** 试过的站位与各自败在哪一项；任务把它记进结果，LLM 就能看到换位的过程。 */
    public List<Attempt> tried() {
        return List.copyOf(tried);
    }

    // 被生存需求打断：直走整趟作废（三五格的路，回来重新挑站位更省事，也不接着用半路的状态）；
    // 走到那趟转给走到停下、记着去处，回来时接着走，不把这一趟丢了干等。
    @Override public void pause() {
        observations.unknown("paused");
        if (stroll != null) {
            stroll.close();
            stroll = null;
            stage = Stage.NEXT_SPOT;
            return;
        }
        if (walk != null) walk.pause();
    }

    // 走向站位途中能不能打断按走路说（悬空、正在跳时停不得）；挑站位、核对、补救时是正常干活。
    @Override public Interruptibility interruptibility() {
        return stage == Stage.WALKING && walk != null ? walk.interruptibility() : Interruptibility.WORKING;
    }

    // 被叫先到安全处再停：手上这趟转给走到，悬空的先落地、落地后原地等着；挑站位、核对时现在就能停。
    @Override public boolean stopSafely() {
        // 停下原因由走到运行自己记：收尾叫的停落地停稳后报自己请求的停，这里不用另留记号。
        return stage == Stage.WALKING && walk != null && walk.stopSafely();
    }

    @Override public boolean stoppedSafely() {
        return walk == null || walk.stoppedSafely();
    }

    @Override public void close() {
        observations.cancelled();
        if (stroll != null) {
            stroll.close();
            stroll = null;
        }
        if (walk != null) {
            walk.close();
            walk = null;
        }
        if (rescueAction != null) rescueAction.close();
    }

    @Override public String describe() {
        return switch (stage) {
            case CHECK_HERE -> "看看现在是不是已经能对目标动手";
            case NEXT_SPOT -> "在挑下一个能靠近" + describeTarget() + "的站位";
            case SHORT_WALK -> "直着走向站位 " + (current == null ? "" : current.feet().toShortString());
            case WALKING -> merged > 0 ? "正在走向" + describeTarget() + "剩下 " + merged + " 个站位里走得到的一个"
                    : current == null ? "正在走向" + describeTarget()
                    : "正在走向站位 " + current.feet().toShortString();
            case OPENING -> "正在为靠近" + describeTarget() + "挖开遮挡或垫方块";
        };
    }

    private String describeTarget() {
        BlockPos anchor = target.anchorBlock();
        return switch (target.kind()) {
            case BLOCK -> "方块 " + anchor.toShortString();
            case ENTITY -> "实体" + target.center();
            case BED -> "床 " + anchor.toShortString();
            case TOSS -> "能往 " + anchor.toShortString() + " 扔东西的地方";
        };
    }

    private ActionStatus checkHere(long gameTick) {
        // 原地还没动步：按严进核对（看得见、原触及距离内）才一步不走，隔着墙或站在外圈先挑看得见的站位走过去。
        Optional<String> failure = StandSpots.checkStandingHere(target, reach, world, guarded);
        if (failure.isEmpty()) return ActionStatus.done();
        start = world.currentFeet();
        // 这次目标里刚从这附近试过、合起来再算也到不了：直接收场，不再重算一轮。
        Optional<UnreachableFromHere.Entry> known = unreachable.recall(target, start);
        if (known.isPresent()) {
            String message = "从 " + known.get().start().toShortString() + " 附近到不了" + describeTarget()
                    + "：这次目标里刚试过，剩下的站位合起来再算也走不到，不再重算";
            LOG.debug("[maicraft-approach] 收场：{}", message);
            return ActionStatus.failed(Problem.of(Problem.Kind.UNREACHABLE, message, null));
        }
        String dimension = world.dimension();
        StandSpots.Ranking ranking = StandSpots.find(target, reach, world, walking, guarded,
                spot -> observations.preference(target, spot, dimension, observations.now()));
        pending.addAll(ranking.spots());
        rejected.addAll(ranking.rejected());
        stage = Stage.NEXT_SPOT;
        return ActionStatus.progressed();
    }

    private ActionStatus takeNextSpot(TickContext context) {
        current = pending.poll();
        if (current != null) {
            observations.begin(target, current, world.dimension(), context.gameTick());
            LOG.debug("[maicraft-approach] 走向站位 {}（还剩 {} 个），靠近{}", current.feet().toShortString(),
                    pending.size(), describeTarget());
            if (strollTo(current)) {
                stage = Stage.SHORT_WALK;
                return ActionStatus.progressed();
            }
            startWalk(current.feet(), target.wetFeetAllowed() && world.inFluid(current.feet()));
            stage = Stage.WALKING;
            return ActionStatus.progressed();
        }
        return lastResort();
    }

    // 三格内平地直接走过去：像玩家那样几步挪过去，不进寻路。湿脚位、悬空中、判断说不稳的照旧走寻路。
    private boolean strollTo(StandSpot spot) {
        BlockPos feet = world.currentFeet();
        if (feet == null || !world.onGround()) return false;
        if (target.wetFeetAllowed() && world.inFluid(spot.feet())) return false;
        Optional<Action> strollAction = strolls.toward(feet, spot.feet(), world, guarded);
        if (strollAction.isEmpty()) return false;
        stroll = strollAction.get();
        LOG.debug("[maicraft-approach] 三格内平地，直着走向站位 {}", spot.feet().toShortString());
        return true;
    }

    // 直走这一趟：到了照旧核对；被挡就退回寻路再试这一站位，不再二次直走——快路不通走慢路，不算靠近失败。
    private ActionStatus strollStep(TickContext context) {
        return switch (stroll.tick(context)) {
            case ActionStatus.Running running -> running;
            case ActionStatus.Done done -> {
                stroll = null;
                yield verifyArrival(context.gameTick());
            }
            case ActionStatus.Failed failed -> {
                LOG.debug("[maicraft-approach] 直走没走到 {}：退回寻路再试这一站位", current.feet().toShortString());
                stroll.close();
                stroll = null;
                startWalk(current.feet(), target.wetFeetAllowed() && world.inFluid(current.feet()));
                stage = Stage.WALKING;
                yield ActionStatus.progressed();
            }
        };
    }

    /**
     * 上路去一个站位：换目标前先把上一趟收掉、交出身体。
     * 湿脚位是水里的格子，寻路给不出「站进去」的路线，按宽松目标走到够得着它的位置就算到；
     * 干的站位按「站进指定格」上路，到了以身体站进那一格并落地为准。
     */
    private void startWalk(BlockPos feet, boolean wetSpot) {
        closeWalk();
        walk = walks.start(wetSpot ? GoalCompiler.interact(feet) : GoalCompiler.standOn(feet),
                permit, LOCAL_PARTIAL_ROUTE_LIMIT_TICKS);
    }

    // 换下一趟前先把上一趟收掉、交出身体。
    private void closeWalk() {
        if (walk != null) {
            walk.close();
            walk = null;
        }
    }

    private ActionStatus walkStep(TickContext context) {
        if (walk == null) return ActionStatus.running();
        // 被暂停或让路时走到停稳了、报的是"已停下"：不是到了，恢复推进时从原地接着走完剩下的路。
        if (walk.report().state() == WalkReport.State.STOPPED) {
            // 收尾叫的停落地停稳了：原地等外层停下，不把停稳当作到了，也不重新上路。
            if (walk.report().stopOutcome() == WalkReport.StopOutcome.SETTLE) return ActionStatus.running();
            walk.resume();
            return ActionStatus.running();
        }
        // 收尾途中（停已请求、还没停稳）不数预算：等着落地就行，不把收尾等落地算成走不到。
        if (walk.stoppedSafely() && walkBudgetTicks < UNBOUNDED_WALK_BUDGET && ++walkTicks > walkBudgetTicks) {
            return walkBudgetExhausted(context.gameTick());
        }
        ActionStatus status = walk.tick(context);
        // 推进这一刻里落地停稳了：报"已停下"不是到了，不进到达核对；收尾叫的停原地等，被暂停或让路的停下一刻从原地续。
        if (walk.report().state() == WalkReport.State.STOPPED) return ActionStatus.running();
        return switch (status) {
            case ActionStatus.Running running -> running;
            // 到了再核对一次：路走完了不等于位置还能用，世界可能在这几刻里变了。
            case ActionStatus.Done done -> {
                if (merged > 0) arrivedFromMerged(context.gameTick());
                yield verifyArrival(context.gameTick());
            }
            // 寻路程序出错：换哪个站位都一样会错，不再挨个试，照原样交上去。
            case ActionStatus.Failed failed when failed.problem().kind() == Problem.Kind.INTERNAL_ERROR -> failed;
            case ActionStatus.Failed failed -> walkFailed(failed.problem(), context.gameTick());
        };
    }

    // 多趟走向站位累计耗满 19 秒仍走不到：抢在外层 400 刻强杀前自己收场并按需写入 8 格邻域不可达记忆
    // （脚下在蓝图里的高处站位走通过时不写，旁边新放方块走法就变了），
    // 防止外层直接 close() 切断不可达缓存导致施工在邻格反复重试。
    private ActionStatus walkBudgetExhausted(long gameTick) {
        closeWalk();
        observations.failed("budget");
        if (merged > 0) {
            recordTried("剩下 " + merged + " 个站位合起来再算", "走近耗时过久仍未到达");
        } else if (current != null) {
            recordTried(current.feet(), "走近耗时过久仍未到达");
            noteDeclaredHighSpotFailed(current.feet());
            dropUnclimbableRest(current.feet());
        }
        return unreachableFromHere(gameTick);
    }

    // 一趟没走通：合起来的那一趟也不行就记下从这里到不了、收场；单个高处站位走不通时先批删其余高处候选，
    // 避免再把一批爬不上去的高处站位合并白算一趟；若属于从这里到不了且还剩同层或更低候选，合起来再算一次；
    // 别的原因照常换下一个站位。
    private ActionStatus walkFailed(Problem problem, long gameTick) {
        observations.finish(gameTick, AttemptEnd.BLOCKED, problem.kind().name());
        boolean noRouteFromHere = walk.report().noRouteFromHere();
        if (merged > 0) {
            recordTried("剩下 " + merged + " 个站位合起来再算", "也走不通：" + problem.message());
            return unreachableFromHere(gameTick);
        }
        recordTried(current.feet(), "这条路走不通：" + problem.message());
        noteDeclaredHighSpotFailed(current.feet());
        dropUnclimbableRest(current.feet());
        if (noRouteFromHere && !mergeTried && !pending.isEmpty()) return mergeRest();
        stage = Stage.NEXT_SPOT;
        return ActionStatus.progressed();
    }

    // 从这里到不了这个站位：寻路是全域找路，剩下的站位多半一样到不了，但一边封死、另一边开着的照样走得到。
    // 剩下的合成一个目标再算一次（走路自己的算路预算照旧），不再一个个空算；待试队列留着，走到了哪个就从里面拿掉。
    private ActionStatus mergeRest() {
        mergeTried = true;
        List<BlockPos> dry = new ArrayList<>();
        List<BlockPos> wet = new ArrayList<>();
        for (StandSpot spot : pending) {
            (target.wetFeetAllowed() && world.inFluid(spot.feet()) ? wet : dry).add(spot.feet());
        }
        merged = pending.size();
        current = null;
        LOG.debug("[maicraft-approach] 站位从这里到不了，剩下 {} 个合起来再算一次，靠近{}", merged, describeTarget());
        closeWalk();
        walk = walks.start(GoalCompiler.anyStance(dry, wet), permit, LOCAL_PARTIAL_ROUTE_LIMIT_TICKS);
        return ActionStatus.progressed();
    }

    // 合起来的那一趟走到了：脚下是哪个候选就当作走到了它，从待试队列拿掉；核对不过时照常换剩下的。
    private void arrivedFromMerged(long gameTick) {
        merged = 0;
        BlockPos here = world.currentFeet();
        for (StandSpot spot : pending) {
            if (spot.feet().equals(here)) {
                current = spot;
                pending.remove(spot);
                observations.begin(target, spot, world.dimension(), gameTick);
                return;
            }
        }
    }

    // 合起来再算也走不通：记下"从这里到不了"，按到不了收场，试过的站位各自为什么不行照常交代；
    // 脚下在蓝图里的高处站位这次走通过不成时不记——旁边新放方块走法就变了，重不重试由调用方按现场清。
    private ActionStatus unreachableFromHere(long gameTick) {
        merged = 0;
        observations.finish(gameTick, AttemptEnd.BLOCKED, "unreachable");
        if (!declaredHighSpotFailed) unreachable.remember(target, start);
        String from = start == null ? "" : "从 " + start.toShortString() + " 附近";
        String message = from + "到不了" + describeTarget() + "：" + triedSummary();
        LOG.debug("[maicraft-approach] 收场：{}到不了{}，记下这次目标里不再重算", from, describeTarget());
        return ActionStatus.failed(Problem.of(Problem.Kind.UNREACHABLE, message, null));
    }

    /**
     * 刚走高处的站位没走通：寻路是全域找路，这一格到不了，同一带比角色脚底高出一跳以上的
     * 其余候选多半也没有梯级——塔顶、屋顶这类「站得上但上不去」的结构顶面，挨个再爬一遍
     * 只会把整段接近耗在走不到的高处上（实机夜宿回站位在一座塔顶的站位间反复 APPROACH，整夜占体）。
     * 脚下不在这次蓝图声明范围里的才从待试队列去掉（盖房时高处站位的脚下就是刚砌的墙、柱、地板，
     * 都在蓝图里，挨个试到候选用尽再进补救），去了几个如实记进试过清单，全留着时不记"不再挨个爬"；
     * 同层与更低的候选照常逐个试，横着走通不通与高处爬不爬得上是两回事。
     */
    private void dropUnclimbableRest(BlockPos failedFeet) {
        BlockPos here = world.currentFeet();
        if (StandSpots.climbTier(failedFeet, here) == 0) return;
        List<StandSpot> dropped = StandSpots.unclimbableRest(pending, here, declared);
        if (dropped.isEmpty()) return;
        pending.removeAll(dropped);
        recordTried("高出不止一跳的其余 " + dropped.size() + " 个候选", "刚试过的高处站位没走通，不再挨个爬");
    }

    // 脚下在这次蓝图声明范围里的高处站位没走通：收场时不再写"从这里到不了"——
    // 盖房时旁边每放一块方块，高处的走法就可能变，同一个目标运行里原地再靠近要重新算路，
    // 重不重试由调用方按现场清（施工那边旁边新放方块就把这一面放回待试）。
    private void noteDeclaredHighSpotFailed(BlockPos failedFeet) {
        if (StandSpots.climbTier(failedFeet, world.currentFeet()) > 0 && declared.contains(failedFeet.below())) {
            declaredHighSpotFailed = true;
        }
    }

    private ActionStatus verifyArrival(long gameTick) {
        Optional<String> failure = StandSpots.checkArrival(target, reach, world, guarded);
        if (failure.isEmpty()) {
            observations.finish(gameTick, AttemptEnd.DONE, "");
            return ActionStatus.done();
        }
        observations.finish(gameTick, AttemptEnd.BLOCKED, failure.get());
        // 补救路径上没有"当前站位"，失败只记核对结论；走过的站位早已各自记过。
        if (current != null) recordTried(current.feet(), failure.get());
        else recordTried("补救后的位置", failure.get());
        stage = Stage.NEXT_SPOT;
        return ActionStatus.progressed();
    }

    /** 候选用尽后的最后手段：先看能不能就地挖，再按许可决定挖开遮挡或垫一块。 */
    private ActionStatus lastResort() {
        ActionStatus underfoot = digUnderfootAnyway();
        if (underfoot != null) return underfoot;
        RejectedSpot blocked = pickBlocked();
        boolean mayChangeBlocks = permissions.changeBlocks() != Permissions.BlockChanges.NONE;
        if (blocked == null || !mayChangeBlocks || opener == null) {
            return giveUp(blocked, mayChangeBlocks);
        }
        Optional<Action> rescue = Optional.empty();
        for (RejectedSpot spot : rescueOrder()) {
            rescue = opener.rescue(spot, target);
            if (rescue.isPresent()) break;
        }
        if (rescue.isEmpty()) return giveUp(blocked, true);
        rescueAction = rescue.get();
        stage = Stage.OPENING;
        return ActionStatus.progressed();
    }

    private ActionStatus openStep(TickContext context) {
        if (!rescueDone) {
            switch (rescueAction.tick(context)) {
                case ActionStatus.Running running -> {
                    return running;
                }
                case ActionStatus.Failed failed -> {
                    recordTried("补救站位", "挖开遮挡或垫方块没有做成：" + failed.problem().message());
                    return giveUp(null, true);
                }
                case ActionStatus.Done done -> rescueDone = true;
            }
        }
        // 补救常常是挖开自己脚下那一块（坑边看不见坑底时挖掉坑沿）或挖进地里的站位，挖完人还在往下掉：
        // 落地前核对必然是"还没落地"，等它站稳再核对，不把掉落的几刻当成补救没用。
        if (!world.onGround() && ++landingTicks <= LANDING_WAIT_TICKS) return ActionStatus.running();
        // 补救做完再核对一次：补救去挖遮挡就要把视线真挖通，还不行就没有更多办法了，如实交代出去。
        Optional<String> failure = StandSpots.checkAfterRescue(target, reach, world, guarded);
        if (failure.isEmpty()) {
            observations.finish(context.gameTick(), AttemptEnd.DONE, "");
            return ActionStatus.done();
        }
        observations.finish(context.gameTick(), AttemptEnd.BLOCKED, failure.get());
        recordTried("补救后的位置", failure.get());
        return giveUp(null, true);
    }

    /** 补救做完后等落地最多这么多刻：挖开脚下一块最多掉几格，再久就是真的没落在能站的地方。 */
    private static final int LANDING_WAIT_TICKS = 40;
    /** 补救动作已经做完，正在等落地、核对。 */
    private boolean rescueDone;
    /** 补救做完后已经等了几刻落地。 */
    private int landingTicks;

    // 只差一点的位置才值得补救：被挡住的、差一点够到的、脚下悬空的（垫一块就平了）、头顶没空间的
    // （埋在土里，只差脚格与头格两块时挖进去站——目标格比地面低时坑边同层的站位都是这样）；
    // 落差太深、泡在液体里、旁边有岩浆、受保护的格子，挖与垫都救不回来或不应去救。
    private static final Set<String> RESCUABLE = Set.of("看不见", "够不着", "到不了", "脚下悬空", "头顶没空间");

    /** 一次补救最多试这么多个位置，免得几百个被拒位置挨个算视线。 */
    private static final int RESCUE_TRIES = 24;

    // 补救先试只是被挡住视线的位置（站得稳、够得着），离人近的先试；其余能救的排后面。
    private List<RejectedSpot> rescueOrder() {
        BlockPos here = world.currentFeet();
        return rejected.stream()
                .filter(spot -> RESCUABLE.contains(spot.failedItem()))
                .sorted(Comparator.<RejectedSpot>comparingInt(spot -> "看不见".equals(spot.failedItem()) ? 0 : 1)
                        .thenComparingDouble(spot -> here == null ? 0 : spot.feet().distSqr(here)))
                .limit(RESCUE_TRIES)
                .toList();
    }

    private RejectedSpot pickBlocked() {
        return rejected.stream()
                .filter(spot -> RESCUABLE.contains(spot.failedItem()))
                .findFirst()
                .orElse(null);
    }

    /**
     * 要挖的那格就在脚下、旁边一格都站不了：不把这次靠近判成到不了，就站在原地动手。
     * 真人也是这么干的：旁边实在没处站，就地挖并在心里记一句下面是什么——
     * 岩浆、深坑这样的话跟着任务结果走，指挥的 LLM 知道挖穿之后人会掉到哪里。
     * 没踩在目标上、或连就地挖的检查都不过（没落地、看不见），不归这里管，照常以失败收场。
     */
    private ActionStatus digUnderfootAnyway() {
        if (!target.removesBlock()) return null;
        BlockPos feet = world.currentFeet();
        if (feet == null || !feet.below().equals(target.block())) return null;
        // 允许站在目标上再核对一遍：没落地、够不着、看不见照样不行，能过说明只是旁边没有落脚的格子。
        Optional<String> failure = StandSpots.checkArrival(target, reach, world, guarded, true);
        if (failure.isPresent()) return null;
        if (records != null) {
            String under = StandSpots.underfootFailure(target.block(), world);
            records.attempt("就站在要挖的那格上", under == null ? "旁边一格都站不了，就地挖" : "旁边一格都站不了，就地挖：" + under);
        }
        return ActionStatus.done();
    }

    private ActionStatus giveUp(RejectedSpot blocked, boolean mayChangeBlocks) {
        // 站位耗尽的放弃同样是"从这里到不了"：记下来，同一个目标运行里、起点附近再要靠近这个对象时
        // 直接按记忆收场，不再把同一批站位重新挑一遍、挨个走一遍（实机同批格跨目标原样重败）；
        // 脚下在蓝图里的高处站位这次走通过不成时例外——旁边新放方块走法就变了，重不重试由调用方按现场清。
        if (!declaredHighSpotFailed) unreachable.remember(target, start);
        StringBuilder message = new StringBuilder("没有能靠近目标的站位");
        if (!tried.isEmpty()) {
            message.append("，").append(triedSummary());
        } else if (!rejected.isEmpty()) {
            message.append("，附近 ").append(rejected.size()).append(" 个候选位置都被拒：").append(breakdown());
        }
        // 三档出路：不许动方块时点破放行许可；允许动方块时区分抛投、遮挡与落脚受限，避免非投喂场景误报"再投喂"。
        String suggestion;
        if (blocked != null && !mayChangeBlocks) {
            suggestion = "允许挖开遮挡或垫方块的话，" + blocked.feet().toShortString() + " 附近也许能过去";
        } else if (blocked != null) {
            if (target.kind() == InteractionKind.TOSS) {
                suggestion = "周围站位比落点低或悬空：可以垫方块到能够着的高度再投喂";
            } else if ("看不见".equals(blocked.failedItem())) {
                suggestion = "附近视线被方块或作物挡住：可先清理遮挡，或垫方块换个角度再试";
            } else {
                suggestion = "周围站位受地形限制或高度不够：可以清理遮挡或垫方块到能够着的位置再试";
            }
        } else {
            suggestion = null;
        }
        LOG.debug("[maicraft-approach] 收场：{}，靠近{}", message, describeTarget());
        Problem problem = Problem.of(Problem.Kind.UNREACHABLE, message.toString(), suggestion);
        return ActionStatus.failed(problem);
    }

    // 试过的站位按结果合并计数拼成一句（原因合并计数的既有做法）：同样的原因说一次带件数，
    // 最多点名两种、其余只说还有几种共几个——候选可上千，逐条念完最坏是数万字的收场说明；
    // 各站位逐条的经过留在试过清单（结果里的 attempts）里，不在这里逐个复读。
    private String triedSummary() {
        ReasonCounts counts = new ReasonCounts();
        for (Attempt attempt : tried) {
            counts.add(Problem.Kind.UNREACHABLE, attempt.result(), 1);
        }
        return counts.message("试过 " + tried.size() + " 个位置", "个");
    }

    /**
     * 站位检查从前往后的顺序：站得稳的几项、正背面、够不够得着、看不看得见、走不走得到。
     * 败在越后面的离能用越近，失败说明按这个顺序倒着列，最接近能用的排最前。
     */
    private static final List<String> CHECK_ORDER = List.of("受保护", "脚下悬空", "头顶没空间", "落差太深",
            "泡在液体里", "泡在水里", "旁边有岩浆", "背面", "够不着", "看不见", "到不了");

    /**
     * 被拒位置各败在哪一项、各几个，离能用最近的先说，并举一个最接近的位置。
     * 原先只说最多的那项：地下的格子全是"头顶没空间"、空中的全是"脚下悬空"，
     * 真正有用的那几格地面位败在"看不见"，这个原因被淹掉，LLM 照着去找"头顶有空间"的地方白跑。
     */
    private String breakdown() {
        List<String> parts = new ArrayList<>();
        RejectedSpot closest = null;
        int closestRank = -1;
        for (RejectedSpot spot : rejected) {
            int rank = CHECK_ORDER.indexOf(spot.failedItem());
            if (rank > closestRank) {
                closestRank = rank;
                closest = spot;
            }
        }
        List<String> items = new ArrayList<>(CHECK_ORDER);
        rejected.stream().map(RejectedSpot::failedItem).distinct().filter(item -> !items.contains(item)).forEach(items::add);
        for (int i = items.size() - 1; i >= 0; i--) {
            long count = countFailures(items.get(i));
            if (count > 0) parts.add(displayItem(items.get(i)) + " " + count + " 个");
        }
        String text = String.join("、", parts);
        return closest == null ? text
                : text + "；最接近能用的是 " + closest.feet().toShortString() + "（" + displayItem(closest.failedItem()) + "）";
    }

    /**
     * 被拒败项在结果里的说法。声明允许湿脚的目标（骑上载具）浅水位已经放行，
     * 还因液体被拒的都是头也会没进水的位置：如实说成"只剩泡水的位置"，不说成"这格不能站"，
     * 免得指挥的 LLM 以为水边永远登不上船。
     */
    private String displayItem(String item) {
        return target.wetFeetAllowed() && "泡在液体里".equals(item) ? "只剩泡水的位置" : item;
    }

    private long countFailures(String item) {
        return rejected.stream().filter(spot -> spot.failedItem().equals(item)).count();
    }

    private void recordTried(BlockPos feet, String whatHappened) {
        recordTried("站位 " + feet.toShortString(), whatHappened);
    }

    private void recordTried(String what, String whatHappened) {
        tried.add(new Attempt(what, whatHappened));
    }
}
