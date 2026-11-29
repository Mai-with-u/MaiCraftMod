// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.sable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.ability.vehicle.spi.VehicleDriver;
import org.maiwithu.maicraft.behavior.navigation.util.ClientSurfaceHeight;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 接管无线红石打字机开到一个地方：驾驶位准备好（腾手、坐下、接管）→ 定落点（飞艇）或目标（车船）与巡航高度 →
 * 每刻看一次载具交给飞控或开车，输出调成开关键按下去 → 飞艇接地、车船慢下来就松开所有键 →
 * 停稳确认：接地（船是浮着）、每秒挪不到 0.35 格、倾斜 &lt; 8° 连着 20 个样本，100 刻内做不到写明"落地了但没停稳" →
 * 交还无线红石打字机。每刻核对还接管着、还坐着、结构还在；每 2 秒核对绑的键没变（回路被改就松键停下）。
 * 按路程给的时间用完了：飞艇就地找落点降下来，车船就地刹住，不悬在空中干等。
 * 被叫先到安全的地方再停（暂停、取消、不急的需求）：飞艇就近找落点快降、车船就地刹住，停稳后松开键坐在驾驶位上等；
 * 再接着开时从停下的地方重新定一趟去原来的目的地。
 * 飞艇沿途每 5 刻看前方 48 格的地形，地面比巡航高度近 6 格以内就把巡航高度抬上去；只按地形抬高，不绕。
 * 装了能用的飞行稳定器时改走"设目标高度 + 给方向"：开之前打开没开的稳定器、给耦合器设上速度，飞控只给船底高度与水平速度，
 * 高度设进高度稳定器、方向按线速度耦合器的四个键；坐着够不着稳定器、读回不对时，按键开的角色齐就照旧按键开，不齐照实停。
 * 固定翼交给它自己的那一半（{@link FixedWingFlight}）：从机头前方滑跑起飞，到了找跑道对准降落；被叫先停、时间用完都是
 * 就近找跑道降落，滑跑中就刹住。
 */
final class TypewriterDrive implements VehicleDriver.Run {

    static final int PARK_SAMPLES = 20, PARK_TICKS = 100, DISCONNECT_TICKS = 40;
    static final double PARKED_SPEED = 0.35, PARKED_TILT = 8;
    static final int CIRCUIT_EVERY = 40, TERRAIN_EVERY = 5, SITE_EVERY = 40;
    static final double ARRIVED_AIR = 6, ARRIVED_GROUND = 5;
    static final double LOOK_AHEAD = 48, TERRAIN_GAP = 6, SITE_GIVE_UP = 48;

    private enum Step { PREPARE, PLAN, PRIME, MOVE, PARK, HOLD, DISCONNECT }

    private final SimulatedCompat compat;
    private final PlayerServices services;
    private final VehicleDriver.DriveRequest request;
    private final TypewriterDriver.Station station;
    private TypewriterCockpit cockpit;
    private final boolean hasTypewriter;
    private final Map<String, BlockPos> throttleRoles;
    private final String throttleProblem;
    private final Map<String, SteeringWheelOutputs.Binding> wheelRoles;
    private final String wheelProblem;
    private final ControllerOutputs.Parsed controllerRoles;
    private final ControllerOutputs.Parsed stabilizedControllers;
    private final boolean airship;
    private final boolean car;
    private final List<String> notes = new ArrayList<>();

    private Step step = Step.PREPARE;
    private long stepStart = Long.MIN_VALUE;
    private long deadline;
    private KeyMixer mixer;
    private ThrottleOutputs throttleOutputs;
    private SteeringWheelOutputs wheelOutputs;
    private ControllerOutputs controllerOutputs;
    private Set<Integer> bound;
    private AirshipPilot flying;
    private GroundPilot driving;
    /** 开固定翼：手上那一半连着它的飞控；不是固定翼为 null。 */
    private FixedWingFlight wing;
    private final boolean plane;
    /** 用飞行稳定器开：手上那一半与飞控；照旧按键开时为 null。改成按键开过就不再回头。 */
    private StabilizedFlight flight;
    private StabilizedPilot steady;
    private boolean keysOnly;
    private boolean needsPlan = true;
    /** 没绑频率的那个输入（角色或方向 用的 键）。 */
    private String unbound = "";
    private AirshipPilot.Course course;
    private Vec3 target;
    private boolean siteChosen;
    private boolean overtime;
    private boolean raised;
    private String landing = "";
    private PilotSample last;
    private double traveled;
    private double maxTilt;
    private int parkedCount;
    private boolean parked;
    private boolean disconnected;
    private VehicleDriver.Report report;
    /** 被叫先到安全的地方再停；这次的就近落点（刹停点）定了没有。 */
    private boolean stopping;
    private boolean stopAimed;
    /** 停下过：再接着开时从停下的地方重新定一趟（换一个飞控），不沿用去近处落点的航线。 */
    private boolean replan;
    /** 之前几趟飞控的阶段变化：重新定过一趟时接在前面。 */
    private final List<String> earlierPhases = new ArrayList<>();
    /** 停下过再接着开时发现已经在目的地、直接交还：这一趟的阶段和经过已经挪进前面那几趟里，结算时不再抄一遍。 */
    private boolean harvested;

