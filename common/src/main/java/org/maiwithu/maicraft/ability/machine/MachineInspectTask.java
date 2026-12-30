// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.state.BlockState;

import org.maiwithu.maicraft.ability.machine.spi.MachineType;
import org.maiwithu.maicraft.ability.machine.spi.NetworkReader;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.kernel.goal.Target;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.progress.ProgressTracker;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.ResultDetails;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.Next;
import org.maiwithu.maicraft.kernel.task.PhasedTask;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 机器查看的任务：分几刻把范围里的格子读一遍，认领的机器方块按相邻与同网分成一台台（分组规则查看与操作共用），
 * 再整理成网、设备与连接三块交出去（{@link MachineAreaReport}），一次给全，不截断。只读，不动角色。
 *
 * <p>"看着像机器但没有机器类型认领"的格（有方块实体、又不是原版方块）按方块 ID 归并着报，
 * 写明缺哪个联动；没加载的格只数个数，不按空气算。指的是档案名时看档案的范围，并和档案整机比对：
 * 没对上的每一格、多出来的格、安装段与部件装没装成都列全；没指档案只给现状，不凭空生成参考设计。
 *
 * <p>读现场（read_site）时多走一步：挑出 target 那一台，按它的包围盒逐格抄成机器蓝图；默认纯只读不建档，
 * 只有显式传 save_archive=true 且给出档案名时才建档，指着已有档案读时不另建档，和档案的整机比对照给。
 */
final class MachineInspectTask extends PhasedTask<MachineInspectTask.Phase> {

    /** 分刻读格子 → 分台 → 交付。 */
    enum Phase { SCAN, DELIVER }

    /** 网络读数要问服务端时最多等多久（刻）：等不到就照实交"读不到"，不卡在这里。 */
    private static final int SUMMARY_WAIT_TICKS = 60;

    /** 一个方块 ID 的没认领格先列几个位置当例子；总数照实给，不悄悄截断。 */
    private static final int SAMPLE_POSITIONS = 8;

    /** 读现场时包围盒最多读这么多格：一台机器远用不到，再大一刻读不完。 */
    private static final long SITE_CELL_LIMIT = 131_072;

    private final MachineInspectInput input;
    private final MachineServices services;
    private final MachineTargets targets;
    /** 读现场时建档用；只看时为 null。 */
    private final MachineArchives archives;
    private final WorldMemory memory;
    /** 读现场抄出来的那一台；只看、或还没走到交付为 null。 */
    private MachineDetails.SiteRead site;
    /** 落实下来的扫描中心与维度。 */
    private BlockPos center;
    private String dimension;
    /** 到目前为止认领的机器方块与它们的方块状态。 */
    private final Map<BlockPos, BlockState> claimedStates = new LinkedHashMap<>();
    /** 没有机器类型认领的格，按方块 ID 归并。 */
    private final Map<String, UnrecognizedAccumulator> unrecognized = new LinkedHashMap<>();
    private int unloadedSoFar;
    private boolean scanComplete;
    /** 交付阶段建好的机器清单；没走到交付为空。 */
    private List<MachineGrouping.Machine> machines = List.of();
    /** 每个认领格挂着的网（网络种类 → 网络编号）：交付时每格只问一次，分组、等读数、整理报告共用。 */
    private final Map<BlockPos, Map<String, String>> memberships = new LinkedHashMap<>();
    /** 整理好的网、设备与连接；交付前没整理为 null，收尾时按已经看到的现整理。 */
    private MachineAreaReport.Result report;
    /** 看的是一份档案时的整机比对；没给档案或没走到交付为 null。 */
    private ArchiveCheck.Result archiveCheck;
    /** 这次读多大范围：给了档案按档案的大小，否则按参数。 */
    private int radius;
    /** 与整网读数共用一次等待，只轮询尚未收到回答的设备。 */
    private final Map<BlockPos, MachineType> waitingForState = new LinkedHashMap<>();
    /** 交付前等网络读数等了几刻。 */
    private int deliverWaits;

