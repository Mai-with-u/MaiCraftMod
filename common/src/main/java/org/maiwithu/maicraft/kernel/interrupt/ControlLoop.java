// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.interrupt;

import org.maiwithu.maicraft.game.player.DeathFacts;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.event.TaskEvent;
import org.maiwithu.maicraft.kernel.event.TaskEventSink;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.CloseReason;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.KeepsTempTaskFacts;
import org.maiwithu.maicraft.kernel.task.Task;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TickResult;
import org.maiwithu.maicraft.kernel.task.Urgency;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 控制循环：每刻决定角色听谁的，并推进那个任务一刻。
 *
 * <p>角色同一时刻只听一个任务。栈底是主任务，上面是生存需求插进来的临时任务；临时任务做完就弹出，
 * 被打断的任务从原地接着做（不会再 start），它的进度跟踪也因为没有被推进而天然不计时。
 * 每一层都经子任务运行器推进：任务抛异常变成程序错误的结果，不会把控制循环一起带崩。
 *
 * <p>每刻的顺序：
 * <ol>
 *   <li>逐个问各生存需求此刻有多急（不需要处理的返回 null，不参与）；</li>
 *   <li>问手上的任务此刻能不能被打断；</li>
 *   <li>按打断规则挑出最急又能插进来的需求：能插就先暂停手上的任务、创建并推进它的临时任务；
 *       不能插就忍住，手上的任务照常推进，被按住的需求留给调用方去提醒；</li>
 *   <li>被推进的任务这一刻走到了结局，就收尾并弹出，下一刻轮到栈里下面的任务恢复。</li>
 * </ol>
 *
 * <p>同样急的几个需求按登记顺序，先登记的先插。某个需求自己的临时任务还在栈里（正在推进或等着恢复）时，
 * 不再为它创建新的临时任务——它的事已经有人在办了。临时任务没做成而处境没有更急时，
 * 这个需求先缓一阵再插：自救没成功就每刻重来一遍，只会让主任务永远动不了，也解决不了问题。
 * 主任务被临时任务停在了半路时只等生存需求先救命，活不接着干，等 LLM 明确换活或解除暂停。
 *
 * <p>不急（SOON）的需求碰上一直停下不安全的任务（飞着、开着车，连着两秒以上）时不干等：先叫手上的任务到安全的地方
 * （就近落地、刹停），它停稳了能打断了，需求照常插进来；收尾期间需求没了或缓成 LATER，就叫它照原样接着做。
 * 一会儿就过去的停不下（坐下、迈上船沿、悬空放一格）照常等它自己过去。
 *
 * <p>临时任务之间也分先后：正在办的临时任务只让给更急的需求，同样急时只让给登记在它前面的需求。
 * 自卫打到一半不会被"天黑了"抢去找床（实机这样被僵尸追着打死）；反过来找床时挨打照样先自卫。
 *
 * <p>主任务可以把生存需求关掉，关的程度有两档：许可写 survival_needs=off 时只关起居类的
 * （吃饭、睡觉、补光、捡回遗物），对眼前危险的反应（自卫、换气、脱险）照插，角色能把手里的一件事
 * 干完又不至于干活干到淹死；寻死这类任务自己声明时一个生存需求都不插。换主任务时按新的主任务算：
 * 新主任务关掉起居类需求时，已经在跑的起居类临时任务立即让位收场。
 *
 * <p>LLM 下达的插一下（看着人蹲几下、点个头）也从这里进来：它排在需求表最后，按同一套打断规则插到栈顶，
 * 做完弹出，主任务从原地接着做；它在做时只让立刻要处理的急事打断，不发临时任务事件，结果不并进主任务。
 */
public final class ControlLoop {
    private static final Logger LOG = LoggerFactory.getLogger(ControlLoop.class);

    /** 手上的任务连着停下不安全多久（刻），不急的需求才叫它先到安全的地方：两秒，一会儿就过去的不打扰。 */
    static final long ASK_SAFE_STOP_AFTER_TICKS = 40;
    /**
     * 不要起居打断的主任务刚结束或取消后，给上层思考下一条指令留出的交接窗口（刻）：二十秒内不在目标间隙抢着发起备床、弄吃的，
     * 免得下一条不许起居打断的目标一到又当场中止；新目标允许起居打断或窗口到期后立即恢复。
     */
    static final long ROUTINE_OFF_HANDOFF_TICKS = 20L * 20;

    /** 插一下最多排几件：再多就是一口气下得太多，前面的还没做完。 */
    public static final int CUT_IN_QUEUE = CutIns.MAX_QUEUED;

