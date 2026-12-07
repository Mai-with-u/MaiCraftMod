// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import java.util.function.BooleanSupplier;
import org.maiwithu.maicraft.game.player.PlayerControlBoundary;
import org.maiwithu.maicraft.kernel.ability.AbilityRegistry;
import org.maiwithu.maicraft.kernel.event.TaskEventLog;
import org.maiwithu.maicraft.kernel.goal.DeathRecovery;
import org.maiwithu.maicraft.kernel.goal.DeathRecoveryActions;
import org.maiwithu.maicraft.kernel.goal.GoalRunStore;
import org.maiwithu.maicraft.kernel.goal.GoalRunTable;
import org.maiwithu.maicraft.kernel.goal.PlayerControlHandover;
import org.maiwithu.maicraft.kernel.goal.RemembersPlaces;
import org.maiwithu.maicraft.kernel.interrupt.ControlLoop;

/**
 * 客户端目标运行表的总装：控制权交接接在玩家控制权边界上（目标成为主任务时请求控制权、下一刻生效），
 * 死亡恢复的原生动作发角色本体自己的重生请求包，成不成由游戏结算。
 */
final class GoalRunTableWiring {

    private GoalRunTableWiring() {}

    static GoalRunTable build(AbilityRegistry abilities, GoalRunStore goalRuns, RemembersPlaces places,
            ControlLoop controlLoop, PlayerControlBoundary playerControl, BooleanSupplier nativeRespawn,
            TaskEventLog taskEvents) {
        // 控制权交接：目标成为主任务时向输入层请求控制权（下一刻生效），查询端读此刻谁拿着控制权。
        PlayerControlHandover handover = new PlayerControlHandover() {
            @Override public boolean automationOwnsControls() {
                return playerControl.input().automationOwnsControls();
            }

            @Override public boolean humanTookOver() {
                return playerControl.input().humanTookOver();
            }

            @Override public void requestControl() {
                // 本刻的角色上下文只在 beginTick 与 endTick 之间有效；下达与恢复都发生在客户端刻里，
                // 这里取的是当刻的玩家本体，不在世界里时边界会如实拒绝。
                playerControl.requestAutomationControl(
                        playerControl.activeContext().orElseThrow(
                                () -> new IllegalStateException("不在世界里，请求不了控制权")).localPlayer());
            }
        };
        // 死亡恢复的原生动作：重生与观战都走角色本体自己的重生请求（死亡界面按钮发的那个包），
        // 成不成由游戏结算；上下文不在或发包出错就如实说发不出去，目标运行表会把问题重新挂上。
        DeathRecoveryActions deathActions = new DeathRecoveryActions() {
            @Override public boolean requestRespawn() { return nativeRespawn.getAsBoolean(); }
            @Override public boolean requestSpectate() { return nativeRespawn.getAsBoolean(); }
        };
        return new GoalRunTable(abilities, goalRuns, places, controlLoop, handover,
                new DeathRecovery(taskEvents), deathActions);
    }
}
