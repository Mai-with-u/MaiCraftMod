// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.sable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import org.junit.jupiter.api.Test;

/** 讲台遥控器与手持遥控器的命名解析、眼距阈值，以及连续输出 4 刻调法与多台讲台冲突拦截。 */
class ControllerControlsTest {

    private static final BlockPos ORIGIN = new BlockPos(100, 64, 100);

    @Test
    void 讲台单台简写与带坐标写法及多台报错和手持遥控器别名解析() {
        BlockPos one = ORIGIN.offset(0, 1, -1);
        BlockPos two = ORIGIN.offset(2, 1, -1);

        assertEquals("讲台:0,1,-1:上", ControllerControls.lecternName(one, ORIGIN, 0));
        assertEquals("遥控器:跳", ControllerControls.remoteName(4));
        assertTrue(ControllerControls.addressedLectern("讲台:上"));
        assertTrue(ControllerControls.addressedLectern("lectern:0,1,-1:jump"));
        assertTrue(ControllerControls.addressedRemote("遥控器:前"));
        assertTrue(ControllerControls.addressedRemote("linked_controller:sneak"));
        assertFalse(ControllerControls.addressed("打字机:W"));
        assertFalse(ControllerControls.addressed("油门"));

        // 单台简写自动归一化为带坐标规范名。
        ControllerControls.Resolution single = ControllerControls.resolveLectern("讲台：前", ORIGIN, List.of(one));
        assertTrue(single.matched());
        assertEquals(one, single.lectern());
        assertEquals(0, single.button());
        assertEquals("讲台:0,1,-1:上", single.canonical());

        // 多台用简写必须报错并列出所有可选讲台。
        ControllerControls.Resolution multiReject = ControllerControls.resolveLectern("讲台:左", ORIGIN, List.of(two, one));
        assertFalse(multiReject.matched());
        assertTrue(multiReject.problem().contains("讲台:0,1,-1:上") && multiReject.problem().contains("讲台:2,1,-1:上"),
                multiReject.problem());

        // 多台带坐标与英文别名准确命中并归一化。
        ControllerControls.Resolution exact = ControllerControls.resolveLectern("lectern: 2, 1, -1 : jump", ORIGIN,
                List.of(one, two));
        assertTrue(exact.matched());
        assertEquals(two, exact.lectern());
        assertEquals(4, exact.button());
        assertEquals("讲台:2,1,-1:跳", exact.canonical());

        // 手持遥控器六键别名统一归一化为规范中文名。
        ControllerControls.Resolution remote = ControllerControls.resolveRemote("remote：back");
        assertTrue(remote.matched());
        assertNull(remote.lectern());
        assertEquals(1, remote.button());
        assertEquals("遥控器:下", remote.canonical());
    }

    @Test
    void 讲台坐姿与站姿及运行期眼距严格卡在服务端极限内() {
        BlockPos lectern = ORIGIN.offset(0, 1, 0);
        // 紧邻 1 格的座位：坐姿眼位 (0.5, 1.15, 1.5) 距讲台中心 (0.5, 1.5, 0.5) 约 1.06 格 <= 1.65。
        BlockPos closeSeat = ORIGIN.offset(0, 1, 1);
        // 隔 2 格的座位：坐姿眼位距讲台中心约 2.03 格 > 1.65（会被 Create 服务端 1.8 格踢出）。
        BlockPos farSeat = ORIGIN.offset(0, 1, 2);
        assertTrue(ControllerControls.seatCanReachLectern(closeSeat, lectern));
        assertFalse(ControllerControls.seatCanReachLectern(farSeat, lectern));

        // 紧邻 1 格甲板站姿眼位距讲台中心约 1.01 格 <= 1.65，隔 2 格约 2.00 格 > 1.65。
        assertTrue(ControllerControls.standingCanReachLectern(ORIGIN.offset(0, 1, 1), lectern));
        assertFalse(ControllerControls.standingCanReachLectern(ORIGIN.offset(0, 1, 2), lectern));

        // 默认 4.5 格交互距离下，0.4 * 4.5 - 0.05 = 1.75 格。
        Vec3 center = Vec3.atCenterOf(lectern);
        assertTrue(ControllerControls.withinLecternRange(center.add(1.70, 0, 0), center, 4.5));
        assertFalse(ControllerControls.withinLecternRange(center.add(1.76, 0, 0), center, 4.5));
    }