    TypewriterDrive(SimulatedCompat compat, PlayerServices services, VehicleDriver.DriveRequest request,
            TypewriterDriver.Station station) {
        this.compat = Objects.requireNonNull(compat, "compat");
        this.services = Objects.requireNonNull(services, "services");
        this.request = Objects.requireNonNull(request, "request");
        this.station = Objects.requireNonNull(station, "station");
        Map<String, BlockPos> throttles = new LinkedHashMap<>();
        Map<String, SteeringWheelOutputs.Binding> wheels = new LinkedHashMap<>();
        String badThrottle = null;
        String badWheel = null;
        for (Map.Entry<String, String> entry : request.roles().entrySet()) {
            if (ThrottleControls.addressed(entry.getValue())) {
                ThrottleControls.Resolution resolved = ThrottleControls.resolve(entry.getValue(), station.origin(),
                        station.throttles());
                if (resolved.matched()) throttles.put(entry.getKey(), resolved.pos());
                else if (badThrottle == null) badThrottle = entry.getKey() + "（" + entry.getValue() + "）：" + resolved.problem();
            } else if (SteeringWheelControls.addressed(entry.getValue())) {
                SteeringWheelControls.Resolution resolved = SteeringWheelControls.resolve(entry.getValue(), station.origin(),
                        station.wheels());
                if (resolved.matched()) wheels.put(entry.getKey(), new SteeringWheelOutputs.Binding(resolved.pos(), resolved.side()));
                else if (badWheel == null) badWheel = entry.getKey() + "（" + entry.getValue() + "）：" + resolved.problem();
            }
        }
        this.throttleRoles = Map.copyOf(throttles);
        this.throttleProblem = badThrottle;
        this.wheelRoles = Map.copyOf(wheels);
        this.wheelProblem = badWheel;
        this.controllerRoles = ControllerOutputs.parse(request.roles(), station.origin(), station.lecterns());
        this.stabilizedControllers = request.stabilized() == null
                ? new ControllerOutputs.Parsed(Map.of(), Set.of(), false, null)
                : ControllerOutputs.parse(request.stabilized().directions(), station.origin(), station.lecterns());
        this.hasTypewriter = station.typewriter() != null;
        Collection<String> activeInputs = request.stabilized() != null
                ? request.stabilized().directions().values() : request.roles().values();
        this.cockpit = buildCockpit(station, activeInputs,
                request.stabilized() != null ? stabilizedControllers : controllerRoles);
        // 装了能用的飞行稳定器就按飞行器开（推进器不在认得的名单里时种类可能说不清）。
        this.airship = request.kind().equals("airship") || request.stabilized() != null;
        this.car = request.kind().equals("car");
        // 装了能用的飞行稳定器的固定翼能悬停，照稳定器开法开，不滑跑。
        this.plane = request.kind().equals("plane") && request.stabilized() == null;
    }

    private TypewriterCockpit buildCockpit(TypewriterDriver.Station targetStation, Collection<String> activeInputs,
            ControllerOutputs.Parsed activeControllers) {
        boolean useTypewriter = activeInputs.stream().anyMatch(TypewriterKeys::addressed);
        BlockPos activeLectern = activeControllers.lecterns().isEmpty()
                ? null : activeControllers.lecterns().iterator().next();
        return new TypewriterCockpit(compat, services, request.structureId(), targetStation,
                useTypewriter, throttleRoles.values(),
                wheelRoles.values().stream().map(SteeringWheelOutputs.Binding::wheel).toList(),
                activeLectern, activeControllers.usesRemote(), request.extraFrequencies());
    }

    @Override public ActionStatus tick(TickContext tick) {
        PlayerContext context = services.context().get();
        ClientLevel level = context == null ? null : context.level();
        LocalPlayer player = context == null ? null : context.localPlayer();
        if (level == null || player == null || context.input() == null) {
            return stop(null, Problem.of(Problem.Kind.INTERNAL_ERROR, "角色不在，开不了"));
        }
        long now = level.getGameTime();
        if (stepStart == Long.MIN_VALUE) stepStart = now;
        Optional<SableStructures.Structure> ship = compat.structure(level, player, request.structureId());
        if (ship.isEmpty()) return stop(level, Problem.of(Problem.Kind.TARGET_GONE, "结构不见了"));
        if (step == Step.PREPARE) {
            ActionStatus prepared = cockpit.prepare(tick);
            if (prepared instanceof ActionStatus.Failed failed) return stop(level, failed.problem());
            if (!(prepared instanceof ActionStatus.Done)) return prepared;
            // 稳定器还没准备好就被叫停过、或回退重建驾驶位后需要重新规划：统一走 Step.PLAN。
            return go(needsPlan || last == null || replan || (flight != null && !flight.primed()) ? Step.PLAN : Step.MOVE, now);
        }
        PilotSample sample = sample(level, ship.get(), now);
        if (step != Step.DISCONNECT) {
            String lost = cockpit.lost(level, player, ship.get());
            if (lost != null) return stop(level, Problem.of(Problem.Kind.STUCK, lost));
        }
        return switch (step) {
            case PLAN -> plan(level, player, ship.get(), sample, now);
            case PRIME -> prime(level, now);
            case MOVE -> move(level, ship.get(), sample, now);
            case PARK -> park(sample, now);
            case HOLD -> hold(level);
            case DISCONNECT -> disconnect(level, player, now);
            case PREPARE -> ActionStatus.running();
        };
    }

