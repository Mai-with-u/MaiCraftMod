// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.follow;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.behavior.combat.Battle;
import org.maiwithu.maicraft.behavior.combat.BattleMoves;
import org.maiwithu.maicraft.behavior.combat.CombatSenses;
import org.maiwithu.maicraft.behavior.combat.Footwork;
import org.maiwithu.maicraft.behavior.combat.ThreatAssessment;
import org.maiwithu.maicraft.behavior.combat.WeaponChoice;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.WalkReport;
import org.maiwithu.maicraft.behavior.navigation.WalkRun;
import org.maiwithu.maicraft.behavior.navigation.WalkTo;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.event.EventFacts;
import org.maiwithu.maicraft.kernel.event.TaskEvent;
import org.maiwithu.maicraft.kernel.event.TaskEventSink;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.Target;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Attempt;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.CloseReason;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.Task;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TickResult;

/** 跟随任务测试（FollowTaskTest）的离线替身与搭台：目标视图、走到、身体动作、帮打感知、过门子任务与事件记录都从这里拿。 */
class FollowTaskTestDoubles {

    /** 跟着的目标玩家：锁定替身报的是他，跟随状况事实也认他。 */
    static final UUID STEVE = UUID.fromString("8667ba71-b85a-4004-af54-457a9734eed7");

    /** 刻号替身。 */
    record Tick(long gameTick) implements TickContext {
        @Override public PlayerContext player() {
            throw new IllegalStateException("跟随任务的离线测试不碰角色对象");
        }
    }

    /** 他此刻样子的拼法：默认站在 (10, 64, 10) 的地上，我在他东边 gap 格。 */
    static final class Him {
        BlockPos ground = new BlockPos(10, 64, 10);
        double gap = 3;
        boolean sleeping;
        boolean dead;
        String portal;
        String dimension = "minecraft:overworld";
        Integer vehicle;
        boolean sameVehicle;
        boolean meRiding;
        boolean inFight;
        Vec3 me;

        FollowView.Sighting sighting() {
            Vec3 feet = Vec3.atBottomCenterOf(ground);
            Vec3 mine = me != null ? me : feet.add(gap, 0, 0);
            return new FollowView.Sighting(new WorldPosition(ground.getX(), ground.getY(), ground.getZ(), dimension),
                    ground, feet, feet.add(0, 1.62, 0), 0f, "西边", gap, gap, mine, sleeping, dead, portal,
                    vehicle, vehicle == null ? null : "minecraft:oak_boat", sameVehicle, meRiding, inFight);
        }
    }

    /** 目标视图替身：锁定与观察按字段回答；visible 为假时看不见。 */
    static final class FakeView implements FollowView {
        final Him him = new Him();
        boolean visible = true;
        Presence presence = Presence.ONLINE;
        Optional<BlockPos> aside = Optional.empty();
        Optional<DangerousWater.Hazard> waterHazard = Optional.empty();
        Optional<BlockPos> shoreSpot = Optional.empty();
        TickContext lockedWith;
        boolean lockFails;
        /** 跟的是不是玩家：默认跟玩家 Steve；改成 false 就是跟一只狼，锁定时不交 UUID。 */
        boolean followsPlayer = true;

        @Override public Locked lock(TickContext context, Target target) {
            lockedWith = context;
            if (lockFails) return null;
            WorldPosition at = new WorldPosition(10, 64, 10, "minecraft:overworld");
            return followsPlayer ? new Locked(7, "minecraft:player", "Steve", at, "西边", STEVE)
                    : new Locked(7, "minecraft:wolf", "minecraft:wolf", at, "西边", null);
        }

        @Override public Sighting observe(TickContext context) {
            return visible ? him.sighting() : null;
        }

        @Override public Presence presence(TickContext context) {
            return presence;
        }

        @Override public Optional<BlockPos> asideSpot(TickContext context, Sighting him, double headingX,
                                                      double headingZ, int distance) {
            return aside;
        }

        @Override public Optional<DangerousWater.Hazard> waterHazard(TickContext context, Sighting him) {
            return waterHazard;
        }

        @Override public Optional<BlockPos> shoreWaitSpot(TickContext context, Sighting him,
                                                          DangerousWater.Hazard hazard) {
            return shoreSpot;
        }
    }