    private final List<SurvivalNeed> needs;
    /** 插一下的排队：挂在需求表最后，和生存需求用同一套打断规则；插进来以后只让立刻的需求打断。 */
    private final CutIns cutIns = new CutIns();
    /** 角色死亡这类循环自身的处境变化从这里告诉宿主。 */
    private final TaskEventSink events;
    /** 死亡决策的挂载对象：停摆的第一刻把死亡事实交给它去挂「死亡恢复」问题。 */
    private final DeathDecisionHost deathDecisions;
    /** 上一刻是否已在死亡停摆里；只在本刻刚看到死亡时收尾插着的任务、发一次事件。 */
    private boolean waitingRespawn;
    /** 本次死亡停摆是否真的向决策宿主挂出了死亡恢复问题（立即重生模式下不挂出）。 */
    private boolean deathDecisionPosted;
    /** 上一刻看到的重生次数；还没看过为 -1。 */
    private long seenRespawns = -1;
    /** 最近一次推进看到的游戏刻，取消主任务计算交接窗口用。 */
    private long lastGameTick = Long.MIN_VALUE;
    /** 不要起居打断的主任务刚收尾后暂缓起居打断到哪一刻；未处于交接窗口时为 Long.MIN_VALUE。 */
    private long routineOffHoldUntil = Long.MIN_VALUE;
    /** 主任务被停在半路时的一句话说明；没被停过为 null。 */
    private String parkedWhere;
    /** 从底到顶的运行栈；最底是主任务，上面是插进来的临时任务。只在客户端线程读写。 */
    private final List<LoopFrame> stack = new ArrayList<>();
    /** 临时任务没做成的需求在等着再试：没到时间、处境也没更急就先不插。 */
    private final NeedRetries retries = new NeedRetries();
    /** 判断时抛过异常的需求；同一个需求的异常只记一次日志，免得每刻刷屏。 */
    private final Set<SurvivalNeed> brokenNeeds = new HashSet<>();
    /** 本刻问到的手上任务能不能打断；本刻没问（手上没任务、停在半路、等重生）时为 null。只给面板看。 */
    private Interruptibility askedInterruptibility;
    /** 本刻想插进来、却被打断规则按住或正等着再试的需求；没有时为 null。只给面板看。 */
    private HeldBackNeed heldBackNeed;
    /** 上一次推进的是哪个任务：换了一件事做时先叫换手收尾。 */
    private Task lastAdvanced;
    /** 换一件事做、新的那件推进之前叫一次（关掉上一件留下的界面）；没接为空操作。 */
    private Consumer<TickContext> onSwitch = context -> {};

    /**
     * 换一件事做（插进临时任务、做完回到下面那件、换了主任务）时、新的那件推进之前叫一次：
     * 生产里关掉上一件留下的工作台、过滤器界面，像人先按 Esc 再干别的。
     */
    public void onTaskSwitch(Consumer<TickContext> hook) {
        this.onSwitch = Objects.requireNonNull(hook, "hook");
    }

    /** 各生存需求在启动时登记一次；顺序决定同样急时谁先插进来。 */
    public ControlLoop(List<SurvivalNeed> needs) {
        this(needs, TaskEventSink.NONE);
    }

    /** 按登记顺序列出控制循环里的生存需求（末尾是插一下的排队）：总装用它核对清单登记的顺序没接错。 */
    public List<SurvivalNeed> needs() {
        return needs;
    }

    /**
     * @param events 角色死亡这类循环自身的处境变化从这里告诉宿主；测试没接事件流时用空实现。
     */
    public ControlLoop(List<SurvivalNeed> needs, TaskEventSink events) {
        this(needs, events, DeathDecisionHost.NONE);
    }

    /**
     * @param events         角色死亡这类循环自身的处境变化从这里告诉宿主；测试没接事件流时用空实现。
     * @param deathDecisions 死亡决策的挂载对象；没接时死亡照常停摆，只是不挂「死亡恢复」问题。
     */
    public ControlLoop(List<SurvivalNeed> needs, TaskEventSink events, DeathDecisionHost deathDecisions) {
        List<SurvivalNeed> all = new ArrayList<>(needs);
        all.add(cutIns);
        this.needs = List.copyOf(all);
        this.events = Objects.requireNonNull(events, "events");
        this.deathDecisions = Objects.requireNonNull(deathDecisions, "deathDecisions");
    }

    /**
     * 换主任务：LLM 派了新活时调用。旧的主任务按"被替换"收尾，返回它交代的结果（没有旧主任务时为 null），
     * 调用方把它记进任务存储，已经发生的事不会因为换活而消失。新主任务的许可写了 survival_needs=off 时，
     * 已经在跑的起居类临时任务立即让位收场，不然它会一直占着身体，新主目标在队列里永远动不了。
     * 新的主任务在第一次被推进时才 start。
     */
    public TaskResult setMainTask(Task task) {
        Objects.requireNonNull(task, "task");
        TaskResult replaced = endMain(CloseReason.REPLACED, false);
        // 新主任务已经接手，旧主任务留下的起居交接窗口作废，完全听新主任务自己的许可。
        routineOffHoldUntil = Long.MIN_VALUE;
        rouseOccupying();
        stack.add(0, new LoopFrame(task, null, null));
        closeRoutineTempTasks();
        return replaced;
    }

    /**
     * 插一下：LLM 下达的、几秒做完的控制角色的事排进队尾，不替换主任务。轮到它、手上的事腾得出身子时
     * 压到栈顶做完弹出；3 秒腾不出身子、角色不在了，经 giveUp 交代为什么没做。排满了不收，回 false。
     */
    public boolean cutIn(Task task, Consumer<TaskResult> giveUp) {
        return cutIns.offer(task, giveUp);
    }

    /** 此刻在做（或被立刻的急事压着等恢复）的插一下；没有时为 null。查询端据此说清主目标为什么停了几秒。 */
    public Task cutInRunning() {
        for (LoopFrame frame : stack) {
            if (frame.from == cutIns) return frame.task;
        }
        return null;
    }