    // 定这一趟：准备飞行稳定器或常规控制件，重置残留输入并规划路线。
    private ActionStatus plan(ClientLevel level, LocalPlayer player, SableStructures.Structure ship, PilotSample sample,
            long now) {
        needsPlan = false;
        bound = cockpit.bound(level);
        if (request.stabilized() != null && !keysOnly && flight == null) {
            ActionStatus fallback = prepareStabilized(level, player, ship, now);
            if (fallback != null) return fallback;
        }
        if (flight == null) {
            Problem missing = checkControlsReady(level);
            if (missing != null) return stop(level, missing);
            // 发车前把本来留在非零档位的受控油门拉杆拉回 0 档，把不在 0° 的受控舵轮复位中立，防止起步残留旧输入。
            zeroActiveThrottles(throttleRoles.values(),
                    lever -> compat.throttleState(level, request.structureId(), lever),
                    (lever, zero) -> cockpit.setThrottle(level, lever, zero));
            zeroActiveWheels(wheelOutputs.wheels(),
                    wheel -> compat.steeringWheelState(level, request.structureId(), wheel),
                    (wheel, zero, stop) -> cockpit.setSteeringWheel(level, wheel, zero, stop));
            throttleOutputs.reset();
            wheelOutputs.reset();
            controllerOutputs.reset();
        }
        // 停下过再接着开：之前那一趟的阶段留着，时间、落点、就地降落都按这一趟重新算。
        if (replan) {
            earlierPhases.addAll(transitions());
            replan = false;
            overtime = false;
            siteChosen = false;
            raised = false;
            parked = false;
            parkedCount = 0;
            // 就近停下的地方已经在目的地附近（最后一段降落时被叫停）：不再起飞，直接交还。
            // 固定翼停在给目的地挑的那条跑道上就是到了，跑道离目的地可能有几十格。
            boolean down = !airship || sample.grounded();
            if (wing != null) notes.addAll(wing.notes());
            boolean there = wing != null ? wing.arrived()
                    : down && sample.flatDistance(request.destination()) <= (airship ? ARRIVED_AIR : ARRIVED_GROUND);
            if (there) {
                parked = true;
                notes.add("停下的地方已经在目的地附近，不再开");
                harvested = true;
                return go(Step.DISCONNECT, now);
            }
            notes.add("从 " + shortText(sample.position()) + " 接着开");
        }
        double distance = sample.flatDistance(request.destination());
        deadline = now + Math.min(12_000, Math.max(1_200, Math.round((60 + distance / 2) * 20)));
        if (plane) {
            planWing(level, ship, sample);
        } else if (airship) {
            // 接着开时人还在空中（落地前叫停又放回来）：已经离地了，不再先垂直爬 8 格，姿态稳了就走。
            double startY = sample.grounded() ? sample.position().y : sample.position().y - AirshipPilot.CLEARANCE;
            if (flight != null) steady = new StabilizedPilot(startY);
            else flying = new AirshipPilot(startY);
            double ground = request.heightKnown() ? request.destination().y : surface(level, request.destination());
            Vec3 touchdown = new Vec3(request.destination().x, ground, request.destination().z);
            Optional<Vec3> site = LandingSites.find(touchdown, halfWidth(ship), ground(level));
            if (site.isPresent()) {
                touchdown = site.get();
                siteChosen = true;
                landing = "落点 " + shortText(touchdown) + "（目的地附近够平够大、不是水的一片）";
            } else {
                landing = "目的地附近还没加载或没找到平地，先往那飞，近了再找落点";
            }
            double cruise = request.cruiseAltitude() != null ? request.cruiseAltitude()
                    : Math.max(sample.position().y, touchdown.y) + 32;
            course = new AirshipPilot.Course(touchdown, Math.max(cruise, touchdown.y + 16));
        } else {
            driving = new GroundPilot(car);
            target = request.destination();
            landing = "目标 " + shortText(target) + (car ? "（车只开直线，路上的障碍不绕）" : "（船只在水面上开直线）");
        }
        return go(flight != null ? Step.PRIME : Step.MOVE, now);
    }

    // 校验飞行稳定器可达性与无线控制键映射，不可用时退回按键模式。
    private ActionStatus prepareStabilized(ClientLevel level, LocalPlayer player, SableStructures.Structure ship,
            long now) {
        String far = StabilizedFlight.outOfReach(request.stabilized(), ship, player.getEyePosition());
        if (far != null) return fallBack(level, far, now);
        if (stabilizedControllers.problem() != null) return fallBack(level, stabilizedControllers.problem(), now);
        Map<String, String> dirs = request.stabilized().directions();
        boolean needTw = dirs.values().stream().anyMatch(TypewriterKeys::addressed);
        if (needTw && !hasTypewriter) return fallBack(level, "结构上没有无线红石打字机", now);
        Map<String, Integer> twDirs = needTw ? keys(dirs) : Map.of();
        if (twDirs == null) return fallBack(level, "线速度耦合器 " + unbound + " 没绑频率", now);
        if (twDirs.size() + stabilizedControllers.bindings().size() != dirs.size()) {
            return fallBack(level, "线速度耦合器有方向没接到认得的无线控制键", now);
        }
        flight = new StabilizedFlight(request.structureId(), request.stabilized(), twDirs,
                stabilizedControllers.bindings());
        return null;
    }

