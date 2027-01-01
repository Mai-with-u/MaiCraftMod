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
 * 用无线红石打字机、油门拉杆、舵轮、讲台遥控器或随身手持遥控器开载具：船上装有任一种或多种混用时都能接手。
 * 驾驶座优先挑能同时够得着本次要用到的控制件最多的座位，其次最近的；用到讲台遥控器时严格只挑坐姿眼位
 * 距讲台中心 <= 1.65 格的近距座位，没有近距座位宁可不坐远座、改站在讲台旁 <= 1.65 格的甲板格。
 * 角色不在船上、或在船上但够不着驾驶位，先告诉驾驶能力走到驾驶位旁的甲板格。
 */
final class TypewriterDriver implements VehicleDriver {

    /** 座位离无线红石打字机/油门拉杆/舵轮多近（方块中心之间，格）算坐着够得着。 */
    static final double SEAT_REACH = 3.5;

    private final SimulatedCompat compat;
    private final PlayerServices services;

    TypewriterDriver(SimulatedCompat compat, PlayerServices services) {
        this.compat = Objects.requireNonNull(compat, "compat");
        this.services = Objects.requireNonNull(services, "services");
    }

    /**
     * 驾驶位：离角色最近的无线红石打字机（没有为 null）、船上全部油门拉杆、全部舵轮、全部讲台遥控器、结构基准原点、
     * 挑出来的驾驶座（没有为 null）以及结构上所有无线收端坐标（供精准匹配手持遥控器）。坐标均为地块坐标。
     */
    record Station(BlockPos typewriter, List<BlockPos> throttles, List<BlockPos> wheels, List<BlockPos> lecterns,
                   BlockPos origin, BlockPos seat, List<BlockPos> receivers) {

        Station {
            throttles = List.copyOf(throttles);
            wheels = List.copyOf(wheels);
            lecterns = List.copyOf(lecterns);
            receivers = receivers == null ? List.of() : List.copyOf(receivers);
        }

        /** 兼容不带舵轮、讲台与收端列表的旧构造器。 */
        Station(BlockPos typewriter, List<BlockPos> throttles, BlockPos origin, BlockPos seat) {
            this(typewriter, throttles, List.of(), List.of(), origin, seat, List.of());
        }

        /** 兼容不带讲台与收端列表的旧构造器。 */
        Station(BlockPos typewriter, List<BlockPos> throttles, List<BlockPos> wheels, BlockPos origin, BlockPos seat) {
            this(typewriter, throttles, wheels, List.of(), origin, seat, List.of());
        }

        /** 兼容不带收端列表的旧构造器。 */
        Station(BlockPos typewriter, List<BlockPos> throttles, List<BlockPos> wheels, List<BlockPos> lecterns,
                BlockPos origin, BlockPos seat) {
            this(typewriter, throttles, wheels, lecterns, origin, seat, List.of());
        }

        /** 角色要待的那一格：有座位是座位，没有时依次落到讲台遥控器、无线红石打字机、油门拉杆、舵轮、结构基准点。 */
        BlockPos spot() {
            if (seat != null) return seat;
            if (!lecterns.isEmpty()) return lecterns.getFirst();
            if (typewriter != null) return typewriter;
            if (!throttles.isEmpty()) return throttles.getFirst();
            if (!wheels.isEmpty()) return wheels.getFirst();
            return origin;
        }
    }

    /** 一次上船选位结果：驾驶位、目标站位格及是否无近座站讲台旁。 */
    record BoardTarget(Station station, BlockPos standTarget, boolean lecternStand) {}

    @Override public Optional<WorldPosition> boardAt(String structureId) {
        return boardAt(structureId, List.of(), Set.of());
    }

    // 已经在这艘船上、离驾驶位够得着就不用走；不然给离驾驶位最近、站得住的甲板格。
    @Override public Optional<WorldPosition> boardAt(String structureId, Collection<String> controls,
            Set<String> extraFrequencies) {
        PlayerContext context = services.context().get();
        ClientLevel level = context == null ? null : context.level();
        LocalPlayer player = context == null ? null : context.localPlayer();
        if (level == null || player == null) return Optional.empty();
        Optional<SableStructures.Structure> ship = compat.structure(level, player, structureId);
        if (ship.isEmpty()) return Optional.empty();
        StructureGeometry.Scan scan = compat.scan(level, ship.get());
        Optional<BoardTarget> target = resolveBoardTarget(level, player, ship.get(), scan, controls, extraFrequencies);
        if (target.isEmpty()) return Optional.empty();
        Vec3 spot = ship.get().pose().toWorld(Vec3.atCenterOf(target.get().standTarget()));
        double readyReach = target.get().lecternStand()
                ? ControllerControls.LECTERN_SEAT_EYE_LIMIT : StructureBlockUse.REACH - 0.5;
        if (ship.get().carriesPlayer() && player.getEyePosition().distanceTo(spot) <= readyReach) {
            return Optional.empty();
        }
        List<StructureGeometry.Deck> decks = StructureGeometry.deck(ship.get(), local -> compat.block(level, ship.get().id(), local));
        return pickDeck(decks, target.get().standTarget(), spot, target.get().lecternStand())
                .map(cell -> new WorldPosition((int) Math.floor(cell.world().x), (int) Math.floor(cell.world().y + 0.01),
                        (int) Math.floor(cell.world().z), level.dimension().location().toString()));
    }

