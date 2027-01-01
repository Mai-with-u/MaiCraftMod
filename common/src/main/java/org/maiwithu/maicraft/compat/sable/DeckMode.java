// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.sable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

import org.maiwithu.maicraft.behavior.navigation.util.BlockPassability;
import org.maiwithu.maicraft.behavior.navigation.util.SpotScan;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.behavior.travel.spi.OfferSink;
import org.maiwithu.maicraft.behavior.travel.spi.TravelSegment;
import org.maiwithu.maicraft.behavior.travel.spi.TravelMode;
import org.maiwithu.maicraft.behavior.travel.spi.TravelOffer;
import org.maiwithu.maicraft.behavior.travel.spi.TravelRequest;
import org.maiwithu.maicraft.behavior.travel.spi.TravelVia;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.result.Problem;

/**
 * 上下物理结构（via=board）：寻路看不见船上的方块，人站在船上要先下船、目的地在船上要先上船，这一段非它不可。
 * 上船：找船边比地面高不过一格、旁边地上站得住的地方，走过去再迈上甲板，站稳 8 刻；走不上去如实说甲板离地多高。
 * 下船：船停着才走，走到离出口近的船沿，迈下去（落差三格以内、落点站得住）；船上走几步去另一头也是它。
 */
final class DeckMode implements TravelMode {

    static final TravelVia VIA = new TravelVia("board", "上下物理结构（飞艇、船、车）：走上甲板站稳，或从船上走下来");
    /** 看多大范围里的结构（格）。 */
    static final int SEARCH = 64;
    /** 下船的落差最多几格：三格以内摔不伤。 */
    static final int MAX_DROP = 3;
    /** 估时：走一格多少刻、上下船多少刻。 */
    static final double WALK_TICKS_PER_BLOCK = 20 / 4.3;
    static final int STEP_TICKS = 40;

    /** 开自己的载具那种方式的名字：指定了它、人又在船上时不抢着下船。 */
    static final String VEHICLE = "vehicle";

    /** 这一段做哪一种。 */
    enum Kind { BOARD, LEAVE, ACROSS }

    private final SableCompat compat;
    private final PlayerServices services;

    DeckMode(SableCompat compat, PlayerServices services) {
        this.compat = Objects.requireNonNull(compat, "compat");
        this.services = Objects.requireNonNull(services, "services");
    }

    @Override public TravelVia via() {
        return VIA;
    }

    // 非它不可：角色正站在船上，或目的地落在一艘船上。
    @Override public boolean claims(TravelRequest request) {
        PlayerContext current = services.context().get();
        ClientLevel level = current == null ? null : current.level();
        LocalPlayer player = current == null ? null : current.localPlayer();
        if (level == null || player == null) return false;
        List<SableStructures.Structure> near = compat.structures(level, player, new AABB(request.from()).inflate(SEARCH));
        // 指定开自己的载具、人已经在船上：这一段由开载具那种方式接手，不先下船。
        if (near.stream().anyMatch(SableStructures.Structure::carriesPlayer)) return !VEHICLE.equals(request.via());
        return request.to() != null && holding(near, request.to()).isPresent();
    }

    @Override public void offer(TravelRequest request, OfferSink sink) {
        PlayerContext current = services.context().get();
        ClientLevel level = current == null ? null : current.level();
        LocalPlayer player = current == null ? null : current.localPlayer();
        if (level == null || player == null) return;
        List<SableStructures.Structure> near = compat.structures(level, player, new AABB(request.from()).inflate(SEARCH));
        Optional<SableStructures.Structure> on = near.stream().filter(SableStructures.Structure::carriesPlayer).findFirst();
        Optional<SableStructures.Structure> target = request.to() == null ? Optional.empty() : holding(near, request.to());
        if (on.isPresent() && target.isPresent() && on.get().id().equals(target.get().id())) {
            across(level, player, on.get(), request, sink);
        } else if (on.isPresent()) {
            leave(level, player, on.get(), request, sink);
        } else if (target.isPresent()) {
            board(level, player, target.get(), request, sink);
        } else {
            sink.decline(Problem.Kind.UNSUPPORTED, "角色不在船上，目的地也不在船上");
        }
    }

