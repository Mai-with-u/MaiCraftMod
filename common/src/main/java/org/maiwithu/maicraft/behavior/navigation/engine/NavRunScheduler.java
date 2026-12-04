// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 寻路驱动的运行排班：同一时刻只允许一个运行控制角色。新运行在旧运行尚未安全停稳时排队
 * 保持算路中等待交出；旧运行停稳、收场或连续多刻无人推进时让位给排队的运行。最近一趟运行
 * 保留引用，供收场后读取垫块、挖块与落地救援记账。服务端驱动与客户端驱动共用这一份排班协议。
 */
final class NavRunScheduler implements NavWalkApi.RunHost {

    private final NavPlanner planner;
    private final NavPlanPool.PlanScheduler scheduler;
    private final NavWalkApi.WalkPlayerSensor sensor;
    private final NavWalkApi.SnapshotCapturer capturer;
    private final Supplier<ItemsToKeep> itemsToKeep;

    private ServerWalkRun activeRun;
    private ServerWalkRun queuedRun;
    private ServerWalkRun lastObservedRun;

    NavRunScheduler(NavPlanner planner, NavPlanPool.PlanScheduler scheduler,
                    NavWalkApi.WalkPlayerSensor sensor, NavWalkApi.SnapshotCapturer capturer,
                    Supplier<ItemsToKeep> itemsToKeep) {
        this.planner = Objects.requireNonNull(planner, "planner");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.sensor = Objects.requireNonNull(sensor, "sensor");
        this.capturer = Objects.requireNonNull(capturer, "capturer");
        this.itemsToKeep = Objects.requireNonNull(itemsToKeep, "itemsToKeep");
    }

    /** 当前持有控制权的运行；没有进行中的走动时为 null。 */
    ServerWalkRun activeRun() {
        return activeRun;
    }

    /** 让新运行上路：旧运行已停稳时立即接管，否则排队并请求旧运行在安全边界停下。 */
    void enqueueOrActivate(ServerWalkRun run) {
        if (activeRun == null || activeRun.isTerminal()) {
            activeRun = run;
            lastObservedRun = run;
            return;
        }
        if (activeRun == run) return;
        if (queuedRun != null && queuedRun != run) {
            queuedRun.abandonQueued();
        }
        queuedRun = run;
        // 请旧运行让路（不是对这一趟叫的停，停稳后报被让路的停）；若已停稳会经 releaseOrDrop 自动激活排队的新运行。
        activeRun.stopForHandover();
    }

    /** 关闭排班：排队的运行作废，活动中的运行原地结算为已停下并交出控制权。 */
    void close(PlayerContext now) {
        if (queuedRun != null) {
            queuedRun.abandonQueued();
            queuedRun = null;
        }
        if (activeRun != null) {
            ServerWalkRun current = activeRun;
            current.yieldControl(now);
            activeRun = null;
        }
    }

    /** 本趟或最近一趟垫下的临时方块坐标（含落地救援留在原地的）。 */
    List<BlockPos> placedBlocksDuringCurrentRun() {
        ServerWalkRun run = currentOrLastRun();
        return run == null ? List.of() : run.placedBlocks();
    }

    /** 本趟或最近一趟的落地救援经过记录。 */
    List<String> landingsDuringCurrentRun() {
        ServerWalkRun run = currentOrLastRun();
        return run == null ? List.of() : run.landings();
    }

    /** 本趟或最近一趟为开路挖掉的方块明细。 */
    List<String> brokenBlocksDuringCurrentRun() {
        ServerWalkRun run = currentOrLastRun();
        return run == null ? List.of() : run.brokenBlocks();
    }

    private ServerWalkRun currentOrLastRun() {
        return activeRun != null ? activeRun : lastObservedRun;
    }

    @Override public NavPlanner planner() { return planner; }
    @Override public NavPlanPool.PlanScheduler scheduler() { return scheduler; }
    @Override public NavWalkApi.WalkPlayerSensor sensor() { return sensor; }
    @Override public NavWalkApi.SnapshotCapturer capturer() { return capturer; }
    @Override public ItemsToKeep itemsToKeep() { return itemsToKeep.get(); }

    @Override
    public void requeue(ServerWalkRun run) {
        enqueueOrActivate(run);
    }

    @Override
    public void releaseOrDrop(ServerWalkRun run) {
        if (queuedRun == run) {
            queuedRun = null;
        }
        if (activeRun == run) {
            lastObservedRun = run;
            activeRun = null;
            if (queuedRun != null && !queuedRun.isTerminal()) {
                activeRun = queuedRun;
                queuedRun = null;
                lastObservedRun = activeRun;
            }
        }
    }

    // 同一时刻只允许一个运行控制角色：旧运行尚未安全停稳时，新运行排队保持算路中等待交出。
    @Override
    public void drive(ServerWalkRun caller, TickContext tick) {
        if (caller.isTerminal()) return;
        long gameTick = tick.gameTick();
        if (caller == activeRun) {
            caller.markDriven(gameTick);
            caller.driveActive(tick);
            return;
        }
        if (caller == queuedRun) {
            if (activeRun == null || activeRun.isTerminal()) {
                activeRun = caller;
                queuedRun = null;
                lastObservedRun = caller;
                caller.markDriven(gameTick);
                caller.driveActive(tick);
                return;
            }
            // 旧运行连续无人推进（上层任务已被暂停或抛弃）时主动收回控制权让新运行上路。
            if (activeRun.isIdleAt(gameTick)) {
                activeRun.yieldControl(tick.player());
                if (activeRun == caller) {
                    caller.markDriven(gameTick);
                    caller.driveActive(tick);
                }
            }
        }
    }
}
