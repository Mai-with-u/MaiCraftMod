// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.baritone;

import java.util.Objects;
import java.util.function.UnaryOperator;

import net.minecraft.core.BlockPos;
import org.maiwithu.maicraft.behavior.navigation.WalkArrival;
import org.maiwithu.maicraft.behavior.navigation.WalkReport;
import org.maiwithu.maicraft.behavior.navigation.calc.NavGoal;
import org.maiwithu.maicraft.behavior.survival.SuicideWayOut;
import org.maiwithu.maicraft.kernel.result.Problem;

/**
 * 一次走到运行的逐刻判断：只读观察，给出一刻的走到情况与要做的动作。
 * 身体在空中时不响应停下请求——等到落回地面或站上支撑才真正交出身体，
 * 免得把一次可以避免的坠落换成中途撒手。到达判断交给 {@link WalkArrival}，
 * 这里不按目标类型分别写一遍。
 */
final class WalkRunProgress {

    /** 需要执行方做的动作；NONE 之外的动作只在状态切换的一刻给出。 */
    enum Action { NONE, CANCEL_ROUTE, FINISH }

    /**
     * 一刻的观察：脚下格与身体状态来自角色，路线状态来自寻路引擎。
     * {@code routePresent} 与 {@code calculating} 分别表示已有可走的路线和仍在搜索。
     * {@code calcError} 是算路程序出错时的异常说明：有它时这次没算出路线是程序的问题，不是没有路。
     */
    record Observation(BlockPos feet, boolean onGround, boolean inWater,
                       boolean routePresent, boolean calculating, boolean calcFailed, String calcError) {

        Observation(BlockPos feet, boolean onGround, boolean inWater,
                    boolean routePresent, boolean calculating, boolean calcFailed) {
            this(feet, onGround, inWater, routePresent, calculating, calcFailed, null);
        }
    }

    record Conclusion(WalkReport report, Action action, boolean done, boolean progressed) {}

    private NavGoal goal;
    private WalkReport report = WalkReport.planning();
    private boolean crossedWater;
    private boolean stopRequested;
    /** 这次停是谁要的停：请求停下时记下来源，停稳结算时报给调用方。 */
    private WalkReport.StopCause stopCause = WalkReport.StopCause.REQUESTED;
    /** 走不通的问题补过现场没有。 */
    private boolean failureExplained;
    /** 这一段走路为换气停下了几次、离目标最近到过哪：停够次数都没靠近就判走不通。 */
    private final BreathStops breaths = new BreathStops();
    /** 水下从这里到不了时，走不通的建议末尾接的那句寻死出路。 */
    private final SuicideWayOut wayOut;

    WalkRunProgress(NavGoal goal) {
        this(goal, SuicideWayOut.NONE);
    }

    WalkRunProgress(NavGoal goal, SuicideWayOut wayOut) {
        // 没有目标就无从判断到没到：这是调用方的程序错误，建的时候就拒绝，不在走的路上兜底。
        this.goal = Objects.requireNonNull(goal, "goal");
        this.wayOut = Objects.requireNonNull(wayOut, "wayOut");
    }

    /** 走投无路时提的寻死出路：水下呼吸预算放弃这段路时，保护闸也从这里取。 */
    SuicideWayOut wayOut() {
        return wayOut;
    }

    /** 走着换了目标点：到没到从这一刻起按新目标判；已经有结论的不改。 */
    void retarget(NavGoal next) {
        this.goal = Objects.requireNonNull(next, "goal");
    }

    WalkReport report() {
        return report;
    }

    /** 请求中途停下；到达或失败后请求不再改变结果。 */
    void requestStop() {
        if (report.state() == WalkReport.State.STOPPED) {
            // 已停稳的运行又被叫停：这次停的归属改记自己叫的停，调用方据此按取消结算。
            stopCause = WalkReport.StopCause.REQUESTED;
            report = report.withStopCause(WalkReport.StopCause.REQUESTED);
            return;
        }
        stopRequested = true;
        stopCause = WalkReport.StopCause.REQUESTED;
    }

    /**
     * 交出身体时就地按"已停下"结算：停在最近一次看到的位置；已经有结论的不改。
     * 还在算路、一步没迈就交出身体时，最近一次看到的位置还没有，用交出时角色脚下的格子；
     * 那也读不到就按"还没上路就让出了身体"失败收场——无论如何都要有结论，交出身体这一步不能卡住。
     *
     * @param feetNow 交出身体这一刻角色脚下的格子；读不到为 null
     */
    void stopWhereLastSeen(BlockPos feetNow) {
        if (done()) return;
        BlockPos feet = report.feet() != null ? report.feet() : feetNow;
        // 让出身体不是谁对这一趟叫的停：报被让路的停，任务恢复推进时据此从原地接着走。
        report = feet != null
                ? WalkReport.stopped(feet, crossedWater, WalkReport.StopCause.YIELDED)
                : WalkReport.failed(Problem.of(Problem.Kind.STUCK, "还在算路就让出了身体，这一趟没有上路", null),
                        null, crossedWater);
    }

    boolean stopRequested() {
        return stopRequested;
    }

