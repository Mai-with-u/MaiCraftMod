// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.sable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

import org.maiwithu.maicraft.ability.vehicle.spi.VehicleReader;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.game.player.PlayerContext;

/**
 * 读一辆 Sable 物理结构载具：座位（坐着够得着无线红石打字机、油门拉杆、舵轮或讲台遥控器，或携有遥控本船的手持遥控器的是驾驶座）、
 * 无线红石打字机、讲台遥控器、随身手持遥控器、每台油门拉杆与每台舵轮左右两路接到结构上哪些收端与执行件、推出来的角色；
 * 种类、姿态、接地、谁在驾驶。油门拉杆与舵轮均追两跳回路，频率字段只记静态接线不放会变的当前档位或转角。
 * 外面同频的发射端没读。
 */
final class VehicleReading implements VehicleReader {

    /** 机械动力的无线红石链路：油门拉杆与舵轮比较器旁的发射端可把信号送到结构上同频收端。 */
    static final String REDSTONE_LINK = "create:redstone_link";

    private final SimulatedCompat compat;
    private final PlayerServices services;

    VehicleReading(SimulatedCompat compat, PlayerServices services) {
        this.compat = Objects.requireNonNull(compat, "compat");
        this.services = Objects.requireNonNull(services, "services");
    }

    /** 离线测试与实机共用的读取接口视图，避免构造完整客户端世界即可完整验证回路与座位逻辑。 */
    record ReadSource(
            Function<BlockPos, BlockState> block,
            Function<BlockPos, String> blockId,
            BiFunction<BlockPos, List<BlockPos>, List<SimulatedParts.KeyLink>> typewriterLinks,
            Predicate<BlockPos> typewriterUsedBySelf,
            Function<BlockPos, Integer> throttleState,
            BiFunction<BlockPos, List<BlockPos>, SimulatedParts.LinkMatch> redstoneLinkReceivers,
            Vec3 sitting,
            Function<BlockPos, Boolean> fluid,
            Function<BlockPos, Double> solidTop,
            Function<BlockPos, SimulatedParts.WheelState> steeringWheelState,
            Predicate<BlockPos> steeringWheelHeldBySelf,
            BiFunction<BlockPos, List<BlockPos>, List<SimulatedParts.KeyLink>> lecternLinks,
            Predicate<BlockPos> lecternUsedBySelf,
            Predicate<BlockPos> lecternHasUser,
            BiFunction<List<BlockPos>, Set<String>, List<SimulatedParts.KeyLink>> linkedControllerLinks,
            Set<String> extraFrequencies) {

        /** 兼容不关心舵轮、讲台与手持遥控器状态的旧测试构造器。 */
        ReadSource(Function<BlockPos, BlockState> block, Function<BlockPos, String> blockId,
                   BiFunction<BlockPos, List<BlockPos>, List<SimulatedParts.KeyLink>> typewriterLinks,
                   Predicate<BlockPos> typewriterUsedBySelf, Function<BlockPos, Integer> throttleState,
                   BiFunction<BlockPos, List<BlockPos>, SimulatedParts.LinkMatch> redstoneLinkReceivers,
                   Vec3 sitting, Function<BlockPos, Boolean> fluid, Function<BlockPos, Double> solidTop) {
            this(block, blockId, typewriterLinks, typewriterUsedBySelf, throttleState, redstoneLinkReceivers,
                    sitting, fluid, solidTop, pos -> null, pos -> false);
        }

        /** 兼容不关心讲台与手持遥控器的测试构造器。 */
        ReadSource(Function<BlockPos, BlockState> block, Function<BlockPos, String> blockId,
                   BiFunction<BlockPos, List<BlockPos>, List<SimulatedParts.KeyLink>> typewriterLinks,
                   Predicate<BlockPos> typewriterUsedBySelf, Function<BlockPos, Integer> throttleState,
                   BiFunction<BlockPos, List<BlockPos>, SimulatedParts.LinkMatch> redstoneLinkReceivers,
                   Vec3 sitting, Function<BlockPos, Boolean> fluid, Function<BlockPos, Double> solidTop,
                   Function<BlockPos, SimulatedParts.WheelState> steeringWheelState,
                   Predicate<BlockPos> steeringWheelHeldBySelf) {
            this(block, blockId, typewriterLinks, typewriterUsedBySelf, throttleState, redstoneLinkReceivers,
                    sitting, fluid, solidTop, steeringWheelState, steeringWheelHeldBySelf,
                    (pos, receivers) -> List.of(), pos -> false, pos -> false, (receivers, extra) -> List.of(), Set.of());
        }
    }