    /** 一次走到替身：按住状态答话，记下叫停、换目标、限跑与收尾。 */
    static final class FakeWalk implements WalkRun {
        final GoalCompiler.Compiled target;
        WalkReport.State state = WalkReport.State.ON_THE_WAY;
        boolean fail;
        boolean stopRequested;
        boolean closed;
        int retargets;
        boolean sprint = true;
        /** 悬在半空：叫它先停稳就请求停下，下一刻落地按已停下结算；落地前没停稳。 */
        boolean airborne;
        int safeStops;

        FakeWalk(GoalCompiler.Compiled target) {
            this.target = target;
        }

        @Override public ActionStatus tick(TickContext context) {
            if (fail) {
                state = WalkReport.State.FAILED;
                return ActionStatus.failed(Problem.of(Problem.Kind.UNREACHABLE, "前面是一道 6 格高的坎"));
            }
            if (stopRequested) {
                state = WalkReport.State.STOPPED;
                return ActionStatus.done();
            }
            if (state == WalkReport.State.ARRIVED) return ActionStatus.done();
            return ActionStatus.running();
        }

        @Override public WalkReport report() {
            return switch (state) {
                case PLANNING -> WalkReport.planning();
                case ON_THE_WAY -> WalkReport.onTheWay(BlockPos.ZERO, false);
                case ARRIVED -> WalkReport.arrived(BlockPos.ZERO, false);
                case STOPPED -> WalkReport.stopped(BlockPos.ZERO, false);
                case FAILED -> WalkReport.failed(Problem.of(Problem.Kind.UNREACHABLE, "过不去"), null, false);
            };
        }

        @Override public boolean stop() {
            stopRequested = true;
            return false;
        }

        @Override public boolean resume() {
            return false;
        }

        @Override public boolean stopSafely() {
            if (!airborne) return false;
            safeStops++;
            stopRequested = true;
            return true;
        }

        @Override public boolean stoppedSafely() {
            return safeStops == 0 || state == WalkReport.State.STOPPED;
        }

        @Override public boolean retarget(GoalCompiler.Compiled next) {
            retargets++;
            return true;
        }

        @Override public void allowSprint(boolean allowed) {
            sprint = allowed;
        }

        @Override public void close() {
            closed = true;
        }

        @Override public String describe() {
            return "走着";
        }
    }

    /** 走到替身：每次开走记下目标与许可；failNext 让下一趟一推进就走不通。 */
    static final class FakeWalks implements WalkTo {
        final List<FakeWalk> runs = new ArrayList<>();
        final List<TerrainPermit> permits = new ArrayList<>();
        boolean failNext;

        @Override public WalkRun start(GoalCompiler.Compiled target, TerrainPermit permit) {
            FakeWalk walk = new FakeWalk(target);
            walk.fail = failNext;
            failNext = false;
            runs.add(walk);
            permits.add(permit);
            return walk;
        }

        FakeWalk last() {
            return runs.get(runs.size() - 1);
        }
    }

    /** 身体动作替身：记下看向、上车、下车、过门与帮打。帮打走真战斗引擎，仗打到哪由替身感知说了算。 */
    static final class FakeMoves implements FollowMoves {
        final List<Vec3> looks = new ArrayList<>();
        Action ride;
        String portalTarget;
        Task portalTask;
        final HelpSenses helpSenses = new HelpSenses();
        int helps;

        @Override public void lookAt(TickContext context, Vec3 point) {
            looks.add(point);
        }

        @Override public Optional<Action> rideAlong(TickContext context, int vehicleId, Permissions permissions) {
            return Optional.ofNullable(ride);
        }

        @Override public Action getOff() {
            return new Instant();
        }

        @Override public Task crossPortal(String targetDimension, Permissions permissions) {
            portalTarget = targetDimension;
            return portalTask;
        }

        @Override public Battle helpFight(Supplier<Vec3> leader) {
            helps++;
            // 替身感知里放一只贴身僵尸，仗就一直在打；测试把它拿走，下一刻引擎说打完了，任务照真收场走。
            helpSenses.fighting = true;
            return new Battle(helpSenses, new HelpMoves(), (threat, attacker, chasing) -> true, 14.0);
        }
    }

    /** 帮打测试用的战场感知：fighting 为真时看得见一只贴身的僵尸，为假时场上什么都没有。 */
    static final class HelpSenses implements CombatSenses {
        boolean fighting;

        @Override public List<CombatSenses.Threat> threats(TickContext context, double radius) {
            return fighting ? List.of(new CombatSenses.Threat(3, UUID.randomUUID(), "minecraft:zombie",
                    2.5, 64, 0, 2.5, ThreatAssessment.Kind.MELEE, false, true, true)) : List.of();
        }