    /**
     * 结束主任务（LLM 取消、角色离开世界）：按给定原因收尾并返回它交代的结果；没有主任务时为 null。
     * 已经插进来的临时任务不受影响。LLM 取消了一条不要起居打断的主任务时，同样留出交接窗口等下一条指令。
     */
    public TaskResult endMainTask(CloseReason reason) {
        TaskResult ended = endMain(reason, reason == CloseReason.CANCELLED);
        rouseOccupying();
        return ended;
    }

    /**
     * 角色离开世界：插着的临时任务按"角色不在了"收尾弹出；主任务只从循环里撤下、不替它收尾——
     * 目标运行表已经让它停手并存成暂停，下次进这个世界时恢复。之前缓着的需求与停在半路的说明一并清掉。
     */
    public void leaveWorld() {
        for (int i = stack.size() - 1; i >= 0; i--) {
            LoopFrame frame = stack.remove(i);
            if (frame.from != null) {
                reportTempClosedEarly(frame, frame.close(CloseReason.PLAYER_GONE), "角色不在了");
            }
        }
        cutIns.dropAll("角色不在了");
        retries.clearWaits();
        brokenNeeds.clear();
        parkedWhere = null;
        waitingRespawn = false;
        deathDecisionPosted = false;
        lastGameTick = Long.MIN_VALUE;
        routineOffHoldUntil = Long.MIN_VALUE;
    }

    /**
     * 新主任务不要起居打断（许可写 survival_needs=off）时，栈上已经在跑或等着恢复的起居类临时任务
     * 立即按"主任务不要起居打断"收场弹出，把身体还给主任务；插入过滤只管以后插不插，管不到已经在栈上的。
     * 对眼前危险的反应（自卫、换气、脱险）不动，主任务干着活也不能不躲车、不还手。
     */
    private void closeRoutineTempTasks() {
        if (!mainRoutineNeedsOff()) return;
        for (int i = stack.size() - 1; i > 0; i--) {
            LoopFrame frame = stack.get(i);
            if (frame.from != null && frame.from.routine()) {
                stack.remove(i);
                LOG.info("{}收场：主任务不要起居打断", frame.task.describe());
                reportTempClosedEarly(frame, frame.close(CloseReason.ROUTINE_NEEDS_OFF), "主任务不要起居打断");
            }
        }
    }

    // 换了主任务或取消旧目标：压着的临时任务里若有人声明能被新指令叫起（正睡着等天亮这类），
    // 叫它起身让出身体。它随后以没做完收场，自己的需求照"没做成"先缓一阵，新主任务才动得起来。
    private void rouseOccupying() {
        for (LoopFrame frame : stack) {
            if (frame.from != null && frame.task instanceof WakesForNewOrders rouse
                    && rouse.wakeForNewOrders()) {
                LOG.info("{}被新指令叫醒，起身让出身体", frame.task.describe());
            }
        }
    }

    // 主任务自己声明不要生存需求（寻死这类明确的事）：一个生存需求都不插，临时任务也不建，不在打断规则里开后门。
    private boolean allSurvivalNeedsOff() {
        if (stack.isEmpty()) return false;
        LoopFrame bottom = stack.get(0);
        return bottom.from == null && bottom.task instanceof SurvivalNeedsOff off && off.survivalNeedsOff();
    }

    // 栈底主任务此刻是否声明不要起居打断；声明过就记在栈帧上，供主任务结束那刻开启交接窗口。
    private boolean mainRoutineNeedsOff() {
        if (stack.isEmpty()) return false;
        LoopFrame bottom = stack.get(0);
        if (bottom.from != null) return false;
        boolean offNow = bottom.task instanceof RoutineNeedsOff off && off.routineNeedsOff();
        if (offNow) bottom.hadRoutineNeedsOff = true;
        return offNow;
    }

    // 此刻起居类的生存需求（吃饭、睡觉、备床、补光、捡回遗物）要不要压住：
    // 主任务声明了 survival_needs=off，或刚结束一条这样的主任务、还在等上层下达下一步的交接窗口内时都不插队；
    // 对眼前危险的反应（自卫、换气、脱险）照插，不干活干到淹死。
    private boolean routineNeedsOff(long gameTick) {
        if (mainRoutineNeedsOff()) return true;
        if (!stack.isEmpty() && stack.get(0).from == null) return false;
        return routineOffHoldUntil != Long.MIN_VALUE && gameTick < routineOffHoldUntil;
    }

    // 这个需求此刻参不参与挑选：全关时生存需求都不参与；只关起居类时，眼前危险的反应照常参与。
    // 插一下不是生存需求（是 LLM 自己下达的目标，例如寻死途中回一句公屏话），全关生存需求时照常参与。
    private boolean excluded(SurvivalNeed need, boolean allOff, boolean routineOff) {
        if (need == cutIns) return false;
        return allOff || routineOff && need.routine();
    }

    // 没走到结局就被收场（角色不在了、新主任务不要起居打断）的临时任务也发一条结束事件：
    // 开始那条已经发过，缺了这条，读事件流的一方分不清身体已经交还还是还在被占着。
    private void reportTempClosedEarly(LoopFrame frame, TaskResult result, String why) {
        if (!frame.from.announcesTempTask()) return;
        events.publish(TaskEvent.Kind.TEMPORARY_TASK_FINISHED,
                why + "，" + frame.task.describe() + "收场：" + result.summary());
    }

