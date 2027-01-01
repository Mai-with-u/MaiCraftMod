// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.settle;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.behavior.navigation.WalkReport;
import org.maiwithu.maicraft.behavior.navigation.WalkRun;
import org.maiwithu.maicraft.behavior.navigation.calc.NavGoal;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.behavior.travel.LeashCompanion;
import org.maiwithu.maicraft.behavior.travel.LeashCompanionPacing;
import org.maiwithu.maicraft.behavior.travel.planning.TravelDestination;
import org.maiwithu.maicraft.behavior.travel.planning.TravelWorldView;
import org.maiwithu.maicraft.kernel.task.Next;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 拴绳牵行的同行推进：手里牵着随行实体时，每刻把同行判断（{@link LeashCompanionPacing}）的结论
 * 落到走到运行上——下一步预测不通过就停步等它、它没有可走的路就沿安全路倒退回去接、
 * 接上后按绕行落脚点或原目的地重新算路接着走、疾跑开关照结论放开或收起。
 * 停步等待、倒退接、绕行三种处置状态都在这里；恢复都留在同一趟走到运行里，不收掉重开一趟
 * 丢掉垫块账与障碍记忆；等待不按固定时间结束、不把等待交回模型。
 * 判断在同行判断那边，动手与这三面状态在这里；出行任务只在 tick 里推进本类一次，
 * 推进要懂的词汇只走 {@link TravelWalk} 一个接口。
 */
final class LeashCompanionPaceRunner {

    /**
     * 同行推进向出行要的现场与拜托：这一段的走到运行、上一刻脚位、这一刻有没有解绳，
     * 以及三样拜托——记一句进展、记下换段重开的目标、走不下去时按掉队结账。由出行任务实现。
     */
    interface TravelWalk {

        /** 这一段的走到运行：停步、续走、换目标、疾跑开关都落在它上面。 */
        WalkRun walk();

        /** 最近一刻身体所在的方块格：下一步预测、绕行落脚点的选法都从这里算。 */
        BlockPos lastFeet();

        /** 这一刻背包里比上一刻多没多出拴绳（手动解绳的记号），退出随行的账据此分清解绳与断绳。 */
        boolean leadGained(TickContext context);

        /** 记一句进展：等待、倒退、绕行都算出行在推进，通用卡住计时据此刷新。 */
        void noteProgress(String line);

        /**
         * 记下换段重开的目标：绕行落脚点走到了、或倒退目标已到接不上换目标时，
         * 目标记在这里经换阶段走回出发，让新的走到同时成为任务当前推进的动作。
         */
        void noteRestartGoal(NavGoal goal);

        /** 原目的地这一程的导航目标：远路仍沿地表分段，否则直接去目的地。 */
        NavGoal forwardSegmentGoal();

        /** 走不下去的结账：按没走到结算，随行实体按掉队记，停在哪、离目的地多远写进细节。 */
        void settleLeftBehind(BlockPos feet, RemainingDistance remaining);
    }

    private final LeashFollow leashFollow;
    private final TravelWalk travel;
    private final TravelWorldView world;
    private final TravelDestination destination;

    /** 正在停步等随行实体：进等待时向走到请求停一次，恢复时把同一趟运行续上。 */
    private boolean waiting;
    /** 随行实体没有可走路径，正沿走过的路倒退回去接它；恢复后按原地重算路线继续去目的地。 */
    private boolean backtracking;
    /** 恢复后走的是绕行落脚点而不是目的地；走到落脚点就换回原目的地继续走。 */
    private boolean detouring;

    /**
     * @param leashFollow 拴绳牵行现场：起步认随行实体、逐刻追拴绳连接、喂给同行判断，出发时已 begin 过
     * @param world       读现场：下一步预测与绕行落脚点的地表
     * @param destination 这次出行的目的地：预测的中点、绕行后重新算路的方向
     */
    LeashCompanionPaceRunner(LeashFollow leashFollow, TravelWalk travel,
            TravelWorldView world, TravelDestination destination) {
        this.leashFollow = leashFollow;
        this.travel = travel;
        this.world = world;
        this.destination = destination;
    }

