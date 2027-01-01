// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.modes;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.Optional;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;

import org.maiwithu.maicraft.behavior.travel.planning.TravelPlanner;
import org.maiwithu.maicraft.behavior.travel.spi.OfferSink;
import org.maiwithu.maicraft.behavior.travel.spi.PortalFace;
import org.maiwithu.maicraft.behavior.travel.spi.TravelSegment;
import org.maiwithu.maicraft.behavior.travel.spi.TravelMode;
import org.maiwithu.maicraft.behavior.travel.spi.TravelOffer;
import org.maiwithu.maicraft.behavior.travel.spi.TravelRequest;
import org.maiwithu.maicraft.behavior.travel.spi.TravelVia;
import org.maiwithu.maicraft.behavior.worldmemory.RememberedPortal;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.game.world.BlockVisibilityTable;
import org.maiwithu.maicraft.kernel.result.Problem;

/** 比较同维度等比门。报价算到离开出口，剩下的路由行程按统一步速和经验接上。 */
public final class PortalMode implements TravelMode {
    private static final TravelVia VIA = new TravelVia("portal", "穿过同维度的等比普通传送门", true);
    private final PortalFace.Sight sight;
    private final DimensionTravelServices services;

    public PortalMode(PortalFace.Sight sight, DimensionTravelServices services) {
        this.sight = sight;
        this.services = services;
    }

    @Override public TravelVia via() {
        return VIA;
    }

    @Override public void offer(TravelRequest request, OfferSink sink) {
        var context = services.context().get();
        Player player = context == null ? null : context.player();
        if (player == null) return;
        boolean found = false;
        // 先合入当下看得见的门。远处的门只查记忆，不为估时请求区块。
        var nearby = seen(player, sight, 128);
        if (!sight.available()) {
            sink.decline(Problem.Kind.UNSUPPORTED, "目前读不到传送门");
            return;
        }
        for (var face : candidates(request.dimension(), services.memory().portals(), nearby)) {
            var offer = offer(face, request.from(), request.dimension());
            if (offer.isEmpty()) continue;
            sink.offer(offer.get());
            found = true;
        }
        if (!found) sink.decline(Problem.Kind.NOT_FOUND, "没有见过通往本维度、能直接走过去的等比门");
    }

    /** 同一面门以现场为准，先覆盖旧记录再判断倍率，避免让已缩放的门仍按旧出口报价。 */
    static List<PortalFace> candidates(String dimension, List<RememberedPortal> remembered, List<PortalFace> nearby) {
        var faces = new LinkedHashMap<UUID, PortalFace>();
        for (var portal : remembered) {
            if (dimension.equals(portal.dimension())) faces.put(portal.face().id(), portal.face());
        }
        for (var face : nearby) faces.put(face.id(), face);
        return List.copyOf(faces.values());
    }

    /** 路过也会记门。报价只读同一份观察，不能改变世界记忆。 */
    public static void observe(Player player, PortalFace.Sight sight, WorldMemory memory) {
        var seen = seen(player, sight, 48);
        if (!seen.isEmpty()) memory.rememberPortals(player.level().dimension().location().toString(), seen, Instant.now());
    }

    private static List<PortalFace> seen(Player player, PortalFace.Sight sight, int radius) {
        // 隔墙或未同步的入口不算亲眼看见，缩放门也记下以覆盖旧的等比路线。
        return sight.read(player, new AABB(player.blockPosition()).inflate(radius)).stream()
                .filter(face -> face.walkable() && Double.isFinite(face.scale()))
                .filter(face -> visible(player, face)).toList();
    }

    static boolean visible(Player player, PortalFace face) {
        var center = face.bounds().getCenter();
        return player.level().isLoaded(BlockPos.containing(center)) && BlockVisibilityTable.evaluatePoint(player, center);
    }

    static Optional<TravelOffer> offer(PortalFace face, BlockPos from, String dimension) {
        if (!face.walkable() || !dimension.equals(face.dimension()) || !Double.isFinite(face.scale())
                || Math.abs(face.scale() - 1) > 1e-8
                || face.normal().dot(from.getCenter().subtract(face.entrance())) < 0) return Optional.empty();
        // 站位离门留出转身距离。入口与出口分别用本侧方向，旋转门的两头并不平行。
        BlockPos front = BlockPos.containing(face.entrance().add(face.normal().scale(1.5)));
        BlockPos beyond = BlockPos.containing(face.exit().add(face.outward().scale(1.5)));
        // 门前对位、穿越、离开共约三格，留出松键站稳的时间。
        long ticks = TravelPlanner.walkTicks(from, front) + 20;
        return Optional.of(new TravelOffer(VIA, front, beyond, ticks, List.of(), List.of(),
                face.id().toString()));
    }

    @Override public TravelSegment start(TravelRequest request, TravelOffer offer) {
        // 报价到出发之间，别的方式可能等了好几刻。只在角色附近看现场，不向远处的门索取实体。
        var context = services.context().get();
        var nearby = context == null || context.player() == null
                ? List.<PortalFace>of() : seen(context.player(), sight, 128);
        var selected = candidates(request.dimension(), services.memory().portals(), nearby).stream()
                .filter(face -> face.id().toString().equals(offer.hint()))
                .filter(face -> offer(face, request.from(), request.dimension()).filter(offer::equals).isPresent())
                .findFirst().orElse(null);
        return new ThroughPortal(services, sight, request, offer, selected);
    }
}