    /** 本刻正在被推进（或被压着等待恢复）的任务里最上面的那个；没有任务时为 null。 */
    public Task currentTask() {
        return stack.isEmpty() ? null : top().task;
    }

    /**
     * 此刻占着角色身体的临时任务：栈顶是生存需求插进来的那一层时就是它；主任务自己在推进、
     * 或者栈上一个任务都没有时为 null。没有主任务时临时任务照样能占身（角色闲着被打了就自卫），
     * 所以不要求它下面压着主任务。查询端据此说清"目标为什么迟迟不动"与"没有目标时角色在干什么"：
     * 不是卡住也不是空闲，是身体被生存需求借走了。插一下不算（它是 LLM 自己下达的目标，见 {@link #cutInRunning}）。
     */
    public Task occupyingTemporaryTask() {
        if (stack.isEmpty()) {
            return null;
        }
        LoopFrame topFrame = stack.getLast();
        return topFrame.from == null || topFrame.from == cutIns ? null : topFrame.task;
    }

    /** 运行栈每一层此刻的样子，从下往上（最底是主任务，最上是此刻在推进的）：给调试面板看角色听谁的。 */
    public List<Layer> layers() {
        List<Layer> layers = new ArrayList<>(stack.size());
        for (LoopFrame frame : stack) {
            layers.add(new Layer(frame.task, frame.from == null ? null : frame.from.name(), frame.urgency, frame.paused));
        }
        return List.copyOf(layers);
    }

    /**
     * LLM 让停在半路的主任务接着做（恢复目标）：撤掉"停在半路"，下一刻照常推进。没停着时什么都不做。
     */
    public void unparkMain() {
        if (!stack.isEmpty() && stack.getFirst().from == null && stack.getFirst().paused) {
            stack.getFirst().paused = false;
            parkedWhere = null;
        }
    }

    /** 主任务被临时任务停在半路时说停在了哪里；没停时为 null。 */
    public String parkedWhere() {
        return parkedWhere;
    }

    /** 临时任务没做成、正在等着再试的需求，按登记顺序。 */
    public List<RetryWait> retryWaits() {
        return retries.waits(needs);
    }

    /** 本刻问到的手上任务此刻能不能打断；被按住的需求为什么插不进来就看它。本刻没问时为 null。 */
    public Interruptibility askedInterruptibility() {
        return askedInterruptibility;
    }

    /** 本刻想插进来、却被打断规则按住或正等着再试的那个最急的需求；没有时为 null。 */
    public HeldBackNeed heldBackNeed() {
        return heldBackNeed;
    }

    /** 推进一刻。 */
    public Decision tick(TickContext context) {
        askedInterruptibility = null;
        heldBackNeed = null;
        lastGameTick = context.gameTick();
        // 角色死了（血量见底、死亡界面）循环就停摆：不再插生存需求的临时任务、不推进任务，
        // 也不把死亡当成"处境不急"继续谎报。重生后（角色对象换掉、活着）从这里自然恢复。
        PlayerContext player = context.player();
        if (player != null && player.isDeadOrDying()) {
            return waitForRespawn(context);
        }
        if (player != null && !player.backpackReceived()) {
            // 刚换了身体（进世界、重生、过传送门），服务器还没把背包整包发来：这一刻身上看着什么都没有，那不是事实。
            // 按它判生存需求会把包里的剑当没有去备武器、把口粮当没有去弄吃的，所以等背包到了再判、再推进。
            return new Decision.WaitingBackpack(stack.isEmpty() ? null : stack.getFirst().task);
        }
        if (player != null) {
            // 重生次数变了却没经过死亡停摆：服务器开着立即重生，死亡落在两刻之间。
            long respawns = player.respawns();
            boolean missedDeath = seenRespawns >= 0 && respawns != seenRespawns && !waitingRespawn;
            seenRespawns = respawns;
            if (missedDeath) return diedBetweenTicks(context);
        }
        if (waitingRespawn) {
            // 从死亡停摆里走出来（重生或以别的方式回到活体）：只了结确实挂出过的死亡决策。
            waitingRespawn = false;
            if (deathDecisionPosted) {
                deathDecisionPosted = false;
                deathDecisions.characterAliveAgain();
            }
        }
        if (stack.isEmpty()) {
            // 手上没有任务，没有东西要保护：任何生存需求此刻都能插进来，找空当的也不例外。
            Choice choice = choose(context, Interruptibility.BETWEEN_ACTIONS, null, null);
            return choice.chosen == null ? Decision.IDLE : takeOver(choice, context, null);
        }
        LoopFrame current = top();
        // 主任务被停在了半路：只等生存需求先救命，活不接着干；建不出救命任务就继续停着。
        if (current.paused) {
            boolean allOff = allSurvivalNeedsOff();
            boolean routineOff = routineNeedsOff(context.gameTick());
            for (SurvivalNeed need : needs) {
                if (excluded(need, allOff, routineOff)) continue;
                if (hasLiveTask(need)) continue;
                Urgency urgency = urgencyOf(need, context, null);
                // 停着时也按没做成的等待来：救不成的需求不每刻重建一遍。
                if (urgency == null || retries.waiting(need, urgency, context.gameTick())) continue;
                Task rescue;
                try {
                    rescue = need.createTask(context);
                } catch (RuntimeException exception) {
                    LOG.warn("生存需求「{}」创建临时任务时出错", need.name(), exception);
                    retries.failed(need, urgency, context.gameTick(), "创建临时任务时程序出错：" + exception.getClass().getSimpleName());
                    continue;
                }
                stack.add(new LoopFrame(rescue, need, urgency));
                return advance(top(), context, null);
            }
            return new Decision.Parked(current.task, parkedWhere == null ? "位置不明" : parkedWhere);
        }
        askedInterruptibility = current.interruptibility(context);
        // 记下从哪一刻起一直停下不安全：一会儿就过去的不叫它收尾。
        if (askedInterruptibility != Interruptibility.UNSAFE_TO_STOP) {
            current.unsafeSince = Long.MIN_VALUE;
        } else if (current.unsafeSince == Long.MIN_VALUE) {
            current.unsafeSince = context.gameTick();
        }
        // 需求看此刻真正在做事的那一层（目标外壳里的能力任务），才认得出它自己管灯、自己在打仗。
        Choice choice = choose(context, askedInterruptibility, current.task.activeTask(), current);
        if (choice.chosen != null) {
            // 能走到这里，说明打断规则已经放行：NOW 本来就不管停不停得下，SOON 与 LATER 只在停下安全时才选得上。
            LOG.info("{}被{}打断（{}），插进临时任务", current.task.describe(), choice.chosen.name(), choice.urgency);
            return takeOver(choice, context, current);
        }
        // 没有人能插进来：忍住，手上的任务继续；被按住的需求交给调用方提醒，也留给面板说清是谁在等。
        if (choice.deferred != null) heldBackNeed = new HeldBackNeed(choice.deferred.name(), choice.deferredUrgency);
        windDownFor(current, choice, context);
        return advance(current, context, choice.deferred);
    }