    // 受力只在服务端：结构在附近才问（不是这种联动认得的结构不答）。
    @Override public Optional<BalanceQuery> balance(String structureId, boolean ballast) {
        PlayerContext context = services.context().get();
        ClientLevel level = context == null ? null : context.level();
        LocalPlayer player = context == null ? null : context.localPlayer();
        if (level == null || player == null || compat.structure(level, player, structureId).isEmpty()) return Optional.empty();
        return Optional.of(new ServerBalanceQuery(services, structureId, ballast));
    }

    @Override public Optional<String> carrying() {
        PlayerContext context = services.context().get();
        ClientLevel level = context == null ? null : context.level();
        LocalPlayer player = context == null ? null : context.localPlayer();
        if (level == null || player == null) return Optional.empty();
        return compat.structures(level, player, player.getBoundingBox().inflate(SimulatedCompat.NEAR)).stream()
                .filter(SableStructures.Structure::carriesPlayer).map(SableStructures.Structure::id).findFirst();
    }

    @Override public Optional<View> read(String structureId) {
        return read(structureId, Set.of());
    }

    @Override public Optional<View> read(String structureId, Set<String> extraFrequencies) {
        PlayerContext context = services.context().get();
        ClientLevel level = context == null ? null : context.level();
        LocalPlayer player = context == null ? null : context.localPlayer();
        if (level == null || player == null) return Optional.empty();
        Optional<SableStructures.Structure> found = compat.structure(level, player, structureId);
        if (found.isEmpty()) return Optional.empty();
        SableStructures.Structure ship = found.get();
        StructureGeometry.Scan scan = compat.scan(level, ship);
        Vec3 sitting = player.isPassenger() && ship.carriesPlayer() ? player.position() : null;
        Set<String> extra = extraFrequencies == null ? Set.of() : Set.copyOf(extraFrequencies);
        ReadSource source = new ReadSource(
                local -> compat.block(level, ship.id(), local),
                local -> {
                    BlockState state = compat.block(level, ship.id(), local);
                    return state == null ? null : BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                },
                (typewriter, receivers) -> compat.typewriterLinks(level, ship.id(), typewriter, receivers),
                typewriter -> compat.typewriterUsedBy(level, ship.id(), typewriter, player.getUUID()),
                throttle -> compat.throttleState(level, ship.id(), throttle),
                (transmitter, receivers) -> compat.redstoneLinkReceivers(level, ship.id(), transmitter, receivers),
                sitting,
                cell -> !level.isLoaded(cell) ? null : !level.getFluidState(cell).isEmpty(),
                cell -> solidTop(level, cell),
                wheel -> compat.steeringWheelState(level, ship.id(), wheel),
                compat::steeringWheelHeldBySelf,
                (lectern, receivers) -> compat.lecternLinks(level, ship.id(), lectern, receivers),
                lectern -> compat.lecternUsedBy(level, ship.id(), lectern, player),
                lectern -> compat.lecternHasUser(level, ship.id(), lectern),
                (receivers, extraFreqs) -> compat.linkedControllerLinks(level, ship.id(), player, receivers, extraFreqs),
                extra);
        return Optional.of(buildView(ship, scan, source));
    }

