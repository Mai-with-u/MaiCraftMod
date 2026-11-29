// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.sable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.ability.vehicle.spi.VehicleDriver;
import org.maiwithu.maicraft.behavior.interaction.StepsInOrder;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 用无线红石打字机、油门拉杆与舵轮开载具：船上装有这三种控制件中任一种或多种混用时都能接手。
 * 驾驶座优先挑能同时够得着本次要用到的控制件最多的座位，其次最近的；没有合适座位就站在控制件旁。
 * 角色不在船上、或在船上但够不着驾驶位，先告诉驾驶能力走到驾驶位旁的甲板格。
 */
final class TypewriterDriver implements VehicleDriver {

    /** 座位离控制件多近（方块中心之间，格）算坐着够得着。 */
    static final double SEAT_REACH = 3.5;

    private final SimulatedCompat compat;
    private final PlayerServices services;

    TypewriterDriver(SimulatedCompat compat, PlayerServices services) {
        this.compat = Objects.requireNonNull(compat, "compat");
        this.services = Objects.requireNonNull(services, "services");
    }

    /**
     * 驾驶位：离角色最近的无线红石打字机（没有为 null）、船上全部油门拉杆、全部舵轮、结构基准原点，
     * 以及挑出来的驾驶座（没有为 null）。坐标均为地块坐标。
     */
    record Station(BlockPos typewriter, List<BlockPos> throttles, List<BlockPos> wheels, BlockPos origin, BlockPos seat) {

        Station {
            throttles = List.copyOf(throttles);
            wheels = List.copyOf(wheels);
        }

        /** 兼容不带舵轮列表的旧构造器。 */
        Station(BlockPos typewriter, List<BlockPos> throttles, BlockPos origin, BlockPos seat) {
            this(typewriter, throttles, List.of(), origin, seat);
        }

        /** 角色要待的那一格：有座位是座位，没有时依次落到无线红石打字机、油门拉杆、舵轮。 */
        BlockPos spot() {
            if (seat != null) return seat;
            if (typewriter != null) return typewriter;
            if (!throttles.isEmpty()) return throttles.getFirst();
            return wheels.getFirst();
        }
    }

    // 已经在这艘船上、离驾驶位够得着就不用走；不然给离驾驶位最近、站得住的甲板格。
    @Override public Optional<WorldPosition> boardAt(String structureId) {
        PlayerContext context = services.context().get();
        ClientLevel level = context == null ? null : context.level();
        LocalPlayer player = context == null ? null : context.localPlayer();
        if (level == null || player == null) return Optional.empty();
        Optional<SableStructures.Structure> ship = compat.structure(level, player, structureId);
        if (ship.isEmpty()) return Optional.empty();
        StructureGeometry.Scan scan = compat.scan(level, ship.get());
        Optional<Station> station = pickStation(ship.get(), scan, player.getEyePosition(),
                true, ThrottleControls.sortedThrottles(scan), SteeringWheelControls.sortedWheels(scan));
        if (station.isEmpty()) return Optional.empty();
        Vec3 spot = ship.get().pose().toWorld(Vec3.atCenterOf(station.get().spot()));
        if (ship.get().carriesPlayer() && player.getEyePosition().distanceTo(spot) <= StructureBlockUse.REACH - 0.5) {
            return Optional.empty();
        }
        return StructureGeometry.deck(ship.get(), local -> compat.block(level, ship.get().id(), local)).stream()
                .min(Comparator.comparingDouble(cell -> cell.world().distanceToSqr(spot)))
                .map(cell -> new WorldPosition((int) Math.floor(cell.world().x), (int) Math.floor(cell.world().y + 0.01),
                        (int) Math.floor(cell.world().z), level.dimension().location().toString()));
    }