    // 不急的需求只因为手上的任务一直停下不安全才插不进来：叫它先到安全的地方再停，停稳了下一刻需求就插得进来。
    // 正在等着再试的需求不算（它本来就插不进来，不值得为它落地）；需求没了或缓成 LATER，就叫它照原样接着做。
    private void windDownFor(LoopFrame current, Choice choice, TickContext context) {
        // 插一下不值得叫手上的事先落地、刹停：等不到空当它自己 3 秒后收场。
        boolean wanted = choice.deferred != null && choice.deferredUrgency == Urgency.SOON
                && choice.deferred != cutIns && !retries.has(choice.deferred);
        boolean longUnsafe = askedInterruptibility == Interruptibility.UNSAFE_TO_STOP
                && context.gameTick() - current.unsafeSince >= ASK_SAFE_STOP_AFTER_TICKS;
        if (wanted && !current.stopAsked && longUnsafe) {
            current.stopAsked = current.stopSafely();
            if (current.stopAsked) {
                LOG.info("{}要{}，先到安全的地方再停：{}", choice.deferred.name(), choice.deferredUrgency, current.task.describe());
            }
        } else if (!wanted && current.stopAsked) {
            LOG.info("等着插进来的需求没了，{}照原样接着做", current.task.describe());
            current.stopAsked = false;
            current.pause();
        }
    }

    /**
     * 服务器开着立即重生：死亡和重生落在两刻之间，死亡界面一刻都没出现。插着的临时任务照样按"角色没了"收尾——
     * 找床、自卫的打点都是死前那个地方的事，带到重生点只会接着找死前那片地方的床；主任务停一下，下一刻从新位置接着做。
     * 不挂死亡决策：已经重生了，没有可选的。原先看不到这次死亡，重生后还按死前的现场"缺床"去杀羊。
     */
    private Decision diedBetweenTicks(TickContext context) {
        endTempTasks();
        retries.clear();
        PlayerContext body = context.player();
        DeathFacts facts = body.deathFacts();
        String cause = facts == null || facts.cause() == null ? "" : "（" + facts.cause() + "）";
        String where = facts == null ? "" : String.format("，已经在 %.0f, %.0f, %.0f 重生", facts.x(), facts.y(), facts.z());
        String main = stack.isEmpty() ? "手上没有主任务"
                : "它下的目标从重生的地方接着做：" + stack.getFirst().task.describe();
        events.publish(TaskEvent.Kind.CHARACTER_DIED,
                "角色死了" + cause + where + "（服务器立即重生）；插着的任务已结束，" + main);
        LOG.info("角色死亡并立即重生：插着的临时任务收尾");
        return new Decision.WaitingRespawn(stack.isEmpty() ? null : stack.getFirst().task);
    }

    // 角色没了：插着的临时任务按"角色不在了"收尾弹出，主任务停手（不收尾）。
    private void endTempTasks() {
        for (int i = stack.size() - 1; i >= 0; i--) {
            LoopFrame frame = stack.get(i);
            if (frame.from != null) {
                stack.remove(i);
                reportTempClosedEarly(frame, frame.close(CloseReason.PLAYER_GONE), "角色不在了");
            }
        }
        cutIns.dropAll("角色死了");
        // 主任务停在原地：先停手上的动作，别让上一刻的输入继续压在一个死掉的身体上。
        if (!stack.isEmpty()) {
            stack.getFirst().pause();
        }
    }

