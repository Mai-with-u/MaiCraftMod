// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.create;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import net.minecraft.world.level.Level;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Block;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.behavior.travel.spi.OfferSink;
import org.maiwithu.maicraft.behavior.travel.spi.TravelSegment;
import org.maiwithu.maicraft.behavior.travel.spi.TravelMode;
import org.maiwithu.maicraft.behavior.travel.spi.TravelOffer;
import org.maiwithu.maicraft.behavior.travel.spi.TravelRequest;
import org.maiwithu.maicraft.behavior.travel.spi.TravelVia;
import org.maiwithu.maicraft.compat.BlockIds;
import org.maiwithu.maicraft.game.interaction.UseKeyPress;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.ScanTargets;
import org.maiwithu.maicraft.game.world.TargetIndex;
import org.maiwithu.maicraft.kernel.result.Problem;

/**
 * 挂锁链滑行当一种出行方式（via=chain）：天上拉着锁链线（几台锁链传动轮互相连着），手里拿着扳手，
 * 走到线下抬头对准按一下使用键就挂上去，线带着人滑，岔路口朝目的地方向选线，到了下索台潜行落地。
 * 只在 via=chain 明确指定时用，不进自动比较。报价按距离排好线下站得了的挂点候选（第一个当挂点），
 * 再把附近这张网贪心走一遍（纯函数 {@link ChainRoutes}），走到没有更近的连接为止，
 * 终点是下索台塔底四周的能站落点；转速为 0 答不出写"线没在动"，挂上也不动，白挂。
 */
final class ChainRideMode implements TravelMode {

    static final TravelVia VIA = new TravelVia("chain",
            "手持扳手挂上锁链传动轮的锁链滑行（滑索）：走到线下挂上去沿线滑，岔路朝向选线，到点下索");
    /** 锁链传动轮的方块注册 ID。 */
    private static final String CONVEYOR_BLOCK = "create:chain_conveyor";

    /** 找锁链传动轮的水平范围（格）：单段连接上限就这个数（Create 服务器配置默认值）。 */
    static final int SEARCH = 32;
    /** 这张网最多读多少台（防一张大网把报价拖住）。 */
    static final int MAX_NODES = 64;
    /** 估时：走到站位、挂索与落地站稳合起来按这么多刻算。 */
    static final int BOARDING_TICKS = 80;
    /** 走路每格多少刻。 */
    static final double WALK_TICKS_PER_BLOCK = 20 / 4.3;
    /** 下索台塔底四周最多往下找多少格能站的落点。 */
    static final int MAX_DROP = 32;
    /** 方块扫描的范围与预算（跟拿东西找机器同一套参数）。 */
    private static final int CHUNK_RADIUS = 3;
    private static final int SCAN_BUDGET = 4096;

    private final CreateCompat compat;
    private final PlayerServices services;
    private final ScanTargets scanTargets;
    /** 按使用键的入口：段的挂索要核对眼前没有挡着的界面才按。 */
    private final UseKeyPress keys = new UseKeyPress();

    ChainRideMode(CreateCompat compat, PlayerServices services) {
        this.compat = Objects.requireNonNull(compat, "compat");
        this.services = Objects.requireNonNull(services, "services");
        this.scanTargets = new ScanTargets(services.blockScans());
    }

    @Override public TravelVia via() {
        return VIA;
    }

