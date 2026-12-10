// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;

import org.maiwithu.maicraft.ability.machine.spi.ExchangePoint;
import org.maiwithu.maicraft.ability.machine.spi.LineMaterials;
import org.maiwithu.maicraft.ability.machine.spi.MachineState;
import org.maiwithu.maicraft.ability.machine.spi.MachineType;
import org.maiwithu.maicraft.ability.machine.spi.MountedPart;
import org.maiwithu.maicraft.ability.machine.spi.NetworkKind;
import org.maiwithu.maicraft.ability.machine.spi.NetworkReader;
import org.maiwithu.maicraft.ability.machine.spi.NetworkSummary;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.kernel.child.ChildTaskAction;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.progress.ProgressTracker;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.ResultDetails;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Next;
import org.maiwithu.maicraft.kernel.task.PhasedTask;
import org.maiwithu.maicraft.kernel.task.Task;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 把机器接进网络的任务：认两端 → 已经接着就不再动（转速为零、过载也照实说接上了）→
 * 没接上就规划一条线路（直线优先、少拐弯、远处用链条这类跨越）→ 写成机器蓝图交给施工铺好 →
 * 再核对两端是不是同一张网、机器转不转 → 接上了先问一遍整网读数，要问服务端的（ME 网、通用机械管网的存量）
 * 等它一会儿再交结果。线材由那种网的联动给；不会接线的网如实说铺不了。
 *
 * <p>线路只铺在空格里，挨着别的机器会被一起接上的格不放；铺好了两端还不同网就照实说，
 * 已经放下的线材不拆。接上了但过载、转速为零不是接线的失败，读数原样交给 LLM。
 */
final class MachineConnectTask extends PhasedTask<MachineConnectTask.Phase> {

    /** 认两端 → 没给来源就扫一片找 → 核对 → 规划线路 → 施工 → 再核对 → 接上了等整网读数。 */
    enum Phase { RESOLVE, FIND_SOURCE, OUTCOME, PLAN, BUILD, CHECK, READ }

    /** 铺完再核对时最多等几刻：新放的线材要过几刻服务器才算好连接、同步给客户端，读早了会把接上的读成没接上。 */
    static final int SETTLE_TICKS = 60;
    /**
     * 接上后整网读数还在路上时最多等几刻：ME 网、通用机械管网的读数要问服务端，问出去过几刻才答；
     * 等够了还没答就照实交"正在要"，不为一份读数拖住接线的结论。
     */
    static final int SUMMARY_WAIT_TICKS = 60;

    private final MachineConnectInput input;
    private final MachineServices services;
    private final MachineArchives archives;
    private final WorldMemory memory;
    /** 线路写成的机器施工输入怎么建成任务：平时是按蓝图施工的同一套任务。 */
    private final BuildsLine lineBuilding;
    private final MachineTargets targets;
    private final LineRoutes routes;
    private NetworkReader reader;
    private NetworkKind kind;
    private BlockPos targetCell;
    private String targetDimension;
    private BlockPos sourceCell;
    /** 找来源的扫描账：见过的候选格与它们的网络编号，扫完挑最近的；规划线路时同网的都能当起点。 */
    private final Map<BlockPos, String> candidates = new LinkedHashMap<>();
    private boolean preferredRunning;
    /** 规划出的线路；没走到规划为 null。 */
    private RoutePlanner.Plan route;
    /** 铺线路那一段交给的施工子任务，包成动作推进；没走到施工为 null。 */
    private ChildTaskAction child;
    /** 铺完开始再核对的那一刻；还没开始为 -1。 */
    private long checkingSince = -1;
    /** 接上那一刻的核对结论：等整网读数时照它交结果；还没接上为 null。 */
    private MachineJoined.Outcome joined;
    /** 等整网读数已经等了几刻。 */
    private int summaryWaits;
    /** 目标格本身不能接网、已自动改接相邻贴面部件格时的说明；未改接时为空串。 */
    private String redirectedNote = "";

    private record AdjacentPartHost(BlockPos pos, String partItemId) {
    }

    /** @param lineBuilding 线路写成的机器施工输入怎么建成任务：平时是按蓝图施工的同一套任务，离线测试换成替身 */
    MachineConnectTask(MachineConnectInput input, MachineServices services, MachineArchives archives,
            WorldMemory memory, BuildsLine lineBuilding) {
        super("接网络", Phase.RESOLVE, new ProgressTracker(1200, 216000));
        this.input = input;
        this.services = services;
        this.archives = archives;
        this.memory = memory;
        this.lineBuilding = lineBuilding;
        this.targets = new MachineTargets(services);
        this.routes = new LineRoutes(services);
    }