    /** 只看不抄：不建档，用不着档案库与世界记忆。 */
    MachineInspectTask(MachineInspectInput input, MachineServices services) {
        this(input, services, null, null);
    }

    MachineInspectTask(MachineInspectInput input, MachineServices services, MachineArchives archives,
            WorldMemory memory) {
        super(input.readSite() ? "读现场机器" : "看机器", Phase.SCAN, new ProgressTracker(400, 2400));
        this.input = input;
        this.services = services;
        this.targets = new MachineTargets(services);
        this.archives = archives;
        this.memory = memory;
    }

    @Override protected Action enter(Phase phase) {
        // 两个阶段都只做判断，不带动手的动作。
        return null;
    }

    @Override protected Next<Phase> tick(Phase phase, TickContext context) {
        return switch (phase) {
            case SCAN -> scanTick();
            case DELIVER -> deliver();
        };
    }

    // 第一刻先落实目标对象，之后每刻读一小段；读完了去交付。
    private Next<Phase> scanTick() {
        if (center == null) {
            Optional<Problem> unresolved = locate();
            if (unresolved.isPresent()) {
                return Next.fail(unresolved.get());
            }
        }
        ReadsMachineArea.Round round = services.area().scan(dimension, center, radius);
        if (round.worldChanged()) {
            return Next.fail(Problem.of(Problem.Kind.UNREACHABLE,
                    "看到一半角色离开了这个世界，这一眼作废", "回到世界再看一遍"));
        }
        absorb(round);
        recordProgress("读机器区：" + describeCells(round));
        if (!round.complete()) {
            return Next.stay();
        }
        scanComplete = true;
        return Next.go(Phase.DELIVER, "范围读完了，整理看到的东西");
    }

    // 落实看哪里：档案按档案锚点与它的大小看，别的目标交给机器目标解析、按参数的半径看。
    private Optional<Problem> locate() {
        MachineArchive archive = input.archive();
        if (archive != null) {
            Optional<MachineWorldView.Spot> spot = services.world().playerSpot();
            if (spot.isPresent() && !spot.get().dimension().equals(archive.dimension())) {
                return Optional.of(Problem.of(Problem.Kind.UNREACHABLE,
                        "档案「" + archive.name() + "」在另一个维度（" + archive.dimension() + "）", null));
            }
            center = archive.anchor();
            dimension = archive.dimension();
            radius = archiveRadius(archive);
            return Optional.empty();
        }
        MachineTargets.Resolution resolved = targets.resolve(input.target());
        if (resolved instanceof MachineTargets.Resolution.DeadEnd dead) {
            return Optional.of(dead.problem());
        }
        center = ((MachineTargets.Resolution.Found) resolved).cell();
        dimension = ((MachineTargets.Resolution.Found) resolved).dimension();
        radius = input.radius();
        return Optional.empty();
    }

    /** 档案的范围：锚点到最远那一格的距离，多看一格，最多看 48 格。 */
    static int archiveRadius(MachineArchive archive) {
        double farthest = 0;
        for (var cell : archive.blueprint().cells()) {
            farthest = Math.max(farthest, Math.sqrt(cell.pos().distSqr(BlockPos.ZERO)));
        }
        return Math.min(48, (int) Math.ceil(farthest) + 1);
    }

    // 把这一轮读出的格子分拣：认领的记下来，没认领的按方块 ID 归并，未加载的记总数。
    // 按半径盲扫角色周围未指定目标的机器时，应用世界可见尺过滤墙后机器；显式指定坐标、看档案或读现场不因遮挡拒收。
    private void absorb(ReadsMachineArea.Round round) {
        unloadedSoFar = round.unloadedCells();
        boolean filterOccluded = blindAreaScan();
        for (ReadsMachineArea.Cell cell : round.cells()) {
            if (filterOccluded && !services.world().blockVisible(cell.pos())) {
                continue;
            }
            MachineType claiming = services.claiming(cell.state());
            if (claiming != null) {
                claimedStates.put(cell.pos(), cell.state());
                continue;
            }
            String blockId = BuiltInRegistries.BLOCK.getKey(cell.state().getBlock()).toString();
            if (!looksLikeUnclaimedMachine(cell.hasBlockEntity(), blockId)) {
                // 没有方块实体的格与原版方块不算"看着像机器"：原版方块归原版能力管。
                continue;
            }
            unrecognized.computeIfAbsent(blockId, key -> new UnrecognizedAccumulator())
                    .add(cell.pos());
        }
    }

