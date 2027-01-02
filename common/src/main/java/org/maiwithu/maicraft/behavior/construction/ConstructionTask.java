// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.construction;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.core.BlockPos;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.progress.ProgressTracker;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.ReasonCounts;
import org.maiwithu.maicraft.kernel.result.ResultDetails;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.AttemptKey;
import org.maiwithu.maicraft.behavior.experience.AttemptRun;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.CloseReason;
import org.maiwithu.maicraft.kernel.task.Next;
import org.maiwithu.maicraft.kernel.task.PhasedTask;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 施工：把一份蓝图变成现实。对图核一遍 → 缺料去拿 → 清障 → 从低到高砌 → 倒桶 → 再核一遍（有限修补）→ 收回临时方块。
 * 开始时就全对的一个动作都不做；材料不够就建到材料尽头如实停下；受保护的格一次列出全部不动；
 * 做不了的格记进结果照建其余。全部对了是完成，否则部分完成带问题。
 */
public final class ConstructionTask extends PhasedTask<ConstructionTask.Phase> {

    /** 核对 → 备料 → 清障 → 砌筑 → 倒桶 → 验收 → 收回临时方块。 */
    public enum Phase { CHECK, SUPPLY, CLEAR, PLACE, POUR, VERIFY, CLEANUP }

    /** 验收不过最多再修几轮；同一批错误重复出现就停，不无限拆建。 */
    private static final int MAX_REPAIR_ROUNDS = 2;

    private final ConstructionInput input;
    private final ConstructionServices services;
    private final ConstructionSite site;
    private Action prepared;
    private boolean started;
    private boolean travelled;
    private int repairRounds;
    private Set<BlockPos> lastNeedingWork = Set.of();
    private CleanupWork cleanup;
    private List<BlockPos> temporariesLeft = List.of();
    /** 卡住转去善后时记下的卡住原因：善后做完照它收场。 */
    private Problem stuckProblem;
    /** 交出去的结果细节：收场时让使用方记一次账，之后照它给，不重复记。 */
    private ResultDetails settledDetails;
    private final AttemptRun run;

    public ConstructionTask(ConstructionInput input, ConstructionServices services) {
        this(input, services, null, false);
    }

    /**
     * 前后两遍分开动手时，拆改范围仍按整张图勘查；前一遍已经动过工时把这事实接过来，
     * 第二遍开工前不再重跑快照复核——复核保护的「勘查到开工」这一段已经在前一遍用掉了。
     */
    public ConstructionTask(ConstructionInput input, ConstructionServices services, SiteSurvey whole, boolean workAlreadyStarted) {
        super("施工", Phase.CHECK, new ProgressTracker(20L * 60, 20L * 60 * 120));
        this.input = input;
        this.services = services;
        // 开工前按联动放置规则换好每格的物品（带漏斗拿漏斗放），备料、换手、记账都认换过的物品。
        CellPlacements placements = CellPlacements.of(services.placementRules());
        Blueprint blueprint = input.blueprint();
        this.site = new ConstructionSite(new Blueprint(blueprint.dimension(), blueprint.anchor(),
                placements.withItems(blueprint.cells())), placements);
        this.site.shareSurvey(whole, workAlreadyStarted);
        this.run = new AttemptRun(services.attempts());
    }

    /** 这遍施工动过世界了吗：前后两遍分开施工时，后一遍开工前拿它承接「已动工」。 */
    public boolean touchedWorld() {
        return site.touchedWorld();
    }

    @Override protected Action enter(Phase phase) {
        Action next = prepared;
        prepared = null;
        return next;
    }

    @Override protected Next<Phase> tick(Phase phase, TickContext context) {
        if (action() != null || phase == Phase.VERIFY) {
            if (!run.active()) run.begin(key(), 0, context.gameTick());
            run.advance(context.gameTick());
        }
        return switch (phase) {
            case CHECK -> check(context);
            case SUPPLY -> runActionThen(context, this::toClear);
            case CLEAR -> runActionThen(context, this::toPlace);
            case PLACE -> runActionThen(context, this::toPour);
            case POUR -> runActionThen(context, () -> Next.go(Phase.VERIFY, "倒完了，再对一遍图"));
            case VERIFY -> action() == null ? verify() : runActionThen(context, this::verify);
            case CLEANUP -> action() == null ? finish() : runActionThen(context, this::finish);
        };
    }