    @Override public Optional<Action> board(String structureId, Permissions permissions) {
        return board(structureId, permissions, List.of(), Set.of());
    }

    // 走到驾驶位旁：在船上就在甲板上走过去；不在船上先挑离驾驶位近的那一边上船，再在甲板上走过去。
    @Override public Optional<Action> board(String structureId, Permissions permissions, Collection<String> controls,
            Set<String> extraFrequencies) {
        PlayerContext context = services.context().get();
        ClientLevel level = context == null ? null : context.level();
        LocalPlayer player = context == null ? null : context.localPlayer();
        if (level == null || player == null) return Optional.empty();
        Optional<SableStructures.Structure> found = compat.structure(level, player, structureId);
        if (found.isEmpty()) return Optional.empty();
        SableStructures.Structure ship = found.get();
        StructureGeometry.Scan scan = compat.scan(level, ship);
        Optional<BoardTarget> target = resolveBoardTarget(level, player, ship, scan, controls, extraFrequencies);
        if (target.isEmpty()) return Optional.empty();
        Vec3 spot = ship.pose().toWorld(Vec3.atCenterOf(target.get().standTarget()));
        double readyReach = target.get().lecternStand()
                ? ControllerControls.LECTERN_SEAT_EYE_LIMIT : StructureBlockUse.REACH - 0.5;
        if (ship.carriesPlayer() && player.getEyePosition().distanceTo(spot) <= readyReach) {
            return Optional.empty();
        }
        Optional<StructureGeometry.Deck> near = pickDeck(DeckMode.deck(compat, level, ship),
                target.get().standTarget(), spot, target.get().lecternStand());
        if (near.isEmpty()) return Optional.of(failing("船上找不到能站的地方，走不到驾驶位旁"));
        StructureGeometry.Deck cell = near.get();
        if (ship.carriesPlayer()) {
            return Optional.of(new DeckSegment(compat, services, permissions, DeckMode.Kind.ACROSS, ship.id(), cell.local(), null));
        }
        DeckMode.Boarding boarding = DeckMode.boarding(compat, level, player, ship, spot, 1.0);
        if (boarding.pair() == null) return Optional.of(failing(boarding.problem()));
        DeckMode.Pair pair = boarding.pair();
        return Optional.of(new StepsInOrder("走到驾驶位旁", List.of(
                new StepsInOrder.Step("上船", () -> new DeckSegment(compat, services, permissions, DeckMode.Kind.BOARD,
                        ship.id(), pair.deck().local(), pair.ground())),
                new StepsInOrder.Step("在船上走到驾驶位旁", () -> pair.deck().local().equals(cell.local()) ? null
                        : new DeckSegment(compat, services, permissions, DeckMode.Kind.ACROSS, ship.id(), cell.local(), null)))));
    }

    // 统一上船选位：给了本次要用的控制件就严格按它们选位（混装无线红石打字机与讲台时不会带错位），否则兜底扫描全部控制件与随身遥控器。
    private Optional<BoardTarget> resolveBoardTarget(ClientLevel level, LocalPlayer player,
            SableStructures.Structure ship, StructureGeometry.Scan scan, Collection<String> controls,
            Set<String> extraFrequencies) {
        boolean remotePresent = hasMatchingRemote(level, ship, scan, player, extraFrequencies);
        return planBoardTarget(ship, scan, player.getEyePosition(), controls, remotePresent);
    }

