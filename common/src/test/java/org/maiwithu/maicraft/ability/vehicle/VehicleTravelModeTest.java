// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.vehicle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import net.minecraft.core.BlockPos;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.maiwithu.maicraft.ability.vehicle.api.VehicleControls;
import org.maiwithu.maicraft.ability.vehicle.spi.FlightStabilizers;
import org.maiwithu.maicraft.ability.vehicle.spi.VehicleDriver;
import org.maiwithu.maicraft.ability.vehicle.spi.VehicleReader;
import org.maiwithu.maicraft.behavior.travel.spi.OfferSink;
import org.maiwithu.maicraft.behavior.travel.spi.TravelSegment;
import org.maiwithu.maicraft.behavior.travel.spi.TravelOffer;
import org.maiwithu.maicraft.behavior.travel.spi.TravelRequest;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 开自己的载具去：没指定 via=vehicle 不出报价；不知道开哪辆、操纵表不齐都答不出并写明；齐了给报价；
 * 这一段开到了算做完，半路停下以卡住结束让行程接着规划。
 */
class VehicleTravelModeTest {

    @TempDir
    Path folder;

    /** 一辆站在上面的替身飞艇：回路推出动力、升力，转向未定。 */
    private static final VehicleReader ABOARD = new VehicleReader() {
        @Override public Optional<View> read(String structureId) {
            return Optional.of(new View(structureId, "", "airship", true, List.of(), List.of(
                    new Input("打字机:W", "a + b", 1, List.of(), "power", ""),
                    new Input("打字机:空格", "a + c", 1, List.of(), "lift", "")),
                    new State(false, 0, 0, 0, 0, "grounded", "self"), ""));
        }

        @Override public Optional<String> carrying() {
            return Optional.of("ship-uuid");
        }
    };

    /** 一个替身驾驶办法：够得着驾驶位，开一次按给定的到没到。 */
    private static VehicleDriver driver(boolean arrives) {
        return driver(arrives, arrives);
    }

    /** 到达与停稳分开摆：到了没停稳也不能算这一段做完。 */
    private static VehicleDriver driver(boolean arrives, boolean parked) {
        return new VehicleDriver() {
            @Override public Optional<WorldPosition> boardAt(String structureId) { return Optional.empty(); }
            @Override public Optional<Run> test(TestRequest request) { return Optional.empty(); }
            @Override public Optional<Run> drive(DriveRequest request) {
                Report report = new Report(request.structureId(), "坐在驾驶座上", List.of(), true, true, "",
                        new Drove(List.of(), "", 200, 3, arrives, arrives ? 2 : 80, parked, 20));
                return Optional.of(new Run() {
                    @Override public Report report() { return report; }
                    @Override public ActionStatus tick(TickContext context) {
                        return ActionStatus.done();
                    }
                    @Override public String describe() { return "开"; }
                });
            }
        };
    }

    private VehicleControls controls() {
        return new VehicleControls(new DocumentStore(folder.resolve("world.db")), "w");
    }

    private static TravelRequest request(String via, Map<String, String> options) {
        return new TravelRequest(new BlockPos(0, 64, 0), new BlockPos(300, 64, 0), "minecraft:overworld", 2,
                Permissions.DEFAULT, options, via);
    }

    /** 收报价的替身：记下报价或拒绝的原因。 */
    private static final class Answers implements OfferSink {
        final List<TravelOffer> offers = new ArrayList<>();
        final List<String> declined = new ArrayList<>();

        @Override public void offer(TravelOffer offer) { offers.add(offer); }
        @Override public void decline(Problem.Kind kind, String reason) { declined.add(kind + " " + reason); }
    }