    // 问报价：附近看得见的锁链传动轮连成一张网，挑个能挂的挂点贪心走到头；扫描没扫完这一刻先不答。
    @Override public void offer(TravelRequest request, OfferSink sink) {
        PlayerContext current = services.context().get();
        Level level = current == null ? null : current.gameLevel();
        Player player = current == null ? null : current.player();
        if (level == null || player == null) return;
        if (request.to() == null) {
            sink.decline(Problem.Kind.INVALID_PARAMETER, "挂锁链滑行要给 target 说去哪");
            return;
        }
        if (request.via() == null || !VIA.name().equals(request.via())) {
            sink.decline(Problem.Kind.UNSUPPORTED, "锁链滑行只在 via=chain 明确指定时用，不进自动比较");
            return;
        }
        if (!compat.holdingChainRideable(player)) {
            sink.decline(Problem.Kind.UNSUPPORTED, "手里没有能挂锁链的物品（要拿着扳手才能挂上锁链）");
            return;
        }
        List<BlockPos> seeds = conveyorsNear(level, request.from());
        if (seeds == null) return;
        if (seeds.isEmpty()) {
            sink.decline(Problem.Kind.UNSUPPORTED, "水平 " + SEARCH + " 格内没有锁链传动轮");
            return;
        }
        Map<BlockPos, Set<BlockPos>> network = readNetwork(level, seeds);
        if (network.isEmpty()) {
            sink.decline(Problem.Kind.UNSUPPORTED, "附近的锁链传动轮一台也没读出来（方块还没加载完）");
            return;
        }
        // 挂点挑能挂的那批：按距离逐个试线下找得到站位的（最近的不一定是能挂上的，悬在河面的段
        // 站不了就换次近的环），一个都挑不出就是真的挂不了，照实说。整批候选经线索带给一段，
        // 走到站位的路被寻路判走不到时在段运行里按远近回退下一档；报价不预检寻路（开销大，可以乐观）。
        double reach = player.getAttributeValue(Attributes.BLOCK_INTERACTION_RANGE) + 1;
        List<ChainHangSpots.HangPoint> standable = ChainHangSpots.standableByDistance(player.getEyePosition(),
                network, (at, relative) -> compat.chainGeometry(level, at, relative), level, player, reach);
        if (standable.isEmpty()) {
            sink.decline(Problem.Kind.UNREACHABLE, "线下找不到够得着、看得见这条锁链的站位（线下是水或墙挡着）");
            return;
        }
        ChainHangSpots.HangPoint hang = standable.get(0);
        Optional<CreateKinetics.Reading> kinetics = compat.kineticReading(level, hang.conveyor());
        if (kinetics.isEmpty() || Math.abs(kinetics.get().speed()) < 1.0e-4) {
            sink.decline(Problem.Kind.UNREACHABLE, "线没在动（这台锁链网络的转速为 0），挂上也不走");
            return;
        }
        ChainRoutes.Route route = routeOf(hang, network, request.to());
        Optional<BlockPos> landing = ChainLandings.landingAround(level, route.endpoint(), MAX_DROP);
        if (landing.isEmpty()) {
            sink.decline(Problem.Kind.UNREACHABLE,
                    "下索台 " + route.endpoint().toShortString() + " 四周找不到能站的地面");
            return;
        }
        // 沿线滑行的距离按链长算，每刻挪多少格按转速换算（连接段上每刻走转速的三百六十分之一格）。
        double blocksPerTick = Math.abs(kinetics.get().speed()) / 360.0;
        long ticks = Math.round(Math.sqrt(hang.aim().distanceToSqr(player.getEyePosition()))
                * WALK_TICKS_PER_BLOCK) + BOARDING_TICKS
                + Math.round(rideLength(level, route) / blocksPerTick);
        sink.offer(new TravelOffer(VIA, request.from(), landing.get(), ticks, List.of(), List.of(),
                encodeHint(network.keySet(), standable)));
    }

    @Override public TravelSegment start(TravelRequest request, TravelOffer offer) {
        Hint hint = decodeHint(offer.hint());
        return new ChainRide(compat, services, request.permissions(), keys::worldInFront,
                hint.networkNodes(), hint.hangs(), request.to());
    }

    /** 线索里编着的两样：这条网络的台位集合与按远近排好的挂点候选。 */
    record Hint(Set<BlockPos> networkNodes, List<ChainHangSpots.HangPoint> hangs) {}

    // 从挂点出发的贪心走法：挂环从那台走，挂连线段按更近的那头走。
    private static ChainRoutes.Route routeOf(ChainHangSpots.HangPoint hang, Map<BlockPos, Set<BlockPos>> network,
            BlockPos destination) {
        Function<BlockPos, Set<BlockPos>> linksOf = at -> network.getOrDefault(at, Set.of());
        return hang.connection() == null
                ? ChainRoutes.walk(hang.conveyor(), linksOf, destination)
                : ChainRoutes.walkFromSegment(hang.conveyor(), hang.conveyor().offset(hang.connection()), linksOf,
                        destination);
    }