    /** 铺线路的施工任务怎么建：线路写成的机器施工输入交给它，拿回要运行的任务。 */
    interface BuildsLine {
        Task task(MachineBuildInput line);
    }

    @Override protected Action enter(Phase phase) {
        // 施工那一步把线路交给按蓝图施工的子任务，包成动作：接网络被打断时它跟着停下松手，提前结束时它按取消收尾。
        // 其余阶段只做判断与读数。
        if (phase != Phase.BUILD) {
            return null;
        }
        child = new ChildTaskAction(lineBuilding.task(routes.buildInput(route, reader.lineMaterials().orElseThrow(),
                targetCell, targetDimension, input.archive(), input.permissions())), records());
        return child;
    }

    @Override protected Next<Phase> tick(Phase phase, TickContext context) {
        return switch (phase) {
            case RESOLVE -> resolve();
            case FIND_SOURCE -> findSource();
            case OUTCOME -> outcome();
            case PLAN -> plan();
            case BUILD -> build(context);
            case CHECK -> check(context);
            case READ -> awaitSummary();
        };
    }

    // 认两端：网络种类要有读取器认；目标与给定的来源落实成格子；目标在档案里时维度先对一遍。
    private Next<Phase> resolve() {
        for (NetworkReader candidate : services.networkReaders()) {
            if (candidate.kind().id().equals(input.kind())) {
                reader = candidate;
                kind = candidate.kind();
            }
        }
        if (reader == null) {
            return Next.fail(Problem.of(Problem.Kind.INVALID_PARAMETER,
                    "没有登记 " + input.kind() + " 这种网络的读取器", "可选值用 lookup 查这个能力"));
        }
        MachineTargets.Resolution target = resolveTarget();
        if (target instanceof MachineTargets.Resolution.DeadEnd dead) {
            return Next.fail(dead.problem());
        }
        MachineTargets.Resolution.Found found = (MachineTargets.Resolution.Found) target;
        targetCell = found.cell();
        targetDimension = found.dimension();
        if (services.world().stateAt(targetCell).isEmpty()) {
            return Next.fail(Problem.of(Problem.Kind.UNREACHABLE, "目标那一格还没加载，看不了机器", "先走近一点再试"));
        }
        Optional<Problem> redirectProblem = tryRedirectAdjacentPartHost();
        if (redirectProblem.isPresent()) {
            return Next.fail(redirectProblem.get());
        }
        if (input.source().isPresent()) {
            MachineTargets.Resolution source = targets.resolve(input.source().get());
            if (source instanceof MachineTargets.Resolution.DeadEnd dead) {
                return Next.fail(dead.problem());
            }
            sourceCell = ((MachineTargets.Resolution.Found) source).cell();
            return Next.go(Phase.OUTCOME, "两端都认好了，核对网络");
        }
        if (input.sourceNetworkId().isPresent()) {
            String wantedNet = input.sourceNetworkId().get();
            if (reader.membership(targetCell).filter(wantedNet::equals).isPresent()) {
                // 目标本身已经挂在点名的那张网上了：不用再扫周围，直接去核对运行状态与整网读数。
                sourceCell = targetCell;
                return Next.go(Phase.OUTCOME, "目标已经在网络 " + wantedNet + " 上，核对状态");
            }
            return Next.go(Phase.FIND_SOURCE, "在 " + input.radius() + " 格内找网络 " + wantedNet + " 的可接线成员");
        }
        return Next.go(Phase.FIND_SOURCE, "没给来源，在 " + input.radius() + " 格内找挂着这种网的格子");
    }

    /** 目标落实：档案名先对档案（挑档案里挂着这种网、或能接这种线的那一格），其余交给机器目标解析。 */
    private MachineTargets.Resolution resolveTarget() {
        if (input.archive() != null) {
            if (services.world().playerSpot().isPresent()
                    && !services.world().playerSpot().get().dimension().equals(input.archive().dimension())) {
                return new MachineTargets.Resolution.DeadEnd(Problem.of(Problem.Kind.UNREACHABLE,
                        "档案「" + input.archive().name() + "」在另一个维度（" + input.archive().dimension() + "）"));
            }
            return new MachineTargets.Resolution.Found(representativeCell(), null, input.archive().dimension());
        }
        return targets.resolve(input.target());
    }