    private AttemptKey key() {
        Blueprint blueprint = input.blueprint();
        BlockPos anchor = blueprint.anchor();
        String area = anchor.getX() + "/" + anchor.getY() + "/" + anchor.getZ();
        return new AttemptKey(blueprint.dimension(), "construct", "blueprint/" + blueprint.cells().size(), "hand", area);
    }

    @Override protected void onSettled(TaskResult result, CloseReason reason) {
        AttemptEnd end = switch (result.status()) {
            case DONE -> AttemptEnd.DONE;
            case CANCELLED -> AttemptEnd.CANCELLED;
            case PARTIAL, FAILED -> AttemptEnd.BLOCKED;
        };
        run.finishNow(end, result.problem() == null ? reason.name() : result.problem().kind().name());
    }

    // 对图核一遍：有格没加载就先走过去一次；全对就结束；挖不动的记做不了；然后去备料。
    private Next<Phase> check(TickContext context) {
        if (action() != null) return runActionThen(context, () -> Next.go(Phase.CHECK, "走到了，重新核对"));
        List<BlockPos> unloaded = site.check(services.site());
        if ((input.survey() == null || !input.survey().only()) && !unloaded.isEmpty() && !travelled && services.travel() != null) {
            travelled = true;
            BlockPos first = unloaded.getFirst();
            var walk = services.travel().toward(new WorldPosition(first.getX(), first.getY(), first.getZ(), services.site().dimension()), input.permissions());
            if (walk.isPresent()) {
                prepared = walk.get();
                return Next.go(Phase.CHECK, "有格没加载，先走过去让它加载出来");
            }
        }
        // 先核整批，再记工地和拿料。只勘查或等确认时不把尚未动工的图纸写进建筑档案。
        if (!started && input.survey() != null) {
            SiteSurvey.Report report = site.survey(input.survey(), services);
            if (report != null) {
                settledDetails = report;
                if (input.survey().only()) return Next.done(result("已勘查，未施工"));
                return Next.fail(Problem.of(Problem.Kind.NEED_APPROVAL,
                        "开工前有 " + report.impacts().size() + " 处拆改或通行影响，尚未动工",
                        "检查 impacts，换址、改图或按原参数带 confirm_site=" + report.confirmSite() + " 确认"));
            }
        }
        if (!started) {
            started = true;
            services.ledger().siteStarted(input.blueprint());
        }
        // 走过去一趟还没加载的格看不到现场，算到不了。
        for (BlockPos pos : unloaded) site.giveUp(pos, Problem.Kind.UNREACHABLE, "那一片没加载，看不到");
        recordProgress("对图核完：还有 " + site.unsettled() + " 格要做");
        if (site.allSettled()) return Next.done(result("开始时已满足，一个动作都没做"));
        for (PlannedCell cell : input.blueprint().cells()) {
            if (site.needsWork(cell.pos()) && services.site().loaded(cell.pos()) && services.site().unbreakable(cell.pos())) {
                // 基岩、世界边界按游戏规则挖不动：这一格在这里做不到，不是施工不支持。
                site.exclude(cell.pos(), CellEnding.IMPOSSIBLE, Problem.Kind.NOT_POSSIBLE_HERE, "挖不动（基岩或世界边界）");
            }
        }
        return toSupply();
    }

    private Next<Phase> toSupply() {
        Map<String, Integer> missing = site.missingMaterials(services.site());
        if (missing.isEmpty() || services.needs() == null) return toClear();
        prepared = new SupplyWork(services, site, records(), input.permissions(), input.purpose(), missing);
        return Next.go(Phase.SUPPLY, "缺 " + missing.size() + " 种料，先去拿");
    }

    private Next<Phase> toClear() {
        List<PlannedCell> cells = site.pendingClear(services.site());
        if (cells.isEmpty()) return toPlace();
        prepared = new ClearingWork(services, site, records(), input.permissions(), cells, input.digTool());
        return Next.go(Phase.CLEAR, "有 " + cells.size() + " 格挡着，先清掉");
    }