    /**
     * 被打断（生存需求插进来）：请求停下；这一刻头在水里、氧气到了该浮头换气的线，就记一次为换气停下。
     * 换完气接着走（{@link #resume()}）还是同一段，次数接着数。
     */
    void pause(boolean outOfBreath) {
        if (report.state() == WalkReport.State.STOPPED) {
            // 已停稳的运行又被暂停（收尾途中目标让位）：这次停改记被暂停的停，恢复后从原地接着走。
            stopCause = WalkReport.StopCause.PAUSED;
            report = report.withStopCause(WalkReport.StopCause.PAUSED);
            return;
        }
        if (!done()) breaths.stopped(outOfBreath);
        // 目标被暂停的停与调用方自己叫的停分开记：恢复后调用方看到被暂停的停才知道要从原地接着走。
        stopRequested = true;
        stopCause = WalkReport.StopCause.PAUSED;
    }

    /** 已停稳的运行从原地接着走：收回停下请求、回到正在算路；泅渡是这段路的累计事实，照旧带着。不是已停下的不改。 */
    void resume() {
        if (report.state() != WalkReport.State.STOPPED) return;
        stopRequested = false;
        stopCause = WalkReport.StopCause.REQUESTED;
        failureExplained = false;
        breaths.resumed();
        report = WalkReport.planning();
    }

    /** 由执行方在路线确实无法继续时写入失败（长时间没有进展、引擎内部出错等）。 */
    void fail(Problem problem, BlockPos feet) {
        if (done()) return;
        report = WalkReport.failed(problem, feet, crossedWater);
    }

    /** 走不通，而且是"从这里到不了"（连续算路没有路线这一类）：靠近据此合并剩下的站位再算一次，不再一个个空算。 */
    void failNoRoute(Problem problem, BlockPos feet) {
        if (done()) return;
        report = WalkReport.failedNoRoute(problem, feet, crossedWater);
    }

    /** 已经走不通了：把问题换成补了现场的那一份；只补一次，后面的观察不再改它。 */
    void explainFailure(UnaryOperator<Problem> explain) {
        if (report.state() != WalkReport.State.FAILED || failureExplained) return;
        failureExplained = true;
        report = report.withProblem(explain.apply(report.problem()));
    }

    /** 算路程序出错的问题：写明是程序的问题和异常本身，建议先做不用走路的事。 */
    static Problem programError(String calcError) {
        return Problem.of(Problem.Kind.INTERNAL_ERROR, "寻路程序出错，这次没算出路线，不是没有路：" + calcError,
                "这是程序的问题，不是地形挡路：换目标、换方向、带垫脚料都绕不开，先做不用走路的事");
    }

    boolean done() {
        var state = report.state();
        return state == WalkReport.State.ARRIVED || state == WalkReport.State.STOPPED
                || state == WalkReport.State.FAILED;
    }

    Conclusion observe(Observation o) {
        if (done()) {
            return new Conclusion(report, Action.NONE, true, false);
        }
        // 泅渡发生在路上就如实记账；到达后不再把水里的漂动算进这段路。
        crossedWater |= o.inWater && o.routePresent;

        // 水下为换气停下够次数都没靠近：换完气接着走的第一刻就判这段路从这里走不通，不再潜下去重算一轮。
        if (o.feet != null) breaths.observe(o.feet, goal.center());
        if (breaths.exhausted()) {
            report = WalkReport.failedNoRoute(breaths.giveUpProblem(wayOut.line()), o.feet, crossedWater);
            return new Conclusion(report, Action.CANCEL_ROUTE, true, false);
        }

        if (o.calcFailed && !o.routePresent) {
            // 算路程序出错与真的没有路分开说：程序出错时换目标、带垫料都绕不开，不能让调用方当成地形问题反复试。
            // 真的没有路在定案前已经过几次一时重算与"搭→挖"脱困，与连续算路没有路线一样可信：
            // 也标成"从这里到不了"，靠近据此把剩下的站位合起来再算一次，全没路记进记忆不再一个个空算。
            report = o.calcError != null
                    ? WalkReport.failed(programError(o.calcError), o.feet, crossedWater)
                    : WalkReport.failedNoRoute(Problem.of(Problem.Kind.UNREACHABLE, "没有能走到目标的路线", null),
                            o.feet, crossedWater);
            return new Conclusion(report, Action.CANCEL_ROUTE, true, false);
        }

        // 到达以身体为准：目标格判断通过且站实落地；宽松目标允许水里漂进范围。
        if (WalkArrival.reached(goal, o.feet, o.onGround, o.inWater)) {
            report = WalkReport.arrived(o.feet, crossedWater);
            return new Conclusion(report, Action.FINISH, true, true);
        }

        // 中途停下分两步：请求先记下，身体仍在空中时继续沿路线走到安全边界再交出。
        if (stopRequested && o.onGround) {
            report = WalkReport.stopped(o.feet, crossedWater, stopCause);
            Action action = o.routePresent ? Action.CANCEL_ROUTE : Action.NONE;
            return new Conclusion(report, action, true, true);
        }

        // 已请求停下而身体还在空中：路线保留，执行段继续把身体带回支撑，落地一刻再取消并交出；
        // 只要还有路线在路上走，走到情况就仍是在路上，不冒充停稳。
        var state = o.routePresent ? WalkReport.State.ON_THE_WAY : WalkReport.State.PLANNING;
        if (state == WalkReport.State.ON_THE_WAY) {
            report = WalkReport.onTheWay(o.feet, crossedWater);
        } else {
            report = WalkReport.planning();
        }
        return new Conclusion(report, Action.NONE, false, false);
    }
}