    /**
     * 目标是普通机器（自身不在网上、也没有网络线缆接口面）时，查找正交相邻的线缆/部件宿主格上
     * 是否有朝向目标格的贴面部件（如 ME 输入/输出/存储总线或接口）：唯一命中则自动改接到该部件格，
     * 命中多格则报错列出各候选坐标由调用方显式指定。
     */
    private Optional<Problem> tryRedirectAdjacentPartHost() {
        Optional<LineMaterials> maybeMaterials = reader.lineMaterials();
        if (input.archive() != null || maybeMaterials.isEmpty() || maybeMaterials.get().network() == null) {
            return Optional.empty();
        }
        LineMaterials materials = maybeMaterials.get();
        if (reader.membership(targetCell).isPresent()
                || !routes.attaches(List.of(targetCell), materials, ExchangePoint.Flow.INPUT).isEmpty()) {
            return Optional.empty();
        }
        List<AdjacentPartHost> hosts = new ArrayList<>();
        for (Direction dir : Direction.values()) {
            BlockPos neighbor = targetCell.relative(dir);
            Optional<BlockState> neighborState = services.world().stateAt(neighbor);
            if (neighborState.isEmpty()) continue;
            MachineType neighborType = services.claiming(neighborState.get());
            if (neighborType == null || neighborType.parts().isEmpty()) continue;
            Direction facingTarget = dir.getOpposite();
            Optional<MountedPart> facingPart = neighborType.parts().get().mountedParts(neighbor).stream()
                    .filter(part -> part.side() == facingTarget)
                    .findFirst();
            if (facingPart.isEmpty()) continue;
            if (reader.membership(neighbor).isPresent()
                    || !routes.attaches(List.of(neighbor), materials, ExchangePoint.Flow.INPUT).isEmpty()) {
                hosts.add(new AdjacentPartHost(neighbor.immutable(), facingPart.get().itemId()));
            }
        }
        if (hosts.size() == 1) {
            AdjacentPartHost host = hosts.getFirst();
            redirectedNote = "目标格本身不能直接接 " + kind.id() + " 网，已自动改接相邻贴面部件格 "
                    + host.pos().toShortString() + "（" + host.partItemId() + "）";
            targetCell = host.pos();
            recordAttempt("自动改接相邻部件格", redirectedNote);
            return Optional.empty();
        }
        if (hosts.size() > 1) {
            String candidatesText = hosts.stream()
                    .map(host -> host.pos().toShortString() + "（" + host.partItemId() + "）")
                    .collect(Collectors.joining("、"));
            return Optional.of(Problem.of(Problem.Kind.INVALID_PARAMETER,
                    "目标格本身不是 " + kind.id() + " 网设备，周围有多个贴面部件格都对着它：" + candidatesText,
                    "请直接把 target 写成要接的那一个部件格坐标再调用 machine_connect"));
        }
        return Optional.empty();
    }

    // 档案的代表格：先挑已经挂在这种网上的，再挑能接这种线的，都没有就用锚点。
    private BlockPos representativeCell() {
        List<BlockPos> cells = LineRoutes.cellsOf(input.archive());
        for (BlockPos cell : cells) {
            if (reader.membership(cell).isPresent()) return cell;
        }
        Optional<LineMaterials> materials = reader.lineMaterials();
        if (materials.isPresent()) {
            for (BlockPos cell : cells) {
                if (!routes.attaches(List.of(cell), materials.get(), ExchangePoint.Flow.INPUT).isEmpty()) return cell;
            }
        }
        return input.archive().anchor();
    }