    /**
     * 死亡停摆：只在看到死亡的第一刻收尾与发事件，之后每刻如实回答"还在等重生"。
     * 插着的临时任务按"角色没了"收尾——已经发生的消耗留在它们交代的结果里；
     * 主任务不收尾，重生后从原地接着做。
     */
    private Decision waitForRespawn(TickContext context) {
        if (!waitingRespawn) {
            waitingRespawn = true;
            endTempTasks();
            PlayerContext body = context.player();
            DeathFacts facts = body == null ? null : body.deathFacts();
            // 死因照死亡界面上那句原话带上（被谁、怎么死的），LLM 才知道下回该防什么。
            String cause = facts == null || facts.cause() == null ? "" : "（" + facts.cause() + "）";
            // 主任务是谁带着：对面按编号记账，只说"主任务"它对不上是哪条目标停了。
            String main = stack.isEmpty() ? "手上没有主任务"
                    : "它下的目标停在原地：" + stack.getFirst().task.describe();
            // 服务器开启立即重生时不显示死亡界面，只停摆并收尾临时任务，不挂“选重生/观战”负号决策。
            boolean immediateRespawn = body != null && !body.showsDeathScreen();
            if (immediateRespawn) {
                deathDecisionPosted = false;
                events.publish(TaskEvent.Kind.CHARACTER_DIED,
                        "角色死了" + cause + "（服务器立即重生，等重生）；" + main);
                LOG.info("角色死亡（服务器立即重生）：控制循环停摆等待重生，不挂死亡决策");
            } else {
                events.publish(TaskEvent.Kind.CHARACTER_DIED,
                        "角色死了" + cause + "，等重生；" + main + "，重生后接着做");
                // 经双端会话标识判断连接是否仍在，避免内核层依赖客户端连接类型。
                deathDecisionPosted = true;
                deathDecisions.characterDied(facts, body != null && body.sessionToken() != null);
                LOG.info("角色死亡：控制循环停摆，等重生");
            }
        } else if (deathDecisionPosted) {
            // 还死着且确实挂过决策：到点没人选，普通世界直接点重生（像真人看一眼死亡界面就点），掉的东西还来得及捡。
            deathDecisions.stillDead(context.gameTick());
        }
        return new Decision.WaitingRespawn(stack.isEmpty() ? null : stack.getFirst().task);
    }

    /**
     * 按打断规则挑出这一刻最急又能插进来的需求，同时记下最急的那个被按住的需求。
     * 手上是临时任务时，排在它后面的需求不参与（见 {@link #outranks}）。
     */
    private Choice choose(TickContext context, Interruptibility interruptibility, Task currentTask, LoopFrame top) {
        Choice choice = new Choice();
        boolean allOff = allSurvivalNeedsOff();
        boolean routineOff = routineNeedsOff(context.gameTick());
        for (SurvivalNeed need : needs) {
            if (excluded(need, allOff, routineOff)) continue;
            if (hasLiveTask(need)) continue;
            // 需求可以看到此刻被推进的任务：要不要让位给主任务由需求自己结合处境判断。
            Urgency urgency = urgencyOf(need, context, currentTask);
            if (urgency == null) {
                // 处境已经不需要处理：之前没做成留下的等待一并作废，下次需要时马上能插。
                retries.settled(need);
                continue;
            }
            if (!outranks(need, urgency, top)) continue;
            boolean waiting = retries.waiting(need, urgency, context.gameTick());
            if (!waiting && InterruptRule.canInterrupt(urgency, interruptibility)) {
                // 同样急的先来先得：只有真的更急才顶掉前面选中的。
                if (choice.chosen == null || urgency.ordinal() > choice.urgency.ordinal()) {
                    choice.chosen = need;
                    choice.urgency = urgency;
                }
            } else if (choice.deferred == null || urgency.ordinal() > choice.deferredUrgency.ordinal()) {
                choice.deferred = need;
                choice.deferredUrgency = urgency;
            }
        }
        return choice;
    }

    /**
     * 创建这个需求的临时任务压到栈顶并推进它；创建就出错时这个需求先缓一阵，本刻照常推进手上的任务。
     * 临时任务建出来了才让被打断的那一层松手：建不出来（出错、给不出）就不白停它一下。
     *
     * @param interrupted 被打断的那一层；手上没有任务时为 null
     */
    private Decision takeOver(Choice choice, TickContext context, LoopFrame interrupted) {
        Task task;
        try {
            task = choice.chosen.createTask(context);
        } catch (RuntimeException exception) {
            LOG.warn("生存需求「{}」创建临时任务时出错", choice.chosen.name(), exception);
            retries.failed(choice.chosen, choice.urgency, context.gameTick(),
                    "创建临时任务时程序出错：" + exception.getClass().getSimpleName());
            return stack.isEmpty() ? Decision.IDLE : advance(top(), context, choice.chosen);
        }
        if (task == null) {
            // 判出要处理、建任务时却给不出（落地的接口还没接上这类）：这一刻不占身体，照常推进手上的任务；
            // 下一刻需求自己再判，不按出错缓着。
            LOG.warn("生存需求「{}」判出来要处理，却没给出临时任务，这一刻没占身体", choice.chosen.name());
            return stack.isEmpty() ? Decision.IDLE : advance(top(), context, null);
        }
        if (interrupted != null) {
            interrupted.stopAsked = false;
            interrupted.pause();
        }
        stack.add(new LoopFrame(task, choice.chosen, choice.urgency));
        return advance(top(), context, null);
    }