    /** 汇总载具的回路、座位、种类与姿态（实机与离线测试共用同一份逻辑）。 */
    static View buildView(SableStructures.Structure ship, StructureGeometry.Scan scan, ReadSource source) {
        List<BlockPos> typewriters = scan.partsOf(StructureGeometry.TYPEWRITER);
        List<BlockPos> throttles = ThrottleControls.sortedThrottles(scan);
        List<BlockPos> wheels = SteeringWheelControls.sortedWheels(scan);
        List<BlockPos> lecterns = ControllerControls.sortedLecterns(scan);
        List<BlockPos> receivers = scan.parts().stream().filter(part -> VehicleParts.RECEIVERS.contains(part.id()))
                .map(StructureGeometry.Part::local).toList();
        boolean complete = scan.complete();
        List<String> notes = new ArrayList<>();
        if (!scan.complete()) notes.add("结构有格没读到（太大或没加载），种类与回路按读到的部分");
        List<Input> inputs = new ArrayList<>();
        boolean occupiedByOther = false;
        boolean selfControlling = false;
        for (BlockPos typewriter : typewriters) {
            List<SimulatedParts.KeyLink> links = source.typewriterLinks().apply(typewriter, receivers);
            if (links == null) {
                complete = false;
                notes.add("有一台无线红石打字机读不到绑的键");
                continue;
            }
            if (lit(source.block(), typewriter) && !source.typewriterUsedBySelf().test(typewriter)) {
                occupiedByOther = true;
            }
            appendWirelessLinks(inputs, links, key -> "打字机:" + TypewriterKeys.name(key), source, Set.of());
        }
        BlockPos origin = ThrottleControls.origin(ship, scan);
        for (BlockPos lectern : lecterns) {
            List<SimulatedParts.KeyLink> links = source.lecternLinks().apply(lectern, receivers);
            if (links == null) {
                complete = false;
                notes.add("有一台讲台遥控器读不到绑的键");
                continue;
            }
            if (source.lecternUsedBySelf().test(lectern)) selfControlling = true;
            else if (source.lecternHasUser().test(lectern)) occupiedByOther = true;
            appendWirelessLinks(inputs, links, button -> ControllerControls.lecternName(lectern, origin, button),
                    source, source.extraFrequencies());
        }
        List<SimulatedParts.KeyLink> remoteLinks = source.linkedControllerLinks().apply(receivers, source.extraFrequencies());
        if (remoteLinks == null) remoteLinks = List.of();
        appendWirelessLinks(inputs, remoteLinks, ControllerControls::remoteName, source, source.extraFrequencies());
        SeatSummary seatSummary = readSeats(ship, scan.seats(), typewriters, throttles, wheels, lecterns,
                !remoteLinks.isEmpty(), source.sitting());
        boolean onWater = VehicleAttitude.onWater(ship.pose(), scan.boxes(), source.fluid());
        List<String> ids = scan.parts().stream().map(StructureGeometry.Part::id).toList();
        String kind = VehicleParts.kind(complete, seatSummary.seats().size(), ids, !scan.wings().isEmpty(), onWater,
                !remoteLinks.isEmpty());
        for (BlockPos throttle : throttles) {
            inputs.add(readThrottle(throttle, origin, receivers, source));
        }
        for (BlockPos wheel : wheels) {
            SimulatedParts.WheelState wheelState = source.steeringWheelState().apply(wheel);
            boolean heldBySelf = source.steeringWheelHeldBySelf().test(wheel);
            if (heldBySelf) selfControlling = true;
            else if (wheelState != null && wheelState.held()) occupiedByOther = true;
            inputs.addAll(readSteeringWheel(wheel, origin, kind, receivers, wheelState, source));
        }
        if (typewriters.size() > 1) notes.add("结构上有 " + typewriters.size() + " 台无线红石打字机，输入名字相同的按离角色最近的那台开");
        notes.add("外面同频的发射端没读（别人可能在远处遥控）");
        VehicleAttitude.Angles angles = VehicleAttitude.angles(ship.pose());
        String contact = VehicleAttitude.contact(ship.pose(), scan.boxes(), source.solidTop());
        String driving = seatSummary.selfDriving() || selfControlling ? "self" : occupiedByOther ? "other" : "";
        State state = new State(StructureGeometry.moving(ship),
                round(StructureGeometry.velocity(ship).length() * 20), round(angles.heading()), round(angles.pitch()),
                round(angles.roll()), contact, driving);
        return new View(ship.id(), ship.name(), kind, complete, seatSummary.seats(), inputs, state, String.join("；", notes));
    }