    /** 离线可测的上船选位纯函数：按本次目标控制件确定驾驶位、站位目标格与是否无近座站讲台旁。 */
    static Optional<BoardTarget> planBoardTarget(SableStructures.Structure ship, StructureGeometry.Scan scan, Vec3 eye,
            Collection<String> controls, boolean remotePresent) {
        BlockPos origin = ThrottleControls.origin(ship, scan);
        List<BlockPos> allThrottles = ThrottleControls.sortedThrottles(scan);
        List<BlockPos> allWheels = SteeringWheelControls.sortedWheels(scan);
        List<BlockPos> allLecterns = ControllerControls.sortedLecterns(scan);
        boolean hasControls = controls != null && !controls.isEmpty();
        boolean wantTypewriter;
        List<BlockPos> wantedThrottles;
        List<BlockPos> wantedWheels;
        List<BlockPos> wantedLecterns;
        boolean wantRemote;
        if (hasControls) {
            wantTypewriter = controls.stream().anyMatch(TypewriterKeys::addressed);
            wantedThrottles = resolveAllThrottles(controls, origin, allThrottles);
            wantedWheels = resolveAllWheels(controls, origin, allWheels);
            wantedLecterns = resolveAllLecterns(controls, origin, allLecterns);
            wantRemote = controls.stream().anyMatch(ControllerControls::addressedRemote) || remotePresent;
        } else {
            wantTypewriter = true;
            wantedThrottles = allThrottles;
            wantedWheels = allWheels;
            boolean lecternPrimary = !allLecterns.isEmpty() && scan.partsOf(StructureGeometry.TYPEWRITER).isEmpty();
            wantedLecterns = lecternPrimary ? List.of(nearest(ship, allLecterns, eye)) : List.of();
            wantRemote = remotePresent;
        }
        Optional<Station> station = pickStation(ship, scan, eye, wantTypewriter, wantedThrottles, wantedWheels,
                wantedLecterns, wantRemote);
        if (station.isEmpty()) return Optional.empty();
        boolean lecternStand = station.get().seat() == null && !wantedLecterns.isEmpty();
        BlockPos standTarget = station.get().seat() != null ? station.get().seat()
                : !wantedLecterns.isEmpty() ? wantedLecterns.getFirst() : station.get().spot();
        return Optional.of(new BoardTarget(station.get(), standTarget, lecternStand));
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
        // 只接管带物理结构的试测（不带 vehicle 的纯地面遥控器仍由机械动力 RemoteButtons 接手）。
        if (request.structureId().isEmpty()) return Optional.empty();
        boolean handlesAny = request.inputs().stream()
                .anyMatch(press -> TypewriterKeys.addressed(press.control())
                        || ThrottleControls.addressed(press.control())
                        || SteeringWheelControls.addressed(press.control())
                        || ControllerControls.addressed(press.control()));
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
        List<BlockPos> allLecterns = ControllerControls.sortedLecterns(scan);
        List<String> requested = request.inputs().stream().map(Press::control).toList();
        boolean wantTypewriter = requested.stream().anyMatch(TypewriterKeys::addressed);
        boolean wantRemote = requested.stream().anyMatch(ControllerControls::addressedRemote);
        List<BlockPos> wantedThrottles = resolveAllThrottles(requested, origin, allThrottles);
        List<BlockPos> wantedWheels = resolveAllWheels(requested, origin, allWheels);
        List<BlockPos> wantedLecterns = resolveAllLecterns(requested, origin, allLecterns);
        Optional<Station> station = pickStation(ship, scan, player.getEyePosition(),
                wantTypewriter, wantedThrottles, wantedWheels, wantedLecterns, wantRemote);
        if (station.isEmpty()) return Optional.empty();
        List<TypewriterTrial.Planned> planned = planTrial(request.inputs(), origin, allThrottles, allWheels, allLecterns);
        return Optional.of(new TypewriterTrial(compat, services, ship.id(), station.get(), planned,
                request.extraFrequencies()));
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
        List<BlockPos> allLecterns = ControllerControls.sortedLecterns(scan);
        Collection<String> activeInputs = request.stabilized() != null
                ? request.stabilized().directions().values() : request.roles().values();
        boolean wantTypewriter = activeInputs.stream().anyMatch(TypewriterKeys::addressed);
        boolean wantRemote = activeInputs.stream().anyMatch(ControllerControls::addressedRemote);
        List<BlockPos> wantedThrottles = resolveAllThrottles(request.roles().values(), origin, allThrottles);
        List<BlockPos> wantedWheels = resolveAllWheels(request.roles().values(), origin, allWheels);
        List<BlockPos> wantedLecterns = resolveAllLecterns(activeInputs, origin, allLecterns);
        Optional<Station> station = pickStation(ship, scan, player.getEyePosition(),
                wantTypewriter, wantedThrottles, wantedWheels, wantedLecterns, wantRemote);
        if (station.isEmpty()) return Optional.empty();
        return Optional.of(new TypewriterDrive(compat, services, request, station.get()));
    }

