// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import org.maiwithu.maicraft.behavior.inventory.containers.BucketInput;
import org.maiwithu.maicraft.game.world.FluidBuckets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.maiwithu.maicraft.ability.machine.spi.FeedPlan;
import org.maiwithu.maicraft.ability.machine.spi.FuelUse;
import org.maiwithu.maicraft.ability.machine.spi.FullRun;
import org.maiwithu.maicraft.ability.machine.spi.MachineFeeding;
import org.maiwithu.maicraft.ability.machine.spi.MachineState;
import org.maiwithu.maicraft.ability.machine.spi.MachineType;
import org.maiwithu.maicraft.ability.machine.spi.RunRequest;
import org.maiwithu.maicraft.behavior.approach.ApproachTarget;
import org.maiwithu.maicraft.behavior.recipe.RecipeLookup;
import org.maiwithu.maicraft.behavior.recipe.ShownRecipe;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.game.world.ItemNameGlossary;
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
import org.maiwithu.maicraft.kernel.task.TaskRecords;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.ability.machine.MachineRunFacts.Switching;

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

    /** 这么久没有新东西出炉，就当作不再出，如实结算；加工总有一个周期，长过它就该看读数了。 */
    static final int NO_GROWTH_LIMIT_TICKS = 20 * 60;

    final MachineRunInput input;
    final MachineServices services;
    private final MachineTargets targets;
    private final MachineRunExperience experience;
    MachineType type;
    /** 认出的机器收料出货的本事；这种机器不收料不出货时为 null（管道、线缆格这类不收料的东西）。 */
    MachineFeeding feeding;
    BlockPos cell;
    /** 选中的配方与要做的批数；只开机时没有。 */
    ShownRecipe recipe;
    int batches;
    /** 往机器里备料与投料的队与账，见 FeedsMachine。 */
    final FeedsMachine feeds = new FeedsMachine(this);
    final List<String> notes = new ArrayList<>();
    /** 产物出口的观察与收取，见 OutputWatch。 */
    final OutputWatch output = new OutputWatch(this);
    /** 开关那两步：走近了没有、出手前方块长什么样。 */
    private Switching switching;
    /** 下一刻要推进的动作：上一刻按现场备好，进入阶段时交给基类。 */
    Action prepared;
    /** 机器自己从头做到尾的那一次（蓝图桌写蓝图、蓝图加农炮施工）；按配方做的为 null。 */
    private FullRun fullRun;
    /** 这次是往发电机这类烧燃料的机器里投燃料：item 就是燃料，投完就收场，不拨开关、不等产物。 */
    boolean fuelRun;

    // 备料投料与出口观察两个现场部件住在各自的类里，它们推进动作与记账经这几个口子用基类的能力。
    ActionStatus runActionOnce(TickContext context) {
        return runAction(context);
    }

    Action currentAction() {
        return action();
    }

    void noteProgress(String progress) {
        recordProgress(progress);
    }

    void noteChange(Change change) {
        recordChange(change);
    }

    TaskRecords taskRecords() {
        return records();
    }

    MachineRunTask(MachineRunInput input, MachineServices services) {
        super("用机器做东西", Phase.RESOLVE,
                new ProgressTracker(NO_GROWTH_LIMIT_TICKS + 600, (long) input.maxSeconds() * 20 + 2400));
        this.input = input;
        this.services = services;
        this.targets = new MachineTargets(services);
        this.experience = new MachineRunExperience(services);
    }

    /** 回执摘要末尾追加物品名对照行：ids 给这段文本可能出现的物品 ID 全集，文本没出现或当前语言没有名字的不生成。 */
    String withNameGlossary(String summary, List<String> itemIds) {
        return ItemNameGlossary.append(summary, itemIds, services.localizedNames());
    }
    /** 只有已经安排好下一眼的界面出口才能交出身体，整段动作与地上掉落物仍由角色看守。 */
    long nextLook() {
        return phase() == Phase.WAIT && output.lookBack != null ? output.lookBack.nextLook() : -1;
    }

    void waiting(long tick, boolean overlapping) {
        experience.waitForOutput(tick, overlapping);
    }

    @Override protected Action enter(Phase phase) {
        Action next = prepared;
        prepared = null;
        return next;
    }

    @Override protected Next<Phase> tick(Phase phase, TickContext context) {
        // 单台关着界面的空等也不占用身体，整段耗时仍含等待。正在回看和需要看守的出口照常记操作。
        long now = context.gameTick();
        if (nextLook() > now) experience.waitForOutput(now, false);
        else experience.advance(now);
        return switch (phase) {
            case RESOLVE -> resolve(context);
            case RECIPE -> pickRecipe(context);
            case CLEAR -> clearConflicts(context);
            case PEEK -> output.peek(context);
            case GATHER -> feeds.gather(context);
            case FEED -> feeds.feed(context);
            case SWITCH -> flipSwitch(context);
            case WAIT -> output.waitForOutput(context);
            case COLLECT -> output.collect(context);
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
        // 点名满桶只做补给，不按桶去查产物，也不拿补给数量当生产量。
        var buckets = feeding == null ? Optional.<BucketInput>empty() : feeding.bucketInput();
        if (input.file() == null && input.item() != null && buckets.isPresent()
                && FluidBuckets.fluidIn(input.item()).isPresent()) {
            experience.beginBuckets(type.id(), input.item(), cell, context.gameTick());
            return feeds.prepareBuckets(buckets.get());
        }
        // 出口怎么看在这里定：掉地上的看那一块地，界面里的投料前点开看，别的站在旁边读。
        output.dropArea = type.dropArea(cell).orElse(null);
        output.menuExit = output.dropArea == null && !type.outputVisible(cell);
        output.watch.baseline = output.menuExit ? 0 : output.outputCount(input.item());
        recordProgress("认出了" + describeMachine() + (output.menuExit ? "；出口在界面里，投料前点开看一眼原有几件"
                : "；出口里现在有 " + output.watch.baseline + " 件" + (input.item() == null ? "" : " " + input.item())));
        // 蓝图桌写蓝图、蓝图加农炮照蓝图施工：不按配方投料，整段交给机器类型；给了蓝图却不是这种机器就当场说。
        Optional<FullRun> whole = feeding == null ? Optional.empty()
                : feeding.fullRun(cell, new RunRequest(input.item(), input.count(), input.file(),
                        input.anchor(), input.rotation(), input.maxSeconds(), input.waitForOutput()),
                        input.permissions());
        if (whole.isPresent()) {
            fullRun = whole.get();
            prepared = fullRun;
            // 整段动作不会进入选配方阶段，在交给机器前开表，下一刻真正执行才计时。
            experience.beginDirect(type.id(), input.item(), cell, true, context.gameTick());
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
                return Next.fail(feeds.cannotFeedProblem(blocked.get()));
            }
            fuelRun = true;
            experience.beginDirect(type.id(), input.item(), cell, false, context.gameTick());
            notes.add(describeMachine() + "烧的燃料：" + fuel.note());
            FeedPlan.Entry fuelEntry = new FeedPlan.Entry(input.item(), input.count(), false);
            feeds.toGather.add(fuelEntry);
            feeds.toFeed.add(fuelEntry);
            return Next.go(Phase.GATHER, "把 " + input.item() + " 当燃料投进" + describeMachine()
                    + "，先备 " + input.count() + " 件");
        }
        if (input.item() == null) experience.beginDirect(type.id(), null, cell, false, context.gameTick());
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
        recipe = experience.choose(atMachine, type.id(), input.item(), input.count(), cell);
        batches = MachineIngredients.batchesNeeded(recipe, input.item(), input.count());
        experience.begin(recipe, type.id(), input.item(), batches, cell, context.gameTick());
        if (atMachine.size() > 1) {
            notes.add("查到 " + atMachine.size() + " 条都能在这台机器上做，优先选了 "
                    + MachineRecipeChoice.describeChoice(recipe));
        }
        recordProgress("选中配方 " + recipe.category() + "，要做 " + batches + " 批");
        // 这条配方在这台机器怎么投，一次解析成计划：每格几件、谁先投、机内冲突。
        feeds.plan = feeding == null ? MachineFeeding.standard(null, cell, recipe, batches)
                : feeding.plan(cell, recipe, batches, input.permissions());
        // 压印器等机器若槽内占着早先遗留的异种模板、半成品或异种输出，先按计划里的腾空动作
        // 开窗取回角色背包，腾空后重算计划再备料投料。
        if (feeds.plan.clearing().isPresent()) {
            prepared = feeds.plan.clearing().get();
            return Next.go(Phase.CLEAR, "先取出" + describeMachine() + "里占着的不兼容物品");
        }
        return feeds.queueIngredients();
    }

    // 冲突占槽物取回背包后刷新出口基线，再按腾空后的槽位计算实际还缺的原料与模板。
    private Next<Phase> clearConflicts(TickContext context) {
        return switch (runAction(context)) {
            case ActionStatus.Running running -> Next.stay();
            case ActionStatus.Done done -> {
                output.watch.baseline = output.menuExit ? 0 : output.outputCount(input.item());
                notes.add("开工前先从" + describeMachine() + "取出了占槽的不兼容物品");
                recordProgress("已腾空" + describeMachine() + "里的冲突槽位");
                // 腾空后槽位变了：重算计划，还缺的原料与模板按腾空后的槽位算。
                feeds.plan = feeding == null ? MachineFeeding.standard(null, cell, recipe, batches)
                        : feeding.plan(cell, recipe, batches, input.permissions());
                yield feeds.queueIngredients();
            }
            case ActionStatus.Failed failed -> Next.fail(failed.problem());
        };
    }

    // 开机：在转就不拨；读数说停着的，走近右键拨一下；别的读数不预判，投了料等产物见分晓。
    // 投的是燃料时到这里就收场：发电机有燃料自己烧，右键只会打开它的界面。
    private Next<Phase> flipSwitch(TickContext context) {
        if (fuelRun) {
            return feeds.finishFuel();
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

    Next<Phase> finishFull(Problem problem) {
        output.watch.produced = fullRun.produced();
        notes.addAll(fullRun.notes());
        if (input.item() != null && output.watch.produced > 0) {
            output.watch.collected = output.watch.produced;
            recordChange(Change.of(Change.Kind.ITEM_GAINED, input.item(), output.watch.produced));
        }
        String made = describeMachine() + "做出了 " + output.watch.produced
                + (input.item() == null ? " 格" : " 件 " + input.item());
        List<String> madeIds = input.item() == null ? List.of() : List.of(input.item());
        if (problem != null) {
            return output.watch.produced == 0 ? Next.fail(problem)
                    : Next.done(TaskResult.builder(TaskResult.Status.PARTIAL,
                            withNameGlossary(made + "，没做完", madeIds)).problem(problem).build());
        }
        if (fullRun.complete()) {
            return Next.done(TaskResult.done(withNameGlossary(made, madeIds)));
        }
        return Next.done(TaskResult.builder(TaskResult.Status.PARTIAL, withNameGlossary(made + "，没做完", madeIds))
                .problem(Problem.of(Problem.Kind.STUCK, "没做完；机器读数：" + describeState(type.state(cell)))).build());
    }

    // 收尾：出了要的量算完成，差一点按部分完成，机器读数与网络读数一起给。
    Next<Phase> finishRun(boolean justSwitchedOn) {
        String machine = describeState(type.state(cell)) + describeNetworks();
        if (justSwitchedOn) {
            String observed = switching != null ? "已拨过开关" : "已查看机器状态";
            return Next.done(TaskResult.done(observed + "；机器读数：" + machine));
        }
        String summary = withNameGlossary(
                MachineRunSummaries.outputSummary(describeMachine(), input, output.watch.produced, output.watch.collected, 0)
                        + MachineRunSummaries.stockNote(services.world(), input, output.watch.produced),
                input.item() == null ? List.of() : List.of(input.item()));
        if (output.watch.produced >= input.count()) return Next.done(TaskResult.done(summary));
        return Next.done(TaskResult.builder(TaskResult.Status.PARTIAL, summary)
                .problem(Problem.of(Problem.Kind.STUCK, "没等到全部产物；机器读数：" + machine)).build());
    }

    // 投料往后的失败：投进去的与已出的照实算数，剩下的进剩余说明；一样没投按失败。
    Next<Phase> stop(Problem problem) {
        if (feeds.fed.isEmpty() && output.watch.produced == 0) {
            return Next.fail(problem);
        }
        return Next.done(TaskResult.builder(TaskResult.Status.PARTIAL,
                        withNameGlossary("做到一半停下：已投 " + feeds.describeFed() + "，出口新增 "
                                + output.watch.produced + " 件", feeds.fedItemIds()))
                .problem(problem).build());
    }

    String describeMachine() {
        return type.name();
    }

    String describeState(MachineState state) {
        return MachineRunSummaries.describeState(state);
    }

    String describeNetworks() {
        return MachineRunSummaries.describeNetworks(services.networkReaders(), cell);
    }

    private BlockState worldState() {
        return services.world().stateAt(cell).orElse(null);
    }

    @Override protected ResultDetails details() {
        if (type == null) {
            // 没认出机器就结束的（目标没落实）：没有机器读数可给。
            return new MachineRunDetails(null, 0, feeds.fed, output.watch.produced, output.watch.collected, 0, 0, "", notes);
        }
        return new MachineRunDetails(recipe == null ? null
                        : new MachineRunDetails.Recipe(recipe.category(), recipe.recipeId()),
                batches, feeds.fed, output.watch.produced, output.watch.collected, output.waitedSeconds(),
                output.lookBack == null ? 0 : output.lookBack.looks(), describeState(type.state(cell)), notes);
    }

    @Override protected List<String> remaining() {
        if (feeds.directInput != null) {
            int missing = input.count() - feeds.deliveredCount();
            return missing <= 0 ? List.of() : List.of("还有 " + missing + " 桶 " + input.item() + " 未确认收下");
        }
        if (fuelRun) {
            int unfed = input.count() - feeds.deliveredCount();
            return unfed <= 0 ? List.of() : List.of("还有 " + unfed + " 件燃料 " + input.item() + " 没投进去");
        }
        if (!input.waitForOutput()) {
            return feeds.toFeed.isEmpty() ? List.of() : List.of("还有 " + feeds.toFeed.size() + " 项料没投进" + describeMachine());
        }
        int left = input.count() - output.watch.produced;
        if (input.item() == null || left <= 0) {
            return List.of();
        }
        if (output.lookBack != null || output.watch.startTick >= 0) {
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
            // 只有普通配方提前离场时出货仍未知。整段动作、燃料和开机按各自的确认结果结算。
            case DONE -> recipe != null && !input.waitForOutput() ? AttemptEnd.UNKNOWN : AttemptEnd.DONE;
            case CANCELLED -> AttemptEnd.CANCELLED;
            case PARTIAL, FAILED -> AttemptEnd.BLOCKED;
        };
        String why = end == AttemptEnd.UNKNOWN ? "left_running"
                : result.problem() == null ? reason.name() : result.problem().kind().name();
        // 不等出货便离开时，是否断电、堵口、何时完成都未知。配方周期只留在原价，不填入实测窗口。
        experience.finish(end, why);
    }
}