    // 是否属于按半径盲扫附近未指定具体坐标/编号的机器：这种发现扫描应遵守世界可见尺，避免透视墙后未知机器。
    private boolean blindAreaScan() {
        return input.archive() == null && !input.readSite()
                && (input.target() == null || input.target() instanceof Target.Here);
    }

    // 交付：先问清每格挂在哪张网上，分组，再把整张网的读数问一遍（要问服务端的回答还在路上就等一会儿），
    // 最后整理成网、设备与连接，一次给全。
    private Next<Phase> deliver() {
        if (deliverWaits == 0) {
            claimedStates.keySet().forEach(at -> memberships.put(at, MachineGrouping.membershipsOf(services, at)));
            List<MachineGrouping.Claimed> claimed = claimedStates.entrySet().stream()
                    .map(entry -> new MachineGrouping.Claimed(entry.getKey(),
                            services.claiming(entry.getValue())))
                    .toList();
            machines = MachineGrouping.group(claimed, at -> memberships.getOrDefault(at, Map.of()));
            recordProgress("认领的机器方块分成 " + machines.size() + " 块相连的");
            // 在整理报告前就问设备，不能到最后一次取状态才发请求，让本次查看始终拿不到答案。
            for (MachineGrouping.Claimed cell : claimed) {
                if (cell.type().statePending(cell.pos())) waitingForState.put(cell.pos(), cell.type());
            }
            askSummaries();
        }
        // 慢设备不阻塞其他设备发问，答不上就在原有期限内按缺读数交付。
        waitingForState.entrySet().removeIf(entry -> !entry.getValue().statePending(entry.getKey()));
        if ((summariesPending() || !waitingForState.isEmpty()) && ++deliverWaits <= SUMMARY_WAIT_TICKS) {
            return Next.stay();
        }
        report = reportNow();
        recordProgress("整理出 " + report.devices().size() + " 个设备、" + report.networks().size() + " 张网与连接件段");
        if (input.archive() != null) {
            archiveCheck = ArchiveCheck.compare(input.archive(), services);
            recordProgress("和档案「" + input.archive().name() + "」比完");
        }
        if (input.readSite()) {
            Optional<Problem> unread = readSite();
            if (unread.isPresent()) return Next.fail(unread.get());
        }
        return Next.done(TaskResult.done(summary()));
    }