    /** 推进这一层一刻（第一次推进时先 start）；它若走到结局就弹出，临时任务没做成时它的需求先缓一阵。 */
    private Decision advance(LoopFrame frame, TickContext context, SurvivalNeed deferred) {
        // 换了一件事做：先让上一件留下的界面关上，新的这件再动手。
        if (frame.task != lastAdvanced) {
            if (lastAdvanced != null) onSwitch.accept(context);
            lastAdvanced = frame.task;
        }
        TickResult result;
        if (!frame.started) {
            frame.started = true;
            // 临时任务占住身体的头一刻发一条开始事件：主目标停住期间，读事件流的一方靠它确认
            // 身体被哪个生存需求借走、拿去做什么；不发这条，占身什么时候开始就查不到。
            if (frame.from != null && frame.from.announcesTempTask()) {
                events.publish(TaskEvent.Kind.TEMPORARY_TASK_STARTED,
                        "生存需求「" + frame.from.name() + "」插进临时任务：" + frame.task.describe());
            }
            frame.runner.begin(frame.task, context);
            // 启动就出错的任务当场有了结果，不再推进它。
            result = frame.runner.finished() ? TickResult.finished(frame.runner.result()) : frame.runner.tick(context);
        } else {
            result = frame.runner.tick(context);
        }
        if (!(result instanceof TickResult.Finished finished)) {
            return new Decision.Advanced(frame.task, frame.from, deferred, null);
        }
        LOG.info("任务结束：{}（{}）", frame.task.describe(), finished.result().summary());
        stack.remove(frame);
        if (frame.from == null && frame.hadRoutineNeedsOff) {
            routineOffHoldUntil = context.gameTick() + ROUTINE_OFF_HANDOFF_TICKS;
        }
        // 收场事件统一在这里发，与开始那条成对：观察者才确认得了身体什么时候被借走、什么时候还回来。
        // 任务能给更具体的收场说明（夜里自己去睡了一觉、自卫的战况）就用它的；给不出就用结果的结论句。
        if (frame.from != null && frame.from.announcesTempTask()) {
            String note = frame.task instanceof AnnouncesFinish announces
                    ? announces.finishedNote(finished.result()) : null;
            events.publish(TaskEvent.Kind.TEMPORARY_TASK_FINISHED,
                    note != null ? note : finished.result().summary());
        }
        // 临时任务做成的事发生在主任务身上：插了一支灯、垫了一块料，把交代的结果递给主任务记账，
        // 不让变化跟着临时任务的结果一起消失。
        // 插一下是 LLM 另下的目标，结果记在它自己名下，不并进主任务。
        if (frame.from != null && frame.from != cutIns && !stack.isEmpty()
                && stack.getFirst().task instanceof KeepsTempTaskFacts keeps) {
            keeps.keepTempTaskFacts(finished.result());
        }
        // 插一下每一件都是新下达的目标，一件出错不按住排在后面的。
        if (frame.from != null && frame.from != cutIns && finished.result().status() != TaskResult.Status.DONE
                && (frame.from.waitsAfterFailure() || programError(finished.result()))) {
            // 自救没做成：处境不更急就先缓一阵再插，让主任务有机会动；做没做成都不影响主任务。
            // 声明不缓的需求（被攻击）不按住：每一下新挨的打都要接着处理，不让它站着挨打；
            // 但程序出错照样缓，免得一个坏掉的临时任务每刻重建、把主任务停停走走。
            retries.failed(frame.from, frame.urgency, context.gameTick(), NeedRetries.failureOf(finished.result()));
        } else if (frame.from != null) {
            // 做成了一次：之前接连没做成的次数清零，下次再出事从五秒等起。
            retries.succeeded(frame.from);
        }
        // 临时任务回不到原来的岗位时不让主任务在新地点悄悄续上：停住等 LLM 决定。
        // 去某地、拿东西这类在哪做都一样的主任务不停：从新地点接着做就是了（原先一被撤离就停在半路，
        // 也没人告诉 LLM，远程出行走走停停）。临时任务说要等 LLM 发话的（被陌生玩家打了）照样停。
        if (frame.task instanceof DisplacedTask displaced && displaced.cannotResumeInPlace()
                && !stack.isEmpty() && stack.getFirst().from == null
                && (displaced.waitsForOrders() || !stack.getFirst().task.resumesAnywhere())) {
            stack.getFirst().paused = true;
            parkedWhere = displaced.stoppedWhere();
            return new Decision.Parked(stack.getFirst().task, parkedWhere);
        }
        return new Decision.Advanced(frame.task, frame.from, deferred, finished.result());
    }

