// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.task;

import org.maiwithu.maicraft.kernel.progress.ProgressTracker;
import org.maiwithu.maicraft.kernel.result.Attempt;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.ResultDetails;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * 分阶段任务：所有任务的基类。
 *
 * <p>任务的进度用一个阶段枚举表达，例如睡觉的"选床 → 拿床 → 放床 → 走到床边 → 躺下"。
 * 子类只写两件事：进入某阶段时要做什么动作（{@link #enter}），以及每刻这个阶段怎么走（{@link #tick(Enum, TickContext)}）。
 * 一个阶段里还有别的事同时在做时，用 {@link #hold} 登记到手上，基类把它们的暂停、先停稳、收尾一起办了，
 * 换阶段时要带着哪些接着做，由子类在 {@link #carriesInto} 里说。
 *
 * <p>下面这些每个任务都要做的事由基类统一处理，子类不再各写一遍：
 * <ul>
 *   <li>换阶段时收尾旧动作、准备新动作，并写日志；</li>
 *   <li>被生存需求打断时暂停动作和手上的事，结束时逐个收尾；</li>
 *   <li>停滞判断：动作报告的真实进展才算进展，<b>换阶段本身不算</b>，
 *       否则在两个阶段之间来回跳的任务永远不会被判为原地打转；</li>
 *   <li>记下运行中确认发生的变化、没能确认的交互和试过的办法，结束时组装成结果；</li>
 *   <li>被替换、被取消或角色没了时，照样如实交代已经发生了什么。</li>
 * </ul>
 *
 * <p>任务里抛出的异常不在这里捕获：由运行子任务的内核统一转成 INTERNAL_ERROR 问题。
 */
public abstract class PhasedTask<P extends Enum<P>> implements Task {
    private static final Logger LOG = LoggerFactory.getLogger(PhasedTask.class);

    /** 面板上"经过"一行最多回看几次换阶段：够看出在哪几个阶段之间来回，又不至于占满一行。 */
    private static final int RECENT_PHASE_CHANGES = 5;

    private final String label;
    private final ProgressTracker progress;
    private final List<Change> changes = new ArrayList<>();
    private final List<Change> unconfirmed = new ArrayList<>();
    private final List<Attempt> attempts = new ArrayList<>();
    /** 和已记的某条一模一样的试法又出现了几次。 */
    private final Map<Attempt, Integer> repeats = new HashMap<>();
    /** 交给动作的记账口：动作记的和任务自己记的进同一份结果。 */
    private final TaskRecords records = new TaskRecords() {
        @Override public void change(Change change) {
            recordChange(change);
        }

        @Override public void unconfirmed(Change change) {
            recordUnconfirmed(change);
        }

        @Override public void attempt(String tried, String whatHappened) {
            recordAttempt(tried, whatHappened);
        }
    };
    /** 最近几次换阶段，先发生的在前；只给面板看，不参与判断。 */
    private final Deque<TaskProgress.PhaseChange> recentPhases = new ArrayDeque<>();
    private P phase;
    private Action action;
    /** 阶段内手上同时在推进的事：跟当前动作一起被暂停、先停稳、收尾，子类不再自备扇出外壳。 */
    private final List<Action> hands = new ArrayList<>();
    private boolean entered;
    /** 被叫先收尾再停（飞着的就近落地）；被打断或接着做时清掉。 */
    private boolean stopping;
    private TaskResult result;

    /**
     * @param label      这件事的名字，用于面板、日志和结果，例如"睡觉"
     * @param firstPhase 第一个阶段
     * @param progress   本任务的进度跟踪；多久没进展算卡住、最多做多久，由能力按自己的节奏决定
     */
    protected PhasedTask(String label, P firstPhase, ProgressTracker progress) {
        this.label = Objects.requireNonNull(label, "label");
        this.phase = Objects.requireNonNull(firstPhase, "firstPhase");
        this.progress = Objects.requireNonNull(progress, "progress");
    }

    /** 进入某个阶段时调用一次：返回这个阶段要做的动作；只做判断、不需要动作的阶段返回 null。 */
    protected abstract Action enter(P phase);

    /** 每刻推进当前阶段：留在原阶段、换阶段、完成或失败。 */
    protected abstract Next<P> tick(P phase, TickContext context);

    /** 本能力特有的结果细节；默认没有。 */
    protected ResultDetails details() {
        return ResultDetails.NONE;
    }

    /** 没完成就结束时，还剩哪些部分没做；默认不列。 */
    protected List<String> remaining() {
        return List.of();
    }

    /** 阶段的中文名，用于面板与日志；默认用枚举名。 */
    protected String describePhase(P value) {
        return value.name();
    }

    /** 换阶段之后调用，例如发一条任务进度事件；默认什么都不做。 */
    protected void onPhaseChange(P from, P to, String why) {}

    /** 任务走到确定结局或被关闭后调用一次，供任务结算自己的外部观测；默认什么都不做。 */
    protected void onSettled(TaskResult result, CloseReason reason) {}

    /** 当前阶段。 */
    protected final P phase() {
        return phase;
    }

    /** 当前阶段的动作；只做判断的阶段为 null。 */
    protected final Action action() {
        return action;
    }

    /**
     * 推进当前动作一刻；动作报告的真实进展会自动记进进度跟踪。
     * 一个阶段里除了当前动作还有别的事同时在做（走路之外还在帮打）时，那些事用 {@link #hold} 登记到手上，自己逐刻推进。
     */
    protected final ActionStatus runAction(TickContext context) {
        if (action == null) {
            throw new IllegalStateException(label + " 的阶段 " + phase + " 没有动作，不能调用 runAction()");
        }
        ActionStatus status = action.tick(context);
        if (status instanceof ActionStatus.Running running && running.progressed()
                || status instanceof ActionStatus.Done) {
            progress.recordProgress(action.describe());
        }
        return status;
    }

    /**
     * 推进当前动作一刻，并按结果决定走向：还在做就留在本阶段；失败就把问题原样上报；做完了才执行给定的走向。
     * 例：{@code case APPROACH -> runActionThen(context, () -> Next.go(Phase.LIE_DOWN, "到床边了"));}
     */
    protected final Next<P> runActionThen(TickContext context, Supplier<Next<P>> whenDone) {
        return switch (runAction(context)) {
            case ActionStatus.Running running -> Next.stay();
            case ActionStatus.Done done -> whenDone.get();
            case ActionStatus.Failed failed -> Next.fail(failed.problem());
        };
    }

    /**
     * 把一件手上正在做的事登记进来：一个阶段里跟当前动作同时在做的，例如跟着走之外还在帮他打、开打之外还在捡拾。
     * 之后被生存需求打断时跟着暂停、被叫先到安全处再停时逐个问过去、收尾时逐个结清，子类不再为它们各写一遍扇出。
     */
    protected final void hold(Action hand) {
        hands.add(Objects.requireNonNull(hand, "hand"));
        // 收尾途中又接了一件（跟随换一趟路、战斗新起一趟走）：它没被叫过先停稳，不叫的话按默认说"停好了"，
        // 刚起跳就被暂停在半空。和换阶段时给新动作补叫一样，这里给新接的补叫一次。
        if (stopping) hand.stopSafely();
    }

    /** 手上的一件事由任务自己收尾了：从登记里放下。还在做却没放下的，留给基类在换阶段或结束时收。 */
    protected final void release(Action hand) {
        hands.remove(hand);
    }

    /**
     * 换阶段时对每件手上的事问一次：要不要带进下一个阶段接着做？要的照原样留着（跟不过去转去等他时那趟路还在走），
     * 不要的当场收尾。默认都不带：和单个动作一样，换阶段就收尾旧的。
     */
    protected boolean carriesInto(P nextPhase, Action hand) {
        return false;
    }

    /** 手上正在做的那件事的一句话，跟在阶段名后面给面板与日志；默认是当前动作，或最近登记的一件手上的事。 */
    protected String doing() {
        if (action != null) return action.describe();
        return hands.isEmpty() ? null : hands.getLast().describe();
    }

    /** 记一次不经过动作的真实进展，例如判断阶段确认选中了一张能用的床。 */
    protected final void recordProgress(String what) {
        progress.recordProgress(what);
    }

    /** 本任务到目前已推进了多少刻：收尾说明里报等了多久、走了多远用它。 */
    protected final long activeTicks() {
        return progress.activeTicks();
    }

    /** 记下一条已确认发生的变化，结束时进入结果的 changes。 */
    protected final void recordChange(Change change) {
        changes.add(Objects.requireNonNull(change, "change"));
    }

    /** 记下一条已提交、但没能确认结果的交互，结束时进入结果的 unconfirmed；这类交互不能盲目重做。 */
    protected final void recordUnconfirmed(Change change) {
        unconfirmed.add(Objects.requireNonNull(change, "change"));
    }

    /** 记下一次试过的办法及结果，结束时进入结果的 attempts。 */
    protected final void recordAttempt(String tried, String whatHappened) {
        Attempt attempt = new Attempt(tried, whatHappened);
        // 一模一样的试法与结果只记一条，后面数次数：同一件事反复试，结果里不该堆出几千条一样的话。
        if (attempts.contains(attempt)) {
            repeats.merge(attempt, 1, Integer::sum);
        } else {
            attempts.add(attempt);
        }
    }

    // 进结果的试法：重复过的在结果后面写明又出现了几次。
    private List<Attempt> attemptsForResult() {
        if (repeats.isEmpty()) return attempts;
        List<Attempt> merged = new ArrayList<>(attempts.size());
        for (Attempt attempt : attempts) {
            Integer more = repeats.get(attempt);
            merged.add(more == null ? attempt
                    : new Attempt(attempt.tried(), attempt.result() + "（同样的结果又出现 " + more + " 次）"));
        }
        return merged;
    }

    /**
     * 本任务的记账口，交给它组合的动作：动作途中确认的变化、没能确认的交互、试过的办法，
     * 和任务自己记的一样进这次的结果。例如拿东西途中腾地方丢了什么，记在发起拿东西的任务里。
     */
    protected final TaskRecords records() {
        return records;
    }

    @Override
    public final void start(TickContext context) {
        enterIfNeeded();
    }

    @Override
    public final TickResult tick(TickContext context) {
        if (result != null) return TickResult.finished(result);
        enterIfNeeded();
        progress.tick();
        TickResult tickResult = apply(tick(phase, context));
        if (tickResult instanceof TickResult.Running) {
            // 先让本刻的动作有机会报告进展，再判断是否原地打转。
            ProgressTracker.Status status = progress.status();
            if (status instanceof ProgressTracker.Status.Stuck
                    || status instanceof ProgressTracker.Status.TimedOut) {
                // 收场前有要善后的（施工垫的临时方块）：给子类一次机会先转去善后，善后完再按卡住交代。
                Next<P> aftercare = beforeGivingUp(noProgressProblem(status));
                if (aftercare != null) {
                    progress.recordProgress("卡住了，先善后");
                    return apply(aftercare);
                }
                return finish(failedResult(noProgressProblem(status)));
            }
        }
        return tickResult;
    }

    @Override
    public final void pause() {
        // 暂停或从收尾里放回来：不再收尾，回来照原样接着做。
        stopping = false;
        if (action != null) action.pause();
        // 手上的事一起松手：走路松键、帮打收手、拉了一半的弓放下，恢复后按当时的处境重新起步。
        for (Action hand : hands) {
            hand.pause();
        }
    }

    /**
     * 先到安全的地方再停：交给当前动作和手上的事逐个问过去（飞着的就近落地、车上的刹停）；
     * 有一样说要收尾就先收尾，都说现在就能停就不用收尾。
     * 子类有自己的收尾（行程里一段坐完别再开下一段）时改写它，记得调回这里。
     */
    @Override
    public boolean stopSafely() {
        stopping = action != null && action.stopSafely();
        for (Action hand : hands) {
            if (hand.stopSafely()) stopping = true;
        }
        return stopping;
    }

    /** 收尾做完了：当前动作与每件手上的事都说停稳了，或那件事已经结束、手上没有了。 */
    @Override
    public boolean stoppedSafely() {
        if (!stopping) return true;
        if (action != null && !action.stoppedSafely()) return false;
        for (Action hand : hands) {
            if (!hand.stoppedSafely()) return false;
        }
        return true;
    }

    /** 此刻在收尾（被叫先到安全的地方再停）：子类别再往前开新的一段。 */
    protected final boolean stopping() {
        return stopping;
    }

    @Override
    public final TaskResult close(CloseReason reason) {
        closeAction();
        if (result != null) return result;
        // 没走到结局就结束：照样交代已经发生的变化和没做完的部分，不能当作什么都没发生。
        String why = switch (reason) {
            case FINISHED -> "结束";
            case REPLACED -> "被新的任务替换";
            case CANCELLED -> "被取消";
            case ROUTINE_NEEDS_OFF -> "主任务不要起居打断，中止";
            case PLAYER_GONE -> "角色没了（死亡、断线或换世界）";
        };
        result = TaskResult.builder(TaskResult.Status.CANCELLED, label + "：" + why)
                .changes(changes).unconfirmed(unconfirmed).attempts(attemptsForResult())
                .remaining(remaining()).details(details()).build();
        onSettled(result, reason);
        return result;
    }

    @Override
    public Interruptibility interruptibility(TickContext context) {
        // 没有进行中的动作，说明正处在两个动作之间，不急的事可以趁这个空当插进来。
        // 有动作就带着这一刻的现场问它：包着子任务的动作按子任务手上那一下说，外层不用各自改写。
        return action == null ? Interruptibility.BETWEEN_ACTIONS : action.interruptibility(context);
    }

    /** 此刻在哪个阶段、走过哪几段、多久没进展；任务已经结束时为空。 */
    @Override
    public final Optional<TaskProgress> currentProgress() {
        if (result != null) return Optional.empty();
        return Optional.of(new TaskProgress(describe(), describePhase(phase), List.copyOf(recentPhases),
                progress.lastProgress(), progress.ticksSinceProgress(), progress.stuckAfterTicks(),
                progress.activeTicks(), progress.maxTicks()));
    }

    @Override
    public final String describe() {
        String text = label + "：" + describePhase(phase);
        String doing = doing();
        return doing == null ? text : text + "，" + doing;
    }

    private void enterIfNeeded() {
        if (entered) return;
        entered = true;
        action = enter(phase);
    }

    private TickResult apply(Next<P> next) {
        return switch (next) {
            case Next.Stay<P> stay -> TickResult.RUNNING;
            case Next.Go<P> go -> {
                P from = phase;
                carryOver(go.phase());
                phase = go.phase();
                entered = false;
                enterIfNeeded();
                // 收尾途中换了阶段：新阶段的动作没被叫过先停稳，不叫的话它按默认说"停好了"，
                // 新阶段刚起飞目标就在半空被暂停。所以对新动作补叫一次；收尾标记照旧留着，
                // 新阶段没有动作（站着等）时就算停稳，子类靠 stopping() 也不会再往前开新的一段。
                if (stopping && action != null) action.stopSafely();
                LOG.debug("{}：{} → {}（{}）", label, from, phase, go.why());
                // 换阶段记一笔给面板：在两个阶段之间来回跳时，一眼就能从"经过"里看出来。
                if (recentPhases.size() == RECENT_PHASE_CHANGES) recentPhases.removeFirst();
                recentPhases.addLast(new TaskProgress.PhaseChange(describePhase(from), describePhase(phase), go.why()));
                onPhaseChange(from, phase, go.why());
                yield TickResult.RUNNING;
            }
            case Next.Done<P> done -> finish(merge(done.result()));
            case Next.Fail<P> fail -> finish(failedResult(fail.problem()));
        };
    }

    /**
     * 卡住或超时、马上要按失败收场时问一次：有要先善后的就给出善后的那一步（例如施工先收回垫的临时方块），
     * 没有给 null 直接收场。只问一次的由子类自己记着；善后阶段里再卡住就照常收场。
     */
    protected Next<P> beforeGivingUp(Problem problem) {
        return null;
    }

    /**
     * 长时间没有真实进展或超过时限时的收尾问题；默认按进度跟踪的通用说法。
     * 手上有现场的任务（走到停在哪、探索走到多远）可以换成本领域的事实，
     * 让收尾说明带着现场，而不是只给一句通用的话。
     */
    protected Problem noProgressProblem(ProgressTracker.Status status) {
        return switch (status) {
            case ProgressTracker.Status.Stuck stuck -> Problem.of(Problem.Kind.STUCK,
                    "自「" + stuck.lastProgress() + "」之后推进了 " + stuck.idleTicks() + " 刻都没有新进展");
            case ProgressTracker.Status.TimedOut timedOut -> Problem.of(Problem.Kind.STUCK,
                    "已推进 " + timedOut.activeTicks() + " 刻，超过这件事最多能做的时长");
            default -> Problem.of(Problem.Kind.STUCK, "长时间没有真实进展");
        };
    }

    // 子类在 Next.done 里只需写结论与细节；运行中用 recordChange() 等记下的内容在这里补进结果。
    private TaskResult merge(TaskResult given) {
        TaskResult.Builder builder = given.toBuilder()
                .changes(changes).unconfirmed(unconfirmed).attempts(attemptsForResult());
        if (given.status() != TaskResult.Status.DONE && given.remaining().isEmpty()) {
            builder.remaining(remaining());
        }
        if (given.details() == ResultDetails.NONE) builder.details(details());
        return builder.build();
    }

    // 一句话结论只带卡住的那句结论；展开的原因在问题的说明里，结果、目标快照与结束事件里不各抄一遍整段。
    private TaskResult failedResult(Problem problem) {
        return TaskResult.builder(TaskResult.Status.FAILED, label + "没有完成：" + problem.headline())
                .problem(problem).changes(changes).unconfirmed(unconfirmed).attempts(attemptsForResult())
                .remaining(remaining()).details(details()).build();
    }

    private TickResult finish(TaskResult value) {
        closeAction();
        result = value;
        onSettled(result, CloseReason.FINISHED);
        return TickResult.finished(value);
    }

    // 换阶段：当前动作照旧收尾；手上的事按子类的意思分流——带进下一阶段的照原样留着，其余的收尾并放下。
    private void carryOver(P nextPhase) {
        if (action != null) {
            action.close();
            action = null;
        }
        hands.removeIf(hand -> {
            if (carriesInto(nextPhase, hand)) return false;
            hand.close();
            return true;
        });
    }

    // 真结束（完成、失败、被取消、被替换）：当前动作与每件手上的事都结清，不留一趟没人推进的路、一场没人管的仗悬着。
    private void closeAction() {
        if (action != null) {
            action.close();
            action = null;
        }
        for (Action hand : hands) {
            hand.close();
        }
        hands.clear();
    }
}