    // 固定翼：巡航高度同飞艇（不给取当前与目的地高的那个 + 32）；起飞时浮在水上的，前方水面也当跑道。
    private void planWing(ClientLevel level, SableStructures.Structure ship, PilotSample sample) {
        double ground = request.heightKnown() ? request.destination().y : surface(level, request.destination());
        double cruise = request.cruiseAltitude() != null ? request.cruiseAltitude()
                : Math.max(sample.position().y, ground) + 32;
        boolean water = VehicleAttitude.onWater(ship.pose(), compat.scan(level, ship).boxes(),
                cell -> !level.isLoaded(cell) ? null : !level.getFluidState(cell).isEmpty());
        Map<String, Integer> keys = cockpit.usesTypewriter() ? keys(request.roles()) : Map.of();
        wing = new FixedWingFlight(keys == null ? Map.of() : keys, throttleRoles, wheelRoles,
                controllerRoles.bindings(), request.roles(), ship, request.forward(), sample,
                new Vec3(request.destination().x, ground, request.destination().z), cruise, water);
        landing = wing.landing();
    }

    // 校验非稳定器模式的控制件：油门拉杆、舵轮、讲台/手持遥控器、无线红石打字机有任一对不上均拦截，防止盲开。
    private Problem checkControlsReady(ClientLevel level) {
        String fix = "用 machine_inspect 看这辆现在的 controls，再用 machine_configure 改操纵表";
        if (throttleProblem != null) return Problem.of(Problem.Kind.NOT_POSSIBLE_HERE, "操纵表里的油门拉杆对不上：" + throttleProblem, fix);
        if (wheelProblem != null) return Problem.of(Problem.Kind.NOT_POSSIBLE_HERE, "操纵表里的舵轮对不上：" + wheelProblem, fix);
        if (controllerRoles.problem() != null) return Problem.of(Problem.Kind.NOT_POSSIBLE_HERE, "操纵表里的讲台或遥控器对不上：" + controllerRoles.problem(), fix);
        String noTypewriter = missingTypewriterProblem(request.roles(), hasTypewriter);
        if (noTypewriter != null) {
            return Problem.of(Problem.Kind.NOT_POSSIBLE_HERE, noTypewriter, "装上无线红石打字机，或用 machine_configure 把这些角色改绑到其他控制件");
        }
        Map<String, Integer> keys = cockpit.usesTypewriter() ? keys(request.roles()) : Map.of();
        if (keys == null) return Problem.of(Problem.Kind.NOT_POSSIBLE_HERE, "操纵表里 " + unbound + " 没绑频率", fix);
        mixer = new KeyMixer(keys);
        throttleOutputs = new ThrottleOutputs(throttleRoles);
        wheelOutputs = new SteeringWheelOutputs(wheelRoles);
        controllerOutputs = new ControllerOutputs(controllerRoles.bindings());
        return null;
    }

    /** 操纵表里有角色指向无线红石打字机但结构上没有无线红石打字机时返回明确原因，否则返回 null。 */
    static String missingTypewriterProblem(Map<String, String> roles, boolean hasTypewriter) {
        if (hasTypewriter) return null;
        List<String> needing = new ArrayList<>();
        for (Map.Entry<String, String> entry : roles.entrySet()) {
            if (TypewriterKeys.addressed(entry.getValue())) {
                needing.add(entry.getKey() + " 用的 " + entry.getValue());
            }
        }
        if (needing.isEmpty()) return null;
        return "操纵表里 " + String.join("、", needing) + " 需要无线红石打字机，但结构上没有无线红石打字机";
    }

    /** 发车前把所有受控且当前不在 0 档的油门拉杆拉回 0 档，避免残留旧档位。 */
    static void zeroActiveThrottles(Collection<BlockPos> levers, Function<BlockPos, Integer> readState,
            BiConsumer<BlockPos, Integer> sendZero) {
        Set<BlockPos> unique = new LinkedHashSet<>(levers);
        for (BlockPos lever : unique) {
            Integer current = readState.apply(lever);
            if (current != null && current != 0) sendZero.accept(lever, 0);
        }
    }

    /** 发车前把所有受控且当前偏离中立 0° 的舵轮复位到 0° 并释放握持，避免残留旧转向角。 */
    static void zeroActiveWheels(Collection<BlockPos> wheels, Function<BlockPos, SimulatedParts.WheelState> readState,
            TypewriterCockpit.WheelSender sendZero) {
        Set<BlockPos> unique = new LinkedHashSet<>(wheels);
        for (BlockPos wheel : unique) {
            SimulatedParts.WheelState current = readState.apply(wheel);
            if (current != null && (Math.abs(current.targetAngle()) >= 0.5f || current.held())) {
                sendZero.send(wheel, 0f, true);
            }
        }
    }

    // 输入换成键码：认不出的跳过，有一个没绑频率就整张不能用（null），哪个没绑记在 unbound 里。
    private Map<String, Integer> keys(Map<String, String> inputs) {
        Map<String, Integer> keys = new HashMap<>();
        for (Map.Entry<String, String> input : inputs.entrySet()) {
            int key = TypewriterKeys.key(input.getValue());
            if (key == TypewriterKeys.UNKNOWN) continue;
            if (bound != null && !bound.contains(key)) {
                unbound = input.getKey() + " 用的 " + input.getValue();
                return null;
            }
            keys.put(input.getKey(), key);
        }
        return keys;
    }

    // 开之前把稳定器准备好：打开没开的、给耦合器设速度，读回对了才走；不对就照旧按键开（角色齐的话）。
    private ActionStatus prime(ClientLevel level, long now) {
        String result = flight.prime(now);
        if (result == null) return ActionStatus.running();
        if (result.isEmpty()) return go(Step.MOVE, now);
        return fallBack(level, result, now);
    }

