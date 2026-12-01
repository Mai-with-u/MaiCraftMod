// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.function.Supplier;

import net.minecraft.world.entity.player.Player;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.maiwithu.maicraft.behavior.navigation.spi.FlyUpGear;
import org.maiwithu.maicraft.behavior.navigation.spi.StowBeforeWalking;
import org.maiwithu.maicraft.game.menu.MenuActions;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 寻路途中的界面清理与随身装备协调件：在路线推进前先关闭无人使用的挡路界面；
 * 当地面上即将执行飞升步而装备尚未就绪时站定开启飞行与悬停；当本步与下一步均不需要飞升时，
 * 站定收起误开或刚用完的喷气背包。收拾期间每刻原地刹车，引擎暂停推进。
 */
final class NavGearCoordinator {

    private static final Logger LOG = LoggerFactory.getLogger(NavGearCoordinator.class);

    /** 本刻界面与装备协调结论。 */
    enum State {
        /** 无需收拾，驱动可照常推进路线步进。 */
        FREE,
        /** 正在关闭挡路界面或拨动装备开关，本刻原地停步、不推进路线。 */
        BUSY,
        /** 刚完成一次开关动作，停步的那几刻不计入移动停滞。 */
        FINISHED,
        /** 飞升步所需装备开启失败，详见 {@link #problem()}。 */
        FAILED
    }

    private final Supplier<List<FlyUpGear>> flyUpGears;
    private final Supplier<List<StowBeforeWalking>> stowsBeforeWalking;
    private final Predicate<PlayerContext> onGroundCheck;
    private Action current;
    private boolean forFlyUp;
    private Problem problem;

    NavGearCoordinator(Supplier<List<FlyUpGear>> flyUpGears,
                       Supplier<List<StowBeforeWalking>> stowsBeforeWalking) {
        this(flyUpGears, stowsBeforeWalking, NavGearCoordinator::playerOnGround);
    }

    /** 包级离线测试构造器：允许注入着地状态判断，避免离线测试构造完整实体。 */
    NavGearCoordinator(Supplier<List<FlyUpGear>> flyUpGears,
                       Supplier<List<StowBeforeWalking>> stowsBeforeWalking,
                       Predicate<PlayerContext> onGroundCheck) {
        this.flyUpGears = flyUpGears == null ? List::of : flyUpGears;
        this.stowsBeforeWalking = stowsBeforeWalking == null ? List::of : stowsBeforeWalking;
        this.onGroundCheck = onGroundCheck == null ? NavGearCoordinator::playerOnGround : onGroundCheck;
    }

    /** 遍历已登记的飞升装备，取一次可飞升格数最多的可达能力；都不可用时返回空。 */
    Optional<FlyUpGear.Reach> bestFlyUpReach(PlayerContext context) {
        if (context == null) return Optional.empty();
        List<FlyUpGear> gears = flyUpGears.get();
        if (gears == null || gears.isEmpty()) return Optional.empty();
        Optional<FlyUpGear.Reach> best = Optional.empty();
        for (FlyUpGear gear : gears) {
            if (gear == null) continue;
            Optional<FlyUpGear.Reach> reach = gear.reach(context);
            if (reach.isPresent() && (best.isEmpty() || reach.get().maxBlocks() > best.get().maxBlocks())) {
                best = reach;
            }
        }
        return best;
    }

    /** 当前是否已有任意飞升装备开好就绪、按跳即可向上飞升。 */
    boolean flyUpReady(PlayerContext context) {
        if (context == null) return false;
        List<FlyUpGear> gears = flyUpGears.get();
        if (gears == null || gears.isEmpty()) return false;
        for (FlyUpGear gear : gears) {
            if (gear != null && gear.ready(context)) return true;
        }
        return false;
    }

    /** 当前是否正在推进随身装备的开启或收起动作。 */
    boolean activeGearBusy() {
        return current != null;
    }

    /** 最近一次开启飞升装备失败时的具体问题；未失败时为 {@code null}。 */
    Problem problem() {
        return problem;
    }

    /** 走路收场或人工接回角色时丢弃尚未完成的装备动作。 */
    void drop() {
        current = null;
        forFlyUp = false;
    }

