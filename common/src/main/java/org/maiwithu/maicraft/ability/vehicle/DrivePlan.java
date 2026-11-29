// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.vehicle;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.ability.vehicle.api.StabilizedPlan;
import org.maiwithu.maicraft.ability.vehicle.api.VehicleControls;
import org.maiwithu.maicraft.ability.vehicle.spi.FlightStabilizers;
import org.maiwithu.maicraft.ability.vehicle.spi.VehicleDriver;
import org.maiwithu.maicraft.ability.vehicle.spi.VehicleReader;
import org.maiwithu.maicraft.behavior.permission.ReadsRememberedPlaces;
import org.maiwithu.maicraft.behavior.travel.planning.LandmarkResolver;
import org.maiwithu.maicraft.behavior.travel.planning.ReadsSeenTargets;
import org.maiwithu.maicraft.kernel.goal.Target;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Problem;

/**
 * 开到某处之前要落实的两件事（纯函数）：去哪——坐标、记过的地点、往东南西北哪边开多远；
 * 能不能开——操纵表缺必需角色就开不了（如实说缺哪个，这是事实，不是猜设计好不好），车头没定也开不了；
 * 能开就把操纵表收成"角色 → 输入"，同一角色有几个输入时按 LLM 定的、试过的、推出来的先后挑一个。
 * 装了能用的飞行稳定器时改用它开（设目标高度 + 给方向），这时不查升力、转向和车头。
 */
final class DrivePlan {

    /** 开车用得上的角色：固定翼另用抬头低头、左右横滚。 */
    static final Set<String> DRIVING = Set.of("power", "reverse", "brake", "lift", "descend",
            "yaw_left", "yaw_right", "steer_left", "steer_right", "pitch_up", "pitch_down", "roll_left", "roll_right");

    /**
     * 去哪。
     *
     * @param at          目的地（世界坐标）；说不清为 null
     * @param heightKnown 高度核实过
     * @param problem     说不清时为什么；说清了为 null
     */
    record Destination(Vec3 at, boolean heightKnown, Problem problem) {}

    private DrivePlan() {}

    /**
     * @param seen 此刻看得见的告示牌从这里读：地点名没记过时按牌子认地方
     * @param feet 角色此刻脚下：坐标没给 y、按方向开多远都从这里算
     */
    static Destination destination(Target target, ReadsRememberedPlaces places, ReadsSeenTargets seen, BlockPos feet) {
        if (target instanceof Target.Position position) {
            boolean known = position.y() != null;
            return new Destination(new Vec3(position.x() + 0.5, known ? position.y() : feet.getY(), position.z() + 0.5),
                    known, null);
        }
        if (target instanceof Target.Landmark landmark) {
            // 地点名：记过的地点优先，没记过认附近唯一写着它的告示牌，开到牌子那一格；都落不了就说清为什么。
            var located = LandmarkResolver.resolve(landmark.name(), places, seen::signs);
            if (located instanceof LandmarkResolver.Resolution.Missing missing) {
                return new Destination(null, false, Problem.of(Problem.Kind.NOT_FOUND,
                        missing.reason(), missing.suggestionOr("改用坐标")));
            }
            WorldPosition place = ((LandmarkResolver.Resolution.Found) located).position();
            return new Destination(new Vec3(place.x() + 0.5, place.y(), place.z() + 0.5), true, null);
        }
        if (target instanceof Target.Direction direction) {
            int[] step = switch (direction.toward()) {
                case NORTH -> new int[]{0, -1};
                case SOUTH -> new int[]{0, 1};
                case WEST -> new int[]{-1, 0};
                case EAST -> new int[]{1, 0};
                default -> null;
            };
            if (step == null) {
                return new Destination(null, false, Problem.of(Problem.Kind.INVALID_PARAMETER,
                        "开载具时方向写东南西北（north / south / east / west），前后左右说不清是按人还是按车"));
            }
            return new Destination(new Vec3(feet.getX() + 0.5 + step[0] * direction.distance(), feet.getY(),
                    feet.getZ() + 0.5 + step[1] * direction.distance()), false, null);
        }
        return new Destination(null, false, Problem.of(Problem.Kind.INVALID_PARAMETER,
                "drive 要给 target：坐标、记过的地点，或往东南西北哪边开多远"));
    }

