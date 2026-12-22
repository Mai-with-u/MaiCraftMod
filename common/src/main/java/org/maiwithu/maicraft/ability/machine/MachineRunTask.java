// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

import org.maiwithu.maicraft.ability.machine.spi.FeedPlan;
import org.maiwithu.maicraft.behavior.inventory.containers.FeedReport;
import org.maiwithu.maicraft.ability.machine.spi.FuelUse;
import org.maiwithu.maicraft.ability.machine.spi.FullRun;
import org.maiwithu.maicraft.ability.machine.spi.MachineFeeding;
import org.maiwithu.maicraft.ability.machine.spi.MachineState;
import org.maiwithu.maicraft.ability.machine.spi.MachineType;
import org.maiwithu.maicraft.ability.machine.spi.RunRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.approach.ApproachTarget;
import org.maiwithu.maicraft.behavior.menu.take.OutputLook;
import org.maiwithu.maicraft.behavior.recipe.RecipeLookup;
import org.maiwithu.maicraft.behavior.recipe.ShownRecipe;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.kernel.progress.ProgressTracker;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.ResultDetails;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.CloseReason;
import org.maiwithu.maicraft.kernel.task.Next;
import org.maiwithu.maicraft.kernel.task.PhasedTask;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.ability.machine.MachineRunFacts.Switching;
import org.maiwithu.maicraft.ability.machine.MachineRunFacts.Watch;

/**
 * 用机器做东西的任务：认机器、按配方备料、投料、开机、等出口出东西、收产物。
 * 一台机器一次做几件；一条生产线上有几台机器就是几次 machine_run。
 *
 * <p>出口只算这次新增：投料前先记下出口里已有什么。动力不够这类事不预判——
 * 照常投料开机，等不到产物时把机器读数（转速 0、过载）写进结果。投料与开机的交互
 * 在等确认时停下不安全，等产物时可以插生存需求，回来接着等。
 *
 * <p>出口有三种看法：画出来、同步过来看得见的（置物台、工作盆、石磨的产物格）站在旁边一直盯着；
 * 产物弹到地上的（锯、粉碎轮）数那一块地上新多出来的掉落物，收的时候走过去捡；
 * 格子在界面里的（通用机械）投料前先点开看一眼原有几件，投完料隔一个加工周期回去点开看、出了就收。
 */
final class MachineRunTask extends PhasedTask<MachineRunTask.Phase> {

    /**
     * 认机器 → 选工序 →（有冲突占槽物的先腾空）→（出口在界面里的先看一眼）→ 备料 → 投料 → 开机 → 等产物 → 收产物；
     * 机器自己从头做到尾的（蓝图桌、蓝图加农炮）认完直接交给它。
     */
    enum Phase { RESOLVE, RECIPE, CLEAR, PEEK, GATHER, FEED, SWITCH, WAIT, COLLECT, FULL }

    /** 等产物时多久看一眼出口。 */
    private static final int POLL_INTERVAL_TICKS = 20;
    /** 这么久没有新东西出炉，就当作不再出，如实结算；加工总有一个周期，长过它就该看读数了。 */
    private static final int NO_GROWTH_LIMIT_TICKS = 20 * 60;

    private final MachineRunInput input;
    private final MachineServices services;
    private final MachineTargets targets;
    private final MachineRunExperience experience;
    private MachineType type;
    /** 认出的机器收料出货的本事；这种机器不收料不出货时为 null（管道、线缆格这类不收料的东西）。 */
    private MachineFeeding feeding;
    private BlockPos cell;
    /** 选中的配方与要做的批数；只开机时没有。 */
    private ShownRecipe recipe;
    private int batches;
    /** 备料与投料各一条队，按投料计划给的顺序从前往后走。 */
    private final Deque<FeedPlan.Entry> toGather = new ArrayDeque<>();
    private final Deque<FeedPlan.Entry> toFeed = new ArrayDeque<>();
    /** 选中的配方在这台机器上怎么投：每格几件、谁先投、机内冲突，一次解析成的计划值。 */
    private FeedPlan plan;
    /** 投进去的账与过程中值得知道的事。 */
    private final List<MachineRunDetails.Fed> fed = new ArrayList<>();
    private final List<String> notes = new ArrayList<>();
    /** 等产物的账：出口基线、新增、拿回数与时间点，都收在这里。 */
    private final Watch watch = new Watch();
    /** 开关那两步：走近了没有、出手前方块长什么样。 */
    private Switching switching;
    /** 下一刻要推进的动作：上一刻按现场备好，进入阶段时交给基类。 */
    private Action prepared;
    /** 正在投的这一样料交得出实情时（扔进去这类不一定件件都进的投法）留着它，做完按实情记账。 */
    private FeedReport feedReporting;
    /** 机器自己从头做到尾的那一次（蓝图桌写蓝图、蓝图加农炮施工）；按配方做的为 null。 */
    private FullRun fullRun;
    /** 这次是往发电机这类烧燃料的机器里投燃料：item 就是燃料，投完就收场，不拨开关、不等产物。 */
    private boolean fuelRun;
    /** 产物掉在地上的机器，产物落在哪一块；不掉地上的为 null。 */
    private AABB dropArea;
    /** 出口在界面里、站在外面看不见：投料前先点开看一眼，投完料隔一个周期回去点开看。 */
    private boolean menuExit;
    /** 开工前点开界面看出口的那一眼；接不上界面时为 null，等产物时就照读不到收手。 */
    private OutputLook peeking;
    /** 出口在界面里的回头看产物；别的出口为 null。 */
    private MenuOutputLookBack lookBack;
    /** 收产物的那一下：捡地上的交得出收了几件，别的按出口里出的件数算。 */
    private Action collecting;