    private Next<Phase> toPlace() {
        // 开工先记下真的悬空格（六邻没有实心、下面几层也没有蓝图的格）：现在不用逐面试，结果里先交代一句。
        // 这只是"现在不用试"，不是永远放不了——垫临时方块接过去砌成了，或下次从旁边垫高再砌，验收核对时这句就撤掉。
        for (PlannedCell cell : site.pendingPlace()) {
            if (!HasPlaceableFace.anyFace(services.site(), cell.pos())
                    && !HasPlaceableFace.supportBelow(site.declared(), cell.pos())) {
                site.problem(Problem.Kind.UNREACHABLE, "够不着，也没有能贴的面", cell.pos());
            }
        }
        List<PlannedCell> cells = site.pendingPlace();
        if (cells.isEmpty()) return toPour();
        prepared = new PlacingWork(services, site, records(), input.permissions(), input.purpose(), cells);
        return Next.go(Phase.PLACE, "开始砌，还有 " + cells.size() + " 格");
    }

    private Next<Phase> toPour() {
        List<BlockPos> strays = site.straySources(services.site());
        List<PlannedCell> pours = site.pendingPour();
        if (strays.isEmpty() && pours.isEmpty()) return toVerify();
        prepared = new PouringWork(services, site, records(), input.permissions(), strays, pours);
        return Next.go(Phase.POUR, "实心格砌完了，处理流体");
    }

    private Next<Phase> toVerify() {
        return Next.go(Phase.VERIFY, "再对一遍图");
    }

    // 验收：再核一遍；点名了开关的门按一次；还有错的格有限修补，同一批错误重复出现就停。
    private Next<Phase> verify() {
        site.check(services.site());
        List<PlannedCell> doors = new ArrayList<>();
        Set<BlockPos> needing = new HashSet<>();
        for (PlannedCell cell : input.blueprint().cells()) {
            if (!site.needsWork(cell.pos()) || !services.site().loaded(cell.pos())) continue;
            if (AdjustingWork.adjustableDoor(cell, services.site().state(cell.pos()))) doors.add(cell);
            else needing.add(cell.pos());
        }
        if (!doors.isEmpty() && repairRounds < MAX_REPAIR_ROUNDS) {
            repairRounds++;
            prepared = new AdjustingWork(services, site, records(), input.permissions(), doors);
            return Next.go(Phase.VERIFY, "有 " + doors.size() + " 扇门开关不对，去按一下");
        }
        if (!needing.isEmpty() && repairRounds < MAX_REPAIR_ROUNDS && !needing.equals(lastNeedingWork)) {
            repairRounds++;
            lastNeedingWork = needing;
            recordAttempt("验收", "有 " + needing.size() + " 格不对，再修一轮");
            return toClear();
        }
        for (BlockPos pos : needing) site.problem(endingKind(site.ending(pos)), endingReason(site.ending(pos)), pos);
        return toCleanup();
    }

    private static String endingReason(CellEnding ending) {
        return switch (ending) {
            case WRONG_BLOCK -> "结束时仍是别的方块";
            case WRONG_STATE -> "方块对了，点名的属性对不上，施工调不了";
            case MISSING -> "结束时仍是空的";
            default -> "结束时没对上";
        };
    }

    // 修了几轮还不对的格算卡住；点名的属性施工调不了（除了门的开关）才是真不支持。
    private static Problem.Kind endingKind(CellEnding ending) {
        return ending == CellEnding.WRONG_STATE ? Problem.Kind.UNSUPPORTED : Problem.Kind.STUCK;
    }

    private Next<Phase> toCleanup() {
        if (services.ledger().temporaries().isEmpty()) return Next.go(Phase.CLEANUP, "没有临时方块要收");
        cleanup = new CleanupWork(services, site, records(), input.permissions(), input.digTool());
        prepared = cleanup;
        return Next.go(Phase.CLEANUP, "收回临时方块");
    }