    // 找来源：分刻扫一片，把挂着这种网的格子记下，机器在转的优先；扫完挑最近的，一个都没有照实说。
    private Next<Phase> findSource() {
        if (services.world().playerSpot().isEmpty()) {
            return Next.fail(Problem.of(Problem.Kind.UNREACHABLE, "角色现在不在世界里，看不了现场", "先回到世界"));
        }
        ReadsMachineArea.Round round = services.area().scan(targetDimension, targetCell, input.radius());
        if (round.worldChanged()) {
            return Next.fail(Problem.of(Problem.Kind.UNREACHABLE,
                    "扫的时候角色离开了这个世界，这一眼作废", "回到世界再来一次"));
        }
        for (ReadsMachineArea.Cell cell : round.cells()) {
            reader.membership(cell.pos()).ifPresent(networkId -> {
                if (input.sourceNetworkId().isPresent() && !input.sourceNetworkId().get().equals(networkId)) {
                    return;
                }
                candidates.put(cell.pos(), networkId);
                if (isRunning(cell.pos(), cell.state())) preferredRunning = true;
            });
        }
        recordProgress("找来源：看过了 " + candidates.size() + " 个挂网的格子");
        if (!round.complete()) {
            return Next.stay();
        }
        BlockPos chosen = chooseSource();
        if (chosen == null) {
            if (input.sourceNetworkId().isPresent()) {
                String wantedNet = input.sourceNetworkId().get();
                return Next.fail(Problem.of(Problem.Kind.NOT_FOUND,
                        input.radius() + " 格内找不到网络「" + wantedNet + "」的任何成员（可能超出 radius 范围，或这张网已经拆改换了编号）",
                        "把 radius 调大、重新 machine_inspect 看现在的网络编号，或直接给在网构件的坐标"));
            }
            return Next.fail(Problem.of(Problem.Kind.NOT_FOUND,
                    input.radius() + " 格内没有挂着 " + kind.id() + " 网的格子",
                    "把 radius 调大，或用 source 指一台在网的机器"));
        }
        sourceCell = chosen;
        return Next.go(Phase.OUTCOME, "找到了在网的一格，核对网络");
    }

    /**
     * 挑来源起点：优先有可接线端口（外露轴面或跨越端）的构件，避免挑到四面封死没法引出动力的成员；
     * 其中在转的优先，再按离目标最近挑。全都看不出接线口时退回全部候选里按同样规则挑。
     */
    private BlockPos chooseSource() {
        Optional<LineMaterials> materials = reader.lineMaterials();
        List<BlockPos> connectable = materials.isEmpty() ? List.of()
                : candidates.keySet().stream().filter(pos -> canAttachFrom(pos, materials.get())).toList();
        Iterable<BlockPos> pool = connectable.isEmpty() ? candidates.keySet() : connectable;
        List<BlockPos> running = new ArrayList<>();
        List<BlockPos> others = new ArrayList<>();
        for (BlockPos pos : pool) {
            (isRunning(pos, services.world().stateAt(pos).orElse(null)) ? running : others).add(pos);
        }
        if (running.isEmpty()) {
            return nearest(others);
        }
        BlockPos best = nearest(running);
        preferredRunning = true;
        return best != null ? best : nearest(others);
    }

    // 这一格能不能引出线路：有对接介质的端口面（或能当链条输送机这类跨越段的一头）才算可接线构件。
    private boolean canAttachFrom(BlockPos cell, LineMaterials materials) {
        return !routes.attaches(List.of(cell), materials, ExchangePoint.Flow.OUTPUT).isEmpty()
                || !routes.spanEnds(List.of(cell), materials).isEmpty();
    }