    /** 开不了的原因：缺必需角色、车头没定；能开为 null。 */
    static Problem notReady(VehicleControls.ControlMap map) {
        if (!map.missing().isEmpty()) {
            return Problem.of(Problem.Kind.NOT_POSSIBLE_HERE, "开这辆还缺：" + String.join("、", map.missing()),
                    "先 vehicle_drive(operation=test) 试按认角色，或 machine_configure 对这个 s# 定角色");
        }
        if (map.forward().isEmpty()) {
            return Problem.of(Problem.Kind.NOT_POSSIBLE_HERE, "车头朝哪还不知道",
                    "试按一下动力键（平着挪的那个方向就当车头），或 machine_configure 写 forward");
        }
        return null;
    }

    /**
     * 用不用飞行稳定器开。
     *
     * @param stabilized 能用就是开法；照旧按键开为 null
     * @param why        装着稳定器却用不上时为什么；没装、能用都是空串
     */
    record Steering(VehicleDriver.Stabilized stabilized, String why) {}

    /** 第一个读得到这辆稳定器的办法来读，计划说能走就给开法；没装、读不到照旧按键，装了用不上带上为什么。 */
    static Steering steering(List<FlightStabilizers> stabilizers, String structureId, VehicleReader.View view) {
        for (FlightStabilizers reader : stabilizers) {
            Optional<FlightStabilizers.Setup> setup = reader.read(structureId);
            if (setup.isEmpty()) continue;
            StabilizedPlan.Plan plan = StabilizedPlan.of(view.kind(), view.controls(), setup.get());
            if (!plan.ready()) return new Steering(null, setup.get().stabilizers().isEmpty() ? "" : plan.why());
            return new Steering(new VehicleDriver.Stabilized(reader, plan.directions(), plan.altitudeHolds(),
                    plan.switchOn(), plan.slowCouplers()), "");
        }
        return new Steering(null, "");
    }

    /** 开不了的原因：用飞行稳定器开时没有；照旧按键开时查操纵表，装着稳定器却用不上的也一并说。 */
    static Problem notReady(VehicleControls.ControlMap map, Steering steering) {
        if (steering.stabilized() != null) return null;
        Problem problem = notReady(map);
        if (problem == null || steering.why().isEmpty()) return problem;
        return Problem.of(problem.kind(), problem.message() + "；飞行稳定器也用不上：" + steering.why(), problem.suggestion());
    }

    /** 收集该结构上飞控红石代理监听的非空无线频率，透传给载具读取与上船以识别纯遥控器+代理内置频道。 */
    static Set<String> proxyFrequencies(List<FlightStabilizers> stabilizers, String structureId) {
        if (stabilizers == null || stabilizers.isEmpty() || structureId == null || structureId.isEmpty()) {
            return Set.of();
        }
        Set<String> found = new LinkedHashSet<>();
        for (FlightStabilizers reader : stabilizers) {
            Optional<FlightStabilizers.Setup> setup = reader.read(structureId);
            if (setup.isEmpty()) continue;
            for (FlightStabilizers.ProxyInput input : setup.get().inputs()) {
                if (!input.frequency().isEmpty()) found.add(input.frequency());
            }
            break;
        }
        return Set.copyOf(found);
    }

    /** 操纵表收成"角色 → 输入"：同一角色按 LLM 定的、试过的、推出来的先后挑第一个。 */
    static Map<String, String> roles(VehicleControls.ControlMap map) {
        Map<String, String> roles = new LinkedHashMap<>();
        for (String source : List.of(VehicleControls.ASSIGNED, VehicleControls.TESTED, VehicleControls.INFERRED)) {
            for (VehicleControls.Entry entry : map.entries()) {
                if (entry.source().equals(source) && DRIVING.contains(entry.role())) {
                    roles.putIfAbsent(entry.role(), entry.control());
                }
            }
        }
        return roles;
    }
}
