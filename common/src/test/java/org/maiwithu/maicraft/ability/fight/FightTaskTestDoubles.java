// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.fight;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;
import org.maiwithu.maicraft.behavior.combat.Footwork;
import org.maiwithu.maicraft.behavior.combat.RangedCombat;
import org.maiwithu.maicraft.behavior.navigation.WalkReport;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.behavior.travel.TravelFakes;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/** 战斗任务测试（FightTaskTest）的离线替身：刻号、点名核对、走位与放箭确认都从这里拿。 */
final class FightTaskTestDoubles {

    /** 刻号替身：战斗任务只经感观、点名核对与走位替身读现场。 */
    record Tick(long gameTick) implements TickContext {
        @Override public PlayerContext player() {
            throw new IllegalStateException("战斗任务测试不碰角色对象");
        }
    }

    /** 点名核对替身：e1 是 7 号僵尸，每刻的观察由测试摆。 */
    static final class Targets implements SeenTargets {
        SeenTargets.Observed now;

        @Override public Locked lock(TickContext context, String observedId) {
            return "e1".equals(observedId) ? new Locked(7, new UUID(0, 7), "minecraft:zombie") : null;
        }

        @Override public Observed observe(TickContext context, int entityId) { return now; }
    }

    /** 走位替身：走到一直在走，出手一下就完；记下起了哪些动作、收尾了几次。 */
    static final class Moves implements FightMoves {
        /** 此刻主手里拿着什么；测试摆。 */
        String held = "minecraft:iron_sword";

        @Override public String mainHand(TickContext context) {
            return held;
        }

        final List<String> started = new ArrayList<>();
        int closed;
        /** 此刻人在哪（拾荒回倒下点的测试用它挪人）；默认打点原地。 */
        double[] at = {0, 64, 0};
        /** 下一趟寻路照这段脚本演（长回程，脚位逐刻挪一格）；为 null 时按普通替身回。 */
        TravelFakes.ScriptedWalk nextWalkScript;
        /** 开打前就躺在身边的掉落物；测试摆。 */
        final Set<Integer> lyingBefore = new HashSet<>();
        /** 捡掉落物时交给它的"不碰"名单。 */
        Set<Integer> pickupSkipped;
        /** 服务器说本玩家收进包的（开打后才冒出来的）；测试摆。 */
        final List<Gained> gained = new ArrayList<>();
        /** 此刻背包里箭的只数；测试摆，-1 为读不到。 */
        int arrows = -1;

        @Override public OptionalInt arrowsCarried(TickContext context) {
            return arrows < 0 ? OptionalInt.empty() : OptionalInt.of(arrows);
        }

        /** 出手动作每刻回什么；默认一挥就中。 */
        ActionStatus strikeStatus = ActionStatus.done();
        /** 自定义出手动作工厂（用于模拟多刻确认窗口）；为 null 时按 strikeStatus 生成。 */
        Supplier<Action> customStrike;
        /** 自定义远程动作工厂与开关（用于模拟近距放箭多刻确认窗口）。 */
        Supplier<Action> customShoot;
        boolean bowReady;
        boolean meleeReady = true;

        @Override public Action strike(TickContext context, int entityId) {
            return customStrike != null ? customStrike.get() : action("打 " + entityId, strikeStatus);
        }

        /** 普通替身走到每刻回什么；默认一直在走。 */
        ActionStatus walkStatus = ActionStatus.running();

        @Override public Action walk(GoalCompiler.Compiled goal) {
            if (nextWalkScript != null) {
                TravelFakes.ScriptedWalk walk = nextWalkScript;
                nextWalkScript = null;
                return walk;
            }
            BlockPos center = goal.goal().center();
            return action("走向 " + center.getX() + "," + center.getZ(), walkStatus);
        }

        final List<Footwork.Step> steps = new ArrayList<>();

        @Override public Action shoot(TickContext context, int entityId) {
            return customShoot != null ? customShoot.get() : action("射 " + entityId, ActionStatus.running());
        }
        @Override public boolean canShoot(TickContext context) { return bowReady; }
        @Override public boolean hasMeleeWeapon(TickContext context) { return meleeReady; }
        @Override public int ticksToReady(TickContext context) { return 0; }
        @Override public void guard(TickContext context, double distance, boolean aboutToStrike) {}
        @Override public void lowerGuard() {}
        @Override public Footwork.Ground ground(TickContext context) { return (dx, dz) -> Footwork.Footing.FLAT; }
        @Override public void step(TickContext context, int faceEntityId, Footwork.Step step) { steps.add(step); }
        @Override public boolean standable(TickContext context, int x, int y, int z) { return true; }

        @Override public double[] selfPosition(TickContext context) { return at.clone(); }

        @Override public long dropCursor(TickContext context) { return 0; }

        @Override public Set<Integer> dropsLyingBefore(TickContext context, long cursor) { return lyingBefore; }

        @Override public Action pickUpNewSince(Set<Integer> before) {
            pickupSkipped = before;
            return action("捡掉落物", ActionStatus.done());
        }

        @Override public List<Gained> pickedUpSince(TickContext context, long cursor) { return gained; }

        private Action action(String what, ActionStatus status) {
            started.add(what);
            return new Action() {
                @Override public ActionStatus tick(TickContext context) { return status; }

                @Override public void close() { closed++; }

                @Override public String describe() { return what; }
            };
        }
    }

    /** 模拟两刻放箭确认窗口的远程替身：第 1 刻松手进入 firing 并让目标倒下，第 2 刻确认 fired=true。 */
    static final class MultiTickShot implements Action, RangedCombat.Fires {
        private final Runnable killOnRelease;
        private int ticks;
        private boolean firingNow;
        private boolean firedNow;

        MultiTickShot(Runnable killOnRelease) {
            this.killOnRelease = killOnRelease;
        }

        @Override public ActionStatus tick(TickContext context) {
            ticks++;
            if (ticks == 1) {
                firingNow = true;
                killOnRelease.run();
                return ActionStatus.running();
            }
            firingNow = false;
            firedNow = true;
            return ActionStatus.done();
        }

        @Override public boolean firing() { return firingNow; }
        @Override public boolean fired() { return firedNow; }
        @Override public String describe() { return "两刻确认放箭"; }
    }
}