    /** 收尾主任务并移出栈底；主任务还没被推进过时也按同样的原因收尾，让它交代结果。 */
    private TaskResult endMain(CloseReason reason, boolean keepRoutineHold) {
        if (stack.isEmpty() || stack.get(0).from != null) {
            return null;
        }
        LoopFrame bottom = stack.remove(0);
        if (keepRoutineHold && bottom.hadRoutineNeedsOff && lastGameTick != Long.MIN_VALUE) {
            routineOffHoldUntil = lastGameTick + ROUTINE_OFF_HANDOFF_TICKS;
        }
        LOG.info("主任务结束（{}）：{}", reason, bottom.task.describe());
        return bottom.close(reason);
    }

    // 手上是临时任务时，这个需求能不能抢它：更急的能；同样急的只有登记在前面的能（自卫排在夜晚前面）；更缓的不能。
    // 手上是主任务或没有任务时都能（照打断规则）。
    private boolean outranks(SurvivalNeed need, Urgency urgency, LoopFrame top) {
        if (top == null || top.from == null) return true;
        // 插一下最多十几秒：只让立刻要处理的急事打断，尽快、找空当的等它做完。
        if (top.from == cutIns) return urgency == Urgency.NOW;
        int compared = urgency.compareTo(top.urgency);
        if (compared != 0) return compared > 0;
        return needs.indexOf(need) < needs.indexOf(top.from);
    }

    // 判断出错的需求按"此刻不需要处理"对待：一个需求的程序错误不能拖垮其余需求与主任务。
    private Urgency urgencyOf(SurvivalNeed need, TickContext context, Task currentTask) {
        try {
            Urgency urgency = need.urgency(context, currentTask);
            brokenNeeds.remove(need);
            return urgency;
        } catch (RuntimeException exception) {
            if (brokenNeeds.add(need)) {
                LOG.warn("生存需求「{}」判断急迫程度时出错，先按不需要处理对待", need.name(), exception);
            }
            return null;
        }
    }

    // 临时任务是不是因为程序出错没做成：不是游戏里的处境，重来也一样错。
    private static boolean programError(TaskResult result) {
        return result.problem() != null && result.problem().kind() == Problem.Kind.INTERNAL_ERROR;
    }

    private LoopFrame top() {
        return stack.get(stack.size() - 1);
    }

    /** 这个需求创建的临时任务是否还在栈里：正在推进，或被打断后等着恢复。 */
    private boolean hasLiveTask(SurvivalNeed need) {
        return stack.stream().anyMatch(frame -> frame.from == need);
    }

    /** 一刻的挑选结果：插进来的需求与它多急，以及最急的那个被按住的需求。 */
    private static final class Choice {
        SurvivalNeed chosen;
        Urgency urgency;
        SurvivalNeed deferred;
        Urgency deferredUrgency;
    }

    /**
     * 运行栈里的一层。
     *
     * @param task     这一层的任务
     * @param needName 插进这一层的生存需求的名字；主任务为 null
     * @param urgency  插进来时多急；主任务为 null
     * @param parked   主任务被临时任务停在了半路，不再推进
     */
    public record Layer(Task task, String needName, Urgency urgency, boolean parked) {}

    /**
     * 想插进来却没插进来的需求：被打断规则按住，或者上次没做成正等着再试。
     *
     * @param needName 需求的名字
     * @param urgency  此刻多急
     */
    public record HeldBackNeed(String needName, Urgency urgency) {}

    /**
     * 一个临时任务没做成、正在等着再试的需求。
     *
     * @param needName  需求的名字
     * @param urgency   没做成那时有多急；处境变得更急会马上再试
     * @param untilTick 缓到哪一刻（游戏刻）
     * @param failures  接连没做成了几次；次数越多缓得越久
     * @param why       上次为什么没做成，用游戏里的话说
     */
    public record RetryWait(String needName, Urgency urgency, long untilTick, int failures, String why) {}

    /** 控制循环本刻的决定：推进了哪个任务、是哪个生存需求插进来的、谁被按住了、有没有任务就此结束。 */
    public sealed interface Decision {

        /** 手上没有任务也没有需要处理的生存需求，本刻什么都没做。 */
        Decision IDLE = new Idle();

        /**
         * 本刻推进了一个任务。
         *
         * @param task         被推进的任务
         * @param interrupting 插进来的生存需求；主任务正常推进时为 null
         * @param deferred     想插进来但被打断规则按住、或刚没做成正在缓一阵的生存需求；没有时为 null
         * @param finished     任务本刻走到结局时的结果；还在做时为 null
         */
        record Advanced(Task task, SurvivalNeed interrupting, SurvivalNeed deferred, TaskResult finished)
                implements Decision {}

        /**
         * 临时任务收尾时把主任务停在了半路：主任务不再推进，事件里带上停在了哪里。
         * LLM 明确派新任务（换掉主任务）之前，角色不再替停住的主任务继续干活。
         */
        record Parked(Task pausedMain, String where) implements Decision {}

        /** 本刻什么都没做。 */
        record Idle() implements Decision {}

        /**
         * 角色死了：循环停摆，本刻不推进任何任务，等重生。
         *
         * @param mainTask 停在原地的主任务；手上没有主任务时为 null
         */
        record WaitingRespawn(Task mainTask) implements Decision {}

        /**
         * 刚换了身体，服务器还没把背包整包发来：本刻不判生存需求、不推进任务，等背包到了再说。
         *
         * @param mainTask 手上的主任务；没有时为 null
         */
        record WaitingBackpack(Task mainTask) implements Decision {}
    }
}