    /**
     * 手里牵着随行实体时的每刻同行推进：改走疾跑通道、按下一步预测收步或接着走；
     * 收步与恢复都留在同一趟出行里，不按固定时间结束、不把等待交回模型。
     * 返回要交给任务走向的那一步；照普通出行走（不用拦下普通流程）时返回 null。
     */
    Next<TravelTask.Phase> pace(TickContext context) {
        if (!leashFollow.active()) {
            if (backtracking) {
                Next<TravelTask.Phase> restored = restoreForwardGoal();
                if (restored != null) return restored;
                if (travel.walk().report().state() == WalkReport.State.FAILED) waiting = false;
            }
            if (waiting) {
                // 随行实体刚全没了，但上几刻为等它请求过停步：走到停稳后把同一趟运行续上，不把它留在半路。
                if (stillStoppingForLeash()) return Next.stay();
            }
            return null;
        }
        double[] next = LeashGuide.nextHolderSpot(world, context.player(), travel.lastFeet(), destination.center());
        LeashFollow.Step step = leashFollow.pace(travel.leadGained(context), next[0], next[1], next[2]);
        step.notes().forEach(travel::noteProgress);
        if (!step.active()) {
            // 随行实体一个不剩（都解了绳或没了）：回到普通 travel，不再控速，同段行程接着走。
            if (backtracking) {
                Next<TravelTask.Phase> restored = restoreForwardGoal();
                if (restored != null) return restored;
                if (travel.walk().report().state() == WalkReport.State.FAILED) waiting = false;
            }
            if (waiting && stillStoppingForLeash()) return Next.stay();
            return null;
        }
        LeashCompanionPacing.Conclusion conclusion = step.conclusion();
        WalkRun walk = travel.walk();
        WalkReport report = walk.report();
        if (detouring && report.state() == WalkReport.State.ARRIVED) {
            detouring = false;
            // 绕行落脚点走到了：经换阶段重开一段走路去原目的地，让新的走到同时成为任务当前动作。
            travel.noteRestartGoal(travel.forwardSegmentGoal());
            return Next.go(TravelTask.Phase.WALK, "绕行落脚点走到了，接着去目的地");
        }
        boolean arrived = report.state() == WalkReport.State.ARRIVED && !backtracking;
        if (conclusion.move() == LeashCompanionPacing.Move.WAIT) {
            return holdForLeash(context, conclusion, report, arrived);
        }
        if (backtracking && report.state() == WalkReport.State.FAILED) return failLeashUnreachable();
        if (arrived && !conclusion.gathered()) {
            // 人已经到目的地，但随行实体还没收拢到恢复线以内：先站着等它，不把没到身边的写成"跟随到达"。
            travel.noteProgress("走到目的地了，等随行实体收拢到身边");
            LeashGuide.faceFarthest(context.player(), leashFollow.tracked());
            return Next.stay();
        }
        // 接着走：从停步恢复时同一趟运行续上，同一段行程不清零重算；疾跑开关照结论放开或收起。
        if (backtracking) {
            Next<TravelTask.Phase> restored = restoreForwardGoal();
            if (restored != null) return restored;
            report = walk.report();
        }
        waiting = false;
        if (report.state() == WalkReport.State.STOPPED && report.stopOutcome() == WalkReport.StopOutcome.SETTLE) {
            walk.resume();
        }
        walk.allowSprint(conclusion.sprint());
        return null;
    }

    /** 收步等随行实体：预测不通过时停下；被挡住就退回去接它，接到仍无路可走时按走不下去收场。 */
    private Next<TravelTask.Phase> holdForLeash(TickContext context, LeashCompanionPacing.Conclusion conclusion,
            WalkReport report, boolean arrived) {
        if (!arrived) {
            if (backtracking) {
                if (report.state() == WalkReport.State.FAILED
                        || report.state() == WalkReport.State.ARRIVED
                                && !LeashGuide.waitingOnWaterOrPanic(leashFollow.tracked())) {
                    return failLeashUnreachable();
                }
            } else if (!waiting) {
                waiting = true;
                travel.walk().stop();
            } else if (conclusion.retreat() && report.state() == WalkReport.State.STOPPED
                    && report.stopOutcome() == WalkReport.StopOutcome.SETTLE) {
                startBacktrack();
            } else if (report.state() == WalkReport.State.FAILED) {
                waiting = false;
                return null;
            }
        } else if (conclusion.retreat() && !LeashGuide.waitingOnWaterOrPanic(leashFollow.tracked())) return null;
        // 等待也算出行正在推进，不让通用卡住计时把这段等待判成原地打转。
        travel.noteProgress(arrived ? "走到目的地了，等随行实体收拢到身边"
                : backtracking ? "倒退回去接随行实体" : "停步等随行实体跟上");
        if (!backtracking || report.state() == WalkReport.State.ARRIVED) {
            LeashGuide.faceFarthest(context.player(), leashFollow.tracked());
        }
        return Next.stay();
    }