    private BlockPos nearest(List<BlockPos> cells) {
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (BlockPos pos : cells) {
            double distance = pos.distSqr(targetCell);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = pos;
            }
        }
        return best;
    }

    /** 这一格的机器读数是不是在转；没有机器类型认领或读不到都按不知道对待。 */
    private boolean isRunning(BlockPos at, BlockState state) {
        if (state == null) {
            return false;
        }
        MachineType type = services.claiming(state);
        if (type == null) {
            return false;
        }
        return type.state(at).activity() == MachineState.Activity.RUNNING;
    }

    // 核对：已经同一张网就不再动；没接上时这种网会接线就去规划，不会接线的如实说铺不了。
    private Next<Phase> outcome() {
        MachineJoined.Outcome outcome = judge();
        if (outcome.joined()) {
            return askSummary(outcome);
        }
        if (reader.lineMaterials().isEmpty()) {
            recordProgress(outcome.note());
            return Next.fail(Problem.of(Problem.Kind.UNSUPPORTED, outcome.note() + "（" + where()
                    + "）；" + kind.id() + " 这种网的联动没有给出接线的方块，铺不了线路",
                    "装了会接这种网的联动后再试，或自己按蓝图用 machine_build 铺"));
        }
        return Next.go(Phase.PLAN, outcome.note() + "，规划一条线路");
    }

    // 规划：来源网里同网的格都能当起点，已有的链条输送机这类能当跨越的一头；目标的接线面是终点。
    // 来源挑往外送的面、目标挑往里收的面：电从能量立方的出口面出来、送进机器收电的那一面。
    private Next<Phase> plan() {
        LineMaterials materials = reader.lineMaterials().orElseThrow();
        List<BlockPos> sourceCells = sourceNetworkCells();
        List<BlockPos> targetCells = input.archive() != null ? LineRoutes.cellsOf(input.archive()) : List.of(targetCell);
        List<RoutePlanner.Attach> targetAttaches = routes.attaches(targetCells, materials, ExchangePoint.Flow.INPUT);
        // 网络型线缆（如 ME 网）目标既无网络接入面又未在先前改接到相邻部件格时，直接给出明确提示。
        if (targetAttaches.isEmpty() && materials.network() != null) {
            return Next.fail(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE,
                    "目标格不是 " + kind.id() + " 网设备，周围也没有紧贴它的总线或接口部件格；不能把线缆直接接到普通机器上（"
                            + where() + "）",
                    "先在机器旁放置并贴面安装总线或接口部件（如输入/输出/存储总线），再把 target 指到该部件格调用 machine_connect"));
        }
        RoutePlanner.Result result = RoutePlanner.plan(routes.attaches(sourceCells, materials, ExchangePoint.Flow.OUTPUT),
                routes.spanEnds(sourceCells, materials),
                targetAttaches, materials,
                routes.ground(), routes.spanAllowed(materials, input.archive()));
        if (result instanceof RoutePlanner.NotFound notFound) {
            return Next.fail(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE, notFound.why() + "（" + where() + "）",
                    "清出一条空路、换一个 source，或自己写蓝图用 machine_build 铺"));
        }
        route = ((RoutePlanner.Found) result).plan();
        // 线路的终点就是要接的那一格：之后核对、读数都看它。
        targetCell = routeEndpoint(targetCells);
        recordProgress("线路：" + route.cells().size() + " 格、拐 " + route.turns() + " 个弯"
                + route.span().map(span -> "、一段 " + span.kind()).orElse(""));
        return Next.go(Phase.BUILD, "按线路施工");
    }

    /** 来源网里能当起点的格：给了来源就是它；找来的话是扫到的、和来源同一张网的全部格。 */
    private List<BlockPos> sourceNetworkCells() {
        if (input.source().isPresent()) return List.of(sourceCell);
        Optional<String> network = reader.membership(sourceCell);
        return network.map(id -> LineRoutes.sameNetwork(candidates, id)).orElse(List.of(sourceCell));
    }

    // 线路最后一格挨着的那台机器格就是接上的那一格；挑不出时保持原来的目标格。
    private BlockPos routeEndpoint(List<BlockPos> targetCells) {
        BlockPos last = route.cells().getLast().pos();
        for (BlockPos cell : targetCells) {
            if (cell.distManhattan(last) == 1) return cell;
        }
        return targetCell;
    }

    // 施工：线路写成机器蓝图（目标有档案就并进去），交给按蓝图施工的同一套任务；它的结局原样接过来。
    private Next<Phase> build(TickContext context) {
        // 铺线路的施工在做：它的真实进展由动作报给接网络，和建机器一样不被一分钟没进展的卡住判断掐掉。
        if (runAction(context) instanceof ActionStatus.Running) {
            return Next.stay();
        }
        TaskResult result = child.settle();
        child = null;
        if (result.status() == TaskResult.Status.FAILED) {
            return Next.fail(result.problem());
        }
        return Next.go(Phase.CHECK, "线路铺完，核对两端");
    }

    // 再核对：同一张网了就算接上（转不转照实说）。还不同网时等一小会儿再看：新放的线材要过几刻服务器才算好连接、
    // 同步给客户端；等够了还不同网就按部分完成交代，已放的线材不拆。
    private Next<Phase> check(TickContext context) {
        MachineJoined.Outcome outcome = judge();
        if (outcome.joined()) {
            return askSummary(outcome);
        }
        if (checkingSince < 0) {
            checkingSince = context.gameTick();
        }
        if (context.gameTick() - checkingSince < SETTLE_TICKS) {
            return Next.stay();
        }
        return Next.done(TaskResult.builder(TaskResult.Status.PARTIAL, "线路铺了，" + outcome.note())
                .problem(Problem.of(Problem.Kind.STUCK, outcome.note() + "（" + where() + "）",
                        "machine_inspect 看看线路哪里断了")).build());
    }

    private MachineJoined.Outcome judge() {
        return MachineJoined.judge(reader.membership(targetCell), reader.membership(sourceCell), machineState());
    }

    // 接上了（本来就接着，或铺完核对接上）：先问一遍整网读数，要问服务端的此刻把问话发出去，再去等它。
    private Next<Phase> askSummary(MachineJoined.Outcome outcome) {
        joined = outcome;
        reader.membership(targetCell).ifPresent(reader::summary);
        return Next.go(Phase.READ, "接上了，读一遍整网读数");
    }

    // 等整网读数：问服务端的那一问还没答就站着等，最多 SUMMARY_WAIT_TICKS 刻；答了或等够了就交结果，
    // 客户端直接读得到的网（应力网）不在路上，下一刻就交。
    private Next<Phase> awaitSummary() {
        Optional<String> network = reader.membership(targetCell);
        if (network.isPresent() && reader.summaryPending(network.get()) && ++summaryWaits <= SUMMARY_WAIT_TICKS) {
            return Next.stay();
        }
        return finishJoined(joined);
    }

    private Next<Phase> finishJoined(MachineJoined.Outcome outcome) {
        Optional<String> network = reader.membership(targetCell);
        NetworkSummary summary = network.map(reader::summary)
                .orElse(NetworkSummary.unreadable("none", "目标不在这张网上"));
        if (input.archive() != null && network.isPresent()) {
            rememberJoined(network.get());
        }
        String redirectSuffix = redirectedNote.isEmpty() ? "" : "（" + redirectedNote + "）";
        String line = outcome.note() + describeSummary(summary)
                + (preferredRunning ? "；来源挑了在转的机器旁那格" : "") + redirectSuffix;
        return Next.done(TaskResult.done(line));
    }

    private String where() {
        return targetCell.toShortString() + " 与 " + sourceCell.toShortString();
    }

    private String describeSummary(NetworkSummary summary) {
        if (!summary.readable()) {
            return "；网络读数读不到（" + summary.note() + "）";
        }
        String readings = summary.readingsAsText();
        return readings.isEmpty() ? "" : "；网络：" + readings;
    }

    /** 目标机器此刻的读数；没有机器类型认领就按读不到对待，不猜。 */
    private MachineState machineState() {
        BlockState state = services.world().stateAt(targetCell).orElse(null);
        MachineType type = state == null ? null : services.claiming(state);
        return type == null ? MachineState.unknown("没有机器类型认领这一格，读不到运行状态")
                : type.state(targetCell);
    }

    /** 接上了把这张网记进档案：种类 → 网络编号，下次看档案知道它挂在哪。 */
    private void rememberJoined(String networkId) {
        Map<String, String> joined = new LinkedHashMap<>();
        joined.put(kind.id(), networkId);
        MachineArchive updated = archives.find(input.archive().name()).orElse(input.archive()).joinedTo(joined);
        if (!archives.save(updated)) {
            recordAttempt("记档案", "档案「" + updated.name() + "」没存进去，接线不受影响");
        }
    }

    /** 把施工子任务已经确认的事实接到本任务的结果里：放了的方块、没确认的交互、试过的办法。 */
    @Override protected ResultDetails details() {
        if (reader == null || targetCell == null) {
            // 还没认出两端就结束的（种类不认、目标没落实）：没有两端可核对。
            return new MachineConnectDetails(kind, null, null, false, null,
                    NetworkSummary.unreadable("none", "还没走到核对这一步"), List.of(), "");
        }
        WorldPosition target = new WorldPosition(targetCell.getX(), targetCell.getY(), targetCell.getZ(),
                targetDimension);
        WorldPosition source = sourceCell == null ? null
                : new WorldPosition(sourceCell.getX(), sourceCell.getY(), sourceCell.getZ(), targetDimension);
        MachineJoined.Outcome outcome = MachineJoined.judge(reader.membership(targetCell),
                sourceCell == null ? Optional.empty() : reader.membership(sourceCell), machineState());
        NetworkSummary summary = reader.membership(targetCell).map(reader::summary)
                .orElse(NetworkSummary.unreadable("none", "目标不在这张网上"));
        return new MachineConnectDetails(kind, target, source, outcome.joined(), outcome.running(), summary,
                route == null ? List.of() : LineRoutes.describe(route), outcome.note());
    }

    @Override protected List<String> remaining() {
        return List.of("把机器接进 " + input.kind() + " 网");
    }

    @Override protected String describePhase(Phase value) {
        return switch (value) {
            case RESOLVE -> "认两端";
            case FIND_SOURCE -> "找挂着这种网的格子";
            case OUTCOME -> "核对网络";
            case PLAN -> "规划线路";
            case BUILD -> "按线路施工";
            case CHECK -> "铺完再核对";
            case READ -> "等整网读数";
        };
    }
}