    // 稳定器用不上：按键开飞艇要的角色（动力、升力、偏航）和车头都齐就改成按键重新定一趟；若控制件组合变化则先释放旧控制件并重建驾驶位回 PREPARE。
    ActionStatus fallBack(ClientLevel level, String why, long now) {
        Map<String, String> roles = request.roles();
        boolean keysReady = roles.containsKey("power") && roles.containsKey("lift")
                && (roles.containsKey("yaw_left") || roles.containsKey("yaw_right")) && !request.forward().isEmpty();
        if (!keysReady) {
            return stop(level, Problem.of(Problem.Kind.NOT_POSSIBLE_HERE, "飞行稳定器用不上：" + why
                    + "；按键开又缺动力、升力、偏航或车头", "把稳定器挪到驾驶位 8 格内，或试按认出按键开要的角色"));
        }
        if (controllerRoles.problem() != null) {
            return stop(level, Problem.of(Problem.Kind.NOT_POSSIBLE_HERE,
                    "飞行稳定器用不上（" + why + "），回退按键开时讲台或遥控器对不上：" + controllerRoles.problem(),
                    "用 machine_inspect 看 controls，再用 machine_configure 改操纵表"));
        }
        releaseControls(level);
        notes.add("飞行稳定器用不上：" + why + "，照旧按键开");
        keysOnly = true;
        flight = null;
        steady = null;
        needsPlan = true;
        boolean nextTw = roles.values().stream().anyMatch(TypewriterKeys::addressed) && hasTypewriter;
        BlockPos nextLectern = controllerRoles.lecterns().isEmpty() ? null : controllerRoles.lecterns().iterator().next();
        boolean nextRemote = controllerRoles.usesRemote();
        boolean changed = nextTw != cockpit.usesTypewriter()
                || !Objects.equals(nextLectern, cockpit.activeLectern()) || nextRemote != cockpit.usesRemote();
        if (changed) {
            cockpit.disconnectUnused(level, nextTw, nextLectern);
            BlockPos fallbackSeat = nextLectern != null && station.seat() != null
                    && !ControllerControls.seatCanReachLectern(station.seat(), nextLectern) ? null : station.seat();
            TypewriterDriver.Station fallbackStation = new TypewriterDriver.Station(station.typewriter(),
                    station.throttles(), station.wheels(), station.lecterns(), station.origin(),
                    fallbackSeat, station.receivers());
            cockpit = buildCockpit(fallbackStation, roles.values(), controllerRoles);
            return go(Step.PREPARE, now);
        }
        return go(Step.PLAN, now);
    }

    TypewriterCockpit cockpit() { return cockpit; }
    boolean preparing() { return step == Step.PREPARE; }

    // 开：每刻把样本交给飞控或开车，输出分别调成无线红石打字机开关键与油门拉杆 0～15 档；到了收油松键去停稳确认。
    private ActionStatus move(ClientLevel level, SableStructures.Structure ship, PilotSample sample, long now) {
        if (cockpit.usesTypewriter() && (now - stepStart) % CIRCUIT_EVERY == 0 && bound != null
                && !bound.equals(cockpit.bound(level))) {
            return stop(level, Problem.of(Problem.Kind.STUCK, "开着开着回路变了（绑的键不一样了），松开所有键停下"));
        }
        if (wing != null) return moveWing(level, ship, sample, now);
        if (stopping && !stopAimed) {
            stopAimed = true;
            notes.add("按要求先停下，就近" + (airship ? "降落" : "刹住"));
            aimHere(level, ship, sample, true);
        }
        if (now >= deadline && !overtime && !stopping) {
            overtime = true;
            notes.add("开了 " + (now - stepStart) / 20 + " 秒还没到，就地" + (airship ? "降落" : "刹住"));
            aimHere(level, ship, sample, false);
        }
        PilotCommand command;
        if (steady != null) {
            // 用飞行稳定器开：飞控给船底高度与水平速度，高度设进高度稳定器，方向按耦合器的四个键。
            steerCourse(level, ship, sample, now);
            StabilizedPilot.Command wanted = steady.tick(sample, course);
            if (steady.phase() == StabilizedPilot.Phase.FAILED) return stop(level, Problem.of(Problem.Kind.STUCK, steady.failure()));
            if (steady.phase() == StabilizedPilot.Phase.LANDED) {
                releaseControls(level);
                return go(Step.PARK, now);
            }
            Set<Integer> held = flight.fly(now, wanted, ship);
            if (flight.problem() != null) return stop(level, Problem.of(Problem.Kind.STUCK, flight.problem()));
            cockpit.hold(held);
            cockpit.applyControllers(now, flight.controllers());
            return ActionStatus.running();
        }
        if (airship) {
            steerCourse(level, ship, sample, now);
            command = flying.tick(sample, course);
            if (flying.phase() == AirshipPilot.Phase.FAILED) return stop(level, Problem.of(Problem.Kind.STUCK, flying.failure()));
            if (flying.phase() == AirshipPilot.Phase.LANDED) {
                releaseControls(level);
                return go(Step.PARK, now);
            }
        } else {
            command = driving.tick(sample, target);
            if (driving.phase() == GroundPilot.Phase.FAILED) return stop(level, Problem.of(Problem.Kind.STUCK, driving.failure()));
            if (driving.phase() == GroundPilot.Phase.STOPPED) {
                releaseControls(level);
                return go(Step.PARK, now);
            }
        }
        if (cockpit.usesTypewriter()) cockpit.hold(mixer.tick(now, command, car));
        if (throttleOutputs != null && !throttleOutputs.isEmpty()) {
            cockpit.applyThrottles(level, throttleOutputs.tick(now, command, car));
        }
        if (wheelOutputs != null && !wheelOutputs.isEmpty()) {
            cockpit.applySteeringWheels(level, wheelOutputs.tick(now, command, car, wheel -> wheelSpec(level, wheel)));
        }
        if (controllerOutputs != null && !controllerOutputs.isEmpty()) {
            cockpit.applyControllers(now, controllerOutputs.tick(now, command, car));
        }
        return ActionStatus.running();
    }