        @Override public List<CombatSenses.Attacker> recentAttackers(TickContext context) {
            return List.of();
        }

        @Override public CombatSenses.CombatProfile profile(TickContext context) {
            return new CombatSenses.CombatProfile(20, 0, Optional.of(new WeaponChoice.Picked(
                    "minecraft:iron_sword", WeaponChoice.Weapon.MELEE)), 4);
        }

        @Override public Entity entityById(TickContext context, int entityId) {
            return null;
        }
    }

    /** 帮打测试用的动手替身：出手一下就成，迈步随便迈，不拉弓。 */
    static final class HelpMoves implements BattleMoves {
        @Override public Action strike(TickContext context, int entityId) { return new Instant(); }
        @Override public Action shoot(TickContext context, int entityId) { return new Instant(); }
        @Override public boolean canShoot(TickContext context) { return false; }
        @Override public boolean hasMeleeWeapon(TickContext context) { return true; }
        @Override public int ticksToReady(TickContext context) { return 0; }
        @Override public void guard(TickContext context, double distance, boolean aboutToStrike) {}
        @Override public void lowerGuard() {}
        @Override public Footwork.Ground ground(TickContext context) {
            return (dx, dz) -> Footwork.Footing.FLAT;
        }
        @Override public void step(TickContext context, int faceEntityId, Footwork.Step step) {}
        @Override public Action walk(GoalCompiler.Compiled goal) { return new Instant(); }
        @Override public double[] selfPosition(TickContext context) { return new double[] {0, 64, 0}; }
        @Override public boolean standable(TickContext context, int x, int y, int z) { return true; }
        @Override public String mainHand(TickContext context) { return "minecraft:iron_sword"; }
    }

    /** 一推进就做完的动作。 */
    static final class Instant implements Action {
        @Override public ActionStatus tick(TickContext context) {
            return ActionStatus.done();
        }

        @Override public String describe() {
            return "一下就好";
        }
    }

    /** 一推进就做完的子任务：过门成功。 */
    static final class CrossedTask implements Task {
        @Override public TickResult tick(TickContext context) {
            return TickResult.finished(TaskResult.done("到了下界"));
        }

        @Override public void pause() {}

        @Override public TaskResult close(CloseReason reason) {
            return TaskResult.done("到了下界");
        }

        @Override public String describe() {
            return "过门";
        }
    }

    /** 过门的子任务替身：走在半路悬着，叫它先停稳要再推进两刻才落地；收尾时交代垫了一块、试过一次找门。 */
    static final class AirborneCrossing implements Task {
        int safeStops;
        /** 叫停之后推进了几刻；没在收尾为 -1。 */
        int stopTicks = -1;
        CloseReason closedWith;

        @Override public TickResult tick(TickContext context) {
            if (stopTicks >= 0) stopTicks++;
            return TickResult.RUNNING;
        }

        @Override public boolean stopSafely() {
            safeStops++;
            stopTicks = 0;
            return true;
        }

        @Override public boolean stoppedSafely() {
            return stopTicks < 0 || stopTicks >= 2;
        }

        @Override public void pause() {
            stopTicks = -1;
        }

        @Override public TaskResult close(CloseReason reason) {
            closedWith = reason;
            return TaskResult.builder(TaskResult.Status.CANCELLED, "跨维度：被取消")
                    .change(new Change(Change.Kind.BLOCK_PLACED, "1, 64, 0", 1, "垫路"))
                    .attempt(new Attempt("找门", "附近 16 格有一扇")).build();
        }

        @Override public Interruptibility interruptibility(TickContext context) {
            return Interruptibility.UNSAFE_TO_STOP;
        }

        @Override public String describe() {
            return "悬空过门";
        }
    }

    /** 记下发出的事件，连同挂在跟随状况上的结构化事实。 */
    static final class Events implements TaskEventSink {
        final List<String> follow = new ArrayList<>();
        final List<EventFacts> facts = new ArrayList<>();

        @Override public void publish(TaskEvent.Kind kind, String message) {
            publish(kind, message, null);
        }

        @Override public void publish(TaskEvent.Kind kind, String message, EventFacts attached) {
            if (kind != TaskEvent.Kind.FOLLOW_STATUS) return;
            follow.add(message);
            facts.add(attached);
        }

        boolean said(String words) {
            return follow.stream().anyMatch(message -> message.contains(words));
        }
    }
}
