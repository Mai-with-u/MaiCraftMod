// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation;

import net.minecraft.core.BlockPos;
import org.maiwithu.maicraft.kernel.result.Problem;

/**
 * 走到情况：一刻走到的观察。状态直接回答"现在怎么样"；脚下的方块格与这段路
 * 到目前为止有没有泅渡，交给上层结算剩余距离、方位与行程事实。
 *
 * @param state        走到进展到哪一步
 * @param feet         这一刻脚所在的方块格；还没开始观察（正在算路）时为 null
 * @param crossedWater 这段路到目前为止有没有泅渡
 * @param stopCause    停下原因：这次停是谁要的停；只有已停下的状态有
 * @param problem      走不下去的原因；只有失败的状态有
 * @param noRouteFromHere 走不通的原因是"从这里到不了"：连续算路 15 秒没有路线、半截路持续没靠近、
 *                     原地小范围往返折返、水下为换气停下 3 次都没靠近，或算路引擎重算与脱困之后仍定案没有路；
 *                     靠近据此不再一个个站位空算。只有失败的状态会是 true
 */
public record WalkReport(State state, BlockPos feet, boolean crossedWater, Problem problem,
                         boolean noRouteFromHere, StopCause stopCause) {

    /**
     * 停下原因：这次停是谁要的停。调用方据此决定接着走还是按取消结算——
     * 自己叫的停（收尾、取消目标）落地停稳了原地等结算；被暂停、被让路的停从原地接着走。
     */
    public enum StopCause {
        /** 自己叫的停：调用方对这一趟运行请求了停下（取消、先到安全处再停）。 */
        REQUESTED,
        /** 被暂停的停：目标或任务被暂停（GoalRunner 暂停、生存需求插进来），恢复后从原地续走。 */
        PAUSED,
        /** 被让路的停：寻路排班把身体让给别的走到运行时自己停的，不是谁对这一趟请求了停下。 */
        YIELDED
    }

    /**
     * 已停下的这一停该怎么接：续走还是按停下结算。全仓消费停下原因的调用点共用这一份结论——
     * 自己叫的停（收尾、取消目标）落地停稳了按停下结算，站着等外层；
     * 被暂停、被让路的停从原地续走，不收掉重开一趟丢掉垫块账本与障碍记忆。
     */
    public enum StopOutcome {
        /** 别人喊的停（被暂停、被让路）：调用方恢复推进时从原地接着走。 */
        RESUME,
        /** 自己叫的停（收尾、取消目标）：落地停稳了原地等外层按取消结算。 */
        SETTLE
    }

    /** 走到进展到哪一步。正在算路与在路上还在走，到达是成功，已停下与失败是终点。 */
    public enum State {
        /** 正在算路：目标已交给寻路，还没有可走的路线或还没迈出第一步。 */
        PLANNING,
        /** 在路上：正沿着路线走。 */
        ON_THE_WAY,
        /** 到达：身体已按目标规则到位（站实落地，宽松目标允许水中到达）。 */
        ARRIVED,
        /** 已停下：中途停下的请求已完成，停在脚下这一格。 */
        STOPPED,
        /** 失败：走不过去或无法继续，原因见 problem。 */
        FAILED
    }

    public WalkReport(State state, BlockPos feet, boolean crossedWater, Problem problem) {
        this(state, feet, crossedWater, problem, false, null);
    }

    public WalkReport {
        if (noRouteFromHere && state != State.FAILED) {
            throw new IllegalArgumentException("只有失败的走到情况才是从这里到不了");
        }
        if (state == State.FAILED && problem == null) {
            throw new IllegalArgumentException("失败的走到情况必须带上问题");
        }
        if (state != State.FAILED && state != State.PLANNING && feet == null) {
            throw new IllegalArgumentException(state + " 的走到情况必须带脚下的方块格");
        }
        if (state == State.STOPPED && stopCause == null) {
            throw new IllegalArgumentException("已停下的走到情况必须带上停下原因");
        }
        if (state != State.STOPPED && stopCause != null) {
            throw new IllegalArgumentException("只有已停下的走到情况才有停下原因");
        }
    }

    public static WalkReport planning() {
        return new WalkReport(State.PLANNING, null, false, null);
    }

    /** 在路上：feet 是这一刻脚下的方块格。 */
    public static WalkReport onTheWay(BlockPos feet, boolean crossedWater) {
        return new WalkReport(State.ON_THE_WAY, feet, crossedWater, null);
    }

    public static WalkReport arrived(BlockPos feet, boolean crossedWater) {
        return new WalkReport(State.ARRIVED, feet, crossedWater, null);
    }

    /** 已停下，停下原因是自己请求的停：留给离线测试与替身构造用。 */
    public static WalkReport stopped(BlockPos feet, boolean crossedWater) {
        return stopped(feet, crossedWater, StopCause.REQUESTED);
    }

    /** 已停下：feet 是停稳时脚下的方块格，停下原因说明这次停是谁要的停。 */
    public static WalkReport stopped(BlockPos feet, boolean crossedWater, StopCause cause) {
        return new WalkReport(State.STOPPED, feet, crossedWater, null, false, cause);
    }

    /** 失败：feet 是停下时脚下的方块格，还能取到就带上，供上层结算剩余距离。 */
    public static WalkReport failed(Problem problem, BlockPos feet, boolean crossedWater) {
        return new WalkReport(State.FAILED, feet, crossedWater, problem);
    }

    /** 失败而且是"从这里到不了"：从这一片起点出发，换别的站位多半也一样，交给靠近合并重算一次再定。 */
    public static WalkReport failedNoRoute(Problem problem, BlockPos feet, boolean crossedWater) {
        return new WalkReport(State.FAILED, feet, crossedWater, problem, true, null);
    }

    /** 换掉失败的问题（补了现场的那一份），别的照旧。 */
    public WalkReport withProblem(Problem next) {
        return new WalkReport(state, feet, crossedWater, next, noRouteFromHere, stopCause);
    }

    /** 已停下的情况换一个停下原因：停稳之后又被暂停或又被叫停时，这次停的归属跟着变。 */
    public WalkReport withStopCause(StopCause next) {
        return new WalkReport(state, feet, crossedWater, problem, noRouteFromHere, next);
    }

    /**
     * 已停下的这一停该怎么接：自己叫的停按停下结算（{@link StopOutcome#SETTLE}），
     * 被暂停、被让路的停从原地续走（{@link StopOutcome#RESUME}）。
     * 只有已停下的走到情况有这一问；别的状态没有停下原因，问了按续走答。
     */
    public StopOutcome stopOutcome() {
        return stopCause == StopCause.REQUESTED ? StopOutcome.SETTLE : StopOutcome.RESUME;
    }
}