    MachineRunTask(MachineRunInput input, MachineServices services) {
        super("用机器做东西", Phase.RESOLVE,
                new ProgressTracker(NO_GROWTH_LIMIT_TICKS + 600, (long) input.maxSeconds() * 20 + 2400));
        this.input = input;
        this.services = services;
        this.targets = new MachineTargets(services);
        this.experience = new MachineRunExperience(services);
    }
    @Override protected Action enter(Phase phase) {
        Action next = prepared;
        prepared = null;
        return next;
    }

    @Override protected Next<Phase> tick(Phase phase, TickContext context) {
        experience.advance(context.gameTick());
        return switch (phase) {
            case RESOLVE -> resolve(context);
            case RECIPE -> pickRecipe(context);
            case CLEAR -> clearConflicts(context);
            case PEEK -> peek(context);
            case GATHER -> gather(context);
            case FEED -> feed(context);
            case SWITCH -> flipSwitch(context);
            case WAIT -> waitForOutput(context);
            case COLLECT -> collect(context);
            case FULL -> full(context);
        };
    }

    // 认机器：目标那一格要有机器类型认领；出口基线在这里记下，之后的增长才算这次的。
    private Next<Phase> resolve(TickContext context) {
        MachineTargets.Resolution resolved = targets.resolve(input.target());
        if (resolved instanceof MachineTargets.Resolution.DeadEnd dead) {
            return Next.fail(dead.problem());
        }
        MachineTargets.Resolution.Found found = (MachineTargets.Resolution.Found) resolved;
        if (found.state() == null) {
            return Next.fail(Problem.of(Problem.Kind.UNREACHABLE,
                    "目标那一格还没加载，动不了机器", "先走近一点再试"));
        }
        type = services.claiming(found.state());
        feeding = type == null ? null : type.feeding().orElse(null);
        cell = found.cell();
        if (type == null) {
            return Next.fail(services.unclaimedHere(found.state(), "用机器做东西"));
        }
        // 出口怎么看在这里定：掉地上的看那一块地，界面里的投料前点开看，别的站在旁边读。
        dropArea = type.dropArea(cell).orElse(null);
        menuExit = dropArea == null && !type.outputVisible(cell);
        watch.baseline = menuExit ? 0 : outputCount(input.item());
        recordProgress("认出了" + describeMachine() + (menuExit ? "；出口在界面里，投料前点开看一眼原有几件"
                : "；出口里现在有 " + watch.baseline + " 件" + (input.item() == null ? "" : " " + input.item())));
        // 蓝图桌写蓝图、蓝图加农炮照蓝图施工：不按配方投料，整段交给机器类型；给了蓝图却不是这种机器就当场说。
        Optional<FullRun> whole = feeding == null ? Optional.empty()
                : feeding.fullRun(cell, new RunRequest(input.item(), input.count(), input.file(),
                        input.anchor(), input.rotation(), input.maxSeconds(), input.waitForOutput()),
                        input.permissions());
        if (whole.isPresent()) {
            fullRun = whole.get();
            prepared = fullRun;
            return Next.go(Phase.FULL, describeMachine() + "从头做到尾");
        }
        if (input.file() != null) {
            return Next.fail(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE,
                    describeMachine() + "不收蓝图：file、anchor 只给蓝图桌（写蓝图）和蓝图加农炮（照蓝图施工）",
                    "去掉 file、anchor 按配方做，或换成蓝图桌、蓝图加农炮"));
        }
        // 发电机这类烧燃料的：item 就是燃料，备齐直接投，不查配方；不吃料的发电机没有可投的格子，照实说不用投。
        FuelUse fuel = feeding == null ? FuelUse.RECIPE : feeding.fuelUse(cell);
        if (input.item() != null && fuel.kind() == FuelUse.Kind.NO_FUEL) {
            return Next.fail(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE,
                    describeMachine() + "不烧燃料、没有燃料格，不用投料：" + fuel.note(),
                    "不给 item 只看它的读数，或换一台烧燃料的发电机"));
        }
        if (input.item() != null && fuel.kind() == FuelUse.Kind.FUEL) {
            Optional<String> blocked = feeding.whyCannotFeed(cell, input.item());
            if (blocked.isPresent()) {
                return Next.fail(cannotFeedProblem(blocked.get()));
            }
            fuelRun = true;
            notes.add(describeMachine() + "烧的燃料：" + fuel.note());
            FeedPlan.Entry fuelEntry = new FeedPlan.Entry(input.item(), input.count(), false);
            toGather.add(fuelEntry);
            toFeed.add(fuelEntry);
            return Next.go(Phase.GATHER, "把 " + input.item() + " 当燃料投进" + describeMachine()
                    + "，先备 " + input.count() + " 件");
        }
        return input.item() == null
                ? Next.go(Phase.SWITCH, "没说要做什么，只开机")
                : Next.go(Phase.RECIPE, "查这台机器做 " + input.item() + " 的配方");
    }

    // 选工序：查到的配方里要有在这台机器上做的；多候选时按存量、主副产与原料常规度择优，不再盲选第 0 条。
    private Next<Phase> pickRecipe(TickContext context) {
        RecipeLookup.Answer answer = services.recipes().making(input.item());
        List<ShownRecipe> atMachine = answer.recipes().stream()
                .filter(candidate -> candidate.madeAt(type.id())).toList();
        if (atMachine.isEmpty()) {
            // 配方查看器没装时看不出"在哪做"，如实说；装了还是没有，就是这台机器做不了。
            String withoutViewer = answer.answered() ? "" : "（这个实例没有配方查看器，看不出哪些配方在哪台机器上做）";
            return Next.fail(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE,
                    "查到的配方里没有在" + describeMachine() + "上做 " + input.item() + " 的" + withoutViewer,
                    "先 lookup 查这台机器能做什么"));
        }
        recipe = MachineRecipeChoice.choose(atMachine, input.item(), input.count(), services.world()::carriedCount,
                candidate -> experience.recipePreference(candidate, type.id(), input.item(), cell, context.gameTick()));
        experience.begin(recipe, type.id(), input.item(), cell, context.gameTick());
        if (atMachine.size() > 1) {
            notes.add("查到 " + atMachine.size() + " 条都能在这台机器上做，优先选了 "
                    + MachineRecipeChoice.describeChoice(recipe));
        }
        batches = MachineIngredients.batchesNeeded(recipe, input.item(), input.count());
        recordProgress("选中配方 " + recipe.category() + "，要做 " + batches + " 批");
        // 这条配方在这台机器怎么投，一次解析成计划：每格几件、谁先投、机内冲突。
        plan = feeding == null ? MachineFeeding.standard(null, cell, recipe, batches)
                : feeding.plan(cell, recipe, batches, input.permissions());
        // 压印器等机器若槽内占着早先遗留的异种模板、半成品或异种输出，先按计划里的腾空动作
        // 开窗取回角色背包，腾空后重算计划再备料投料。
        if (plan.clearing().isPresent()) {
            prepared = plan.clearing().get();
            return Next.go(Phase.CLEAR, "先取出" + describeMachine() + "里占着的不兼容物品");
        }
        return queueIngredients();
    }

    // 冲突占槽物取回背包后刷新出口基线，再按腾空后的槽位计算实际还缺的原料与模板。
    private Next<Phase> clearConflicts(TickContext context) {
        return switch (runAction(context)) {
            case ActionStatus.Running running -> Next.stay();
            case ActionStatus.Done done -> {
                watch.baseline = menuExit ? 0 : outputCount(input.item());
                notes.add("开工前先从" + describeMachine() + "取出了占槽的不兼容物品");
                recordProgress("已腾空" + describeMachine() + "里的冲突槽位");
                // 腾空后槽位变了：重算计划，还缺的原料与模板按腾空后的槽位算。
                plan = feeding == null ? MachineFeeding.standard(null, cell, recipe, batches)
                        : feeding.plan(cell, recipe, batches, input.permissions());
                yield queueIngredients();
            }
            case ActionStatus.Failed failed -> Next.fail(failed.problem());
        };
    }

    private Next<Phase> queueIngredients() {
        notes.addAll(plan.notes());
        // 没有自动投料能力的机器（例如动力合成器阵列、管道等）在备料前直接明确失败，不白跑去备料。
        if (feeding == null && !plan.entries().isEmpty()) {
            return Next.fail(Problem.of(Problem.Kind.UNSUPPORTED,
                    describeMachine() + "不支持 machine_run 自动投料（没有自动投料方法）",
                    "如该机器支持配置格位请改用 machine_configure，否则改用 use 或漏斗/管道手动投料"));
        }
        // 备料队按同名原料合并总量一次拿齐，投料队保留原计划的逐格投放条目，两段职责彻底分离。
        toGather.clear();
        toFeed.clear();
        toGather.addAll(MachineIngredients.consolidateForGather(plan.entries()));
        toFeed.addAll(plan.entries());
        // 机内仍占着与这条配方不兼容的物品（腾空过但没腾干净）：备料前直接如实说明，不白跑一趟拿料。
        if (plan.conflict().isPresent()) {
            return Next.fail(cannotFeedProblem(plan.conflict().get()));
        }
        // 现场机器朝向不对、缺少配套台位这类摆法原因，备料前如实说明，不白跑一趟拿料。
        String probe = toGather.isEmpty() ? input.item() : toGather.peek().item();
        if (probe != null && feeding != null) {
            Optional<String> blocked = feeding.whyCannotFeed(cell, probe);
            if (blocked.isPresent()) {
                return Next.fail(cannotFeedProblem(blocked.get()));
            }
        }
        // 不等待出货（wait=false）时不会回头点数新产出，省去开工前打开界面看出口基线的多余动作。
        if (menuExit && input.waitForOutput()) {
            peeking = services.interactions().lookIntoMenu(cell, input.item(), false, input.permissions())
                    .orElse(null);
            if (peeking != null) {
                prepared = peeking;
                return Next.go(Phase.PEEK, "开工前点开" + describeMachine() + "看一眼出口");
            }
        }
        return afterPeek();
    }

    private Next<Phase> afterPeek() {
        return Next.go(toGather.isEmpty() ? Phase.SWITCH : Phase.GATHER,
                toGather.isEmpty() ? "不用再往机器里补料，去开机或等产物" : "备投料要的东西");
    }

    // 开工前看一眼界面里的出口：原有几件记成起点，回头看时只算新出的；看不成就说不清原有几件，照常开工。
    private Next<Phase> peek(TickContext context) {
        return switch (runAction(context)) {
            case ActionStatus.Running running -> Next.stay();
            case ActionStatus.Done done -> {
                watch.baseline = peeking.seen();
                notes.addAll(peeking.notes());
                recordProgress("开工前出口里有 " + watch.baseline + " 件 " + input.item());
                yield afterPeek();
            }
            case ActionStatus.Failed failed -> {
                notes.add("开工前没看成出口（" + failed.problem().message() + "），出口里原有几件说不清，回头看到的都算这次的");
                yield afterPeek();
            }
        };
    }

    // 备料：备料队已按同名原料合并成总量，先扣掉角色随身已有的件数，够数直接跳过，差一点一次性补齐差额。
    private Next<Phase> gather(TickContext context) {
        if (action() != null) {
            return switch (runAction(context)) {
                case ActionStatus.Running running -> Next.stay();
                case ActionStatus.Done done -> {
                    toGather.poll();
                    yield Next.go(toGather.isEmpty() ? Phase.FEED : Phase.GATHER,
                            toGather.isEmpty() ? "料备齐了" : "拿到了一样料，接着备下一样");
                }
                case ActionStatus.Failed failed -> Next.fail(Problem.of(Problem.Kind.NEED_ITEM,
                        "备投料要的东西没拿齐：" + failed.problem().message(),
                        failed.problem().suggestion()));
            };
        }
        while (!toGather.isEmpty()) {
            FeedPlan.Entry next = toGather.peek();
            WantedItem wanted = new WantedItem(next.item());
            int available = Math.max(0, services.world().carriedCount(wanted));
            int missing = next.count() - available;
            if (missing <= 0) {
                toGather.poll();
                recordProgress("身上已有 " + next.item() + " ×" + available + "，够投 " + next.count() + " 件");
                continue;
            }
            prepared = services.needs().actionFor(new ItemRequest(wanted, missing,
                    "投进机器的料"), input.permissions(), records());
            return Next.go(Phase.GATHER, available > 0
                    ? "身上已有 " + next.item() + " ×" + available + "，再去补 " + missing + " 件"
                    : "去拿 " + next.item() + " ×" + missing);
        }
        return Next.go(Phase.FEED, "料备齐了");
    }

    // 投料：交给机器类型的投法（手持右键顶面、放进输入槽），投好一样记一样；
    // 现场朝向不对或缺配套台位导致给不出投法的，按现场摆法原因报 NOT_POSSIBLE_HERE；
    // 连摆法原因都没有的是联动认领了机器但没接投料方法，如实按 UNSUPPORTED 说，不再误报成机器不收这种物品。
    private Next<Phase> feed(TickContext context) {
        if (action() != null) {
            return switch (runAction(context)) {
                case ActionStatus.Running running -> Next.stay();
                case ActionStatus.Done done -> {
                    settleFeed(toFeed.poll());
                    yield Next.go(toFeed.isEmpty() ? Phase.SWITCH : Phase.FEED,
                            toFeed.isEmpty() ? (fuelRun ? "燃料投完了" : "投料完了，开机") : "投进去一样，接着投下一样");
                }
                case ActionStatus.Failed failed -> {
                    // 取回残留物后燃料也可能放不进去，背包已增加的照样入账。
                    if (feedReporting != null) feedReporting.recovered().forEach(this::recordChange);
                    yield stop(failed.problem());
                }
            };
        }
        FeedPlan.Entry next = toFeed.peek();
        if (next == null) {
            return Next.go(Phase.SWITCH, "投料完了，开机");
        }
        // 这种机器根本没有投料本事（管道、线缆格）：与给不出投法一样按"投不了"如实收场。
        Optional<Action> offering = feeding == null ? Optional.empty()
                : feeding.feed(cell, next, input.permissions());
        return offering
                .map(action -> {
                    prepared = action;
                    feedReporting = action instanceof FeedReport report ? report : null;
                    return Next.go(Phase.FEED, "把 " + next.item() + " 投进" + describeMachine());
                })
                .orElseGet(() -> {
                    Optional<String> blocked = feeding == null ? Optional.empty()
                            : feeding.whyCannotFeed(cell, next.item());
                    return stop(blocked
                            .map(this::cannotFeedProblem)
                            .orElseGet(() -> Problem.of(Problem.Kind.UNSUPPORTED,
                                    describeMachine() + "投不了 " + next.item() + "：联动认得这台机器，但还没接它的投料方法",
                                    "用 use 打开它的界面手动放料试试")));
                });
    }

    private Problem cannotFeedProblem(String why) {
        return Problem.of(Problem.Kind.NOT_POSSIBLE_HERE, describeMachine() + "现在没法投料：" + why);
    }

    // 一样料投完记账：投法交得出实情（扔进去的）按进去的件数记，没进去的在哪写进说明；
    // 一下就整份放好的（手持右键放上置物台）按要投的件数记。没进去的不重投，交给 LLM 看说明再定。
    private MachineRunDetails.Fed settleFeed(FeedPlan.Entry asked) {
        int count = feedReporting == null ? asked.count() : feedReporting.delivered();
        if (feedReporting != null) {
            feedReporting.recovered().forEach(this::recordChange);
            notes.addAll(feedReporting.notes());
            feedReporting = null;
        }
        MachineRunDetails.Fed settled = new MachineRunDetails.Fed(asked.item(), count);
        fed.add(settled);
        if (count > 0) {
            recordChange(new Change(Change.Kind.ITEM_CONSUMED, asked.item(), count, "投进了" + describeMachine()));
        }
        recordProgress(count == asked.count() ? "投进了 " + asked.item() + " ×" + count
                : "要投 " + asked.item() + " ×" + asked.count() + "，进去了 " + count + " 件");
        return settled;
    }

    // 开机：在转就不拨；读数说停着的，走近右键拨一下；别的读数不预判，投了料等产物见分晓。
    // 投的是燃料时到这里就收场：发电机有燃料自己烧，右键只会打开它的界面。
    private Next<Phase> flipSwitch(TickContext context) {
        if (fuelRun) {
            return finishFuel();
        }
        MachineState now = type.state(cell);
        if (now.activity() == MachineState.Activity.RUNNING) {
            recordProgress("机器本来就在转，不拨开关");
            return Next.go(Phase.WAIT, "机器在转，等产物");
        }
        if (now.activity() != MachineState.Activity.OFFLINE) {
            recordProgress("机器读数：" + describeState(now) + "，先等产物看做不做");
            return Next.go(Phase.WAIT, "看不出停着，等产物");
        }
        if (action() != null) {
            return switch (runAction(context)) {
                case ActionStatus.Running running -> Next.stay();
                // 走近那一步完成，重进阶段装右键；右键完成也重进阶段，下一刻转入等待。
                case ActionStatus.Done done -> Next.go(Phase.SWITCH,
                        switching.before() == null ? "走到了开关跟前" : "拨过了，去等产物");
                case ActionStatus.Failed failed -> stop(failed.problem());
            };
        }
        if (switching == null) {
            switching = new Switching(null);
            prepared = services.close().toward(ApproachTarget.ofBlock(cell), input.permissions());
            return Next.go(Phase.SWITCH, describeMachine() + "停着，走到开关跟前");
        }
        if (switching.before() == null) {
            // 出手前冻结方块状态，拨没拨得动以状态变没变为准。
            BlockState before = worldState();
            switching = new Switching(before);
            prepared = services.interactions().useBlock(cell,
                    InteractionConfirmation.blockChanged(cell, before));
            return Next.go(Phase.SWITCH, "右键拨一下开关");
        }
        recordAttempt("拨开关", "右键过了，开关读数 " + describeState(type.state(cell)));
        return Next.go(Phase.WAIT, "开关拨过了，等产物");
    }

    // 等产物：出口里目标物品的增长是进展；到量、到时限或久无新货就收，不等死。wait=false 时投料开机即直接收场。
    private Next<Phase> waitForOutput(TickContext context) {
        if (input.item() == null) {
            return finishRun(true);
        }
        if (!input.waitForOutput()) {
            return finishWithoutWaiting();
        }
        if (menuExit) {
            return peeking == null ? unseenOutput() : lookBack(context);
        }
        long tick = context.gameTick();
        watch.lastTick = tick;
        if (watch.startTick < 0) {
            watch.startTick = tick;
            watch.lastGrowthTick = tick;
            watch.nextPollTick = tick;
        }
        if (tick >= watch.nextPollTick) {
            watch.nextPollTick = tick + POLL_INTERVAL_TICKS;
            int made = outputCount(input.item()) - watch.baseline;
            if (made > watch.produced) {
                watch.produced = made;
                watch.lastGrowthTick = tick;
                recordProgress("出口新增 " + made + " 件 " + input.item());
            }
        }
        if (watch.produced >= input.count()) {
            return Next.go(Phase.COLLECT, "出够了 " + watch.produced + " 件");
        }
        if (tick - watch.lastGrowthTick >= NO_GROWTH_LIMIT_TICKS) {
            notes.add("等了 " + NO_GROWTH_LIMIT_TICKS / 20 + " 秒没看到出口新增，机器读数："
                    + describeState(type.state(cell)));
            return Next.go(Phase.COLLECT, "久无新货，收手");
        }
        if (tick - watch.startTick >= (long) input.maxSeconds() * 20) {
            notes.add("等到 " + input.maxSeconds() + " 秒上限，出口观察到新增 " + watch.produced + " 件，机器读数："
                    + describeState(type.state(cell)));
            return Next.go(Phase.COLLECT, "到了等待上限，收手");
        }
        return Next.stay();
    }

    // 出口在界面里：交给回头看产物——等一个周期、点开看、出了就收；收手后按它交回的账结算。
    private Next<Phase> lookBack(TickContext context) {
        if (lookBack == null) {
            LookBackSchedule schedule = new LookBackSchedule(
                    LookBackSchedule.cycleTicks(recipe == null ? null : recipe.definition()), watch.baseline);
            lookBack = new MenuOutputLookBack(services.interactions(), cell, input.item(), input.count(),
                    input.collect(), input.permissions(), (long) input.maxSeconds() * 20, schedule);
            prepared = lookBack;
            return Next.go(Phase.WAIT, "隔一个加工周期回去点开" + describeMachine() + "看产物");
        }
        return switch (runAction(context)) {
            case ActionStatus.Running running -> Next.stay();
            case ActionStatus.Done done -> settleLookBack(null);
            case ActionStatus.Failed failed -> settleLookBack(failed.problem());
        };
    }

    // 回头看收手：出了几件、收进背包几件、等了多久看了几回照它的账写；够数算完成，
    // 几回都没出、到了上限、看不成都按部分完成，附机器读数，交给 LLM 看是没电、没转还是配方不对。
    private Next<Phase> settleLookBack(Problem problem) {
        watch.produced = lookBack.produced();
        watch.collected = lookBack.collected();
        notes.addAll(lookBack.notes());
        if (watch.collected > 0) {
            recordChange(Change.of(Change.Kind.ITEM_GAINED, input.item(), watch.collected));
        }
        int preExistingCollected = Math.min(watch.baseline, Math.max(0, watch.collected - watch.produced));
        if (preExistingCollected > 0) {
            notes.add("收进背包的 " + watch.collected + " 件里有 " + preExistingCollected + " 件是开工前就在出口里的");
        }
        if (lookBack.leftInExit() > 0) {
            notes.add(lookBack.leftInExit() + " 件 " + input.item() + " 未收进背包"
                    + (input.collect() ? "（去向未确认）" : "（按要求不收）"));
        }
        String summary = MachineRunSummaries.outputSummary(describeMachine(), input, watch.produced, watch.collected,
                preExistingCollected)
                + "，投完料等了 " + lookBack.waitedTicks() / 20 + " 秒、回去点开看了 " + lookBack.looks() + " 回" + MachineRunSummaries.stockNote(services.world(), input, watch.produced);
        if (problem == null && lookBack.ending() == MenuOutputLookBack.Ending.ENOUGH) {
            return Next.done(TaskResult.done(summary));
        }
        String machine = describeState(type.state(cell)) + describeNetworks();
        Problem why = problem != null ? problem
                : lookBack.ending() == MenuOutputLookBack.Ending.NOTHING_NEW
                ? Problem.of(Problem.Kind.STUCK, "连着 " + LookBackSchedule.EMPTY_LOOKS_LIMIT
                        + " 回点开看都没看到出口新增 " + input.item() + "；机器读数：" + machine)
                : Problem.of(Problem.Kind.STUCK, "到了等待上限 " + input.maxSeconds() + " 秒，出口未见足量产物；机器读数：" + machine);
        return Next.done(TaskResult.builder(TaskResult.Status.PARTIAL, summary).problem(why).build());
    }

    // 收产物：拿得进背包就拿回，拿不进或不要了就留在出口，都如实写。
    private Next<Phase> collect(TickContext context) {
        if (!input.collect() || watch.produced == 0) {
            if (!input.collect()) {
                notes.add("按要求未收取出口观察到的 " + watch.produced + " 件");
            }
            return finishRun(false);
        }
        if (action() != null) {
            return switch (runAction(context)) {
                case ActionStatus.Running running -> Next.stay();
                case ActionStatus.Done done -> {
                    settleCollected();
                    yield finishRun(false);
                }
                case ActionStatus.Failed failed -> {
                    notes.add("从出口拿东西没成：" + failed.problem().message());
                    yield finishRun(false);
                }
            };
        }
        // 掉在地上的走过去一件件捡，别的照机器类型的拿法（置物台空手右键、石磨空手右键收产物格）。
        Optional<Action> taking = dropArea != null
                ? services.interactions().pickUpFrom(dropArea, input.item()).map(look -> (Action) look)
                : feeding == null ? Optional.empty()
                : feeding.take(cell, input.item(), watch.produced, input.permissions());
        return taking
                .map(action -> {
                    prepared = action;
                    collecting = action;
                    return Next.go(Phase.COLLECT, dropArea != null ? "去捡机器旁边地上的 " + input.item()
                            : "从出口拿回 " + watch.produced + " 件");
                })
                .orElseGet(() -> {
                    notes.add("这台机器的出口拿不进背包");
                    return finishRun(false);
                });
    }

    // 收到了几件：捡地上的按背包清点交回的件数算（地上原有的同种东西也会一起捡起来），别的按出口里出的件数算。
    private void settleCollected() {
        int got = watch.produced;
        if (collecting instanceof OutputLook look) {
            got = look.taken();
            notes.addAll(look.notes());
            if (got < watch.produced) {
                notes.add("出了 " + watch.produced + " 件，捡进背包 " + got + " 件，其余去向未确认");
            }
        }
        watch.collected = got;
        if (got > 0) {
            recordChange(Change.of(Change.Kind.ITEM_GAINED, input.item(), got));
        }
    }

    // 机器自己从头做到尾：动作跑完按它交回的件数、做全没有与说明结算；半路失败时做出过的照实算数。
    private Next<Phase> full(TickContext context) {
        if (action() == null) {
            return finishFull(null);
        }
        return switch (runAction(context)) {
            case ActionStatus.Running running -> Next.stay();
            case ActionStatus.Done done -> finishFull(null);
            case ActionStatus.Failed failed -> finishFull(failed.problem());
        };
    }

    private Next<Phase> finishFull(Problem problem) {
        watch.produced = fullRun.produced();
        notes.addAll(fullRun.notes());
        if (input.item() != null && watch.produced > 0) {
            watch.collected = watch.produced;
            recordChange(Change.of(Change.Kind.ITEM_GAINED, input.item(), watch.produced));
        }
        String made = describeMachine() + "做出了 " + watch.produced + (input.item() == null ? " 格" : " 件 " + input.item());
        if (problem != null) {
            return watch.produced == 0 ? Next.fail(problem)
                    : Next.done(TaskResult.builder(TaskResult.Status.PARTIAL, made + "，没做完").problem(problem).build());
        }
        if (fullRun.complete()) {
            return Next.done(TaskResult.done(made));
        }
        return Next.done(TaskResult.builder(TaskResult.Status.PARTIAL, made + "，没做完")
                .problem(Problem.of(Problem.Kind.STUCK, "没做完；机器读数：" + describeState(type.state(cell)))).build());
    }

    // 出口在界面里、这一处却点不开界面看（没接上界面）：投料开机到此为止，不对着读不到的出口干等，也不说做好了；
    // 做没做好交给 LLM 之后打开界面看。
    private Next<Phase> unseenOutput() {
        notes.add(describeMachine() + "的出口在界面里，这里点不开界面看：料投进去了，做没做好之后用 use 打开它看");
        if (input.collect()) notes.add("出口读不到，这次没收产物");
        return Next.done(TaskResult.builder(TaskResult.Status.PARTIAL,
                        "料投进了" + describeMachine() + "，出口读不到，没等产物")
                .problem(Problem.of(Problem.Kind.UNSUPPORTED, describeMachine() + "的出口这里读不到，等不了产物；"
                        + "机器读数：" + describeState(type.state(cell)) + describeNetworks()))
                .build());
    }

    // 燃料投完：要的都进去了算完成；燃料格放不下的按部分完成，读数照给，发电没发电由读数与 LLM 再看。
    private Next<Phase> finishFuel() {
        int delivered = fuelDelivered();
        String line = "往" + describeMachine() + "里投了 " + delivered + " 件 " + input.item() + " 当燃料；机器读数："
                + describeState(type.state(cell)) + describeNetworks();
        if (delivered >= input.count()) {
            return Next.done(TaskResult.done(line));
        }
        return Next.done(TaskResult.builder(TaskResult.Status.PARTIAL, line)
                .problem(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE,
                        "要投 " + input.count() + " 件，燃料格只放进去 " + delivered + " 件",
                        "燃料格满了就等它烧掉一些再投，或少投几件"))
                .build());
    }

    private int fuelDelivered() {
        return fed.stream().mapToInt(MachineRunDetails.Fed::count).sum();
    }

    // 投料开机即走（wait=false）：不进入轮询或回头看等待，跳过本次收货，附上预估加工周期与机器读数方便调用方配 timer 回头来取。
    private Next<Phase> finishWithoutWaiting() {
        String cycleHint = MachineRunSummaries.describeCycleHint(recipe, batches);
        notes.add(input.collect()
                ? "wait=false 不等待出货，已跳过本次收货，可配 timer 稍后自行来取"
                : "wait=false 不等待出货，不收产物，可配 timer 稍后查看");
        notes.add(cycleHint + "（按配方或常规周期估，实际受加速升级与转速影响）");
        String machine = describeState(type.state(cell)) + describeNetworks();
        boolean fedAny = fed.stream().anyMatch(entry -> entry.count() > 0);
        String summary = MachineRunSummaries.noWaitSummary(describeMachine(), fedAny, input.collect(), cycleHint, machine);
        return Next.done(TaskResult.done(summary));
    }

    // 收尾：出了要的量算完成，差一点按部分完成，机器读数与网络读数一起给。
    private Next<Phase> finishRun(boolean justSwitchedOn) {
        String machine = describeState(type.state(cell)) + describeNetworks();
        if (justSwitchedOn) {
            String observed = switching != null ? "已拨过开关" : "已查看机器状态";
            return Next.done(TaskResult.done(observed + "；机器读数：" + machine));
        }
        String summary = MachineRunSummaries.outputSummary(describeMachine(), input, watch.produced, watch.collected, 0)
                + MachineRunSummaries.stockNote(services.world(), input, watch.produced);
        if (watch.produced >= input.count()) return Next.done(TaskResult.done(summary));
        return Next.done(TaskResult.builder(TaskResult.Status.PARTIAL, summary)
                .problem(Problem.of(Problem.Kind.STUCK, "没等到全部产物；机器读数：" + machine)).build());
    }

    // 投料往后的失败：投进去的与已出的照实算数，剩下的进剩余说明；一样没投按失败。
    private Next<Phase> stop(Problem problem) {
        if (fed.isEmpty() && watch.produced == 0) {
            return Next.fail(problem);
        }
        return Next.done(TaskResult.builder(TaskResult.Status.PARTIAL,
                        "做到一半停下：已投 " + describeFed() + "，出口新增 " + watch.produced + " 件")
                .problem(problem).build());
    }

    private String describeFed() {
        List<String> parts = new ArrayList<>();
        for (MachineRunDetails.Fed item : fed) {
            parts.add(item.item() + " ×" + item.count());
        }
        return String.join("、", parts);
    }

    /** 出口里目标物品现在有几件（掉地上的数那一块地）；没给目标物品或读不到按 0 算：等的是增长，基线之下不会误报。 */
    private int outputCount(String itemId) {
        if (itemId == null) {
            return 0;
        }
        if (dropArea != null) {
            return services.world().itemsOnGround(dropArea, itemId);
        }
        return type.output(cell).stream()
                .filter(shown -> shown.itemId().equals(itemId))
                .mapToInt(shown -> shown.count())
                .sum();
    }

    private String describeMachine() {
        return type.name();
    }

    private String describeState(MachineState state) {
        return MachineRunSummaries.describeState(state);
    }

    private String describeNetworks() {
        return MachineRunSummaries.describeNetworks(services.networkReaders(), cell);
    }

    private BlockState worldState() {
        return services.world().stateAt(cell).orElse(null);
    }

    @Override protected ResultDetails details() {
        if (type == null) {
            // 没认出机器就结束的（目标没落实）：没有机器读数可给。
            return new MachineRunDetails(null, 0, fed, watch.produced, watch.collected, 0, 0, "", notes);
        }
        return new MachineRunDetails(recipe == null ? null
                        : new MachineRunDetails.Recipe(recipe.category(), recipe.recipeId()),
                batches, fed, watch.produced, watch.collected, waitedSeconds(),
                lookBack == null ? 0 : lookBack.looks(), describeState(type.state(cell)), notes);
    }

    // 等产物等了多久：回头看的按它的账，站在旁边盯着的按开始等到最后一次看出口。
    private int waitedSeconds() {
        if (lookBack != null) {
            return (int) (lookBack.waitedTicks() / 20);
        }
        return watch.startTick < 0 ? 0 : (int) ((watch.lastTick - watch.startTick) / 20);
    }

    @Override protected List<String> remaining() {
        if (fuelRun) {
            int unfed = input.count() - fuelDelivered();
            return unfed <= 0 ? List.of() : List.of("还有 " + unfed + " 件燃料 " + input.item() + " 没投进去");
        }
        if (!input.waitForOutput()) {
            return toFeed.isEmpty() ? List.of() : List.of("还有 " + toFeed.size() + " 项料没投进" + describeMachine());
        }
        int left = input.count() - watch.produced;
        if (input.item() == null || left <= 0) {
            return List.of();
        }
        if (lookBack != null || watch.startTick >= 0) {
            return List.of("出口尚未观察到目标中的 " + left + " 件 " + input.item() + "，可另查网络库存");
        }
        return List.of("还差 " + left + " 件 " + input.item());
    }

    @Override protected String describePhase(Phase value) {
        return switch (value) {
            case RESOLVE -> "认机器";
            case RECIPE -> "选工序";
            case CLEAR -> "腾空机器冲突槽位";
            case PEEK -> "开工前看一眼出口";
            case GATHER -> "备料";
            case FEED -> "投料";
            case SWITCH -> "开机";
            case WAIT -> "等产物";
            case COLLECT -> "收产物";
            case FULL -> "机器自己做";
        };
    }

    @Override protected void onSettled(TaskResult result, CloseReason reason) {
        AttemptEnd end = switch (result.status()) {
            case DONE -> input.waitForOutput() ? AttemptEnd.DONE : AttemptEnd.UNKNOWN;
            case CANCELLED -> AttemptEnd.CANCELLED;
            case PARTIAL, FAILED -> AttemptEnd.BLOCKED;
        };
        String why = end == AttemptEnd.UNKNOWN ? "left_running"
                : result.problem() == null ? reason.name() : result.problem().kind().name();
        experience.finish(end, why);
    }
}