    /**
     * 每刻推进一次界面检查与装备协调：先清理无人使用的挡路界面，再按本步和下一步是否需要飞升
     * 决定开启飞升装备还是收起误开装备；正在进行的开关动作每刻原地刹车推进直至结束。
     *
     * @param context           本刻角色上下文
     * @param currentIsFlyUp    当前步是否为飞升步
     * @param nextIsFlyUp       紧随其后的下一步是否为飞升步（连飞间隙不收起装备）
     * @param busyWithBlockWork 步进器当前是否正因方块作业占用背包/换槽界面
     */
    State tick(PlayerContext context, boolean currentIsFlyUp, boolean nextIsFlyUp, boolean busyWithBlockWork) {
        if (context == null) return State.FREE;
        // 未在执行方块换槽作业且没有正在跑的装备动作时，先关掉残留的挡路界面，防止界面卡住移动输入。
        if (current == null && !busyWithBlockWork && screenInTheWay(context)) {
            brakeInPlace(context);
            return State.BUSY;
        }
        if (current == null) {
            forFlyUp = onGroundCheck.test(context) && currentIsFlyUp;
            current = forFlyUp
                    ? prepareFlyUp(context).orElse(null)
                    : (currentIsFlyUp || nextIsFlyUp) ? null : stowBeforeWalking(context).orElse(null);
            if (current == null) return State.FREE;
            problem = null;
            LOG.info("[maicraft-path] {}", current.describe());
        }
        brakeInPlace(context);
        ActionStatus status = current.tick(TickContext.of(context.gameTick(), context));
        if (status instanceof ActionStatus.Running) return State.BUSY;
        current = null;
        if (status instanceof ActionStatus.Failed failed) {
            LOG.info("[maicraft-path] {}", failed.problem().message());
            // 收起误开装备失败时不阻断走路；飞升步开不起来装备则明确失败，交驱动重算绕行。
            if (forFlyUp) {
                problem = Problem.of(Problem.Kind.STUCK, failed.problem().message(), null);
                return State.FAILED;
            }
        }
        return State.FINISHED;
    }

    /**
     * 检查是否有无人使用的界面挡住世界操作：若存在则请求恢复世界画面；
     * 正在被落地备料或其他动作使用的界面绝不误关，关不掉时记日志并放行。
     */
    static boolean screenInTheWay(PlayerContext context) {
        MenuActions menus = context == null ? null : context.menuActions();
        if (menus == null || !menus.blocksWorld(context) || menus.screenInUse(context)) return false;
        try {
            LOG.debug("[maicraft-path] 走路先关挡路的界面：没有动作在用它");
            return !menus.ensureWorldVisible(context);
        } catch (RuntimeException stuck) {
            LOG.info("[maicraft-path] 开着的界面关不掉，照常走：{}", stuck.getMessage());
            return false;
        }
    }

    private Optional<Action> prepareFlyUp(PlayerContext context) {
        List<FlyUpGear> gears = flyUpGears.get();
        if (gears == null || gears.isEmpty()) return Optional.empty();
        // 已有装备开好就绪时不再重复拉起开关动作。
        for (FlyUpGear gear : gears) {
            if (gear != null && gear.ready(context)) return Optional.empty();
        }
        FlyUpGear chosen = null;
        int maxBlocks = Integer.MIN_VALUE;
        for (FlyUpGear gear : gears) {
            if (gear == null) continue;
            Optional<FlyUpGear.Reach> reach = gear.reach(context);
            if (reach.isPresent() && reach.get().maxBlocks() > maxBlocks) {
                maxBlocks = reach.get().maxBlocks();
                chosen = gear;
            }
        }
        return chosen == null ? Optional.empty() : Optional.ofNullable(chosen.prepare(context));
    }

    private Optional<Action> stowBeforeWalking(PlayerContext context) {
        List<StowBeforeWalking> stows = stowsBeforeWalking.get();
        if (stows == null || stows.isEmpty()) return Optional.empty();
        for (StowBeforeWalking stow : stows) {
            if (stow == null) continue;
            Optional<Action> action = stow.stow(context);
            if (action.isPresent()) return action;
        }
        return Optional.empty();
    }

    private static void brakeInPlace(PlayerContext context) {
        if (context.input() != null) {
            context.input().applyNavigationMovement(PlayerInput.Movement.STOPPED, context.gameTick());
        }
    }

    private static boolean playerOnGround(PlayerContext context) {
        Player player = context.player();
        return player != null && player.onGround();
    }
}
