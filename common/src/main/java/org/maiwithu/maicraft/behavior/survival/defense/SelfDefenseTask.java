// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.survival.defense;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import net.minecraft.world.entity.player.Player;

import org.maiwithu.maicraft.behavior.combat.AfterFight;
import org.maiwithu.maicraft.behavior.combat.ArrowChanges;
import org.maiwithu.maicraft.behavior.combat.Battle;
import org.maiwithu.maicraft.behavior.combat.BattleMoves;
import org.maiwithu.maicraft.behavior.combat.Battlefield;
import org.maiwithu.maicraft.behavior.combat.CombatSenses;
import org.maiwithu.maicraft.behavior.combat.CombatObservation;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.combat.ThreatAssessment;
import org.maiwithu.maicraft.kernel.event.TaskEvent;
import org.maiwithu.maicraft.kernel.event.TaskEventSink;
import org.maiwithu.maicraft.kernel.interrupt.AnnouncesFinish;
import org.maiwithu.maicraft.kernel.interrupt.DisplacedTask;
import org.maiwithu.maicraft.kernel.progress.ProgressTracker;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.ResultDetails;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.CloseReason;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.Next;
import org.maiwithu.maicraft.kernel.task.PhasedTask;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 自卫插曲：谁威胁角色就打谁，打完回到开打的原地。怎么打全交给战斗引擎（{@link Battle}），和点名战斗是同一个；
 * 这里只记插曲的账：打点、危险消失后观察一阵、捡这一仗掉出来的东西和射出去的箭、打完走回打点、
 * 回不去就暂停主任务说明停在哪；开始与结束事件由控制循环统一发布，这里只给收场事件带战况的说明。
 *
 * <p>名单无差别：正在追我的都打（会分裂的怪裂开后新个体天然进来）。不追出打点 16 格（只比水平距离）去打没在打我的；
 * 正压着我打的、远处射我的不受这个限制。危险消失后再观察两秒（跑得几乎一样快的怪会在边界上一进一出）；
 * 撤离往家（没记过家就往打点）那一侧跑。甩开了追兵不算完：跟打完一样先观察一阵、再走回打点，
 * 回到打点这场才算收好，守着原地的主任务从原地接着做，不用等 LLM 解除暂停；
 * 走不回打点才如实交代人停在哪，让守着原地的主任务停下等指示。
 *
 * <p>夜里撤不掉又打不过：不就地等天亮——引擎照常迎战与撤离，撤不掉就迎战到死；甩开追兵后天黑血低
 * 也不停在野地里等下一只，撤离照常收场，夜里没床的备床睡觉由夜晚这项生存需求接手。
 *
 * <p>被没点名的玩家打：不还手，只退到他够不着外、举着盾；他停手后停下来等 LLM 决定（还手就 fight 点名他，
 * 不理就让主任务继续），不自己走回去接着干活。自家人打角色只发事件、不停工。
 */