    // 走到驾驶位旁：在船上就在甲板上走过去；不在船上先挑离驾驶位近的那一边上船，再在甲板上走过去。
    @Override public Optional<Action> board(String structureId, Permissions permissions) {
        PlayerContext context = services.context().get();
        ClientLevel level = context == null ? null : context.level();
        LocalPlayer player = context == null ? null : context.localPlayer();
        if (level == null || player == null) return Optional.empty();
        Optional<SableStructures.Structure> found = compat.structure(level, player, structureId);
        if (found.isEmpty()) return Optional.empty();
        SableStructures.Structure ship = found.get();
        StructureGeometry.Scan scan = compat.scan(level, ship);
        Optional<Station> station = pickStation(ship, scan, player.getEyePosition(),
                true, ThrottleControls.sortedThrottles(scan), SteeringWheelControls.sortedWheels(scan));
        if (station.isEmpty()) return Optional.empty();
        Vec3 spot = ship.pose().toWorld(Vec3.atCenterOf(station.get().spot()));
        if (ship.carriesPlayer() && player.getEyePosition().distanceTo(spot) <= StructureBlockUse.REACH - 0.5) {
            return Optional.empty();
        }
        Optional<StructureGeometry.Deck> near = DeckMode.deck(compat, level, ship).stream()
                .min(Comparator.comparingDouble(cell -> cell.world().distanceToSqr(spot)));
        if (near.isEmpty()) return Optional.of(failing("船上找不到能站的地方，走不到驾驶位旁"));
        StructureGeometry.Deck cell = near.get();
        if (ship.carriesPlayer()) {
            return Optional.of(new DeckLeg(compat, services, permissions, DeckMode.Kind.ACROSS, ship.id(), cell.local(), null));
        }
        DeckMode.Boarding boarding = DeckMode.boarding(compat, level, player, ship, spot, 1.0);
        if (boarding.pair() == null) return Optional.of(failing(boarding.problem()));
        DeckMode.Pair pair = boarding.pair();
        return Optional.of(new StepsInOrder("走到驾驶位旁", List.of(
                new StepsInOrder.Step("上船", () -> new DeckLeg(compat, services, permissions, DeckMode.Kind.BOARD,
                        ship.id(), pair.deck().local(), pair.ground())),
                new StepsInOrder.Step("在船上走到驾驶位旁", () -> pair.deck().local().equals(cell.local()) ? null
                        : new DeckLeg(compat, services, permissions, DeckMode.Kind.ACROSS, ship.id(), cell.local(), null)))));
    }

    // 一个立刻以"到不了"失败的动作：上不去的原因交给调用方照实说。
    private static Action failing(String why) {
        return new Action() {
            @Override public ActionStatus tick(TickContext context) {
                return ActionStatus.failed(Problem.of(Problem.Kind.UNREACHABLE, why));
            }

            @Override public String describe() {
                return "走到驾驶位旁";
            }
        };
    }

    @Override public Optional<Run> test(TestRequest request) {
        // 一条无线红石打字机、油门拉杆或舵轮的输入都没有（例如只按遥控器）：不是这种办法管的。
        boolean handlesAny = request.inputs().stream()
                .anyMatch(press -> TypewriterKeys.addressed(press.control())
                        || ThrottleControls.addressed(press.control())
                        || SteeringWheelControls.addressed(press.control()));
        if (!handlesAny) return Optional.empty();
        PlayerContext context = services.context().get();
        ClientLevel level = context == null ? null : context.level();
        LocalPlayer player = context == null ? null : context.localPlayer();
        if (level == null || player == null) return Optional.empty();
        Optional<SableStructures.Structure> found = compat.structure(level, player, request.structureId());
        if (found.isEmpty()) return Optional.empty();
        SableStructures.Structure ship = found.get();
        StructureGeometry.Scan scan = compat.scan(level, ship);
        BlockPos origin = ThrottleControls.origin(ship, scan);
        List<BlockPos> allThrottles = ThrottleControls.sortedThrottles(scan);
        List<BlockPos> allWheels = SteeringWheelControls.sortedWheels(scan);
        List<String> requested = request.inputs().stream().map(Press::control).toList();
        boolean wantTypewriter = requested.stream().anyMatch(TypewriterKeys::addressed);
        List<BlockPos> wantedThrottles = resolveAllThrottles(requested, origin, allThrottles);
        List<BlockPos> wantedWheels = resolveAllWheels(requested, origin, allWheels);
        Optional<Station> station = pickStation(ship, scan, player.getEyePosition(),
                wantTypewriter, wantedThrottles, wantedWheels);
        if (station.isEmpty()) return Optional.empty();
        List<TypewriterTrial.Planned> planned = planTrial(request.inputs(), origin, allThrottles, allWheels);
        return Optional.of(new TypewriterTrial(compat, services, ship.id(), station.get(), planned));
    }