    @Test
    void 没指定开载具不出报价_操纵表不齐答不出() {
        VehicleTravelMode mode = new VehicleTravelMode(List.of(driver(true)), List.of(ABOARD), controls(), id -> Optional.empty(), List.of());
        Answers quiet = new Answers();
        mode.offer(request(null, Map.of()), quiet);
        assertTrue(quiet.offers.isEmpty());
        Answers missing = new Answers();
        mode.offer(request("vehicle", Map.of()), missing);
        assertTrue(missing.offers.isEmpty());
        assertTrue(missing.declined.getFirst().contains("偏航"), missing.declined.toString());
        Answers gone = new Answers();
        mode.offer(request("vehicle", Map.of("vehicle", "s9")), gone);
        assertTrue(gone.declined.getFirst().startsWith("NOT_FOUND"), gone.declined.toString());
    }

    @Test
    void 齐了给报价_开到了这一段做完_半路停下以卡住结束() {
        VehicleControls controls = controls();
        controls.assign("ship-uuid", Map.of("打字机:A", "yaw_left"), "+z");
        VehicleTravelMode mode = new VehicleTravelMode(List.of(driver(true)), List.of(ABOARD), controls, id -> Optional.empty(), List.of());
        Answers answers = new Answers();
        TravelRequest request = request("vehicle", Map.of());
        mode.offer(request, answers);
        TravelOffer offer = answers.offers.getFirst();
        assertEquals("vehicle", offer.via().name());
        assertTrue(offer.estimatedTicks() > 0);
        TravelSegment segment = mode.start(request, offer);
        assertInstanceOf(ActionStatus.Done.class, segment.tick(null), "够得着驾驶位就直接开，开到了算做完");
        assertTrue(segment.summary().contains("开到了"), segment.summary());

        VehicleTravelMode stopsShort = new VehicleTravelMode(List.of(driver(false)), List.of(ABOARD), controls, id -> Optional.empty(), List.of());
        TravelSegment stopped = stopsShort.start(request, offer);
        ActionStatus status = stopped.tick(null);
        ActionStatus.Failed failed = assertInstanceOf(ActionStatus.Failed.class, status);
        assertEquals(Problem.Kind.STUCK, failed.problem().kind());
        assertTrue(failed.problem().message().contains("80"), failed.problem().message());
    }

    @Test
    void 开到了但没停稳不算这一段做完() {
        VehicleControls controls = controls();
        controls.assign("ship-uuid", Map.of("打字机:A", "yaw_left"), "+z");
        VehicleTravelMode mode = new VehicleTravelMode(List.of(driver(true, false)), List.of(ABOARD), controls,
                id -> Optional.empty(), List.of());
        Answers answers = new Answers();
        TravelRequest request = request("vehicle", Map.of());
        mode.offer(request, answers);
        TravelSegment segment = mode.start(request, answers.offers.getFirst());
        ActionStatus status = segment.tick(null);
        ActionStatus.Failed failed = assertInstanceOf(ActionStatus.Failed.class, status,
                "到达但未停稳不能提前宣告这一段完成");
        assertEquals(Problem.Kind.STUCK, failed.problem().kind());
        assertTrue(failed.problem().message().contains("停稳"), failed.problem().message());
    }