    // 被叫先停或超时：飞艇就近找落点（平地优先，不然正下方），车船就地刹住。
    private void aimHere(ClientLevel level, SableStructures.Structure ship, PilotSample sample, boolean updateLanding) {
        if (airship) {
            Vec3 here = new Vec3(sample.position().x, surface(level, sample.position()), sample.position().z);
            Vec3 site = LandingSites.find(here, halfWidth(ship), ground(level)).orElse(here);
            course = new AirshipPilot.Course(site, course.cruiseAltitude());
            siteChosen = true;
            if (updateLanding) landing = "按要求就近落在 " + shortText(site);
        } else {
            target = sample.position();
        }
    }

    // 开固定翼：被叫先停、时间用完都交给手上那一半就近找跑道降（滑跑中刹住）；落下停住了收油松键去停稳确认。
    private ActionStatus moveWing(ClientLevel level, SableStructures.Structure ship, PilotSample sample, long now) {
        if (stopping && !stopAimed) {
            stopAimed = true;
            notes.add("按要求先停下，就近找跑道降落");
            wing.stop(level, sample);
        }
        if (now >= deadline && !overtime && !stopping) {
            overtime = true;
            notes.add("开了 " + (now - stepStart) / 20 + " 秒还没到，就近找跑道降落");
            wing.stop(level, sample);
        }
        Set<Integer> held = wing.fly(level, ship, sample, now, wheel -> wheelSpec(level, wheel));
        if (wing.phase() == FixedWingPilot.Phase.FAILED) return stop(level, Problem.of(Problem.Kind.STUCK, wing.failure()));
        if (wing.phase() == FixedWingPilot.Phase.LANDED) {
            releaseControls(level);
            return go(Step.PARK, now);
        }
        landing = wing.landing();
        if (cockpit.usesTypewriter()) cockpit.hold(held);
        if (!wing.throttles().isEmpty()) cockpit.applyThrottles(level, wing.throttles());
        if (!wing.wheels().isEmpty()) cockpit.applySteeringWheels(level, wing.wheels());
        if (cockpit.usesLectern() || cockpit.usesRemote()) cockpit.applyControllers(now, wing.controllers());
        return ActionStatus.running();
    }

    private SteeringWheelOutputs.WheelSpec wheelSpec(ClientLevel level, BlockPos wheel) {
        SimulatedParts.WheelState state = compat.steeringWheelState(level, request.structureId(), wheel);
        return state == null ? null : new SteeringWheelOutputs.WheelSpec(state.facing(), state.angleLimit());
    }

    // 飞艇的航线：落点还没定的近了再找，近到 48 格还没有就落在目的地；前方地形高就抬巡航高度。
    private void steerCourse(ClientLevel level, SableStructures.Structure ship, PilotSample sample, long now) {
        double distance = sample.flatDistance(course.touchdown());
        if (!siteChosen && (now - stepStart) % SITE_EVERY == 0 && distance < 96) {
            Vec3 aim = new Vec3(request.destination().x, surface(level, request.destination()), request.destination().z);
            Optional<Vec3> site = LandingSites.find(aim, halfWidth(ship), ground(level));
            if (site.isPresent()) {
                course = new AirshipPilot.Course(site.get(), Math.max(course.cruiseAltitude(), site.get().y + 16));
                siteChosen = true;
                landing = "落点 " + shortText(site.get()) + "（近了找到的平地）";
            } else if (distance < SITE_GIVE_UP) {
                course = new AirshipPilot.Course(aim, course.cruiseAltitude());
                siteChosen = true;
                landing = "目的地附近找不到够平够大的落点，落在目的地 " + shortText(aim);
            }
        }
        if ((now - stepStart) % TERRAIN_EVERY == 0) {
            OptionalDouble highest = LandingSites.highestAhead(sample.position(), course.touchdown(), halfWidth(ship),
                    LOOK_AHEAD, ground(level));
            if (highest.isPresent() && highest.getAsDouble() + TERRAIN_GAP > course.cruiseAltitude()
                    && !descending() && distance > LOOK_AHEAD / 2) {
                course = new AirshipPilot.Course(course.touchdown(), highest.getAsDouble() + TERRAIN_GAP);
                if (!raised) notes.add("前方地形高，巡航高度抬到 " + Math.round(course.cruiseAltitude()));
                raised = true;
            }
        }
    }

    // 停稳确认：松开所有键后，接地（船浮着就行）、慢、不斜，连着 20 个样本；100 刻内做不到照实说。
    private ActionStatus park(PilotSample sample, long now) {
        // 固定翼迫降在水面上：浮着就行，和船一样。
        boolean settled = (request.kind().equals("boat") || sample.grounded() || (wing != null && wing.afloat()))
                && sample.velocity().length() < PARKED_SPEED && sample.tilt() < PARKED_TILT;
        parkedCount = settled ? parkedCount + 1 : 0;
        if (parkedCount >= PARK_SAMPLES) {
            parked = true;
            return go(stopping ? Step.HOLD : Step.DISCONNECT, now);
        }
        if (now - stepStart >= PARK_TICKS) {
            notes.add(airship ? "落地了但没停稳" : "停下了但没停稳");
            return go(stopping ? Step.HOLD : Step.DISCONNECT, now);
        }
        return ActionStatus.running();
    }