    // 卡住要收场时先把垫的临时方块收回来：原先卡住直接按失败结束，临时方块一块不收，
    // 实机接网络在平台边上留下一串圆石，结果里还写没有遗留。善后阶段里再卡住就照常收场。
    @Override protected Next<Phase> beforeGivingUp(Problem problem) {
        if (stuckProblem != null || phase() == Phase.CLEANUP) return null;
        stuckProblem = problem;
        return toCleanup();
    }

    private Next<Phase> finish() {
        temporariesLeft = cleanup == null ? services.ledger().temporaries() : cleanup.left();
        if (stuckProblem != null) {
            // 是卡住转来善后的：善后做完照实按卡住交代，带上还剩的临时方块。
            return Next.fail(stuckProblem);
        }
        if (site.allSettled() && temporariesLeft.isEmpty()) return Next.done(result("按图建好了"));
        // 格全建好（没做成的格为 0）只剩临时方块没收回时，不再说"按图建了一部分：0 格没做成"的自相矛盾话，
        // 总结只交代遗留的临时方块；状态仍是部分完成、问题仍是"临时方块没收回"（完成态带不上问题，这是任务结果的硬校验）。
        // 其余总结的格数和问题开头的格数是同一个数：挖不动、受保护没动的格也是没做成的格。
        String summary = site.notDone() == 0
                ? "按图建好了，还有 " + temporariesLeft.size() + " 块临时方块没收回（下次施工会接着收）"
                : "按图建了一部分：" + site.notDone() + " 格没做成" + failureNote();
        return Next.done(TaskResult.builder(TaskResult.Status.PARTIAL, summary)
                .problem(problem()).remaining(remaining()).details(details()).build());
    }

    /** 总结一句里最多逐格点名几格：再多的只给总数，全表在结果细节 problems。 */
    private static final int MAX_LISTED_FAILURE_CELLS = 8;

    /**
     * 没做成的格摊平进总结一句：主句已说"N 格没做成"，括号里按原因组直接列坐标，不再重复"没做成"一层，
     * 组间用"；"、组内"原因：坐标、坐标"；最多点名 {@link #MAX_LISTED_FAILURE_CELLS} 格，再多的给总数。
     * 宿主转述里程碑只看总结这一句，不必为一格卡住再专门查一轮结果细节。
     * 坐标只进总结，问题里那句仍是不带坐标的合并计数（上一层引结论句的口径不变）。
     */
    private String failureNote() {
        List<ConstructionDetails.ProblemGroup> groups = site.problemGroups();
        if (groups.isEmpty()) return "";
        StringBuilder note = new StringBuilder("（");
        int listed = 0;
        for (ConstructionDetails.ProblemGroup group : groups) {
            StringBuilder cells = new StringBuilder();
            for (BlockPos pos : group.positions()) {
                if (listed >= MAX_LISTED_FAILURE_CELLS) break;
                if (cells.length() > 0) cells.append("、");
                cells.append(pos.toShortString());
                listed++;
            }
            if (cells.length() == 0) continue;
            if (note.length() > "（".length()) note.append("；");
            note.append(group.reason()).append("：").append(cells);
        }
        if (listed < site.notDone()) note.append("……共 ").append(site.notDone()).append(" 格，全表在结果细节 problems");
        return note.append("）").toString();
    }

    // 问题按轻重挑：受保护的格要同意；缺料说还缺什么；其余把没做成的格按原因合并计数转述出来，
    // 种类跟着格数最多的那种原因走（站位、视线、走不到是到不了，修不好、点了不生效是卡住）。
    private Problem problem() {
        if (site.protectedCount() > 0) {
            return Problem.of(Problem.Kind.NEED_APPROVAL,
                    "有 " + site.protectedCount() + " 格是玩家的东西或在玩家的地盘里，没动：" + positions(CellEnding.PROTECTED),
                    protectedSuggestion());
        }
        for (var group : site.problemGroups()) {
            if (group.reason().startsWith("缺 ")) {
                return Problem.of(Problem.Kind.NEED_ITEM, "材料用完了：" + group.reason().substring(2) + " 还缺 " + group.count() + " 格的量",
                        "拿到材料后再下达一次同样的目标，会从没建完的地方接着做");
            }
        }
        ReasonCounts reasons = site.reasonCounts();
        if (!reasons.isEmpty()) {
            return Problem.of(reasons.kind(), reasons.message(site.notDone() + " 格没做成", "格"));
        }
        if (!temporariesLeft.isEmpty()) {
            return Problem.of(Problem.Kind.STUCK, "有 " + temporariesLeft.size() + " 块临时方块没收回", "下一次施工会接着收");
        }
        // 没记下原因的格（验收时每格都会记一句，正常走不到这里）：照实说几格没对上，算卡住。
        return Problem.of(Problem.Kind.STUCK, "有 " + site.notDone() + " 格没对上", null);
    }