final class SelfDefenseTask extends PhasedTask<SelfDefenseTask.Phase>
        implements DisplacedTask, AnnouncesFinish {

    /**
     * 自卫的阶段：打 → 危险消失后的观察期 → 捡这一仗掉出来的东西和射出去的箭 → 走回打点。
     * 撤离在打的阶段里由引擎做；撤不掉就迎战到死，不再有原地等天亮的分路。
     */
    enum Phase { ENGAGE, WATCH, PICKUP, RETURN }

    /** 打点圆心到追击上限（只比水平距离）。 */
    static final double CHASE_LIMIT = 16.0;

    /** 位移打点多近算回到（只比水平距离）。 */
    private static final double RETURN_DRIFT = 1.5;
    /** 走回打点的寻路目标多近算走到。 */
    private static final double RETURN_WALK_RADIUS = 1.0;

    /** 危险刚离开的观察期（刻）；太短会把边界上进一出的怪漏掉。 */
    static final int WATCH_TICKS = 40;

    /** 整场半分钟没有任何进展（没出手、没迈步、没射出一箭）才算卡住。 */
    private static final long STUCK_AFTER_TICKS = 20L * 30;

    private final CombatSenses senses;
    private final BattleMoves moves;
    private final TaskEventSink events;
    private final SelfDefenseNeed need;
    private final Battle battle;
    /** 自卫只旁路记掉血、箭耗与确认终态；威胁判断、撤退和走回打点规则不变。 */
    private final CombatObservation observation;

    private final double[] anchor = new double[3];
    private double healthAtStart = -1;
    private int watchTicksLeft;
    private boolean reportedCornered;
    /** 战后打扫：捡这一仗掉出来的东西、走回打点，与点名战斗共用一份。 */
    private final AfterFight aftermath;
    /** 刚决定换去的阶段：外壳在换阶段时被基类收尾，靠它分清是换阶段还是任务真结束。 */
    private Phase goingTo;
    /** 收尾走不回打点，或被陌生玩家打了：主任务不能悄悄续上。 */
    private boolean displaced;
    /** 主任务为什么停、离打点几格、人停在哪：交给控制循环写进主任务的暂停说明。 */
    private String displacedWhy;
    /** 走回打点收场那刻记下的一场账：位移几格、掉了约几颗心，控制循环发收场事件时带上。 */
    private String finishFacts;
    /** 被陌生玩家打了：不管主任务在哪做都一样，都停下等 LLM 决定还不还手。 */
    private boolean awaitsOrders;
    /** 最近一刻的游戏刻号：卡住收场的善后钩子里没有上下文，用它给屏蔽名单记时刻。 */
    private long lastTick;
    /** 这次打过角色的陌生玩家（实体编号）：不还手，收场时暂停主任务等 LLM 决定。 */
    private final Set<Integer> strangers = new LinkedHashSet<>();
    /** 这一场打掉了谁、拿什么打、挥中几下、射了几箭。 */
    private final DefenseTally tally = new DefenseTally();
    /** 箭账补记成变化：新离开的记消耗、新捡回的记收获，每多一支补一支。 */
    private final ArrowChanges arrowChanges = new ArrowChanges();
    /** 开打时身边已经躺着的掉落物：不是这一仗的，打完不去捡。没接捡掉落物为 null。 */
    private Set<Integer> dropsBefore;

    SelfDefenseTask(CombatSenses senses, BattleMoves moves, TaskEventSink events, SelfDefenseNeed need) {
        this(senses, moves, events, need, AttemptCollector.disabled());
    }

    SelfDefenseTask(CombatSenses senses, BattleMoves moves, TaskEventSink events, SelfDefenseNeed need,
                    AttemptCollector attempts) {
        super("自卫", Phase.ENGAGE, new ProgressTracker(STUCK_AFTER_TICKS, Long.MAX_VALUE));
        this.senses = Objects.requireNonNull(senses, "senses");
        this.moves = Objects.requireNonNull(moves, "moves");
        this.events = Objects.requireNonNull(events, "events");
        this.need = Objects.requireNonNull(need, "need");
        this.observation = new CombatObservation(Objects.requireNonNull(attempts, "attempts"));
        this.aftermath = new AfterFight(moves, this::recordProgress, this::stopping);
        this.battle = new Battle(senses, moves, new Battlefield.Roster() {
            @Override public boolean wanted(CombatSenses.Threat threat, boolean attacker, boolean chasing) {
                return SelfDefenseTask.this.wanted(threat, attacker, chasing);
            }

            @Override public boolean ignores(CombatSenses.Threat threat) {
                return need.trusted(threat);
            }
        }, ThreatAssessment.VIGILANCE_RADIUS);
        // 撤离往家那一侧跑；没记过家就往打点（开打时干活的地方）那一侧，不一路往野外越跑越远。
        battle.retreatToward(context -> need.home(context).orElse(new double[] {anchor[0], anchor[2]}));
    }

    // 名单：正在追我的都打；出打点 16 格、又没在打我的不追（守在打点附近），正压着我打的、远处射我的照打；
    // 前一次自卫记下走不到、又没打我的不为它再插进来。
    private boolean wanted(CombatSenses.Threat threat, boolean attacker, boolean chasing) {
        if (!chasing) return false;
        // 没点名的玩家打我：不还手（打不打他由 LLM 定），引擎只退到他够不着外、举着盾；记下是谁，收场时说清。
        if (threat.kind() == ThreatAssessment.Kind.PLAYER) {
            if (attacker) strangers.add(threat.entityId());
            return false;
        }
        if (!attacker && need.ignored(threat.entityId())) return false;
        boolean shooting = threat.kind() == ThreatAssessment.Kind.RANGED && threat.aggressive() && threat.visible();
        return attacker || shooting || Math.hypot(threat.x() - anchor[0], threat.z() - anchor[2]) <= CHASE_LIMIT;
    }

    private final Driver driver = new Driver();

    @Override protected Action enter(Phase phase) { return driver; }

    @Override
    protected Next<Phase> tick(Phase phase, TickContext context) {
        lastTick = context.gameTick();
        if (observation.observing()) {
            CombatSenses.CombatProfile body = senses.profile(context);
            String dimension = context.player() == null || context.player().gameLevel() == null ? "unknown"
                    : context.player().gameLevel().dimension().location().toString();
            observation.tick(context.gameTick(), dimension, "self_defense", "battle", moves.mainHand(context),
                    80, body.health(), moves.arrowsCarried(context).orElse(-1));
        }
        return switch (phase) {
            case ENGAGE -> engage(context);
            case WATCH -> watch(context);
            case PICKUP -> pickUp(context);
            case RETURN -> back(context);
        };
    }

    // 换阶段都走这里：先记下要去哪，外壳收尾时据此决定战斗引擎留不留着。
    private Next<Phase> go(Phase to, String why) {
        goingTo = to;
        return Next.go(to, why);
    }

    // 卡住或超时按失败收场前：多半是够不到（头顶、隔坑、寻路绕不过去），与走回打点收场同待遇，
    // 把打不到的记进屏蔽名单；否则超时收场不落名单，同一只下一刻又把自卫插进来，主目标零进展。
    @Override
    protected Next<Phase> beforeGivingUp(Problem problem) {
        need.ignoreUnreachable(battle.unreachable(), lastTick);
        return null;
    }

    private Next<Phase> engage(TickContext context) {
        if (healthAtStart < 0) {
            healthAtStart = senses.profile(context).health();
            double[] self = moves.selfPosition(context);
            System.arraycopy(self, 0, anchor, 0, 3);
            if (need.drops() != null) dropsBefore = need.drops().nearby();
        }
        Battle.Moment moment = battle.tick(context);
        tally.note(context, moment, senses, moves);
        recordTally();
        if (moment.progressed()) recordProgress(moment.doing());
        if (moment.cornered() && !reportedCornered) {
            reportedCornered = true;
            events.publish(TaskEvent.Kind.NEED_UNHANDLED, "想撤也走不动：撤离路线连着走不通，退无可退，就地迎战");
        }
        return switch (moment.state()) {
            // 甩开了追兵：没有陌生玩家参与时先观察一阵再走回打点；被陌生玩家打过的（含残血或空手撤离甩开），
            // 跟停手一样当场停下来等 LLM 决定还不还手，不自己走回打点接着干活。
            case ESCAPED -> strangers.isEmpty() ? watchFirst() : stoppedByStranger(context);
            case FINISHED -> strangers.isEmpty() ? watchFirst() : stoppedByStranger(context);
            default -> Next.stay();
        };
    }

    private Next<Phase> watchFirst() {
        watchTicksLeft = WATCH_TICKS;
        return go(Phase.WATCH, "威胁暂时消失，观察一阵");
    }

    // 被没点名的玩家打了：他停手或角色撤开后不走回打点、不接着干活——停下来等 LLM 决定还不还手；
    // 有没有对玩家出过手按实际打中玩家下数如实写，只在 0 下时写"没有还手"。
    private Next<Phase> stoppedByStranger(TickContext context) {
        displaced = true;
        awaitsOrders = true;
        List<String> names = new ArrayList<>();
        for (int id : strangers) {
            names.add(senses.entityById(context, id) instanceof Player player
                    ? player.getName().getString() : "实体 " + id);
        }
        String who = String.join("、", names);
        int playerHits = tally.hitsOnPlayers();
        String reaction = playerHits == 0 ? "没有还手" : "还了手 " + playerHits + " 下";
        displacedWhy = "被玩家 " + who + " 打了，" + reaction + "，" + whereNow(context);
        events.publish(TaskEvent.Kind.NEED_UNHANDLED, "被玩家 " + who + " 打了：退到够不着的地方举着盾，" + reaction + "；"
                + "主任务已暂停，等你决定（要还手就用 fight 点名他，想当切磋就 fight(target=他, spar=true)，不理就让主任务继续）");
        return Next.done(TaskResult.builder(TaskResult.Status.DONE, "被玩家 " + who + " 打了，" + reaction + "，停下等指示")
                .details(details(distanceFromAnchor(context), heartsLost(context))).build());
    }

    // 观察期：引擎照样每刻看一眼，又有要打的就回去打；走不到又不打我的引擎自己不理。
    private Next<Phase> watch(TickContext context) {
        Battle.Moment moment = battle.tick(context);
        // 最后一只刚倒下时引擎已经收手：观察期里接着看它倒没倒，别漏记。
        tally.note(context, moment, senses, moves);
        recordTally();
        if (moment.state() != Battle.State.FINISHED) {
            return go(Phase.ENGAGE, "又有威胁出现，继续打");
        }
        if (--watchTicksLeft <= 0) {
            // 真出过手才捡：只躲开、只撤离的没东西可捡。
            boolean fought = tally.hits() > 0 || tally.shots() > 0;
            return dropsBefore != null && fought ? go(Phase.PICKUP, "观察期内没有新威胁，捡这一仗掉出来的东西")
                    : go(Phase.RETURN, "观察期内没有新威胁，走回打点");
        }
        recordProgress("观察期还剩 " + watchTicksLeft + " 刻");
        return Next.stay();
    }

    // 打完像玩家一样把这一仗掉出来的东西、自己射出去插在近处的箭捡回来，再走回打点；捡的时候又有威胁就回去打。
    // 捡不到的（走不过去、够不着）不算自卫没做成，照样走回打点。实机 10-14 一晚上自卫射掉二十多支箭，一支没捡。
    private Next<Phase> pickUp(TickContext context) {
        Battle.Moment moment = battle.tick(context);
        tally.noteArrows(context, moves);
        recordTally();
        if (moment.state() != Battle.State.FINISHED) {
            // 捡拾在外壳换阶段收尾时结清：回去打，回来重新捡剩下的。
            return go(Phase.ENGAGE, "捡东西时又有威胁出现，继续打");
        }
        if (aftermath.pickUp(context, () -> need.drops().pickUpNewSince(dropsBefore)) == AfterFight.PickStep.PICKING) {
            return Next.stay();
        }
        return go(Phase.RETURN, "这一仗掉出来的东西捡完了，走回打点");
    }

    private Next<Phase> back(TickContext context) {
        // 走回打点的路上照样盯着：又有怪冲过来（尤其苦力怕）就回去打、去躲。原先这一段不看威胁，
        // 自卫"还在做"、需求又插不进来，实机 10-14 撤离后往回走，苦力怕走到跟前点着引信，一下没躲被炸死。
        tally.noteArrows(context, moves);
        recordTally();
        if (battle.tick(context).state() != Battle.State.FINISHED) {
            return go(Phase.ENGAGE, "走回打点的路上又有威胁，回去应对");
        }
        double drift = distanceFromAnchor(context);
        double heartsLost = heartsLost(context);
        // 走回打点这一段与点名战斗回倒下点共用一份（战后打扫）：位移 1.5 格内算回到，
        // 寻路目标是 1.0 格；收尾途中落地报的「已停下」不算走回了，也不另起一趟。
        return switch (aftermath.walkBack(context,
                new AfterFight.Spot(anchor, RETURN_DRIFT, RETURN_WALK_RADIUS), "走回打点", aftermath::walkDescribe)) {
            case NEAR -> {
                need.ignoreUnreachable(battle.unreachable(), context.gameTick());
                finishFacts = "位移 " + Math.round(drift) + " 格，掉了约 " + Math.round(heartsLost) + " 颗心";
                yield Next.done(TaskResult.builder(TaskResult.Status.DONE, "自卫结束，回到打点继续干活")
                        .details(details(drift, heartsLost)).build());
            }
            case WALK_FAILED -> {
                // 走不回去：不冒充回到了岗位。主任务停在半路，事件里说明停在了哪里。
                displaced = true;
                need.ignoreUnreachable(battle.unreachable(), context.gameTick());
                double[] self = moves.selfPosition(context);
                String where = Math.round(self[0]) + ", " + Math.round(self[1]) + ", " + Math.round(self[2]);
                displacedWhy = "自卫打完走不回打点，" + whereNow(context);
                // 守着原地的主任务会暂停等下一步指示（暂停说明里写着为什么停）；在哪做都一样的从这里接着做。
                events.publish(TaskEvent.Kind.NEED_UNHANDLED,
                        "自卫结束但走不回打点（还差 " + Math.round(drift) + " 格），停在了 " + where + "；" + tally.describe());
                yield Next.done(TaskResult.builder(TaskResult.Status.DONE,
                                "自卫结束；人停在了 " + where + "，回不去原来的打点")
                        .details(details(drift, heartsLost)).build());
            }
            case WALKING, WAITING_TO_STOP, WALK_ENDED -> Next.stay();
        };
    }

    /**
     * 收场事件的说明：开始与结束事件由控制循环统一发布，这里只供内容——
     * 结果的结论句带着这场怎么收的（回到打点、甩开了追兵、卡住、出错），再带上一场战况与位移，
     * 读事件流的一方不用翻结果细节就知道这场打得怎么样。
     */
    @Override
    public String finishedNote(TaskResult result) {
        String facts = finishFacts == null ? "" : finishFacts + "；";
        // 寻路到站了却够不着的（在头顶、崖上、隔着方块）：说清在哪一侧、差几格，读事件的一方知道为什么没打成。
        String outOfReach = battle.outOfReachScenes().isEmpty() ? ""
                : "够不着：" + String.join("；", battle.outOfReachScenes().values()) + "；";
        return "自卫插曲收场：" + result.summary() + "；" + facts + outOfReach + tally.describe();
    }

    // 主任务暂停说明里的那半句：离打点几格、人停在哪、打点在哪。
    private String whereNow(TickContext context) {
        return "离打点 " + Math.round(distanceFromAnchor(context)) + " 格，人停在 " + here(context)
                + "（打点在 " + anchorSpot() + "）";
    }

    private String here(TickContext context) {
        double[] self = moves.selfPosition(context);
        return Math.round(self[0]) + ", " + Math.round(self[1]) + ", " + Math.round(self[2]);
    }

    private String anchorSpot() {
        return Math.round(anchor[0]) + ", " + Math.round(anchor[1]) + ", " + Math.round(anchor[2]);
    }

    private double heartsLost(TickContext context) {
        return Math.max(0, (healthAtStart - senses.profile(context).health()) / 2.0);
    }

    /** 角色离打点多远（水平，格）。 */
    private double distanceFromAnchor(TickContext context) {
        double[] self = moves.selfPosition(context);
        return Math.hypot(self[0] - anchor[0], self[2] - anchor[2]);
    }

    @Override
    protected ResultDetails details() {
        return ResultDetails.NONE;
    }

    @Override
    public boolean cannotResumeInPlace() {
        return displaced;
    }

    @Override
    public String stoppedWhere() {
        return displacedWhy != null ? displacedWhy : "打点在 " + anchorSpot();
    }

    @Override
    public boolean waitsForOrders() {
        return awaitsOrders;
    }

    @Override
    public Interruptibility interruptibility(TickContext context) {
        Interruptibility afterFight = aftermath.currentInterruptibility();
        return afterFight != null ? afterFight : battle.interruptibility();
    }

    /** 引擎与走回打点接进基类的暂停与收尾：基类持有的是这个外壳。 */
    private final class Driver implements Action {
        @Override
        public ActionStatus tick(TickContext context) {
            return ActionStatus.running();
        }

        @Override
        public void pause() {
            battle.pause();
            aftermath.pause();
        }

        // 被叫先到安全处再停：引擎的走位、走回打点、捡东西逐个转过去，悬在半空的先落地，都停稳了自卫才算停稳。
        @Override
        public boolean stopSafely() {
            return battle.stopSafely() || aftermath.stopSafely();
        }

        @Override
        public boolean stoppedSafely() {
            return battle.stoppedSafely() && aftermath.stoppedSafely();
        }

        @Override
        public void close() {
            // 换阶段或任务结束时基类收尾外壳。打、观察、捡东西、走回打点这几段都靠同一个战斗引擎盯着威胁，
            // 在它们之间换阶段时引擎不收尾，举着的盾、走位接着用，边界上进一出的怪不用多等几刻重建出手；
            // 任务真结束（goingTo 为空）才收尾：出手、寻路、拉了一半的弓收尾，盾放下。
            boolean battleGoesOn = goingTo != null;
            goingTo = null;
            if (!battleGoesOn) battle.close();
            // 换阶段时捡拾与走回的那一趟跟着结清：回去打或任务结束都从这里重新起步。
            aftermath.close();
        }

        @Override
        public String describe() {
            String afterFight = aftermath.currentDescribe();
            return afterFight != null ? afterFight : battle.describe();
        }
    }

    // 这一场打掉的、射掉的、捡回的箭随手记成变化：自卫插在主任务身上，收场后结果并进主任务，
    // 调用方拿主任务的结果对背包和世界的账时，这一段的变化也在里面（各种箭合在一起按 minecraft:arrow 记）。
    private void recordTally() {
        for (String type : tally.takeNewDefeats()) recordChange(Change.of(Change.Kind.ENTITY_AFFECTED, type, 1));
        arrowChanges.record(tally.arrowsTaken(), tally.arrowsPickedUp(), this::recordChange);
    }

    @Override
    protected void onSettled(TaskResult result, CloseReason reason) {
        AttemptEnd end = switch (result.status()) {
            case DONE -> AttemptEnd.DONE;
            case CANCELLED -> AttemptEnd.CANCELLED;
            case PARTIAL, FAILED -> AttemptEnd.BLOCKED;
        };
        observation.finish(end, result.problem() == null ? reason.name() : result.problem().kind().name());
    }

    private DefenseDetails details(double drift, double heartsLost) {
        return new DefenseDetails(drift, heartsLost, tally.defeated(), tally.weapon(), tally.hits(), tally.shots(),
                tally.arrowsSpent(), tally.arrowsPickedUp(), tally.hitsOnPlayers());
    }

    /**
     * 自卫的结果细节：位移、红心差，打掉了谁（"种类 ×只数"）、拿什么打、确认挥中几下、射了几箭、
     * 箭净少了几支（按背包数，捡回的已抵掉；读不到背包为 null）、捡回几支、打中玩家几下（自卫里应为 0）。
     */
    record DefenseDetails(double driftBlocks, double heartsLost, List<String> defeated, String weapon, int hits,
                          int shots, Integer arrowsSpent, int arrowsPickedUp, int hitsOnPlayers) implements ResultDetails {
        DefenseDetails {
            defeated = List.copyOf(defeated);
        }
    }
}