    /** 兼容只传油门列表的选座入口。 */
    static Optional<Station> pickStation(SableStructures.Structure ship, StructureGeometry.Scan scan, Vec3 eye,
            boolean needTypewriter, List<BlockPos> wantedThrottles) {
        return pickStation(ship, scan, eye, needTypewriter, wantedThrottles, List.of(), List.of(), false);
    }

    /** 兼容不传讲台与手持遥控器的选座入口。 */
    static Optional<Station> pickStation(SableStructures.Structure ship, StructureGeometry.Scan scan, Vec3 eye,
            boolean needTypewriter, List<BlockPos> wantedThrottles, List<BlockPos> wantedWheels) {
        return pickStation(ship, scan, eye, needTypewriter, wantedThrottles, wantedWheels, List.of(), false);
    }

    /**
     * 按本次实际要用到的控制件挑选驾驶位与驾驶座（纯函数，离线可测）：
     * 船上有任一固定控制件或本轮使用随身手持遥控器即接手；
     * 若本轮涉及讲台遥控器，严格只挑坐姿眼位距讲台中心 <= 1.65 格的近距座位，无近距座位宁可不坐远座、改站讲台旁。
     */
    static Optional<Station> pickStation(SableStructures.Structure ship, StructureGeometry.Scan scan, Vec3 eye,
            boolean needTypewriter, List<BlockPos> wantedThrottles, List<BlockPos> wantedWheels,
            List<BlockPos> wantedLecterns, boolean wantRemote) {
        List<BlockPos> typewriters = scan.partsOf(StructureGeometry.TYPEWRITER);
        List<BlockPos> throttles = ThrottleControls.sortedThrottles(scan);
        List<BlockPos> wheels = SteeringWheelControls.sortedWheels(scan);
        List<BlockPos> lecterns = ControllerControls.sortedLecterns(scan);
        if (typewriters.isEmpty() && throttles.isEmpty() && wheels.isEmpty() && lecterns.isEmpty() && !wantRemote) {
            return Optional.empty();
        }
        BlockPos typewriter = typewriters.stream()
                .min(Comparator.comparingDouble(local -> ship.pose().toWorld(Vec3.atCenterOf(local)).distanceToSqr(eye)))
                .orElse(null);
        List<BlockPos> targets = new ArrayList<>();
        if (needTypewriter && typewriter != null) targets.add(typewriter);
        addUnique(targets, wantedThrottles);
        addUnique(targets, wantedWheels);
        addUnique(targets, wantedLecterns);
        if (targets.isEmpty()) {
            if (typewriter != null) targets.add(typewriter);
            addUnique(targets, throttles);
            addUnique(targets, wheels);
            addUnique(targets, lecterns);
        }
        BlockPos seat;
        if (!wantedLecterns.isEmpty()) {
            // 用到讲台时严格过滤远座：坐姿眼位必须距所有目标讲台中心 <= 1.65 格，不满足宁可不坐、站讲台旁。
            seat = scan.seats().stream()
                    .filter(candidate -> wantedLecterns.stream()
                            .allMatch(lectern -> ControllerControls.seatCanReachLectern(candidate, lectern)))
                    .min(Comparator.comparingInt((BlockPos candidate) -> -reachableCount(candidate, targets, lecterns))
                            .thenComparingDouble(candidate -> nearestDistSqr(candidate, wantedLecterns)))
                    .orElse(null);
        } else if (targets.isEmpty() && wantRemote) {
            // 纯手持遥控器无船上固定控制件：挑离角色最近的座位坐着开。
            seat = scan.seats().stream()
                    .min(Comparator.comparingDouble(candidate -> ship.pose().toWorld(Vec3.atCenterOf(candidate)).distanceToSqr(eye)))
                    .orElse(null);
        } else {
            seat = scan.seats().stream()
                    .filter(candidate -> reachableCount(candidate, targets, lecterns) > 0)
                    .min(Comparator.comparingInt((BlockPos candidate) -> -reachableCount(candidate, targets, lecterns))
                            .thenComparingDouble(candidate -> nearestDistSqr(candidate, targets)))
                    .orElse(null);
        }
        List<BlockPos> receivers = scan.parts().stream().filter(part -> VehicleParts.RECEIVERS.contains(part.id()))
                .map(StructureGeometry.Part::local).toList();
        return Optional.of(new Station(typewriter, throttles, wheels, lecterns, ThrottleControls.origin(ship, scan),
                seat, receivers));
    }

    /** 兼容只传油门列表的试测计划入口。 */
    static List<TypewriterTrial.Planned> planTrial(List<Press> inputs, BlockPos origin, List<BlockPos> allThrottles) {
        return planTrial(inputs, origin, allThrottles, List.of(), List.of());
    }

