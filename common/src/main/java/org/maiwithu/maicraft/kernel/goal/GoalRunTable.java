// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.goal;

import org.maiwithu.maicraft.game.player.DeathFacts;
import org.maiwithu.maicraft.kernel.ability.AbilityRegistry;
import org.maiwithu.maicraft.kernel.ability.ExecutionMode;
import org.maiwithu.maicraft.kernel.event.TaskEventLog;
import org.maiwithu.maicraft.kernel.interrupt.ControlLoop;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.CloseReason;
import org.maiwithu.maicraft.kernel.task.Task;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TickResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 目标运行表：LLM 下达过的目标都在这里按编号找到，查看、暂停、解除暂停、取消、回答都经过它。
 *
 * <p>下达与恢复共用主目标受理规则。只有明确指定手上的目标，才可以放下它换活。
 * 带同一个请求键的下达只算一次：网络重试时角色不会把同一件事做两遍。
 *
 * <p>目标成为主任务的那一刻（新下达，或暂停的目标被恢复），经控制权交接接口向输入层请求角色
 * 的控制权；没拿到之前不推进，查询端如实说在等交接。人按 F8 收回角色后不会被抢回来，
 * 等下一个目标下达或恢复时才再次请求。
 *
 * <p>结束了的目标只保留最近 {@value #KEPT_FINISHED} 条供查询；还没结束的一条都不丢。只在客户端线程使用。
 */
public final class GoalRunTable {
    private static final Logger LOG = LoggerFactory.getLogger(GoalRunTable.class);
    static final int KEPT_FINISHED = 64;
    /** 不控制角色的目标当场最多同步推进几刻：记地点、计时器等立即可结，异步等网的随后交回真实游戏刻。 */
    static final int ASIDE_SYNC_TICKS = 4;
    /** 跨真实游戏刻异步推进的不控制角色目标（如机器查看等 ME 网汇总）最多允许推进几刻（6 秒）。 */
    static final int ASIDE_REAL_TICK_LIMIT = 120;
    /** 保留旧常量名供已有语义对照。 */
    static final int ASIDE_TICK_LIMIT = ASIDE_REAL_TICK_LIMIT;

    private final AbilityRegistry registry;
    /** 死亡恢复决策：角色死后给 LLM 的选择，挂在这里，回答也先到这里。 */
    private final DeathRecovery deathRecovery;
    /** 当期的目标运行存储：进世界时换成那个世界的存盘，下达、推进、恢复都落在它上面。 */
    private GoalRunStore store;
    private final ControlLoop loop;
    /** 控制权交接：目标成为主任务时经它请求控制权，查询端经它看此刻谁拥有控制权。 */
    private final PlayerControlHandover handover;
    /** 当期的记地点入口：进世界时接上，退世界恢复占位。推进器都经 relay 读它，换世界不用换推进器。 */
    private RemembersPlaces places;
    /** 记地点的固定转发：目标推进器拿着它，每次记地点都落到当期的入口上。 */
    private final RemembersPlaces relay = (name, position) -> places.remember(name, position);
    /** 退世界后恢复的占位：没有当期记忆时记地点是程序错误，不悄悄丢掉。 */
    private final RemembersPlaces detachedPlaceholder;
    /** 按下达顺序；结束了的超出保留条数时从最早的开始丢。 */
    private final Map<Long, GoalRunner> runners = new LinkedHashMap<>();
    private final GoalRequests requests = new GoalRequests();

    /** 只有游戏线程可以登记、核对与撤回本次进入世界期间的请求。 */
    public GoalRequests requests() {
        return requests;
    }

    /** 同一能力按实际输入决定这次怎样动手。 */
    public Optional<ExecutionMode> mode(Goal goal) {
        return registry.find(goal.ability()).map(module -> module.modeFor(goal));
    }

    /** 现在作为主任务交给控制循环的目标；没有时为 -1。 */
    private long mainRunId = -1;
    // 连接重建不改变现场。角色离开后，即使下次还是同一世界、同一编号也要重新观察。
    private volatile String playId = UUID.randomUUID().toString();

    /** 开始事件可能早于加入运行表，首次启动的修订号从一开始。 */
    public int revision(long id) {
        GoalRunner runner = runners.get(id);
        if (runner != null) return runner.run().revision();
        return id < 0 ? find(id).map(GoalRun::revision).orElse(1) : 1;
    }

    /** 本次角色现场的标识，与世界、角色的长期归属分开。 */
    public String playId() {
        return playId;
    }
    /** 以插一下下达的目标编号：不替换主目标，不能暂停，离开世界时取消、不存成暂停。 */
    private final Set<Long> cutInIds = new HashSet<>();
    /** 跨真实游戏刻异步推进的旁路目标（如等服务端回包的机器查看）：每游戏刻推进一次，不阻塞主任务。 */
    private final List<AsideRun> asideRuns = new ArrayList<>();
    /** 旁路目标编号集合：离开世界时直接按角色离开收尾，不存成暂停。 */
    private final Set<Long> asideIds = new HashSet<>();

    /** 一条正在跨真实游戏刻推进的旁路目标及剩余游戏刻预算。 */
    private static final class AsideRun {
        final GoalRunner runner;
        int ticksLeft;

        AsideRun(GoalRunner runner, int ticksLeft) {
            this.runner = runner;
            this.ticksLeft = ticksLeft;
        }
    }

    public GoalRunTable(AbilityRegistry registry, GoalRunStore store, RemembersPlaces remembers, ControlLoop loop,
                        PlayerControlHandover handover) {
        this(registry, store, remembers, loop, handover,
                new DeathRecovery(new TaskEventLog()), DeathRecoveryActions.NONE);
    }

    public GoalRunTable(AbilityRegistry registry, GoalRunStore store, RemembersPlaces remembers, ControlLoop loop,
                        PlayerControlHandover handover, DeathRecovery deathRecovery,
                        DeathRecoveryActions deathActions) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.store = Objects.requireNonNull(store, "store");
        this.detachedPlaceholder = Objects.requireNonNull(remembers, "remembers");
        this.places = remembers;
        this.loop = Objects.requireNonNull(loop, "loop");
        this.handover = Objects.requireNonNull(handover, "handover");
        this.deathRecovery = Objects.requireNonNull(deathRecovery, "deathRecovery");
        this.deathActions = Objects.requireNonNull(deathActions, "deathActions");
    }

    /** 控制循环看到角色死亡的第一刻把现场事实交到这里：挂一次死亡恢复决策，同一个死亡过程只挂一次。 */
    public void characterDied(DeathFacts facts, boolean connectionAlive) {
        deathRecovery.onDeath(facts, connectionAlive);
    }

    /**
     * 还死着的每一刻：普通世界挂着的死亡决策到点没人回答，就像真人那样直接点重生
     * （掉的东西五分钟就消失，等不起 LLM 想一轮）。
     */
    public void stillDead(long gameTick) {
        if (!deathRecovery.autoRespawnDue(gameTick)) return;
        long id = deathRecovery.decisionRun().map(GoalRun::id).orElseThrow();
        DeathRecovery.Choice choice = deathRecovery.answer(id, "respawn");
        deathRecovery.applied(choice, deathActions.requestRespawn(), true);
    }

    /**
     * 控制循环说主任务被临时任务带离原地、停在了半路：把这个目标挂成暂停，事件流发一条"暂停"，
     * LLM 才知道要看现场、决定接着做还是换办法（原先目标一直显示在跑，身体却停着，没人知道）。
     */
    public void mainParked(String why) {
        if (mainRunId == -1) return;
        GoalRunner runner = runners.get(mainRunId);
        if (runner == null || runner.run().state() != GoalRunState.RUNNING) return;
        // 停在半路的主任务没人推进，"先到安全处再停"的收尾走不完：已经叫过取消的当场按取消收掉，
        // 其余直接挂暂停，不等收尾（原先走先收尾再暂停，目标一直显示在跑、暂停事件发不出来）。
        if (runner.cancelPending()) {
            loop.endMainTask(CloseReason.CANCELLED);
            mainRunId = -1;
            return;
        }
        // 为什么停、离原来的岗位几格、停在哪写进这条目标：暂停事件和目标此刻在做什么都带上，LLM 不必猜是不是游戏重连了。
        runner.run().noteWhyPaused(why);
        runner.pauseParked();
    }

    /** 死亡过程结束（重生或以别的方式回到活体）：本轮死亡决策了结，下次死亡再挂新的。 */
    public void characterAliveAgain() {
        deathRecovery.backAlive();
    }

    /**
     * 进一个世界：记地点指到这个世界的世界记忆，存储换成这个世界的存盘，再把上次没结束的目标读回来，
     * 全部恢复为暂停，等 LLM 明确解除暂停才接着做。换世界是整份现场丢弃重建，进之前先离开上一个世界。
     */
    public void enterWorld(RemembersPlaces worldPlaces, GoalRunStore worldStore) {
        this.places = Objects.requireNonNull(worldPlaces, "worldPlaces");
        this.store = Objects.requireNonNull(worldStore, "worldStore");
        restore();
    }

    /**
     * 离开世界（退出到标题、断线、换世界）：每个没结束的目标停手并存成暂停，控制循环撤下主任务、
     * 临时任务按"角色不在了"收尾；表清空，记地点摘回占位。下次进同一个世界时从存盘恢复，和重启游戏是同一回事。
     */
    public void leaveWorld() {
        for (GoalRunner runner : runners.values()) {
            if (!runner.run().unfinished()) continue;
            try {
                // 插一下和旁路只读目标不跨世界：按角色离开收尾，不存成暂停等下次进世界恢复。
                if (cutInIds.contains(runner.run().id()) || asideIds.contains(runner.run().id())) {
                    runner.close(CloseReason.PLAYER_GONE);
                    continue;
                }
                runner.leaveWorld();
            } catch (RuntimeException failure) {
                // 一个目标停手时出错不能拦住其余目标存盘：记下来，接着处理下一个。
                LOG.warn("目标 {} 随角色离开世界停手时出错", runner.run().id(), failure);
            }
        }
        loop.leaveWorld();
        runners.clear();
        requests.clear();
        playId = UUID.randomUUID().toString();
        cutInIds.clear();
        asideRuns.clear();
        asideIds.clear();
        mainRunId = -1;
        deathRecovery.forget();
        places = detachedPlaceholder;
    }

    /**
     * 下达一个目标。请求键已经下达过、那个目标还查得到时，不再新开，返回原来那个。
     *
     * @param requestKey 网络重试用的幂等键；可以为 null
     */
    public Launch launch(Goal goal, String requestKey) {
        return launch(goal, requestKey, null);
    }

    /** 先决定能否接手，再分配编号和写存盘；冲突时不能留下未执行的目标。 */
    public Launch launch(Goal goal, String requestKey, MainGoalReplacement replace) {
        if (requestKey != null) {
            // 内部直接下达也沿用同一份受理记录，不能因旧结果回收而再次动手。
            GoalRequests.Acceptance result = requests.apply(requestKey, List.of(goal, Optional.ofNullable(replace)),
                    () -> launch(goal, null, replace).runner().run().id(), true);
            return new Launch(require(result.id()), result.repeated());
        }
        boolean cutting = cutsIn(goal);
        if (cutting && replace != null) throw new WrongGoalRunState("插一下不会替换主目标，去掉 replace");
        if (!cutting) prepareMain(replace);
        GoalRunner runner = GoalRunner.launch(goal, registry, store, relay);
        long id = runner.run().id();
        runners.put(id, runner);
        if (cutting) {
            cutIn(runner);
            LOG.info("目标 {} 下达了：能力 {}（插一下）", id, goal.ability());
        } else {
            makeMain(runner);
            LOG.info("目标 {} 下达了：能力 {}（主目标）", id, goal.ability());
        }
        dropOldFinished();
        return new Launch(runner, false);
    }

    // 执行方式问能力这一次怎么跑：同一个能力按参数有的插一下、有的换主目标（公屏说一句话插一下，对生物说话换主目标）。
    private boolean cutsIn(Goal goal) {
        return registry.find(goal.ability()).map(module -> module.modeFor(goal) == ExecutionMode.CUTS_IN).orElse(false);
    }

    // 插一下：排进控制循环的队，不替换主目标。人按 F8 拿着角色时不抢；排满了不收。都如实收场，LLM 看结果就知道没做。
    private void cutIn(GoalRunner runner) {
        cutInIds.add(runner.run().id());
        if (handover.humanTookOver()) {
            runner.giveUp(notNow("人在操作角色（按过 F8），这会儿不做"));
            return;
        }
        if (!loop.cutIn(runner, runner::giveUp)) {
            runner.giveUp(notNow("前面还排着 " + ControlLoop.CUT_IN_QUEUE + " 件插一下的事，等它们做完再下"));
            return;
        }
        handover.requestControl();
    }

    private static TaskResult notNow(String why) {
        return TaskResult.failed(why + "，这件插一下的事没做", Problem.of(Problem.Kind.WRONG_TIME, why));
    }

    /**
     * 不控制角色的目标（只读分析、只改记忆）：先当场同步推进几刻，计时器、记地点这类立即可结的目标
     * 当场返回终态；若仍在运行（例如机器查看发包等服务端 ME 网汇总回包，必须交回渲染线程让网络收包），
     * 则挂入异步旁路表由 {@link #tickAside(TickContext)} 随真实游戏刻逐刻推进，不强行在单刻内取消。
     */
    public GoalRun runAside(Goal goal, TickContext context) {
        GoalRunner runner = GoalRunner.launch(goal, registry, store, relay);
        long id = runner.run().id();
        runners.put(id, runner);
        asideIds.add(id);
        runner.start(context);
        for (int i = 0; i < ASIDE_SYNC_TICKS && runner.run().state() == GoalRunState.RUNNING; i++) {
            if (runner.tick(context) instanceof TickResult.Finished) {
                runner.close(CloseReason.FINISHED);
            }
        }
        if (runner.run().state() == GoalRunState.RUNNING) {
            asideRuns.add(new AsideRun(runner, ASIDE_REAL_TICK_LIMIT));
            return runner.run();
        }
        if (runner.run().unfinished()) {
            runner.close(CloseReason.CANCELLED);
        }
        asideIds.remove(id);
        dropOldFinished();
        return runner.run();
    }

    /**
     * 每真实游戏刻推进所有等待跨刻完成的不控制角色旁路目标（如等待服务端 ME 网汇总回包的机器查看）。
     * 在客户端主线程每刻调用，不抢占角色控制权，也不受主任务或玩家接管影响。
     */
    public void tickAside(TickContext context) {
        if (asideRuns.isEmpty()) return;
        boolean finishedAny = false;
        Iterator<AsideRun> iterator = asideRuns.iterator();
        while (iterator.hasNext()) {
            AsideRun entry = iterator.next();
            GoalRunner runner = entry.runner;
            if (!runner.run().unfinished()) {
                asideIds.remove(runner.run().id());
                iterator.remove();
                finishedAny = true;
                continue;
            }
            if (runner.run().state() != GoalRunState.RUNNING) {
                runner.close(CloseReason.CANCELLED);
                asideIds.remove(runner.run().id());
                iterator.remove();
                finishedAny = true;
                continue;
            }
            if (runner.tick(context) instanceof TickResult.Finished) {
                runner.close(CloseReason.FINISHED);
                asideIds.remove(runner.run().id());
                iterator.remove();
                finishedAny = true;
            } else if (--entry.ticksLeft <= 0 || runner.run().state() != GoalRunState.RUNNING) {
                runner.close(CloseReason.CANCELLED);
                asideIds.remove(runner.run().id());
                iterator.remove();
                finishedAny = true;
            }
        }
        if (finishedAny) dropOldFinished();
    }

    /**
     * 在客户端主线程取消指定异步旁路目标并将其从旁路轮询表移除，防止调用方超时或中断后残留孤儿任务。
     * 若目标在取消前恰好已自然落定，直接返回其当前终态记录，不覆写既有结果。
     */
    public Optional<GoalRun> cancelAside(long id) {
        boolean removed = false;
        Iterator<AsideRun> iterator = asideRuns.iterator();
        while (iterator.hasNext()) {
            AsideRun entry = iterator.next();
            if (entry.runner.run().id() != id) continue;
            iterator.remove();
            asideIds.remove(id);
            removed = true;
            if (entry.runner.run().unfinished()) {
                entry.runner.close(CloseReason.CANCELLED);
            }
            break;
        }
        if (removed) dropOldFinished();
        return find(id);
    }

    /** 这个目标此刻在做什么的一句话；已经结束时为空。
     *  自动化还没拿到控制权时如实说明在等交接，不把"卡在第 0 步"呈现成正在推进。 */
    public Optional<String> doing(long id) {
        if (deathRecovery.owns(id)) {
            // 死亡恢复决策的编号不在 runners 表里：和按编号查目标一样先认领，返回决策的说明。
            // answer 成功后同一次工具调用还会回来查视图，这里漏特判会把已经成功的回答污染成"编号不存在"。
            return Optional.of(deathRecovery.describe());
        }
        GoalRunner runner = runners.get(id);
        if (runner == null) {
            // 表里没有、存盘里还有：角色离开世界时停成暂停的那条（实机 10-16 角色死亡退出后，
            // 查询答"没有编号"，对面的任务台账永远等不到这条目标的下文）。照实回答它停在哪。
            return storedRun(id).map(this::storedRunDoing);
        }
        if (!runner.run().unfinished()) return Optional.empty();
        String describe = runner.describe();
        // 主目标在推进中却轮不到它：生存需求的临时任务（夜里自保、睡觉这类）占着身体，目标要等它做完。
        // 这个事实不说明，对面会把"等天亮"当成卡死，反复取消重下——临时任务不随换活退场，重下还是一样。
        if (runner.run().state() == GoalRunState.RUNNING && id == mainRunId) {
            Task cutting = loop.cutInRunning();
            if (cutting != null) {
                return Optional.of("先做插一下的「" + cutting.describe() + "」，几秒后从原地接着推进：" + describe);
            }
            Task occupying = loop.occupyingTemporaryTask();
            if (occupying != null) {
                return Optional.of("生存需求的临时任务「" + occupying.describe() + "」占着角色，"
                        + "这条目标要等它做完才接着推进：" + describe);
            }
        }
        if (runner.run().state() == GoalRunState.RUNNING && !handover.automationOwnsControls()) {
            // 人按 F8 收回了角色：只能等人交回，重新下达也抢不回来，如实说清，免得 LLM 反复下达。
            if (handover.humanTookOver()) {
                return Optional.of("角色在玩家手上（按过 F8），玩家再按 F8 交回之前不会推进：" + describe);
            }
            return Optional.of("等待控制权交接（下一刻生效）：" + describe);
        }
        return Optional.of(describe);
    }

    /**
     * 没有主目标时角色此刻在做什么：生存需求的临时任务占着身体（闲着被打了在自卫、饿了在吃饭）就写明
     * 是哪件临时任务；它做完弹出后又为空。observe(self) 没有主目标时用它代替"空闲"，
     * 对面才不用靠事件流猜角色为什么在跑动、战斗。
     */
    public Optional<String> occupiedByTemporaryTask() {
        return temporaryTaskDoing().map(GoalRunTable::occupiedWithoutMainGoal);
    }

    /**
     * 此刻占着身体的生存需求临时任务自己的一句话（例如"自卫：正在打僵尸"）；没有为空。
     * 不管有没有主目标都照实给，调用方自己决定怎么说。
     */
    public Optional<String> temporaryTaskDoing() {
        Task occupying = loop.occupyingTemporaryTask();
        return occupying == null ? Optional.empty() : Optional.of(occupying.describe());
    }

    /** 没有主目标、身体被临时任务占着时 doing 的一句话：先说被谁占着，再说清没有在做的目标。 */
    private static String occupiedWithoutMainGoal(String temporaryTask) {
        return "生存需求的临时任务「" + temporaryTask + "」占着身体，没有在做的目标";
    }

    // 存盘里的目标在做什么：它随角色离开世界停成暂停，没有推进器，说明就说到这里。
    private String storedRunDoing(GoalRun run) {
        String purpose = run.goal().purpose();
        return "随角色离开世界，停在暂停（进这个世界时会恢复）：" + run.goal().ability()
                + (purpose == null || purpose.isBlank() ? "" : "（" + purpose + "）");
    }

    /**
     * 重启后读回还没结束的目标，全部恢复为暂停，等 LLM 明确解除暂停才接着做。
     * sequence 里某一步自己的记录不单独恢复：整个 sequence 解除暂停后会找到它接着用。
     */
    public void restore() {
        for (GoalRun run : store.unfinished()) {
            if (run.parentRunId() == GoalRun.NO_PARENT && !runners.containsKey(run.id())) {
                runners.put(run.id(), GoalRunner.restore(run, registry, store, relay));
            }
        }
    }

    /** 只在角色还在努力停稳时报告收尾意图，终态直接看实际结果。 */
    public Optional<GoalWindDown.Ending> stoppingFor(long id) {
        GoalRunner runner = runners.get(id);
        if (runner == null || !runner.run().unfinished() || !runner.windingDown()) return Optional.empty();
        return Optional.of(runner.stoppingFor());
    }

    /** 现在作为主任务的目标；没有主任务，或者它已经结束时为空。observe(self) 用它说"手上在做什么"。 */
    public Optional<GoalRun> mainGoal() {
        GoalRunner runner = runners.get(mainRunId);
        return runner == null || !runner.run().unfinished() ? Optional.empty() : Optional.of(runner.run());
    }

    /** 此刻控制着角色动手的目标与当前步骤能力；生存需求临时任务占着身体或没有在跑的目标时为空。 */
    public record ActiveGoal(long goalRunId, String ability) {}

    /**
     * 查此刻动手的是哪条目标、哪个能力：若生存需求的临时任务正占着身体，返回空（事件不挂目标）；
     * 若插一下目标正在推进，返回插一下的编号与能力；否则若主目标正在推进，返回主目标编号与当前步骤能力。
     */
    public Optional<ActiveGoal> activeGoal() {
        if (loop.occupyingTemporaryTask() != null) return Optional.empty();
        if (loop.cutInRunning() instanceof GoalRunner cutting && cutting.run().unfinished()) {
            return Optional.of(new ActiveGoal(cutting.run().id(), cutting.activeAbility()));
        }
        GoalRunner runner = runners.get(mainRunId);
        if (runner != null && runner.run().state() == GoalRunState.RUNNING) {
            return Optional.of(new ActiveGoal(runner.run().id(), runner.activeAbility()));
        }
        return Optional.empty();
    }

    /** 按编号查目标运行；不在表里时到存盘里找（角色离开世界时停成暂停的那几条），都没有才为空。
     *  挂着的死亡恢复决策也按编号查得到。 */
    public Optional<GoalRun> find(long id) {
        if (deathRecovery.owns(id)) {
            return deathRecovery.decisionRun();
        }
        GoalRunner runner = runners.get(id);
        if (runner != null) {
            return Optional.of(runner.run());
        }
        return storedRun(id);
    }

    // 表里没有的目标从存盘里找：离开世界时停成暂停、下次进这个世界恢复的那几条。
    private Optional<GoalRun> storedRun(long id) {
        return store.unfinished().stream().filter(run -> run.id() == id).findFirst();
    }

    /** 这个目标此刻在等的问题（sequence 时是正在跑的那一步的问题）；不在等回答时为空。死亡恢复的问题也从这里看。 */
    public Optional<Question> pendingQuestion(long id) {
        if (deathRecovery.owns(id)) {
            return Optional.ofNullable(deathRecovery.pendingQuestion());
        }
        GoalRunner runner = runners.get(id);
        if (runner == null) {
            return storedRun(id).map(run -> run.question()).filter(Objects::nonNull);
        }
        return Optional.ofNullable(runner.pendingQuestion());
    }

    /** 表里的目标运行，最近下达的在前；挂着死亡恢复决策时它排在最前面。 */
    public List<GoalRun> recent() {
        List<GoalRun> runs = new ArrayList<>();
        for (GoalRunner runner : runners.values()) {
            runs.add(runner.run());
        }
        Collections.reverse(runs);
        // 挂着的死亡恢复决策排在最前面：它是此刻最要紧、最该回答的一条。
        deathRecovery.decisionRun().ifPresent(first -> runs.add(0, first));
        return runs;
    }

    /** 暂停：手上的动作停下、松开按键，目标原地不动；生存需求照常处理（被打了照样还手）。 */
    public void pause(long id) {
        requireNotDeathDecision(id);
        GoalRunner runner = require(id);
        if (cutInIds.contains(id)) {
            throw new WrongGoalRunState("目标 " + id + " 是插一下的事，做完就结束，不能暂停；要停用 cancel");
        }
        GoalRunState state = runner.run().state();
        if (state != GoalRunState.RUNNING && state != GoalRunState.AWAITING_ANSWER) {
            throw new WrongGoalRunState("目标 " + id + " 现在是 " + state + "，不能暂停");
        }
        runner.pauseGoal();
    }

    /** 原地继续手上的事，或在空闲时接回存盘目标。 */
    public void resume(long id) {
        resume(id, null);
    }

    /** 恢复存盘目标也会占用身体，先核对当前主目标，不能把恢复当作隐式替换。 */
    public void resume(long id, MainGoalReplacement replace) {
        requireNotDeathDecision(id);
        GoalRunner runner = require(id);
        // 还在先落地再暂停的路上又叫恢复：不停了，照原样接着做；等着取消的不收回。
        if (replace != null && mainRunId == id) throw new WrongGoalRunState("恢复手上的目标不用 replace");
        if (runner.windingDown() && runner.run().state() == GoalRunState.RUNNING) {
            try {
                runner.keepGoing();
                requests.release(id);
            } catch (IllegalStateException cancelling) {
                throw new WrongGoalRunState("目标 " + id + " 正在先到安全的地方再取消，取消说了就算");
            }
            return;
        }
        if (runner.run().state() != GoalRunState.PAUSED) {
            throw new WrongGoalRunState("目标 " + id + " 现在是 " + runner.run().state() + "，不在暂停");
        }
        if (mainRunId != id) prepareMain(replace);
        runner.resumeGoal();
        requests.release(id);
        // 主任务被临时任务带离原地后停在半路：恢复就是让它从新地点接着做。
        if (mainRunId == id) loop.unparkMain();
        if (mainRunId != id) {
            makeMain(runner);
        } else {
            // 已经是主任务也要请求：恢复是一次明确的下达；人按 F8 收回了角色时请求不生效，由输入层把关。
            handover.requestControl();
        }
    }

    /** 取消：正在跑的任务按"被取消"收尾，已经发生的变化如实记进结果。 */
    public void cancel(long id) {
        requireNotDeathDecision(id);
        GoalRunner runner = require(id);
        if (!runner.run().unfinished()) {
            throw new WrongGoalRunState("目标 " + id + " 已经结束");
        }
        if (mainRunId == id) {
            // 手上的任务此刻停下不安全（飞着、开着车）：先收尾，停稳了它自己按取消结束，控制循环照常把它收掉。
            if (runner.cancelAfterSafeStop()) {
                return;
            }
            // 是主任务：经控制循环收尾，它会连同压在上面等它的位置一起清掉。
            loop.endMainTask(CloseReason.CANCELLED);
            mainRunId = -1;
        } else {
            asideRuns.removeIf(entry -> entry.runner.run().id() == id);
            asideIds.remove(id);
            runner.close(CloseReason.CANCELLED);
        }
    }

    /**
     * 回答目标挂起的问题。
     *
     * @param optionId 所选回答的编号，必须是问题给出的选项之一
     */
    public void answer(long id, String optionId) {
        if (id < 0) {
            // 负数编号是死亡恢复决策的数域：不管本轮决策还挂着没有，回答都先走死亡恢复这边，
            // 决策已了结的迟到答复才能得到"本轮已了结"的明确回话，而不是被当成编号不存在。
            applyDeathChoice(deathRecovery.answer(id, optionId));
            return;
        }
        GoalRunner runner = require(id);
        Question question = runner.pendingQuestion();
        if (question == null) {
            throw new WrongGoalRunState("目标 " + id + " 没有在等回答");
        }
        if (question.options().stream().noneMatch(option -> option.id().equals(optionId))) {
            throw new WrongGoalRunState("问题没有编号为 " + optionId + " 的回答，可选："
                    + String.join("、", question.options().stream().map(Question.Option::id).toList()));
        }
        runner.answer(optionId);
    }

    /**
     * 执行死亡恢复的回答：重生与观战经原生动作发请求，发不出去就把同一个问题重新挂上，不吞答复；
     * 取消目标就地收尾主任务（当前目标），死亡屏幕留给人。发出去或取消了，本轮决策就地了结。
     */
    private void applyDeathChoice(DeathRecovery.Choice choice) {
        switch (choice) {
            case RESPAWN -> deathRecovery.applied(choice, deathActions.requestRespawn());
            case SPECTATE -> deathRecovery.applied(choice, deathActions.requestSpectate());
            case CANCEL_GOAL -> {
                if (mainRunId != -1) {
                    // 是主任务：经控制循环收尾，它会连同压在上面等它的位置一起清掉。
                    loop.endMainTask(CloseReason.CANCELLED);
                    mainRunId = -1;
                }
                deathRecovery.applied(choice, true);
            }
        }
    }

    /** 死亡恢复的记录只能用 answer 回答：暂停、恢复、取消对它都不适用，如实说清。 */
    private void requireNotDeathDecision(long id) {
        if (deathRecovery.owns(id)) {
            throw new WrongGoalRunState("死亡恢复决策只用 answer 回答");
        }
    }

    // 下达和恢复都在游戏线程核对当时看到的那件事。等回答、停在半路也仍是手上的事。
    private void prepareMain(MainGoalReplacement replace) {
        GoalRun current = mainGoal().orElse(null);
        if (replace == null) {
            if (current == null) return;
            throw conflict("仍保留主目标 " + current.id() + "，新目标未执行；换活请先核对主目标");
        }
        if (!replace.matches(current)) {
            throw conflict("主目标已经变化，新目标未执行；重新查看手上的事");
        }
        GoalRunner previous = runners.get(current.id());
        // 飞行或驾驶中不能直接换手。不把新动作留下排队，停稳后交回新的现场。
        if (previous.windingDown()) throw conflict("主目标正在安全收尾，新目标未执行");
        if (previous.cancelAfterSafeStop()) {
            throw conflict("主目标已开始安全收尾，新目标未执行；停稳后再决定");
        }
    }

    /** 在游戏线程核对角色现场，拒绝把上次进世界时的决定交给现在的角色。 */
    public void checkPlay(String expected) {
        if (expected != null && !playId.equals(expected)) {
            throw conflict("角色现场已经变化，本次操作未执行；重新查看手上的事");
        }
    }

    // 记录冲突当时的事实，网络线程不再回读可能已经变了的主目标。
    private MainGoalConflict conflict(String message) {
        return new MainGoalConflict(message, playId, mainGoal()
                .map(run -> new MainGoalReplacement(run.id(), run.revision())).orElse(null));
    }

    /** 当前行动与请求的换活条件不符；调用方需要重新观察，不能原样排队重放。 */
    public static final class MainGoalConflict extends RuntimeException {
        public final String playId;
        public final MainGoalReplacement current;

        private MainGoalConflict(String message, String playId, MainGoalReplacement current) {
            super(message);
            this.playId = playId;
            this.current = current;
        }
    }

    private void makeMain(GoalRunner runner) {
        loop.setMainTask(runner);
        mainRunId = runner.run().id();
        // 成为决定角色在做什么的那一方，就向输入层请求控制权；人类 F8 抢回后不立刻抢回，
        // 这里就是"下一个目标下达或恢复时才再次请求"的那个时机。
        handover.requestControl();
    }

    private GoalRunner require(long id) {
        GoalRunner runner = runners.get(id);
        if (runner == null) throw new UnknownGoalRun(id);
        return runner;
    }

    private void dropOldFinished() {
        long finished = runners.values().stream().filter(runner -> !runner.run().unfinished()).count();
        Iterator<GoalRunner> iterator = runners.values().iterator();
        while (finished > KEPT_FINISHED && iterator.hasNext()) {
            GoalRun run = iterator.next().run();
            if (!run.unfinished()) {
                cutInIds.remove(run.id());
                iterator.remove();
                finished--;
            }
        }
    }

    /**
     * 一次下达的结果。
     *
     * @param runner   推进这个目标的目标推进器
     * @param repeated 同一个请求键之前已经下达过，这次没有新开，返回的是原来那个
     */
    public record Launch(GoalRunner runner, boolean repeated) {}

    /** 死亡恢复的原生动作：重生与观战的请求从这里发出去；启动时接上，测试给替身。 */
    private final DeathRecoveryActions deathActions;

    /** 编号不在表里：不存在，或者结束太久已经不保留。 */
    public static final class UnknownGoalRun extends RuntimeException {
        public UnknownGoalRun(long id) {
            super("没有编号为 " + id + " 的目标");
        }
    }

    /** 这个操作不适用于目标现在的处境，例如对已经结束的目标取消、对没在等回答的目标回答。 */
    public static final class WrongGoalRunState extends RuntimeException {
        public WrongGoalRunState(String message) {
            super(message);
        }
    }
}