    // 按要求停稳了：键都松开、油门拉回 0 档，坐在驾驶位上等，等暂停（再接着开）或收掉（交还控制件）。
    private ActionStatus hold(ClientLevel level) {
        releaseControls(level);
        return ActionStatus.running();
    }

    private ActionStatus disconnect(ClientLevel level, LocalPlayer player, long now) {
        releaseControls(level);
        cockpit.disconnect(level);
        boolean twDone = !cockpit.usesTypewriter() || !cockpit.lit(level);
        boolean lecternDone = !cockpit.usesLectern() || !cockpit.lecternActive(level, player);
        if (twDone && lecternDone) {
            disconnected = true;
            return finish();
        }
        if (now - stepStart >= DISCONNECT_TICKS) {
            notes.add("交还控制件后 " + DISCONNECT_TICKS / 20 + " 秒仍未确认断开");
            return finish();
        }
        return ActionStatus.running();
    }

    // 安全收油松键：立即松开所有无线开关按键、拉回油门拉杆 0 档，并将舵轮复位中立 0°。
    private void releaseControls(ClientLevel level) {
        cockpit.releaseAll(level);
        resetOutputs();
    }

    private void resetOutputs() {
        if (throttleOutputs != null) throttleOutputs.reset();
        if (wheelOutputs != null) wheelOutputs.reset();
        if (controllerOutputs != null) controllerOutputs.reset();
        if (flight != null) flight.resetControllers();
        if (wing != null) wing.resetThrottles();
    }

    // 这一刻的样本：船底中心、速度（每秒）、车头朝向、倾斜、转速、接地；顺手记行程与最大倾斜。
    private PilotSample sample(ClientLevel level, SableStructures.Structure ship, long now) {
        AABB bounds = ship.worldBounds();
        Vec3 position = new Vec3(bounds.getCenter().x, bounds.minY, bounds.getCenter().z);
        Vec3 velocity = StructureGeometry.velocity(ship).scale(20);
        SableStructures.Pose pose = ship.pose();
        Vec3 nose = pose.toWorld(pose.rotationPoint().add(axis(request.forward()))).subtract(pose.position());
        double heading = Math.toDegrees(Math.atan2(-nose.x, nose.z));
        VehicleAttitude.Angles angles = VehicleAttitude.angles(pose);
        double tilt = Math.max(Math.abs(angles.pitch()), Math.abs(angles.roll()));
        String contact = VehicleAttitude.contact(pose, compat.scan(level, ship).boxes(),
                cell -> VehicleReading.solidTop(level, cell));
        double turnRate = last == null ? 0 : PilotSample.turn(last.heading(), heading) * 20;
        double tiltRate = last == null ? 0 : (tilt - last.tilt()) * 20;
        if (last != null) traveled += Math.hypot(position.x - last.position().x, position.z - last.position().z);
        maxTilt = Math.max(maxTilt, tilt);
        last = new PilotSample(now, position, velocity, heading, tilt, turnRate, tiltRate, contact);
        return last;
    }

    private static Vec3 axis(String forward) {
        double sign = forward.startsWith("-") ? -1 : 1;
        return forward.endsWith("x") ? new Vec3(sign, 0, 0) : new Vec3(0, 0, sign);
    }

    private static double halfWidth(SableStructures.Structure ship) {
        AABB bounds = ship.worldBounds();
        return Math.max(bounds.getXsize(), bounds.getZsize()) / 2;
    }

    // 那一柱地面的顶面高度（站上去脚底的 y）；没加载按原来的高度。
    private static double surface(ClientLevel level, Vec3 at) {
        int x = (int) Math.floor(at.x);
        int z = (int) Math.floor(at.z);
        if (!level.getChunkSource().hasChunk(x >> 4, z >> 4)) return at.y;
        // 客户端只同步了含树叶的高度图，"忽略树叶"那张一直是空的（整列读成世界最底层）；从同步的那张往下补读。
        return ClientSurfaceHeight.motionBlockingNoLeaves(level, x, z);
    }

    // 读世界地面给落点与前方地形用：只读已经加载的区块，没加载答不知道。
    private static LandingSites.Ground ground(ClientLevel level) {
        return new LandingSites.Ground() {
            @Override public Integer top(int x, int z) {
                if (!level.getChunkSource().hasChunk(x >> 4, z >> 4)) return null;
                return ClientSurfaceHeight.motionBlockingNoLeaves(level, x, z);
            }

            @Override public boolean liquid(int x, int z) {
                int y = ClientSurfaceHeight.motionBlockingNoLeaves(level, x, z) - 1;
                return !level.getFluidState(new BlockPos(x, y, z)).isEmpty();
            }
        };
    }

    private static String shortText(Vec3 at) {
        return Math.round(at.x) + "," + Math.round(at.y) + "," + Math.round(at.z);
    }

    private ActionStatus go(Step next, long now) {
        step = next;
        stepStart = now;
        return ActionStatus.progressed();
    }

    // 停：先松开按着的键并把油门拉回 0 档，接管着就交还，经过照写；用稳定器开时船会悬在最后设的高度，也写明。
    private ActionStatus stop(ClientLevel level, Problem problem) {
        releaseControls(level);
        cockpit.disconnect(level);
        notes.add(problem.message());
        if (flight != null && last != null && !last.grounded() && !Double.isNaN(flight.target())) {
            notes.add("高度稳定器还保持着 y=" + Math.round(flight.target()) + "，船会悬在那里");
        }
        writeReport();
        return ActionStatus.failed(problem);
    }