    // 船上走几步：挑离目的地最近的甲板格。
    private void across(ClientLevel level, LocalPlayer player, SableStructures.Structure ship, TravelRequest request,
            OfferSink sink) {
        Optional<StructureGeometry.Deck> spot = deck(level, ship).stream()
                .min(Comparator.comparingDouble(cell -> cell.world().distanceToSqr(Vec3.atBottomCenterOf(request.to()))));
        if (spot.isEmpty()) {
            sink.decline(Problem.Kind.UNREACHABLE, "船上找不到能站的地方");
            return;
        }
        long ticks = Math.round(spot.get().world().distanceTo(player.position()) * WALK_TICKS_PER_BLOCK) + STEP_TICKS;
        sink.offer(new TravelOffer(VIA, request.from(), BlockPos.containing(spot.get().world()), ticks, List.of(), List.of(),
                hint(Kind.ACROSS, ship, spot.get().local(), null)));
    }

    // 下船：离角色近的船沿，旁边落差三格以内、站得住的地上格。
    private void leave(ClientLevel level, LocalPlayer player, SableStructures.Structure ship, TravelRequest request,
            OfferSink sink) {
        Pair best = leaving(compat, level, player, ship);
        if (best == null) {
            sink.decline(Problem.Kind.UNREACHABLE, "船沿下面找不到落差三格以内、站得住的地方");
            return;
        }
        long ticks = Math.round(best.cost() * WALK_TICKS_PER_BLOCK) + STEP_TICKS;
        sink.offer(new TravelOffer(VIA, request.from(), best.ground(), ticks, List.of(), List.of(),
                hint(Kind.LEAVE, ship, best.deck().local(), best.ground())));
    }

    // 上船：船边比旁边地面高不过一格的甲板格，地上那格站得住、离角色近。
    private void board(ClientLevel level, LocalPlayer player, SableStructures.Structure ship, TravelRequest request,
            OfferSink sink) {
        Boarding boarding = boarding(compat, level, player, ship, Vec3.atBottomCenterOf(request.to()), 0.25);
        if (boarding.pair() == null) {
            sink.decline(Problem.Kind.UNREACHABLE, boarding.problem());
            return;
        }
        Pair best = boarding.pair();
        long ticks = Math.round(Math.sqrt(best.ground().distSqr(request.from())) * WALK_TICKS_PER_BLOCK) + STEP_TICKS;
        sink.offer(new TravelOffer(VIA, request.from(), BlockPos.containing(best.deck().world()), ticks, List.of(),
                List.of(), hint(Kind.BOARD, ship, best.deck().local(), best.ground())));
    }

    /**
     * 下船的一处：离角色近的船沿，旁边往下三格以内站得住、又不撞船体的地上格；找不到为 null。
     * 在船上施工要换到船边地上站时也走它。
     */
    static Pair leaving(StructureReads reads, ClientLevel level, LocalPlayer player, SableStructures.Structure ship) {
        List<AABB> hull = hull(reads, level, ship);
        Pair best = null;
        for (StructureGeometry.Deck cell : deck(reads, level, ship)) {
            for (BlockPos ground : beside(cell.world())) {
                // 往下三格以内找第一个站得住、又不撞船体的地上格，交给环扫内核；一处只有一个落脚，不往深里翻。
                Optional<BlockPos> found = SpotScan.downward(ground, MAX_DROP,
                        landing -> BlockPassability.isDryStandable(level, landing) && !touches(hull, landing));
                if (found.isEmpty()) continue;
                BlockPos landing = found.get();
                // 从甲板迈到地面格之间被船舷、栏杆或世界方块挡住时不能选作下船点，避免直走顶死。
                if (!clearStep(hull, level, cell.world(), Vec3.atBottomCenterOf(landing))) continue;
                double stepDist = Math.hypot(cell.world().x - (landing.getX() + 0.5),
                        cell.world().z - (landing.getZ() + 0.5));
                double cost = cell.world().distanceTo(player.position()) + (ground.getY() - landing.getY()) + stepDist;
                if (best == null || cost < best.cost()) best = new Pair(cell, landing, cost);
            }
        }
        return best;
    }