    @Test
    void 纯手持遥控器绑定飞控代理频道时_行程报价与上船全链路透传代理频率() {
        List<Set<String>> readFreqs = new ArrayList<>();
        List<Set<String>> boardFreqs = new ArrayList<>();
        BlockPos coupler = new BlockPos(2, 0, 0);
        FlightStabilizers.Setup setup = new FlightStabilizers.Setup(
                List.of(new FlightStabilizers.Stabilizer(FlightStabilizers.ALTITUDE_HOLD, BlockPos.ZERO, true, true,
                                FlightStabilizers.OUTPUT_DIRECT, "hold_set", 70, 70, 0, 0, 0),
                        new FlightStabilizers.Stabilizer(FlightStabilizers.ATTITUDE_HOLD, new BlockPos(1, 0, 0), true, true,
                                FlightStabilizers.OUTPUT_DIRECT, "level", Double.NaN, Double.NaN, 0, 0, 0),
                        new FlightStabilizers.Stabilizer(FlightStabilizers.VELOCITY_COUPLER, coupler, true, true,
                                FlightStabilizers.OUTPUT_DIRECT, "", Double.NaN, Double.NaN, 6, 0, 6)),
                List.of(new FlightStabilizers.ProxyInput("f + 1", FlightStabilizers.VELOCITY_COUPLER, coupler, "body_vz_pos"),
                        new FlightStabilizers.ProxyInput("f + 2", FlightStabilizers.VELOCITY_COUPLER, coupler, "body_vz_neg"),
                        new FlightStabilizers.ProxyInput("f + 3", FlightStabilizers.VELOCITY_COUPLER, coupler, "body_vx_pos"),
                        new FlightStabilizers.ProxyInput("f + 4", FlightStabilizers.VELOCITY_COUPLER, coupler, "body_vx_neg")),
                true, "");
        FlightStabilizers stab = new FlightStabilizers() {
            @Override public Optional<Setup> read(String structureId) { return Optional.of(setup); }
            @Override public boolean holdAltitude(String structureId, BlockPos local, double y) { return true; }
            @Override public boolean switchOn(String structureId, BlockPos local) { return true; }
            @Override public boolean setHorizontalSpeed(String structureId, BlockPos local, double speed) { return true; }
        };
        VehicleReader remoteOnlyReader = new VehicleReader() {
            @Override public Optional<View> read(String structureId) {
                return read(structureId, Set.of());
            }
            @Override public Optional<View> read(String structureId, Set<String> extraFrequencies) {
                readFreqs.add(Set.copyOf(extraFrequencies));
                // 仅当收到代理频率时才能认出随身遥控器与 airship，验证没有漏传。
                if (!extraFrequencies.contains("f + 1")) return Optional.empty();
                return Optional.of(new View(structureId, "", "airship", true, List.of(), List.of(
                        new Input("遥控器:上", "f + 1", 0, List.of(), "unknown", ""),
                        new Input("遥控器:下", "f + 2", 0, List.of(), "unknown", ""),
                        new Input("遥控器:右", "f + 3", 0, List.of(), "unknown", ""),
                        new Input("遥控器:左", "f + 4", 0, List.of(), "unknown", "")),
                        new State(false, 0, 0, 0, 0, "grounded", ""), ""));
            }
            @Override public Optional<String> carrying() { return Optional.of("ship-uuid"); }
        };
        VehicleDriver spyDriver = new VehicleDriver() {
            @Override public Optional<WorldPosition> boardAt(String structureId) { return Optional.empty(); }
            @Override public Optional<Action> board(String structureId, Permissions permissions,
                    Collection<String> controls, Set<String> extraFrequencies) {
                boardFreqs.add(Set.copyOf(extraFrequencies));
                return Optional.empty();
            }
            @Override public Optional<Run> test(TestRequest request) { return Optional.empty(); }
            @Override public Optional<Run> drive(DriveRequest request) {
                Report report = new Report(request.structureId(), "坐在驾驶座上", List.of(), true, true, "",
                        new Drove(List.of(), "", 100, 1, true, 1, true, 20));
                return Optional.of(new Run() {
                    @Override public Report report() { return report; }
                    @Override public ActionStatus tick(TickContext context) { return ActionStatus.done(); }
                    @Override public String describe() { return "开"; }
                });
            }
        };
        VehicleTravelMode mode = new VehicleTravelMode(List.of(spyDriver), List.of(remoteOnlyReader), controls(),
                id -> Optional.empty(), List.of(stab));
        Answers answers = new Answers();
        TravelRequest req = request("vehicle", Map.of());
        mode.offer(req, answers);
        assertEquals(1, answers.offers.size(), "收到代理频率后应正常出报价：" + answers.declined);
        TravelSegment segment = mode.start(req, answers.offers.getFirst());
        assertInstanceOf(ActionStatus.Done.class, segment.tick(null));
        assertEquals(Set.of("f + 1", "f + 2", "f + 3", "f + 4"), readFreqs.getFirst());
        assertEquals(Set.of("f + 1", "f + 2", "f + 3", "f + 4"), boardFreqs.getFirst());
    }
}
