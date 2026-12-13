// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.compat.mekanism;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.server.ServerOperationRegistry;
import org.maiwithu.maicraft.server.compat.ServerCompatRegistry;

/** 通用机械的服务端联动入口：登记只读操作 mekanism.network 与 mekanism.machine，回答的字段名与客户端读的一致。 */
class MekanismServerCompatTest {

    @Test
    void 登记只读操作mekanism点network与mekanism点machine() {
        ServerOperationRegistry operations = new ServerOperationRegistry();
        new ServerCompatRegistry(operations).add(new MekanismServerCompat((level, at) -> Optional.empty(),
                (level, at) -> Optional.empty()));
        assertTrue(operations.registered(MekanismServerCompat.OPERATION));
        assertTrue(operations.registered(MekanismServerCompat.MACHINE_OPERATION));
    }

    @Test
    void 能量网写存量上限与单位_没有流量与装的是什么() {
        JsonObject answer = MekanismServerCompat.json(new MekanismNetworkReads.PipeNetwork("5f1c", "energy", 14, 3,
                Optional.of(new MekanismNetworkReads.Stock("", 6_400, 24_000, -1, "FE"))));
        assertTrue(answer.get("found").getAsBoolean());
        assertEquals("5f1c", answer.get("network").getAsString());
        assertEquals("energy", answer.get("medium").getAsString());
        assertEquals(14, answer.get("pipes").getAsInt());
        assertEquals(3, answer.get("machines").getAsInt());
        assertEquals(6_400L, answer.get("energy_stored").getAsLong());
        assertEquals(24_000L, answer.get("energy_max").getAsLong());
        assertEquals("FE", answer.get("energy_unit").getAsString());
        assertFalse(answer.has("energy_flow"));
        assertFalse(answer.has("energy"));
    }

    @Test
    void 流体网写装的是什么与上一刻送出多少() {
        JsonObject answer = MekanismServerCompat.json(new MekanismNetworkReads.PipeNetwork("9a0b", "fluid", 6, 2,
                Optional.of(new MekanismNetworkReads.Stock("minecraft:water", 1_500, 6_000, 250, "mB"))));
        assertEquals("minecraft:water", answer.get("fluid").getAsString());
        assertEquals(1_500L, answer.get("fluid_stored").getAsLong());
        assertEquals(6_000L, answer.get("fluid_max").getAsLong());
        assertEquals(250L, answer.get("fluid_flow").getAsLong());
        assertEquals("mB", answer.get("fluid_unit").getAsString());
    }

    @Test
    void 空的化学品网不写装的是什么_存量照写零() {
        JsonObject answer = MekanismServerCompat.json(new MekanismNetworkReads.PipeNetwork("77cc", "chemical", 4, 1,
                Optional.of(new MekanismNetworkReads.Stock("", 0, 2_000, 0, "mB"))));
        assertFalse(answer.has("chemical"));
        assertEquals(0L, answer.get("chemical_stored").getAsLong());
        assertEquals(2_000L, answer.get("chemical_max").getAsLong());
    }

    @Test
    void 物品网不存东西_只写管道与机器() {
        JsonObject answer = MekanismServerCompat.json(new MekanismNetworkReads.PipeNetwork("13de", "item", 9, 4,
                Optional.empty()));
        assertEquals(9, answer.get("pipes").getAsInt());
        assertFalse(answer.has("item_stored"));
        assertFalse(answer.has("item_max"));
    }

    /** 离线用的机器运行读数替身。 */
    private static MekanismMachineReads.MachineRuntime runtime(boolean working, Optional<Double> progress,
            Optional<MekanismMachineReads.Energy> energy, List<MekanismMachineReads.Slots> slots) {
        return new MekanismMachineReads.MachineRuntime(working, progress, energy, slots);
    }

    @Test
    void 加工机写干活进度电量与各格内容() {
        JsonObject answer = MekanismServerCompat.machineJson(runtime(true, Optional.of(0.35),
                Optional.of(new MekanismMachineReads.Energy(48_000, 96_000)),
                List.of(new MekanismMachineReads.Slots("input",
                                List.of(new MekanismMachineReads.Stack("minecraft:iron_ore", 3))),
                        new MekanismMachineReads.Slots("output", List.of()),
                        new MekanismMachineReads.Slots("power", List.of()))));
        assertTrue(answer.get("found").getAsBoolean());
        assertTrue(answer.get("working").getAsBoolean());
        assertEquals(0.35, answer.get("progress").getAsDouble(), 1e-9);
        assertEquals(48_000L, answer.get("energy_stored").getAsLong());
        assertEquals(96_000L, answer.get("energy_max").getAsLong());
        assertEquals("minecraft:iron_ore ×3", answer.get("slot_input").getAsString());
        assertEquals("", answer.get("slot_output").getAsString(), "输出格空着给空串：说明这组格确实是空的");
        assertEquals("", answer.get("slot_power").getAsString());
        assertFalse(answer.has("slot_extra"), "没有这一类格就不写，和空着是两回事");
    }

    @Test
    void 发电机不写进度_多叠连着写_附加格是燃料格的组() {
        JsonObject answer = MekanismServerCompat.machineJson(runtime(true, Optional.empty(),
                Optional.of(new MekanismMachineReads.Energy(2_000, 20_000)),
                List.of(new MekanismMachineReads.Slots("extra",
                                List.of(new MekanismMachineReads.Stack("minecraft:lava_bucket", 1),
                                        new MekanismMachineReads.Stack("minecraft:bucket", 1))),
                        new MekanismMachineReads.Slots("power", List.of()))));
        assertFalse(answer.has("progress"), "发电机没有加工进度");
        assertEquals("minecraft:lava_bucket ×1，minecraft:bucket ×1", answer.get("slot_extra").getAsString());
        assertEquals(2_000L, answer.get("energy_stored").getAsLong());
    }

    @Test
    void 不在干活的机器照写working为假与电量() {
        JsonObject answer = MekanismServerCompat.machineJson(runtime(false, Optional.empty(),
                Optional.of(new MekanismMachineReads.Energy(0, 96_000)), List.of()));
        assertFalse(answer.get("working").getAsBoolean());
        assertEquals(0L, answer.get("energy_stored").getAsLong());
        assertEquals(96_000L, answer.get("energy_max").getAsLong());
    }
}