    // 读现场：挑出 target 那一台（指档案时是和档案有交集的几台），框包围盒逐格抄成机器蓝图；显式要求建档时才落档。
    private Optional<Problem> readSite() {
        List<MachineGrouping.Machine> chosen = siteMachines();
        if (chosen.isEmpty() && input.archive() == null) {
            return Optional.of(Problem.of(Problem.Kind.NOT_FOUND, "这一片没有认得的机器，读不成机器蓝图",
                    "target 指机器的一格，或加大 radius"));
        }
        Set<BlockPos> cells = new LinkedHashSet<>();
        chosen.forEach(machine -> cells.addAll(machine.cells()));
        if (input.archive() != null) cells.addAll(LineRoutes.cellsOf(input.archive()));
        BlockPos min = corner(cells, true);
        BlockPos max = corner(cells, false);
        long volume = (long) (max.getX() - min.getX() + 1) * (max.getY() - min.getY() + 1) * (max.getZ() - min.getZ() + 1);
        if (volume > SITE_CELL_LIMIT) {
            return Optional.of(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE, "这台机器的包围盒有 " + volume + " 格，一次读不完",
                    "让 target 指小一点的那一台，或分几块读"));
        }
        BlockPos anchor = input.archive() != null ? input.archive().anchor() : min;
        MachineSiteCopy.Result copied = MachineSiteCopy.copy(anchor, min, max, services.world()::stateAt,
                services::claiming);
        List<String> notes = new ArrayList<>(copied.notes());
        // 机器格碰到看的范围边上：分组只认范围里的格，伸出去的那部分没算进这台，抄出来缺一块。
        boolean reachesEdge = input.archive() == null && cells.stream()
                .anyMatch(cell -> Math.sqrt(cell.distSqr(center)) >= radius - 1);
        if (reachesEdge) {
            notes.add("这台机器碰到了这次看的范围边上（半径 " + radius + " 格），伸出去的部分没算进来；加大 radius 再读");
        }
        if (copied.unread() > 0) notes.add(copied.unread() + " 格没加载，没抄，不按空气算");
        if (copied.flowing() > 0) notes.add(copied.flowing() + " 格流动的水或岩浆没写：源格倒下去它自己会流");
        if (copied.blueprint().cells().isEmpty()) {
            notes.add("逐格清单是空的（只有安装段与部件），machine_build 要至少一格方块：照着建前在 cells 里补一格");
        }
        // 默认纯只读不保存永久档案也不写世界记忆；只有指着已有档案（沿用原名）或显式 saveArchive=true 且给了名字时才关联档案。
        String archiveName = null;
        boolean archived = false;
        if (input.archive() != null) {
            archiveName = input.archive().name();
        } else if (input.saveArchive()) {
            String wanted = input.name() == null ? null : input.name().trim();
            if (wanted != null && !wanted.isEmpty()) {
                archived = archive(wanted, anchor, copied.blueprint(), notes);
                archiveName = archived ? wanted : null;
            } else {
                notes.add("未提供显式档案名，本次仅返回机器蓝图，未保存永久档案");
            }
        }
        // 抄进来的设备：挑中的那几块机器方块里的设备（连接件随设备一起抄，不另列）。
        Set<BlockPos> chosenCells = new LinkedHashSet<>();
        chosen.forEach(machine -> chosenCells.addAll(machine.cells()));
        List<String> devicesRead = report.devicesIn(chosenCells);
        site = new MachineDetails.SiteRead(devicesRead, archiveName, archived, anchor,
                List.of(copied.size().getX(), copied.size().getY(), copied.size().getZ()), copied.json(),
                copied.blueprint().cells().size(), copied.blueprint().installations().size(),
                copied.blueprint().parts().size(), copied.unread(), copied.unread() == 0 && !reachesEdge, notes);
        recordProgress("读成机器蓝图：" + site.cells() + " 格方块、" + site.installations() + " 段安装段、"
                + site.parts() + " 个部件");
        return Optional.empty();
    }

    // 读现场挑哪几台：指档案时是和档案格有交集的几台；不然是 target 落在的那一台，不在任何一台上就挑离它最近的。
    private List<MachineGrouping.Machine> siteMachines() {
        if (input.archive() != null) {
            Set<BlockPos> archived = new HashSet<>(LineRoutes.cellsOf(input.archive()));
            return machines.stream().filter(machine -> machine.cells().stream().anyMatch(archived::contains)).toList();
        }
        for (MachineGrouping.Machine machine : machines) {
            if (machine.cells().contains(center)) return List.of(machine);
        }
        return machines.stream()
                .min(Comparator.comparingDouble(machine -> machine.cells().stream()
                        .mapToDouble(cell -> cell.distSqr(center)).min().orElse(Double.MAX_VALUE)))
                .map(List::of).orElse(List.of());
    }

    /** 一组格的最小角或最大角。 */
    static BlockPos corner(Set<BlockPos> cells, boolean lowest) {
        int x = lowest ? Integer.MAX_VALUE : Integer.MIN_VALUE;
        int y = x;
        int z = x;
        for (BlockPos cell : cells) {
            x = lowest ? Math.min(x, cell.getX()) : Math.max(x, cell.getX());
            y = lowest ? Math.min(y, cell.getY()) : Math.max(y, cell.getY());
            z = lowest ? Math.min(z, cell.getZ()) : Math.max(z, cell.getZ());
        }
        return new BlockPos(x, y, z);
    }

    // 建档：名字已经有一台机器在用就不覆盖；存进去了在世界记忆里记一条"这台机器在哪"。存不进只记说明，不改判。
    private boolean archive(String name, BlockPos anchor, MachineBlueprint blueprint, List<String> notes) {
        if (archives.find(name).isPresent()) {
            notes.add("档案名「" + name + "」已经有一台机器在用，没另建档案；换一个 name 再读");
            return false;
        }
        if (!archives.save(MachineArchive.fresh(name, dimension, anchor, blueprint, null))) {
            notes.add("档案「" + name + "」没存进去：蓝图照样给在 blueprint 里");
            return false;
        }
        memory.rememberMachine(new WorldPosition(anchor.getX(), anchor.getY(), anchor.getZ(), dimension), name,
                Instant.now());
        return true;
    }

    private String summary() {
        StringBuilder line = new StringBuilder();
        if (site != null) {
            String subject = !site.devices().isEmpty()
                    ? String.join("、", site.devices()) + " 连同它们之间的连接件"
                    : site.archive() != null ? "档案「" + site.archive() + "」那一片" : "那一片机器";
            line.append("把 ").append(subject)
                    .append(" 读成了机器蓝图（").append(site.cells()).append(" 格方块、").append(site.installations())
                    .append(" 段安装段、").append(site.parts()).append(" 个部件）")
                    .append(site.archived() ? "，建了档案「" + site.archive() + "」" : "")
                    .append(site.complete() ? "" : "，没读全，见 site.notes").append("；");
        }
        if (machines.isEmpty()) {
            line.append("这一片没有认得的机器");
        } else {
            // 设备、部件、网与连接件段各几个：一眼看出这一片有多少东西、连成了几张网。
            long parts = report.parts();
            long networks = report.readNetworks();
            long segments = report.networks().size() - networks;
            line.append("看到 ").append(report.devices().size() - parts).append(" 个设备");
            if (parts > 0) line.append("、").append(parts).append(" 个线缆上的部件");
            if (networks > 0) line.append("，挂在 ").append(networks).append(" 张网上");
            if (segments > 0) line.append("，另有 ").append(segments).append(" 段没有网络读取器的连接件（管道这类）");
        }
        if (!unrecognized.isEmpty()) {
            line.append("；有 ").append(unrecognized.values().stream().mapToInt(value -> value.cells).sum())
                    .append(" 格看着像机器但没有机器类型认领");
        }
        if (unloadedSoFar > 0) {
            line.append("；").append(unloadedSoFar).append(" 格没加载，不知道是什么");
        }
        if (archiveCheck != null) {
            line.append("；和档案「").append(input.archive().name()).append("」比：")
                    .append(archiveCheck.allMatch() ? "全部对上" : describeCheck());
        }
        line.append("。机器能不能转以各设备的运行状态为准，光看组成说不准");
        return line.toString();
    }

    private String describeCheck() {
        List<String> parts = new ArrayList<>();
        if (!archiveCheck.differences().isEmpty()) parts.add(archiveCheck.differences().size() + " 格没对上");
        long segments = archiveCheck.installations().stream().filter(entry -> !entry.done()).count();
        if (segments > 0) parts.add(segments + " 段安装段没装成");
        long mounted = archiveCheck.parts().stream().filter(entry -> !entry.done()).count();
        if (mounted > 0) parts.add(mounted + " 个部件没装上");
        if (!archiveCheck.complete()) parts.add("有格没加载、下不了整机一致的结论");
        return parts.isEmpty() ? "全部对上" : String.join("、", parts);
    }

    /**
     * 看着像机器、但还没有机器类型认领的格：有方块实体（机器都要存东西），又不是原版方块
     * （原版没有"缺联动"一说，箱子与熔炉归原版能力管）。纯函数，输入就是方块 ID。
     */
    static boolean looksLikeUnclaimedMachine(boolean hasBlockEntity, String blockId) {
        return hasBlockEntity && !blockId.startsWith("minecraft:");
    }

    private String describeCells(ReadsMachineArea.Round round) {
        return "本轮读出 " + round.cells().size() + " 个非空格，认领了 " + claimedStates.size() + " 格";
    }

    // 结果细节：交付时整理好的网、设备与连接；没走到整理就收尾（被取消、出错）时按已经看到的现整理，不当作什么都没看到。
    @Override protected ResultDetails details() {
        String missing = "装了它所属模组的联动、且该联动认领这种机器时才能认出来";
        MachineAreaReport.Result shown = report != null ? report : reportNow();
        return new MachineDetails(shown.networks(), shown.devices(), shown.connections(), unrecognized.entrySet()
                .stream().map(entry -> new MachineDetails.UnrecognizedBlock(entry.getKey(), entry.getValue().cells,
                        entry.getValue().samples, missing)).toList(),
                unloadedSoFar, scanComplete, input.archive() == null ? null : input.archive().name(), archiveCheck,
                note(), site);
    }

    private String note() {
        if (!scanComplete) {
            return "范围没有读完，列出的只是已经看到的部分";
        }
        return "";
    }

    // 没走到结局就收场（被取消、被替换）时，把差的部分说进结论：整网读数还在路上最要紧——
    // 数据块里的读数是上一次收到的，调用方要按"这一问没答上"理解，不能当成当拍实况。
    @Override protected List<String> remaining() {
        if (!scanComplete) {
            return List.of("范围没有读完，列出的只是已经看到的部分");
        }
        return summariesPending() || !waitingForState.isEmpty()
                ? List.of("设备或整网读数还没答全，已有旧读数按标注的时间看") : List.of();
    }

    // 把这一眼整理成网、设备与连接：看的是档案时，有格落在档案里的设备与网带上档案名，LLM 用名字指它。
    private MachineAreaReport.Result reportNow() {
        MachineArchive archive = input.archive();
        Set<BlockPos> archived = archive == null ? Set.of() : new LinkedHashSet<>(LineRoutes.cellsOf(archive));
        return new MachineAreaReport(services::claiming, services.networkReaders(), services.world()::stateAt)
                .report(machines, claimedStates, memberships, archived, archive == null ? null : archive.name());
    }

    // 范围里见到的每张网问一遍整网读数：要问服务端的（ME 网）此刻发出去，回答到了整理报告时直接用。
    private void askSummaries() {
        seenNetworks().forEach((id, kind) -> readerOf(kind).ifPresent(reader -> reader.summary(id)));
    }

    // 有没有哪张网的读数还在路上（问了服务端还没回）。
    private boolean summariesPending() {
        for (Map.Entry<String, String> network : seenNetworks().entrySet()) {
            Optional<NetworkReader> reader = readerOf(network.getValue());
            if (reader.isPresent() && reader.get().summaryPending(network.getKey())) return true;
        }
        return false;
    }

    /** 范围里见到的网：网络编号 → 种类，按第一次见到的顺序。 */
    private Map<String, String> seenNetworks() {
        Map<String, String> seen = new LinkedHashMap<>();
        memberships.values().forEach(cell -> cell.forEach((kind, id) -> seen.putIfAbsent(id, kind)));
        return seen;
    }

    private Optional<NetworkReader> readerOf(String kind) {
        return services.networkReaders().stream().filter(reader -> reader.kind().id().equals(kind)).findFirst();
    }

    @Override protected String describePhase(Phase value) {
        return switch (value) {
            case SCAN -> "读范围内的格子";
            case DELIVER -> "整理看到的机器";
        };
    }

    /** 没认领格的归并账：共几格，前几个位置当例子；方块 ID 是归并的键，放在清单条目上。 */
    private static final class UnrecognizedAccumulator {
        final List<BlockPos> samples = new ArrayList<>();
        int cells;

        void add(BlockPos pos) {
            cells++;
            if (samples.size() < SAMPLE_POSITIONS) {
                samples.add(pos);
            }
        }
    }
}