    /** 停步等待结束后把同一趟走到续上；还在停步收尾时返回真，先不让普通流程插手。 */
    private boolean stillStoppingForLeash() {
        WalkReport stopped = travel.walk().report();
        if (stopped.state() != WalkReport.State.STOPPED) return true;
        if (stopped.stopOutcome() == WalkReport.StopOutcome.SETTLE) {
            if (travel.walk().resume()) waiting = false;
        } else {
            waiting = false;
        }
        return false;
    }

    /** 随行实体没有可走路径时倒退到它身边：同一趟走到换目标重算，路线按已有许可清障/垫路。 */
    private boolean startBacktrack() {
        LeashCompanion far = LeashCompanion.farthest(leashFollow.tracked()).orElse(null);
        if (far == null) return false;
        WalkRun walk = travel.walk();
        if (!walk.retarget(GoalCompiler.of(LeashGuide.retreatGoal(far))) || !walk.resume()) return false;
        backtracking = true;
        travel.noteProgress("随行实体没有可走的路，沿安全路退回去接它");
        return true;
    }

    /** 恢复后从当前站的位置重新算路去原目的地；走到倒退目标已经报到达时经换阶段另开一段，仍算同一趟出行。
     *  返回要交给任务走向的那一步；接不上（沿用手里这趟继续牵行判断）返回 null。 */
    private Next<TravelTask.Phase> restoreForwardGoal() {
        backtracking = false;
        NavGoal segment = travel.forwardSegmentGoal();
        NavGoal detour = travel.lastFeet() == null || !leashFollow.active() ? null
                : LeashGuide.detourGoal(world, travel.lastFeet(), destination.aimFrom(travel.lastFeet()), leashFollow);
        detouring = detour != null;
        if (detour != null) {
            segment = detour;
            travel.noteProgress("换成随行实体能走的路绕一下");
        }
        WalkRun walk = travel.walk();
        WalkReport current = walk.report();
        waiting = false;
        if (walk.retarget(GoalCompiler.of(segment))) {
            if (current.state() == WalkReport.State.STOPPED
                    && current.stopOutcome() == WalkReport.StopOutcome.SETTLE) {
                walk.resume();
            }
            travel.noteProgress("随行实体能跟上了，重新算路接着去目的地");
            return null;
        }
        if (current.state() == WalkReport.State.ARRIVED) {
            // 倒退目标已经走到、这趟运行已是终态接不上换目标：把目标记下来经换阶段重开一段走路，
            // 让新的走到同时成为任务当前动作；不走阶段的话，字段换了新运行而基类还在逐刻推进旧的终态运行，
            // 旧运行报的"做完"会跟新运行的"正在算路"拼在一起，冒出"报了做完但没到达"的内部错误。
            travel.noteRestartGoal(segment);
            travel.noteProgress("随行实体能跟上了，重新算路接着去目的地");
            return Next.go(TravelTask.Phase.WALK, "随行实体能跟上了，重新算路接着去目的地");
        }
        return null;
    }

    /** 走不下去的终态：退回去接它仍无路可走，按没走到收场并逐只写清随行实体最后在哪。 */
    private Next<TravelTask.Phase> failLeashUnreachable() {
        backtracking = false;
        waiting = false;
        travel.settleLeftBehind(travel.lastFeet(),
                RemainingDistance.from(destination, travel.lastFeet()));
        return Next.fail(LeashGuide.unreachableProblem(travel.lastFeet(), leashFollow.tracked()));
    }
}