    /** 上船的一处，或上不去的原因（两者只有一个）。 */
    record Boarding(Pair pair, String problem) {}

    /**
     * 上船的一处：船边比旁边地面高不过一格的甲板格，地上那格站得住；代价是离角色多远加上离 toward 多远乘 weight。
     * 驾驶前上船时 toward 给驾驶位、weight 给 1，挑离驾驶位近的那一边上。
     */
    static Boarding boarding(StructureReads reads, ClientLevel level, LocalPlayer player, SableStructures.Structure ship,
            Vec3 toward, double weight) {
        List<AABB> hull = hull(reads, level, ship);
        Pair best = null;
        double lowest = Double.MAX_VALUE;
        for (StructureGeometry.Deck cell : deck(reads, level, ship)) {
            for (BlockPos ground : beside(cell.world())) {
                // 往下两格以内找第一个站得住、又不撞船体的地上格，交给环扫内核；同一处只有这一个落脚，
                // 高过一格走不上去时不往深里翻，但高差照记——上不去的原因要说成"甲板高了几格"，不是"没有地"。
                Optional<BlockPos> found = SpotScan.downward(ground, 2,
                        stand -> BlockPassability.isDryStandable(level, stand) && !touches(hull, stand));
                if (found.isEmpty()) continue;
                BlockPos stand = found.get();
                double rise = cell.world().y - stand.getY();
                lowest = Math.min(lowest, rise);
                if (rise > 1.05) continue;
                // 跨步路线被船舷、栏杆或世界墙挡住的甲板格直接排除，只选真正能一步迈上去的开放船边。
                if (!clearStep(hull, level, Vec3.atBottomCenterOf(stand), cell.world())) continue;
                double stepDist = Math.hypot(cell.world().x - (stand.getX() + 0.5),
                        cell.world().z - (stand.getZ() + 0.5));
                double cost = Math.sqrt(stand.distSqr(player.blockPosition())) + stepDist
                        + cell.world().distanceTo(toward) * weight;
                if (best == null || cost < best.cost()) best = new Pair(cell, stand, cost);
            }
        }
        if (best != null) return new Boarding(best, null);
        return new Boarding(null, lowest == Double.MAX_VALUE
                ? "船边旁边找不到能站的地面" : "甲板离地 " + Math.round(lowest) + " 格，走不上去");
    }

    /** 线索拆解后的可读结构：类型、物理结构 ID、甲板地块坐标与可选地面落脚格。 */
    record ParsedHint(Kind kind, String structureId, BlockPos deckLocal, BlockPos ground) {}

    /** 从甲板路段的 hint 字段还原结构编号、甲板格与可选地面落脚格；保留末尾空段以免 ACROSS 空地面格越界。 */
    static ParsedHint parseHint(String rawHint) {
        String[] hint = rawHint == null ? new String[0] : rawHint.split("\\|", -1);
        if (hint.length < 4) {
            throw new IllegalArgumentException("甲板路段线索格式不完整：" + rawHint);
        }
        BlockPos ground = hint[3].isEmpty() ? null : BlockPos.of(Long.parseLong(hint[3]));
        return new ParsedHint(Kind.valueOf(hint[0]), hint[1], BlockPos.of(Long.parseLong(hint[2])), ground);
    }

    @Override public TravelSegment start(TravelRequest request, TravelOffer offer) {
        ParsedHint parsed = parseHint(offer.hint());
        return new DeckSegment(compat, services, request.permissions(), parsed.kind(), parsed.structureId(),
                parsed.deckLocal(), parsed.ground());
    }

    /** 一处甲板格与它旁边的地上格，以及走这一处的代价。 */
    record Pair(StructureGeometry.Deck deck, BlockPos ground, double cost) {}

    /** 甲板上能站的格（此刻的位姿换到世界里）。 */
    static List<StructureGeometry.Deck> deck(StructureReads reads, ClientLevel level, SableStructures.Structure ship) {
        return StructureGeometry.deck(ship, local -> reads.block(level, ship.id(), local));
    }