    // 附近已经看见的锁链传动轮：方块扫描分几刻答，没扫完返回 null（这一刻先不答）。
    private List<BlockPos> conveyorsNear(Level level, BlockPos center) {
        Set<Block> blocks = BlockIds.blocksOf(List.of(CONVEYOR_BLOCK));
        if (blocks.isEmpty()) return List.of();
        scanTargets.ensure(level, blocks);
        TargetIndex.Result query = services.blockScans().query(level, center, blocks, MAX_NODES, CHUNK_RADIUS,
                SCAN_BUDGET);
        if (!query.complete()) return null;
        return query.hits().stream()
                .filter(at -> horizontalDistance(at, center) <= SEARCH)
                .toList();
    }

    // 把看得见的传动轮连成一张网：从种子逐台读连接集合，越读越远；读不到的台当没有这条连接，最多读 MAX_NODES 台。
    private Map<BlockPos, Set<BlockPos>> readNetwork(Level level, List<BlockPos> seeds) {
        Map<BlockPos, Set<BlockPos>> network = new LinkedHashMap<>();
        Deque<BlockPos> pending = new ArrayDeque<>(seeds);
        while (!pending.isEmpty() && network.size() < MAX_NODES) {
            BlockPos at = pending.poll();
            if (network.containsKey(at)) continue;
            Optional<Set<BlockPos>> links = compat.chainConnections(level, at);
            if (links.isEmpty()) continue;
            network.put(at.immutable(), links.get());
            for (BlockPos relative : links.get()) {
                BlockPos other = at.offset(relative);
                if (!network.containsKey(other)) pending.add(other);
            }
        }
        return network;
    }

    // 沿走法各段的链长加起来；几何没读到的按两台的距离近似。
    private double rideLength(Level level, ChainRoutes.Route route) {
        double length = 0;
        for (ChainRoutes.Hop hop : route.hops()) {
            length += compat.chainGeometry(level, hop.from(), hop.connection())
                    .map(stats -> (double) stats.chainLength())
                    .orElseGet(() -> Math.sqrt(hop.connection().distSqr(BlockPos.ZERO)));
        }
        return length;
    }

    // 网络台位与挂点候选一起编进线索给一段用：「!」前是这条网络的台位（准星选中哪台才算挂这条线），
    // 「!」后每档是「挂哪台 | 挂哪条连接（环上留空）| 瞄准点」，按远近排开，
    // 第一档是报价挑中的挂点，其余是走到站位走不通时的后备。
    static String encodeHint(Set<BlockPos> networkNodes, List<ChainHangSpots.HangPoint> hangs) {
        String nodes = networkNodes.stream().map(ChainRideMode::text).collect(Collectors.joining(";"));
        return nodes + "!" + hangs.stream().map(ChainRideMode::oneHang).collect(Collectors.joining(";"));
    }

    // 报价编的线索还原成一段起步要用的东西：网络台位与按远近排好的挂点候选。
    static Hint decodeHint(String hint) {
        String[] sections = hint.split("!", 2);
        Set<BlockPos> nodes = new LinkedHashSet<>();
        for (String part : sections[0].split(";")) {
            if (!part.isEmpty()) nodes.add(pos(part));
        }
        List<ChainHangSpots.HangPoint> hangs = new ArrayList<>();
        for (String part : (sections.length < 2 ? "" : sections[1]).split(";")) {
            String[] parts = part.split("\\|");
            BlockPos connection = parts[1].isEmpty() ? null : pos(parts[1]);
            hangs.add(new ChainHangSpots.HangPoint(pos(parts[0]), connection, new Vec3(
                    Double.parseDouble(parts[2]), Double.parseDouble(parts[3]), Double.parseDouble(parts[4]))));
        }
        return new Hint(Set.copyOf(nodes), List.copyOf(hangs));
    }

    private static String oneHang(ChainHangSpots.HangPoint hang) {
        return text(hang.conveyor()) + "|" + (hang.connection() == null ? "" : text(hang.connection())) + "|"
                + hang.aim().x + "|" + hang.aim().y + "|" + hang.aim().z;
    }

    private static BlockPos pos(String text) {
        String[] parts = text.split(",");
        return new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
    }

    private static String text(BlockPos at) {
        return at.getX() + "," + at.getY() + "," + at.getZ();
    }

    private static double horizontalDistance(BlockPos a, BlockPos b) {
        double dx = a.getX() - b.getX();
        double dz = a.getZ() - b.getZ();
        return Math.sqrt(dx * dx + dz * dz);
    }
}