    /**
     * 受保护格怎样能继续：许可检查按拒绝的路数给的建议（撤掉圈地、摘掉地标、提许可档位）原样转述，
     * 多种拒绝都在时逐句都给——圈地与地标不受理可档位影响，提档位的指引只跟提档位的拒绝走。
     * 末尾补施工语境的重下指引：任务已经收场，改好后要重新下达同样的目标才从没建完的地方接着做。
     * 没拿到建议就不编：宁可不写，不给跟拒绝原因对不上的指引。
     */
    private String protectedSuggestion() {
        List<String> suggestions = site.protectedSuggestions();
        return suggestions.isEmpty() ? null
                : String.join("；", suggestions) + "；改好后再下达一次同样的目标，会从没建完的地方接着做";
    }

    private String positions(CellEnding ending) {
        List<String> out = new ArrayList<>();
        for (PlannedCell cell : input.blueprint().cells()) {
            if (site.ending(cell.pos()) == ending) out.add(cell.pos().toShortString());
        }
        return String.join("、", out);
    }

    private TaskResult result(String summary) {
        return TaskResult.builder(TaskResult.Status.DONE, summary).details(details()).build();
    }

    // 结果细节只在收场时出一次：先交给使用方记账（盖房子记建筑档案、改建后整栋比对），之后照它给。
    @Override protected ResultDetails details() {
        if (settledDetails == null) {
            // 连同这次真放下的格与受保护没动的格数一起交出去：盖房子只把真放下的记成她的。
            settledDetails = input.recorder().record(site.details(services.site().dimension(), temporariesLeft, input.fixturesSkipped()),
                    services.site(), site.placed(), site.protectedCount());
        }
        return settledDetails;
    }

    @Override protected List<String> remaining() {
        if (settledDetails instanceof SiteSurvey.Report) return List.of();
        List<String> left = new ArrayList<>();
        int unsettled = site.unsettled();
        if (unsettled > 0) left.add("还有 " + unsettled + " 格没砌");
        if (!temporariesLeft.isEmpty()) left.add("还有 " + temporariesLeft.size() + " 块临时方块没收回");
        return left;
    }

    // 运行中进度描述自然带上已完成/总格数与剩余待做格数（有受保护或放弃格时一并写明跳过数），
    // 让外层查目标进展时一眼看清整体推进程度，而不只看到单格坐标。
    @Override protected String doing() {
        String actionDoing = super.doing();
        int total = site.totalCells();
        if (total <= 0) return actionDoing;
        String progress;
        // 去工地途中已经核过整张图，即使还没写工地记录也知道还差多少格。
        if (!started && !travelled) {
            progress = "共 " + total + " 格";
        } else {
            int notDone = site.notDone();
            int done = total - notDone;
            int skipped = site.skippedWork();
            int remaining = site.remainingWork();
            progress = skipped > 0
                    ? "已完成 " + done + "/" + total + " 格（剩 " + remaining + " 格，跳过 " + skipped + " 格）"
                    : "已完成 " + done + "/" + total + " 格（剩 " + remaining + " 格）";
        }
        return actionDoing == null ? progress : progress + "，" + actionDoing;
    }

    @Override protected String describePhase(Phase value) {
        return switch (value) {
            case CHECK -> "对图核对";
            case SUPPLY -> "备料";
            case CLEAR -> "清障";
            case PLACE -> "砌筑";
            case POUR -> "倒桶";
            case VERIFY -> "验收";
            case CLEANUP -> "收回临时方块";
        };
    }
}