    @Test
    void 连续驾驶需求按4刻一组输出讲台与手持遥控器并拦截同刻多台讲台() {
        BlockPos lecternA = ORIGIN.offset(0, 1, -1);
        BlockPos lecternB = ORIGIN.offset(2, 1, -1);

        // 同时指向两台讲台必须拦截（Create 服务端限一名玩家同刻接管一台讲台）。
        ControllerOutputs.Parsed conflict = ControllerOutputs.parse(
                Map.of("power", "讲台:0,1,-1:上", "lift", "讲台:2,1,-1:跳"), ORIGIN, List.of(lecternA, lecternB));
        assertNotNull(conflict.problem());
        assertTrue(conflict.problem().contains("同一时刻只能接管一台讲台"), conflict.problem());

        // 单台讲台 + 手持遥控器混用解析成功，满量立即按住、半量按 4 刻分组脉冲。
        ControllerOutputs.Parsed ok = ControllerOutputs.parse(
                Map.of("power", "讲台:0,1,-1:上", "yaw_right", "遥控器:右"), ORIGIN, List.of(lecternA));
        assertNull(ok.problem());
        assertEquals(Set.of(lecternA), ok.lecterns());
        assertTrue(ok.usesRemote());

        ControllerOutputs outputs = new ControllerOutputs(ok.bindings());
        ControllerOutputs.Frame f0 = outputs.tick(0, new PilotCommand(1.0, 0.0, 0.5, false), false);
        assertEquals(Set.of(0), f0.lecterns().get(lecternA), "满动力立即按住讲台上键");
        assertTrue(f0.remote().isEmpty(), "0.5 转向第一组累计 0.5 暂不按");

        ControllerOutputs.Frame f4 = outputs.tick(4, new PilotCommand(1.0, 0.0, 0.5, false), false);
        assertEquals(Set.of(0), f4.lecterns().get(lecternA));
        assertEquals(Set.of(3), f4.remote(), "第二组累计满 1.0 按住遥控器右键");

        ControllerOutputs.Frame zero = outputs.tick(8, new PilotCommand(0.0, 0.0, 0.0, false), false);
        assertTrue(zero.isEmpty(), "需求归零时全部松开");
    }

    @Test
    void 多把随身遥控器只选命中本船最多的单把并按机械动力规则判生效手位() {
        SimulatedParts.KeyLink k0 = new SimulatedParts.KeyLink(0, "minecraft:iron_ingot", "minecraft:redstone", List.of(ORIGIN));
        SimulatedParts.KeyLink k1 = new SimulatedParts.KeyLink(1, "minecraft:gold_ingot", "minecraft:redstone", List.of(ORIGIN));
        SimulatedParts.KeyLink k2 = new SimulatedParts.KeyLink(2, "minecraft:copper_ingot", "minecraft:redstone", List.of(ORIGIN));
        SimulatedParts.KeyLink k4 = new SimulatedParts.KeyLink(4, "minecraft:diamond", "minecraft:redstone", List.of(ORIGIN));

        // 1. 主手拿着无关遥控器（0 命中），副手（槽 40）拿着本船遥控器：选中副手槽 40，但因主手遮蔽副手 activeInHand=false（需切手）。
        Optional<SimulatedParts.RemoteMatch> offhandShadowed = SimulatedParts.selectBestRemote(0, true,
                List.of(new SimulatedParts.RemoteCandidate(SimulatedParts.OFFHAND_SLOT, List.of(k0, k1))));
        assertTrue(offhandShadowed.isPresent());
        assertEquals(SimulatedParts.OFFHAND_SLOT, offhandShadowed.get().slot());
        assertFalse(offhandShadowed.get().activeInHand(), "主手拿无关遥控器时会遮蔽副手，必须判为未生效");

        // 2. 主手拿剑（非遥控器），副手（槽 40）拿着本船遥控器：直接生效无需切手。
        Optional<SimulatedParts.RemoteMatch> offhandActive = SimulatedParts.selectBestRemote(0, false,
                List.of(new SimulatedParts.RemoteCandidate(SimulatedParts.OFFHAND_SLOT, List.of(k0, k1))));
        assertTrue(offhandActive.isPresent());
        assertTrue(offhandActive.get().activeInHand(), "主手非遥控器时副手本船遥控器直接生效");

        // 3. 背包两把都命中本船：只选命中键最多的单把（槽 12 命中 3 键 > 槽 15 命中 1 键），绝不跨两把拼入 k4。
        Optional<SimulatedParts.RemoteMatch> bestSingle = SimulatedParts.selectBestRemote(0, false,
                List.of(new SimulatedParts.RemoteCandidate(15, List.of(k4)),
                        new SimulatedParts.RemoteCandidate(12, List.of(k0, k1, k2))));
        assertTrue(bestSingle.isPresent());
        assertEquals(12, bestSingle.get().slot());
        assertFalse(bestSingle.get().activeInHand());
        assertEquals(List.of(k0, k1, k2), bestSingle.get().links(), "绝不把槽 15 的 k4 拼进槽 12");
    }
}