    /** 兼容不传讲台列表的试测计划入口。 */
    static List<TypewriterTrial.Planned> planTrial(List<Press> inputs, BlockPos origin,
            List<BlockPos> allThrottles, List<BlockPos> allWheels) {
        return planTrial(inputs, origin, allThrottles, allWheels, List.of());
    }

    /** 把试按请求里的每条输入翻译成计划项（无线红石打字机键、油门拉杆、舵轮、讲台遥控器、手持遥控器或其他）。 */
    static List<TypewriterTrial.Planned> planTrial(List<Press> inputs, BlockPos origin,
            List<BlockPos> allThrottles, List<BlockPos> allWheels, List<BlockPos> allLecterns) {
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
            } else if (ControllerControls.addressedLectern(press.control())) {
                ControllerControls.Resolution resolved = ControllerControls.resolveLectern(press.control(), origin, allLecterns);
                planned.add(new TypewriterTrial.Planned(press.control(), TypewriterTrial.Kind.LECTERN,
                        resolved.button(), resolved.lectern(), null, resolved.canonical(), resolved.problem(), press.ticks()));
            } else if (ControllerControls.addressedRemote(press.control())) {
                ControllerControls.Resolution resolved = ControllerControls.resolveRemote(press.control());
                planned.add(new TypewriterTrial.Planned(press.control(), TypewriterTrial.Kind.REMOTE,
                        resolved.button(), null, null, resolved.canonical(), resolved.problem(), press.ticks()));
            } else {
                planned.add(new TypewriterTrial.Planned(press.control(), TypewriterTrial.Kind.OTHER,
                        TypewriterKeys.UNKNOWN, null, null, "", "", press.ticks()));
            }
        }
        return planned;
    }

    /** 挑甲板格：站讲台旁优先挑站姿眼位 <= 1.65 格内最近的，避免站太远被服务端踢出讲台。 */
    static Optional<StructureGeometry.Deck> pickDeck(List<StructureGeometry.Deck> decks, BlockPos targetLocal,
            Vec3 targetWorld, boolean lecternStand) {
        if (lecternStand) {
            Optional<StructureGeometry.Deck> close = decks.stream()
                    .filter(cell -> ControllerControls.standingCanReachLectern(cell.local(), targetLocal))
                    .min(Comparator.comparingDouble(cell -> cell.world().distanceToSqr(targetWorld)));
            if (close.isPresent()) return close;
        }
        return decks.stream().min(Comparator.comparingDouble(cell -> cell.world().distanceToSqr(targetWorld)));
    }

    private boolean hasMatchingRemote(ClientLevel level, SableStructures.Structure ship, StructureGeometry.Scan scan,
            LocalPlayer player, Set<String> extraFrequencies) {
        List<BlockPos> receivers = scan.parts().stream().filter(part -> VehicleParts.RECEIVERS.contains(part.id()))
                .map(StructureGeometry.Part::local).toList();
        return compat.matchingRemote(level, ship.id(), player, receivers, extraFrequencies).isPresent();
    }

    private static BlockPos nearest(SableStructures.Structure ship, List<BlockPos> candidates, Vec3 eye) {
        return candidates.stream()
                .min(Comparator.comparingDouble(local -> ship.pose().toWorld(Vec3.atCenterOf(local)).distanceToSqr(eye)))
                .orElse(candidates.getFirst());
    }

    private static void addUnique(List<BlockPos> into, List<BlockPos> items) {
        for (BlockPos item : items) {
            if (!into.contains(item)) into.add(item);
        }
    }

    private static List<BlockPos> resolveAllLecterns(Collection<String> controls, BlockPos origin,
            List<BlockPos> allLecterns) {
        Set<BlockPos> found = new LinkedHashSet<>();
        for (String control : controls) {
            if (!ControllerControls.addressedLectern(control)) continue;
            ControllerControls.Resolution resolved = ControllerControls.resolveLectern(control, origin, allLecterns);
            if (resolved.matched()) found.add(resolved.lectern());
        }
        return List.copyOf(found);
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

    private static int reachableCount(BlockPos seat, List<BlockPos> targets, List<BlockPos> lecterns) {
        Vec3 seatCenter = Vec3.atCenterOf(seat);
        int count = 0;
        for (BlockPos target : targets) {
            boolean reachable = lecterns.contains(target)
                    ? ControllerControls.seatCanReachLectern(seat, target)
                    : seatCenter.distanceTo(Vec3.atCenterOf(target)) <= SEAT_REACH;
            if (reachable) count++;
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