    @Override public Optional<Run> drive(DriveRequest request) {
        PlayerContext context = services.context().get();
        ClientLevel level = context == null ? null : context.level();
        LocalPlayer player = context == null ? null : context.localPlayer();
        if (level == null || player == null) return Optional.empty();
        Optional<SableStructures.Structure> found = compat.structure(level, player, request.structureId());
        if (found.isEmpty()) return Optional.empty();
        SableStructures.Structure ship = found.get();
        StructureGeometry.Scan scan = compat.scan(level, ship);
        BlockPos origin = ThrottleControls.origin(ship, scan);
        List<BlockPos> allThrottles = ThrottleControls.sortedThrottles(scan);
        List<BlockPos> allWheels = SteeringWheelControls.sortedWheels(scan);
        boolean wantTypewriter = request.stabilized() != null
                || request.roles().values().stream().anyMatch(TypewriterKeys::addressed);
        List<BlockPos> wantedThrottles = resolveAllThrottles(request.roles().values(), origin, allThrottles);
        List<BlockPos> wantedWheels = resolveAllWheels(request.roles().values(), origin, allWheels);
        Optional<Station> station = pickStation(ship, scan, player.getEyePosition(),
                wantTypewriter, wantedThrottles, wantedWheels);
        if (station.isEmpty()) return Optional.empty();
        return Optional.of(new TypewriterDrive(compat, services, request, station.get()));
    }

    /** 兼容只传油门列表的选座入口。 */
    static Optional<Station> pickStation(SableStructures.Structure ship, StructureGeometry.Scan scan, Vec3 eye,
            boolean needTypewriter, List<BlockPos> wantedThrottles) {
        return pickStation(ship, scan, eye, needTypewriter, wantedThrottles, List.of());
    }

    /**
     * 按本次实际要用到的控制件挑选驾驶位与驾驶座（纯函数，离线可测）：
     * 船上至少有一台无线红石打字机、油门拉杆或舵轮才接手；座位优先选能同时够得着目标控制件最多的，平局选最近的。
     */
    static Optional<Station> pickStation(SableStructures.Structure ship, StructureGeometry.Scan scan, Vec3 eye,
            boolean needTypewriter, List<BlockPos> wantedThrottles, List<BlockPos> wantedWheels) {
        List<BlockPos> typewriters = scan.partsOf(StructureGeometry.TYPEWRITER);
        List<BlockPos> throttles = ThrottleControls.sortedThrottles(scan);
        List<BlockPos> wheels = SteeringWheelControls.sortedWheels(scan);
        if (typewriters.isEmpty() && throttles.isEmpty() && wheels.isEmpty()) return Optional.empty();
        BlockPos typewriter = typewriters.stream()
                .min(Comparator.comparingDouble(local -> ship.pose().toWorld(Vec3.atCenterOf(local)).distanceToSqr(eye)))
                .orElse(null);
        List<BlockPos> targets = new ArrayList<>();
        if (needTypewriter && typewriter != null) targets.add(typewriter);
        for (BlockPos lever : wantedThrottles) {
            if (!targets.contains(lever)) targets.add(lever);
        }
        for (BlockPos wheel : wantedWheels) {
            if (!targets.contains(wheel)) targets.add(wheel);
        }
        if (targets.isEmpty()) {
            if (typewriter != null) targets.add(typewriter);
            targets.addAll(throttles);
            targets.addAll(wheels);
        }
        BlockPos seat = scan.seats().stream()
                .filter(candidate -> reachableCount(candidate, targets) > 0)
                .min(Comparator.comparingInt((BlockPos candidate) -> -reachableCount(candidate, targets))
                        .thenComparingDouble(candidate -> nearestDistSqr(candidate, targets)))
                .orElse(null);
        return Optional.of(new Station(typewriter, throttles, wheels, ThrottleControls.origin(ship, scan), seat));
    }

