// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.sable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.ability.vehicle.spi.FlightStabilizers;
import org.maiwithu.maicraft.ability.vehicle.spi.VehicleDriver;

/**
 * 用飞行稳定器开飞艇手上那一半（替身稳定器）：船底高度换成转动点高度设进高度稳定器，读回是自己设的才算收下，
 * 60 刻没收下照实停；差不到半格、隔不够 10 刻不重设；开之前打开没开的、给耦合器设速度并读回；够不着的稳定器说离多远；
 * 水平速度按耦合器的最大速度折成四个方向的键，超了两根轴一起缩。
 */
class StabilizedFlightTest {

    private static final BlockPos HOLD = new BlockPos(0, 0, 0);
    private static final BlockPos ATTITUDE = new BlockPos(1, 0, 0);
    private static final BlockPos COUPLER = new BlockPos(2, 0, 0);

    /** 替身稳定器：记下设过的目标高度；accepts 为假时服务器像没收到一样，读回的还是原来的样子。 */
    private static final class Fake implements FlightStabilizers {
        final boolean accepts;
        final List<Double> targets = new ArrayList<>();
        String mode = "hold_current";
        double target = 64;
        boolean attitudeOn;
        double speed;
        double maxXPos;
        double maxXNeg;
        double maxYPos;
        double maxYNeg;
        double maxZPos;
        double maxZNeg;

        Fake(boolean accepts) {
            this.accepts = accepts;
        }

        Fake speeds(double xPos, double xNeg, double yPos, double yNeg, double zPos, double zNeg) {
            this.maxXPos = xPos;
            this.maxXNeg = xNeg;
            this.maxYPos = yPos;
            this.maxYNeg = yNeg;
            this.maxZPos = zPos;
            this.maxZNeg = zNeg;
            return this;
        }

        @Override public Optional<Setup> read(String structureId) {
            return Optional.of(new Setup(List.of(
                    new Stabilizer(ALTITUDE_HOLD, HOLD, true, true, OUTPUT_DIRECT, mode, target, 70, 0, 0, 0),
                    new Stabilizer(ATTITUDE_HOLD, ATTITUDE, attitudeOn, true, OUTPUT_DIRECT, "level", Double.NaN, Double.NaN, 0, 0, 0),
                    new Stabilizer(VELOCITY_COUPLER, COUPLER, true, true, OUTPUT_DIRECT, "", Double.NaN, Double.NaN,
                            maxXPos, maxXNeg, maxYPos, maxYNeg, maxZPos, maxZNeg)),
                    List.of(), true, ""));
        }

        @Override public boolean holdAltitude(String structureId, BlockPos local, double y) {
            targets.add(y);
            if (accepts) {
                mode = "hold_set";
                target = y;
            }
            return true;
        }

        @Override public boolean switchOn(String structureId, BlockPos local) {
            if (accepts) attitudeOn = true;
            return true;
        }

        @Override public boolean setHorizontalSpeed(String structureId, BlockPos local, double value) {
            if (accepts) {
                speed = value;
                if (maxXPos <= 0) maxXPos = value;
                if (maxXNeg <= 0) maxXNeg = value;
                if (maxZPos <= 0) maxZPos = value;
                if (maxZNeg <= 0) maxZNeg = value;
            }
            return true;
        }
    }

    private static VehicleDriver.Stabilized plan(Fake fake) {
        return new VehicleDriver.Stabilized(fake, Map.of("+x", "打字机:D", "-x", "打字机:A", "+z", "打字机:W", "-z", "打字机:S"),
                List.of(HOLD), List.of(ATTITUDE), List.of(COUPLER));
    }

    /** 一艘没转的船：转动点在世界 (0.5, 72, 0.5)，船底 y=70（转动点比船底高 2 格）。 */
    private static SableStructures.Structure ship() {
        SableStructures.Pose pose = new SableStructures.Pose(new Vec3(0.5, 72, 0.5), new double[]{0, 0, 0, 1},
                new Vec3(0.5, 2, 0.5), new Vec3(1, 1, 1));
        return new SableStructures.Structure("ship", "", new AABB(-2, 70, -2, 3, 74, 3), pose, pose, BlockPos.ZERO,
                new BlockPos(2, 4, 2), true, BlockPos.ZERO);
    }