    // 把无线开关控制件（无线红石打字机、讲台遥控器、随身手持遥控器）的各键回路统一转换成 Input 条目。
    private static void appendWirelessLinks(List<Input> inputs, List<SimulatedParts.KeyLink> links,
            Function<Integer, String> controlName, ReadSource source, Set<String> extraFrequencies) {
        for (SimulatedParts.KeyLink link : links) {
            List<String> drives = new ArrayList<>();
            for (BlockPos receiver : link.receivers()) drives.addAll(neighbours(source.blockId(), receiver));
            String freq = link.first() + " + " + link.second();
            VehicleParts.Role role = link.receivers().isEmpty() && extraFrequencies.contains(freq)
                    ? new VehicleParts.Role(VehicleParts.ROLE_UNKNOWN, "连着飞控红石代理的无线频道")
                    : VehicleParts.role(link.receivers().size(), drives);
            inputs.add(new Input(controlName.apply(link.key()), freq, link.receivers().size(),
                    VehicleParts.grouped(drives), role.role(), role.basis()));
        }
    }

    // 追一台舵轮的左右两路回路：分别查左侧/右侧比较器两跳，并与底部/顶部传动轴两跳合并；动态转角只写进 basis 不进 frequency。
    private static List<Input> readSteeringWheel(BlockPos wheel, BlockPos origin, String kind, List<BlockPos> receivers,
            SimulatedParts.WheelState wheelState, ReadSource source) {
        BlockState state = source.block().apply(wheel);
        Direction face = wheelState != null ? wheelState.facing() : SteeringWheelControls.facing(state);
        String angleNote = wheelState == null ? "当前转角读不到"
                : "当前 " + Math.round(wheelState.targetAngle()) + "° / 上限 ±" + wheelState.angleLimit() + "°";
        List<Input> result = new ArrayList<>(2);
        for (SteeringWheelControls.Side side : SteeringWheelControls.Side.values()) {
            SteeringWheelControls.Circuit circuit = SteeringWheelControls.traceCircuit(wheel, state, side, receivers,
                    source.block(), source.blockId(), source.redstoneLinkReceivers());
            String angleDir = SteeringWheelControls.angleDirectionLabel(face, side);
            VehicleParts.Role role = VehicleParts.steeringWheelRole(kind, side, angleDir, circuit);
            result.add(new Input(SteeringWheelControls.name(wheel, origin, side), circuit.staticWiring(),
                    circuit.receivers(), VehicleParts.grouped(circuit.actuators().values()),
                    role.role(), role.basis() + "；" + angleNote));
        }
        return result;
    }

    // 追一台油门拉杆的两跳回路：第一跳看自身六邻格 + 实心附着方块其余五邻格，第二跳看同频无线红石收端六邻格。
    // 同一地块格上的执行件按坐标去重，避免既直连又紧贴收端时重复计数。
    // frequency 只记静态接线（直连红石 / 频率物品对），当前档位放在 basis 里，防止拆回再组装误判改线。
    private static Input readThrottle(BlockPos throttle, BlockPos origin, List<BlockPos> receivers, ReadSource source) {
        BlockState leverState = source.block().apply(throttle);
        List<BlockPos> powered = ThrottleControls.poweredCells(throttle, leverState, source.block());
        Map<BlockPos, String> actuators = new LinkedHashMap<>();
        boolean hasDirect = false;
        boolean hasTransmitter = false;
        Set<String> frequencies = new LinkedHashSet<>();
        Set<BlockPos> matchedReceivers = new LinkedHashSet<>();
        for (BlockPos cell : powered) {
            String id = source.blockId().apply(cell);
            if (id == null) continue;
            if (VehicleParts.actuator(id)) {
                actuators.putIfAbsent(cell.immutable(), id);
                hasDirect = true;
            }
            if (REDSTONE_LINK.equals(id)) {
                SimulatedParts.LinkMatch match = source.redstoneLinkReceivers().apply(cell, receivers);
                if (match != null) {
                    hasTransmitter = true;
                    frequencies.add(match.first() + " + " + match.second());
                    matchedReceivers.addAll(match.receivers());
                }
            }
        }
        for (BlockPos receiver : matchedReceivers) {
            for (Direction side : Direction.values()) {
                BlockPos neighbour = receiver.relative(side);
                String id = source.blockId().apply(neighbour);
                if (id != null && VehicleParts.actuator(id)) {
                    actuators.putIfAbsent(neighbour.immutable(), id);
                }
            }
        }
        List<String> drives = List.copyOf(actuators.values());
        String frequency = staticWiring(hasDirect, frequencies);
        VehicleParts.Role role = VehicleParts.throttleRole(hasDirect, hasTransmitter, matchedReceivers.size(), drives);
        Integer signal = source.throttleState().apply(throttle);
        String levelNote = signal == null ? "当前档位读不到" : "当前 " + signal + "/15 档";
        return new Input(ThrottleControls.name(throttle, origin), frequency, matchedReceivers.size(),
                VehicleParts.grouped(drives), role.role(), role.basis() + "；" + levelNote);
    }