    /** 兼容只传油门列表的试测计划入口。 */
    static List<TypewriterTrial.Planned> planTrial(List<Press> inputs, BlockPos origin, List<BlockPos> allThrottles) {
        return planTrial(inputs, origin, allThrottles, List.of());
    }

    /** 把试按请求里的每条输入翻译成计划项（无线红石打字机键、油门拉杆、舵轮或其他）。 */
    static List<TypewriterTrial.Planned> planTrial(List<Press> inputs, BlockPos origin,
            List<BlockPos> allThrottles, List<BlockPos> allWheels) {
        List<TypewriterTrial.Planned> planned = new ArrayList<>();
        for (Press press : inputs) {
            if (TypewriterKeys.addressed(press.control())) {
                planned.add(new TypewriterTrial.Planned(press.control(), TypewriterTrial.Kind.TYPEWRITER,
                        TypewriterKeys.key(press.control()), null, null, "", "", press.ticks()));
            } else if (ThrottleControls.addressed(press.control())) {
                ThrottleControls.Resolution resolved = ThrottleControls.resolve(press.control(), origin, allThrottles);
                planned.add(new TypewriterTrial.Planned(press.control(), TypewriterTrial.Kind.THROTTLE,
                        TypewriterKeys.UNKNOWN, resolved.pos(), null, resolved.canonical(), resolved.problem(), press.ticks()));
            } else if (SteeringWheelControls.addressed(press.control())) {
                SteeringWheelControls.Resolution resolved = SteeringWheelControls.resolve(press.control(), origin, allWheels);
                planned.add(new TypewriterTrial.Planned(press.control(), TypewriterTrial.Kind.STEERING_WHEEL,
                        TypewriterKeys.UNKNOWN, resolved.pos(), resolved.side(), resolved.canonical(), resolved.problem(),
                        press.ticks()));
            } else {
                planned.add(new TypewriterTrial.Planned(press.control(), TypewriterTrial.Kind.OTHER,
                        TypewriterKeys.UNKNOWN, null, null, "", "", press.ticks()));
            }
        }
        return planned;
    }

    private static List<BlockPos> resolveAllThrottles(Collection<String> controls, BlockPos origin,
            List<BlockPos> allThrottles) {
        Set<BlockPos> found = new LinkedHashSet<>();
        for (String control : controls) {
            if (!ThrottleControls.addressed(control)) continue;
            ThrottleControls.Resolution resolved = ThrottleControls.resolve(control, origin, allThrottles);
            if (resolved.matched()) found.add(resolved.pos());
        }
        return List.copyOf(found);
    }

    private static List<BlockPos> resolveAllWheels(Collection<String> controls, BlockPos origin,
            List<BlockPos> allWheels) {
        Set<BlockPos> found = new LinkedHashSet<>();
        for (String control : controls) {
            if (!SteeringWheelControls.addressed(control)) continue;
            SteeringWheelControls.Resolution resolved = SteeringWheelControls.resolve(control, origin, allWheels);
            if (resolved.matched()) found.add(resolved.pos());
        }
        return List.copyOf(found);
    }

    private static int reachableCount(BlockPos seat, List<BlockPos> targets) {
        Vec3 seatCenter = Vec3.atCenterOf(seat);
        int count = 0;
        for (BlockPos target : targets) {
            if (seatCenter.distanceTo(Vec3.atCenterOf(target)) <= SEAT_REACH) count++;
        }
        return count;
    }

    private static double nearestDistSqr(BlockPos seat, List<BlockPos> targets) {
        double best = Double.MAX_VALUE;
        for (BlockPos target : targets) {
            best = Math.min(best, seat.distSqr(target));
        }
        return best;
    }
}