    private List<StructureGeometry.Deck> deck(ClientLevel level, SableStructures.Structure ship) {
        return deck(compat, level, ship);
    }

    /** 船体的逐格碰撞换到此刻的世界里。 */
    static List<AABB> hull(StructureReads reads, ClientLevel level, SableStructures.Structure ship) {
        List<AABB> boxes = new ArrayList<>();
        for (AABB local : reads.scan(level, ship).boxes()) boxes.add(StructureGeometry.toWorld(ship.pose(), local));
        return boxes;
    }

    // 甲板格旁边一两格的地上格（同一高度那一层）。
    private static List<BlockPos> beside(Vec3 deck) {
        List<BlockPos> cells = new ArrayList<>();
        for (Direction side : Direction.Plane.HORIZONTAL) {
            for (int step = 1; step <= 2; step++) {
                cells.add(BlockPos.containing(deck.x + side.getStepX() * step, deck.y + 0.01, deck.z + side.getStepZ() * step));
            }
        }
        return cells;
    }

    /** 人站在这一格（脚）时身体撞不撞船体。 */
    static boolean touches(List<AABB> hull, BlockPos feet) {
        AABB body = new AABB(feet.getX() + 0.2, feet.getY(), feet.getZ() + 0.2, feet.getX() + 0.8, feet.getY() + 1.8,
                feet.getZ() + 0.8);
        return hull.stream().anyMatch(body::intersects);
    }

    /**
     * 纯函数：判断从 {@code fromFeet} 跨步到 {@code toFeet} 的直线走廊在跨步高度上是否被船体碰撞盒（船舷、栏杆、高船墙）挡住。
     * 沿连线取三个中间采样点，以两格较高脚面略上方为脚底检查角色身体盒；普通平齐甲板位于脚面以下不会误拦。
     */
    static boolean clearStep(List<AABB> hull, Vec3 fromFeet, Vec3 toFeet) {
        return clearStep(hull, null, fromFeet, toFeet);
    }

    /** 同上，并同步检查主世界方块碰撞盒，防止隔着岸边围栏或矮墙挑中假登乘点。 */
    static boolean clearStep(List<AABB> hull, BlockGetter level, Vec3 fromFeet, Vec3 toFeet) {
        double stepY = Math.max(fromFeet.y, toFeet.y) + 0.05;
        for (double t : new double[]{0.25, 0.5, 0.75}) {
            double x = fromFeet.x + (toFeet.x - fromFeet.x) * t;
            double z = fromFeet.z + (toFeet.z - fromFeet.z) * t;
            AABB swept = new AABB(x - 0.28, stepY, z - 0.28, x + 0.28, stepY + 1.75, z + 0.28);
            if (hull.stream().anyMatch(swept::intersects)) return false;
            if (level != null && collidesWorld(level, swept)) return false;
        }
        return true;
    }

    private static boolean collidesWorld(BlockGetter level, AABB box) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int x = Mth.floor(box.minX); x <= Mth.floor(box.maxX); x++) {
            for (int y = Mth.floor(box.minY); y <= Mth.floor(box.maxY); y++) {
                for (int z = Mth.floor(box.minZ); z <= Mth.floor(box.maxZ); z++) {
                    cursor.set(x, y, z);
                    VoxelShape shape = level.getBlockState(cursor).getCollisionShape(level, cursor, CollisionContext.empty());
                    if (shape.isEmpty()) continue;
                    for (AABB part : shape.toAabbs()) {
                        if (part.move(x, y, z).intersects(box)) return true;
                    }
                }
            }
        }
        return false;
    }

    private static Optional<SableStructures.Structure> holding(List<SableStructures.Structure> near, BlockPos to) {
        Vec3 at = Vec3.atCenterOf(to);
        return near.stream().filter(ship -> ship.worldBounds().inflate(1).contains(at)).findFirst();
    }

    private static String hint(Kind kind, SableStructures.Structure ship, BlockPos deckLocal, BlockPos ground) {
        return kind + "|" + ship.id() + "|" + deckLocal.asLong() + "|" + (ground == null ? "" : ground.asLong());
    }
}