    // 静态接线文字：只含直连标记与去重后的频率物品对，绝不混入动态档位。
    private static String staticWiring(boolean hasDirect, Set<String> frequencies) {
        if (frequencies.isEmpty()) return "直连红石";
        String wireless = String.join("；", frequencies);
        return hasDirect ? "直连红石；" + wireless : wireless;
    }

    private record SeatSummary(List<Seat> seats, boolean selfDriving) {}

    // 座位在 3.5 格内够得着无线红石打字机/油门拉杆/舵轮、或坐姿眼位 1.65 格内够得着讲台、或随身手持遥控器遥控本船时即标为驾驶座。
    private static SeatSummary readSeats(SableStructures.Structure ship, List<BlockPos> seatCells,
            List<BlockPos> typewriters, List<BlockPos> throttles, List<BlockPos> wheels,
            List<BlockPos> lecterns, boolean hasRemote, Vec3 sitting) {
        List<Seat> seats = new ArrayList<>();
        boolean selfDriving = false;
        for (BlockPos seat : seatCells) {
            Vec3 seatCenter = Vec3.atCenterOf(seat);
            boolean driver = hasRemote
                    || typewriters.stream().anyMatch(t -> seatCenter.distanceTo(Vec3.atCenterOf(t)) <= TypewriterDriver.SEAT_REACH)
                    || throttles.stream().anyMatch(t -> seatCenter.distanceTo(Vec3.atCenterOf(t)) <= TypewriterDriver.SEAT_REACH)
                    || wheels.stream().anyMatch(w -> seatCenter.distanceTo(Vec3.atCenterOf(w)) <= TypewriterDriver.SEAT_REACH)
                    || lecterns.stream().anyMatch(l -> ControllerControls.seatCanReachLectern(seat, l));
            Vec3 at = ship.pose().toWorld(seatCenter);
            if (driver && sitting != null && sitting.distanceTo(at) < 1.5) selfDriving = true;
            seats.add(new Seat(round(at.x), round(at.y), round(at.z), driver));
        }
        return new SeatSummary(seats, selfDriving);
    }

    // 收端旁边六格里认得的执行件。
    private static List<String> neighbours(Function<BlockPos, String> readBlockId, BlockPos receiver) {
        List<String> found = new ArrayList<>();
        for (Direction side : Direction.values()) {
            String id = readBlockId.apply(receiver.relative(side));
            if (id != null && VehicleParts.actuator(id)) found.add(id);
        }
        return found;
    }

    private static boolean lit(Function<BlockPos, BlockState> readBlock, BlockPos typewriter) {
        BlockState state = readBlock.apply(typewriter);
        return state != null && state.hasProperty(BlockStateProperties.POWERED)
                && state.getValue(BlockStateProperties.POWERED);
    }

    // 世界里一格顶面的高度（格内）：没有碰撞为 -1，没加载为 null。
    static Double solidTop(ClientLevel level, BlockPos cell) {
        if (!level.isLoaded(cell)) return null;
        VoxelShape shape = level.getBlockState(cell).getCollisionShape(level, cell);
        return shape.isEmpty() ? -1.0 : shape.max(Direction.Axis.Y);
    }

    private static double round(double value) {
        return Math.round(value * 10) / 10.0;
    }
}
