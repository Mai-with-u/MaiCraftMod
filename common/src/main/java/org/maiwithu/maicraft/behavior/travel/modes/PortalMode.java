// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.modes;

import java.util.List;
import java.util.Optional;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;

import org.maiwithu.maicraft.behavior.travel.planning.TravelPlanner;
import org.maiwithu.maicraft.behavior.travel.spi.OfferSink;
import org.maiwithu.maicraft.behavior.travel.spi.PortalFace;
import org.maiwithu.maicraft.behavior.travel.spi.TravelLeg;
import org.maiwithu.maicraft.behavior.travel.spi.TravelMode;
import org.maiwithu.maicraft.behavior.travel.spi.TravelOffer;
import org.maiwithu.maicraft.behavior.travel.spi.TravelRequest;
import org.maiwithu.maicraft.behavior.travel.spi.TravelVia;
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
        // 只读已经同步的实体，入口两面分开考虑，不能为了进门先穿过它。
        for (PortalFace face : sight.read(player, new AABB(request.from()).inflate(128))) {
            var offer = offer(face, request.from(), request.dimension());
            if (offer.isEmpty()) continue;
            sink.offer(offer.get());
            found = true;
        }
        if (!found) sink.decline(Problem.Kind.NOT_FOUND, "附近没有通往本维度、能直接走过去的等比门");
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
                Integer.toString(face.id())));
    }

    @Override public TravelLeg start(TravelRequest request, TravelOffer offer) {
        return new ThroughPortal(services, sight, request, offer);
    }
}
