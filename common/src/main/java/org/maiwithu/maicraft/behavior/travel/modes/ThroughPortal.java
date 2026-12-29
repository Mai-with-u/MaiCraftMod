// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.modes;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.behavior.navigation.GroundSteering;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.WalkReport;
import org.maiwithu.maicraft.behavior.navigation.WalkRun;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.behavior.travel.spi.PortalFace;
import org.maiwithu.maicraft.behavior.travel.spi.TravelLeg;
import org.maiwithu.maicraft.behavior.travel.spi.TravelOffer;
import org.maiwithu.maicraft.behavior.travel.spi.TravelRequest;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;

/** 先用普通寻路走到门前。最后几步对准选中的门，穿过后沿出口方向走开，避免重新穿回去。 */
final class ThroughPortal implements TravelLeg {
    private final DimensionTravelServices services;
    private final PortalFace.Sight sight;
    private final TravelRequest request;
    private final TravelOffer offer;
    private WalkRun walk;
    private PortalFace selected;
    private boolean aligned;
    private boolean crossed;
    private boolean stopping;
    private int steps;

    ThroughPortal(DimensionTravelServices services, PortalFace.Sight sight, TravelRequest request, TravelOffer offer) {
        this.services = services;
        this.sight = sight;
        this.request = request;
        this.offer = offer;
        walk = services.walks().start(GoalCompiler.standOn(offer.from()), TerrainPermit.of(request.permissions()));
    }

    @Override public ActionStatus tick(TickContext tick) {
        PlayerContext context = services.context().get();
        Player player = context == null ? null : context.player();
        if (player == null || context.input() == null) return ActionStatus.running();
        if (!request.dimension().equals(player.level().dimension().location().toString())) {
            return ActionStatus.failed(Problem.of(Problem.Kind.TARGET_GONE, "已经离开这扇门所在的维度"));
        }
        if (walk != null) {
            // 走近前记下原来的门面，连出口只动了半格也要改用新现场重新比较。
            if (selected == null) {
                selected = read(player);
                if (selected == null || PortalMode.offer(selected, request.from(), request.dimension())
                        .filter(offer::equals).isEmpty()) return changed();
            }
            ActionStatus status = walk.tick(tick);
            if (walk.report().state() == WalkReport.State.STOPPED) {
                if (stopping) return ActionStatus.done();
                walk.resume();
                return ActionStatus.running();
            }
            if (!(status instanceof ActionStatus.Done)) return status;
            walk.close();
            walk = null;
            return ActionStatus.progressed();
        }
        // 同维度不会换世界。只认对正后出现在出口附近、并且已经离开入口的真实位移。
        Vec3 feet = player.position();
        if (!crossed && aligned && atExit(selected, feet)) crossed = true;
        if (crossed && (!player.level().isLoaded(player.blockPosition()) || !player.onGround())) {
            context.input().halt(player);
            return ActionStatus.running();
        }
        if (++steps > 100) {
            return ActionStatus.failed(Problem.of(Problem.Kind.STUCK, crossed ? "穿过了门，没能走离出口" : "走到门前后没有穿到出口"));
        }
        if (crossed) {
            if (feet.subtract(selected.exit()).dot(selected.outward()) >= 1.1) {
                context.input().halt(player);
                return ActionStatus.done();
            }
            return toward(context, player, selected.exit().add(selected.outward().scale(1.5)));
        }
        // 对位、前进期间也复核门。若有人移动门、换了出口或改成缩放门，交还行程重新选路。
        if (!selected.equals(read(player))) return changed();
        Vec3 front = selected.entrance().add(selected.normal().scale(1.2));
        if (!aligned && Math.hypot(feet.x - front.x, feet.z - front.z) <= .25) aligned = true;
        return toward(context, player, aligned ? selected.entrance().subtract(selected.normal()) : front);
    }

    private PortalFace read(Player player) {
        return sight.read(player, new AABB(offer.from()).inflate(4)).stream()
                .filter(face -> Integer.toString(face.id()).equals(offer.hint())).findFirst().orElse(null);
    }

    private ActionStatus changed() {
        return ActionStatus.failed(Problem.of(Problem.Kind.TARGET_GONE, "选中的等比门已消失或改变"));
    }

    static boolean atExit(PortalFace face, Vec3 feet) {
        return feet.distanceToSqr(face.exit()) < 4 && feet.distanceToSqr(face.entrance()) > 4
                && feet.subtract(face.exit()).dot(face.outward()) >= -.05;
    }

    private ActionStatus toward(PlayerContext context, Player player, Vec3 target) {
        Vec3 delta = target.subtract(player.position());
        // 不因为选中了这一扇门就允许直走穿过旁边的另一扇，岩浆和火也照常避让。
        Vec3 eye = player.getEyePosition();
        Vec3 end = eye.add(delta.x, 0, delta.z);
        for (PortalFace face : sight.read(player, new AABB(eye, end).inflate(.1))) {
            if (!crossed && face.id() == selected.id()) continue;
            if (face.normal().dot(delta) < 0 && face.normal().dot(eye.subtract(face.entrance())) > 0
                    && face.obstacles().stream().anyMatch(box -> box.clip(eye, end).isPresent())) {
                return ActionStatus.failed(Problem.of(Problem.Kind.UNREACHABLE, "前面还有另一扇传送门"));
            }
        }
        if (GroundSteering.hazardAhead(player.level(), player.position(), delta.x, delta.z, state -> false)) {
            context.input().halt(player);
            return ActionStatus.running();
        }
        context.input().lookAt(player, end);
        context.input().applySteering(yaw -> GroundSteering.keys(delta.x, delta.z, yaw, false),
                player.getYRot(), context.gameTick());
        return ActionStatus.running();
    }

    @Override public void requestSafeStop() {
        stopping = true;
        if (walk != null) walk.stopSafely();
    }

    @Override public Interruptibility interruptibility() {
        if (walk != null) return walk.interruptibility();
        return aligned ? Interruptibility.UNSAFE_TO_STOP : Interruptibility.WORKING;
    }

    @Override public void pause() {
        if (walk != null) walk.pause();
        else release();
    }

    @Override public void close() {
        if (walk != null) walk.close();
        release();
    }

    private void release() {
        var context = services.context().get();
        if (context != null && context.input() != null) context.input().halt(context.player());
    }

    @Override public String summary() {
        return crossed ? "穿过等比传送门" : "未确认穿过等比传送门";
    }

    @Override public String describe() {
        if (walk != null) return "走到等比传送门前";
        return crossed ? "走离传送门出口" : "对准并穿过等比传送门";
    }
}