    private static StabilizedFlight flight(Fake fake) {
        return new StabilizedFlight("ship", plan(fake), Map.of("+x", 1, "-x", 2, "+z", 3, "-z", 4));
    }

    @Test
    void 船底高度换成转动点高度设下去_读回是自己设的才算收下() {
        Fake fake = new Fake(true);
        StabilizedFlight flight = flight(fake);
        flight.fly(0, new StabilizedPilot.Command(80, 0, 0), ship());
        assertEquals(List.of(82.0), fake.targets, "转动点比船底高 2 格");
        flight.fly(5, new StabilizedPilot.Command(80.3, 0, 0), ship());
        assertEquals(1, fake.targets.size(), "差不到半格不重设");
        flight.fly(6, new StabilizedPilot.Command(85, 0, 0), ship());
        assertEquals(1, fake.targets.size(), "隔不够 10 刻不重设");
        for (long tick = 10; tick <= 200; tick++) flight.fly(tick, new StabilizedPilot.Command(85, 0, 0), ship());
        assertEquals(List.of(82.0, 87.0), fake.targets);
        assertNull(flight.problem(), "读回的目标就是设下去的");
    }

    @Test
    void 高度稳定器不收目标就照实停() {
        Fake fake = new Fake(false);
        StabilizedFlight flight = flight(fake);
        for (long tick = 0; tick <= StabilizedFlight.CONFIRM_TICKS + 20; tick++) {
            flight.fly(tick, new StabilizedPilot.Command(80, 0, 0), ship());
        }
        assertNotNull(flight.problem());
        assertTrue(flight.problem().contains("没收下目标高度"), flight.problem());
    }

    @Test
    void 开之前打开没开的_设上速度_读回对了才走() {
        Fake fake = new Fake(true);
        StabilizedFlight flight = flight(fake);
        assertEquals("", flight.prime(0));
        assertEquals(StabilizedFlight.SPEED, fake.speed);
        assertEquals(List.of("打开了 1 个没开的稳定器", "线速度耦合器有水平方向最大速度 ≤ 0，补设成每秒 6 格"), flight.notes());

        StabilizedFlight ignored = flight(new Fake(false));
        assertNull(ignored.prime(0), "还在等读回");
        String why = ignored.prime(StabilizedFlight.CONFIRM_TICKS);
        assertEquals("打开稳定器、设线速度耦合器的速度后 3 秒读回还没变", why);
    }

    @Test
    void 坐着够不着的稳定器说离多远() {
        Fake fake = new Fake(true);
        VehicleDriver.Stabilized far = new VehicleDriver.Stabilized(fake, Map.of(), List.of(new BlockPos(0, 2, 12)),
                List.of(), List.of());
        String why = StabilizedFlight.outOfReach(far, ship(), new Vec3(0.5, 73, 0.5));
        assertNotNull(why);
        assertTrue(why.startsWith("高度稳定器离驾驶位 12"), why);
        assertNull(StabilizedFlight.outOfReach(plan(fake), ship(), new Vec3(0.5, 73, 0.5)));
    }

    @Test
    void 水平速度按耦合器的最大速度折成四个方向的键() {
        Map<String, Double> slow = StabilizedFlight.demands(3, -4, 6, 6);
        assertEquals(0.5, slow.get("+x"), 1e-9);
        assertEquals(4 / 6.0, slow.get("-z"), 1e-9);
        Map<String, Double> fast = StabilizedFlight.demands(12, 6, 6, 6);
        assertEquals(1.0, fast.get("+x"), 1e-9, "超了两根轴一起缩，保住方向");
        assertEquals(0.5, fast.get("+z"), 1e-9);
        assertEquals(0.0, StabilizedFlight.demands(0, 5, 6, 0).get("+z"), 1e-9, "那根轴最大速度是 0 就不按");
    }