    private ActionStatus finish() {
        writeReport();
        return ActionStatus.done();
    }

    private void writeReport() {
        List<String> phases = new ArrayList<>(earlierPhases);
        if (!harvested) phases.addAll(transitions());
        double left = last == null ? -1 : TypewriterTrial.round(last.flatDistance(request.destination()), 10);
        // 固定翼停在给目的地挑的那条跑道上就算开到了，跑道离目的地有多远照实写在 distance_left。
        boolean arrived = wing != null ? wing.arrived() : left >= 0 && left <= (airship ? ARRIVED_AIR : ARRIVED_GROUND);
        if ((flying != null && flying.unplannedTouchdown()) || (steady != null && steady.unplannedTouchdown())) {
            notes.add("不是按进近落的：还没到落点就碰到了地面");
        }
        if (flight != null) notes.addAll(0, flight.notes());
        if (wing != null && !harvested) notes.addAll(0, wing.notes());
        VehicleDriver.Takeoff takeoff = wing == null ? null
                : new VehicleDriver.Takeoff(TypewriterTrial.round(wing.rolled(), 10), wing.liftoffSpeed(), wing.leftGround());
        VehicleDriver.Drove drove = new VehicleDriver.Drove(phases, landing, TypewriterTrial.round(traveled, 10),
                TypewriterTrial.round(maxTilt, 10), arrived, left, parked, parkedCount, flight != null ? "stabilizers" : "keys",
                takeoff, wing == null ? null : wing.goArounds());
        report = new VehicleDriver.Report(request.structureId(), cockpit.seat(), List.of(), cockpit.released(),
                disconnected, String.join("；", notes), drove, wing == null ? Map.of() : wing.flown());
    }

    @Override public VehicleDriver.Report report() {
        return report;
    }

    // 这一趟飞控（或开车）的阶段变化；还没定一趟为空。
    private List<String> transitions() {
        if (wing != null) return wing.transitions();
        if (steady != null) return steady.transitions();
        if (flying != null) return flying.transitions();
        return driving != null ? driving.transitions() : List.of();
    }

    // 飞艇在垂直下降：这时不再按前方地形抬巡航高度。
    private boolean descending() {
        return steady != null ? steady.phase() == StabilizedPilot.Phase.DESCENT
                : flying != null && flying.phase() == AirshipPilot.Phase.DESCENT;
    }

    // 被打断：松开所有键（飞艇会慢慢往下沉，不会悬着加速），回来先核对还接管着，再按现在的样子接着开。
    // 正在就近停或已经停稳的：不用再停了，回来从停下的地方重新定一趟去原来的目的地。
    @Override public void pause() {
        PlayerContext context = services.context().get();
        cockpit.pause(context == null ? null : context.level());
        resetOutputs();
        if (stopping || step == Step.HOLD) replan = true;
        stopping = false;
        stopAimed = false;
        if (step == Step.MOVE || step == Step.PARK || step == Step.HOLD || step == Step.PRIME) {
            step = Step.PREPARE;
            stepStart = Long.MIN_VALUE;
        }
    }

    /**
     * 先到安全的地方再停：开着（在飞、在开）的，飞艇就近找落点快降、车船就地刹住，停稳后坐着等；
     * 还没开起来、已经在停稳确认或交还的（几秒就完）现在就能停。
     */
    @Override public boolean stopSafely() {
        // 飞艇还在地上（刚要起飞）停下就是安全的，现在就能停；只有在空中、车船开着才先就近停。
        if (step != Step.HOLD && (step != Step.MOVE || interruptibility() != Interruptibility.UNSAFE_TO_STOP)) return false;
        stopping = true;
        return true;
    }

    @Override public boolean stoppedSafely() {
        return !stopping || step == Step.HOLD || report != null;
    }

    @Override public void close() {
        cockpit.close();
        resetOutputs();
        if (report == null) {
            notes.add("开到一半被收掉了");
            writeReport();
        }
    }

    @Override public Interruptibility interruptibility() {
        if (step == Step.PREPARE) return cockpit.interruptibility();
        // 在空中、在开着的车船上停下不安全：只让必须立刻处理的事插进来。
        boolean airborne = last != null && !last.grounded();
        if (step == Step.MOVE && (!airship || airborne)) return Interruptibility.UNSAFE_TO_STOP;
        return Interruptibility.WORKING;
    }

    @Override public String describe() {
        return switch (step) {
            case PREPARE -> cockpit.describe();
            case PLAN -> "定航线";
            case PRIME -> "打开飞行稳定器、设速度";
            case MOVE -> (stopping ? "就近停下：" : "") + (wing != null ? "开固定翼（"
                    + wing.phase().name().toLowerCase(Locale.ROOT) + "）" : steady != null ? "用飞行稳定器飞（"
                    + steady.phase().name().toLowerCase(Locale.ROOT) + "）"
                    : airship ? "飞（" + flying.phase().name().toLowerCase(Locale.ROOT) + "）" : stopping ? "刹住" : "开过去");
            case PARK -> "停稳确认";
            case HOLD -> "按要求停稳了，坐在驾驶位上等";
            case DISCONNECT -> cockpit.usesTypewriter() ? "交还无线红石打字机" : "复位控制件";
        };
    }
}