    @Test
    void 非对称四方向最大速度各自折算按键占比() {
        // +x 上限 8、-x 上限 4、+z 上限 6、-z 上限 4：正负方向按各自上限折算。
        Map<String, Double> positive = StabilizedFlight.demands(4, -2, 8, 4, 6, 4);
        assertEquals(0.5, positive.get("+x"), 1e-9);
        assertEquals(0.5, positive.get("-z"), 1e-9);

        // -x 请求 6 超过上限 4（占比 1.5），两根轴按同一倍率缩放保住方向。
        Map<String, Double> scaled = StabilizedFlight.demands(-6, 3, 8, 4, 6, 4);
        assertEquals(1.0, scaled.get("-x"), 1e-9);
        assertEquals(1 / 3.0, scaled.get("+z"), 1e-9);

        // 只有 -x 上限为 0 时，请求 -x 不按，+z 照常按。
        Map<String, Double> blocked = StabilizedFlight.demands(-3, 2, 6, 0, 4, 4);
        assertEquals(0.0, blocked.get("-x"), 1e-9);
        assertEquals(0.5, blocked.get("+z"), 1e-9);
    }

    @Test
    void 飞行时按耦合器正负四个方向各自上限折算按键并保留已设正值() {
        // 仅 -x 为 0 时，开前补设只填 -x，保留玩家已经设好的其他方向正值与竖轴上限。
        Fake primeFake = new Fake(true).speeds(8, 0, 3, 2, 6, 5);
        StabilizedFlight primed = flight(primeFake);
        assertEquals("", primed.prime(0));
        assertEquals(8.0, primeFake.maxXPos, 1e-9);
        assertEquals(StabilizedFlight.SPEED, primeFake.maxXNeg, 1e-9);
        assertEquals(3.0, primeFake.maxYPos, 1e-9);
        assertEquals(2.0, primeFake.maxYNeg, 1e-9);
        assertEquals(6.0, primeFake.maxZPos, 1e-9);
        assertEquals(5.0, primeFake.maxZNeg, 1e-9);

        // 飞行时 +x 上限 8、-x 上限 2：同样请求每秒 2 格，沿 -x 是满量立刻按住，沿 +x 仅 1/4 占比延后累计。
        Fake flyNegFake = new Fake(true).speeds(8, 2, 0, 0, 6, 6);
        StabilizedFlight flyNeg = flight(flyNegFake);
        Set<Integer> negKeys = flyNeg.fly(0, new StabilizedPilot.Command(80, -2, 0), ship());
        assertTrue(negKeys.contains(2), "-x 上限为 2 时请求 -2 应满量按住 -x 键");

        Fake flyPosFake = new Fake(true).speeds(8, 2, 0, 0, 6, 6);
        StabilizedFlight flyPos = flight(flyPosFake);
        assertFalse(flyPos.fly(0, new StabilizedPilot.Command(80, 2, 0), ship()).contains(1),
                "+x 上限为 8 时请求 +2 仅占 1/4，第一组不按");
        assertFalse(flyPos.fly(4, new StabilizedPilot.Command(80, 2, 0), ship()).contains(1));
        assertFalse(flyPos.fly(8, new StabilizedPilot.Command(80, 2, 0), ship()).contains(1));
        assertTrue(flyPos.fly(12, new StabilizedPilot.Command(80, 2, 0), ship()).contains(1),
                "+x 累计四组达到满额后才按住一次 +x 键");
    }

    @Test
    void 讲台与手持遥控器驱动飞行稳定器四个方向并支持清空累加器() {
        BlockPos lectern = new BlockPos(0, 1, -1);
        Fake fake = new Fake(true).speeds(6, 6, 0, 0, 6, 6);
        VehicleDriver.Stabilized plan = new VehicleDriver.Stabilized(fake,
                Map.of("+x", "讲台:0,1,-1:右", "-x", "讲台:0,1,-1:左", "+z", "遥控器:上", "-z", "遥控器:下"),
                List.of(HOLD), List.of(ATTITUDE), List.of(COUPLER));
        StabilizedFlight flight = new StabilizedFlight("ship", plan, Map.of(), Map.of(
                "+x", new ControllerControls.Binding(lectern, 3),
                "-x", new ControllerControls.Binding(lectern, 2),
                "+z", new ControllerControls.Binding(null, 0),
                "-z", new ControllerControls.Binding(null, 1)));
        assertTrue(flight.fly(0, new StabilizedPilot.Command(80, 6, 6), ship()).isEmpty());
        assertEquals(Set.of(3), flight.controllers().lecterns().get(lectern), "+x 满速应按住讲台右键");
        assertEquals(Set.of(0), flight.controllers().remote(), "+z 满速应按住手持遥控器上键");
        flight.resetControllers();
        assertTrue(flight.controllers().isEmpty(), "resetControllers 后应清空本刻输出");
    }
}
