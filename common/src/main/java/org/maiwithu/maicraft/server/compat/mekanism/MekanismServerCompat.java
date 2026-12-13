// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.compat.mekanism;

import java.util.Objects;
import java.util.Optional;

import com.google.gson.JsonObject;
import net.minecraft.server.level.ServerPlayer;

import org.maiwithu.maicraft.server.compat.AskedCell;
import org.maiwithu.maicraft.server.compat.ServerCompatModule;
import org.maiwithu.maicraft.server.compat.ServerCompatRegistry;

/**
 * 通用机械（Mekanism）的服务端联动入口：登记两项只读操作——
 * {@code mekanism.network}：客户端问某一格管道所在那张管网怎样，回答几段管道、连着几处机器，
 * 以及网里存着多少电、多少流体或化学品（存量只在服务端，客户端读不到）；
 * {@code mekanism.machine}：客户端问某一格机器怎样，回答在不在干活、加工进度、电量缓冲与各格现在有什么
 * （双端方块实体上都有，但客户端不开界面读不到）。
 * 两者都只答角色所在维度、角色附近已加载的格子（{@link AskedCell}），不替角色动手。
 */
public final class MekanismServerCompat extends ServerCompatModule {

    public static final String MOD_ID = "mekanism";
    /** 只读操作的名字：客户端的通用机械管网读取器经它问。 */
    public static final String OPERATION = "mekanism.network";
    /** 只读操作的名字：客户端的机器读数经它问某一格机器的运行状态。 */
    public static final String MACHINE_OPERATION = "mekanism.machine";

    private final MekanismNetworkReads reads;
    private final MekanismMachineReads machineReads;

    public MekanismServerCompat(MekanismNetworkReads reads, MekanismMachineReads machineReads) {
        super(MOD_ID, "通用机械");
        this.reads = Objects.requireNonNull(reads, "reads");
        this.machineReads = Objects.requireNonNull(machineReads, "machineReads");
    }

    @Override public void contribute(ServerCompatRegistry registry) {
        registry.readOperation(this, OPERATION, 1, this::answer);
        registry.readOperation(this, MACHINE_OPERATION, 1, this::answerMachine);
    }

    // 问哪一格就答哪一格管道所在的网：先核对这一格在角色附近、已加载，再读那张网的汇总；不是管道答 found=false。
    private JsonObject answer(ServerPlayer player, JsonObject body) {
        AskedCell cell = AskedCell.nearPlayer(player, body);
        Optional<MekanismNetworkReads.PipeNetwork> network = call("读管网存量",
                () -> reads.network(cell.level(), cell.at()));
        return network.map(MekanismServerCompat::json).orElseGet(() -> {
            JsonObject none = new JsonObject();
            none.addProperty("found", false);
            return none;
        });
    }

    // 问哪一格就答哪一格机器的运行读数：先核对这一格在角色附近、已加载，再读机器方块实体；不是机器答 found=false。
    private JsonObject answerMachine(ServerPlayer player, JsonObject body) {
        AskedCell cell = AskedCell.nearPlayer(player, body);
        Optional<MekanismMachineReads.MachineRuntime> runtime = call("读机器运行读数",
                () -> machineReads.machine(cell.level(), cell.at()));
        return runtime.map(MekanismServerCompat::machineJson).orElseGet(() -> {
            JsonObject none = new JsonObject();
            none.addProperty("found", false);
            return none;
        });
    }

    /**
     * 汇总写成回答：字段名就是客户端读的名字。存量按介质起名（energy_stored、fluid_stored、chemical_stored……），
     * 流体与化学品再写装的是什么（fluid、chemical）和上一刻送出去多少（_flow）；不存东西的网没有这几项。
     */
    static JsonObject json(MekanismNetworkReads.PipeNetwork network) {
        JsonObject out = new JsonObject();
        out.addProperty("found", true);
        out.addProperty("network", network.networkKey());
        out.addProperty("medium", network.medium());
        out.addProperty("pipes", network.pipes());
        out.addProperty("machines", network.machines());
        network.stock().ifPresent(stock -> {
            String medium = network.medium();
            if (!stock.contents().isEmpty()) out.addProperty(medium, stock.contents());
            out.addProperty(medium + "_stored", stock.stored());
            out.addProperty(medium + "_max", stock.capacity());
            if (stock.flow() >= 0) out.addProperty(medium + "_flow", stock.flow());
            out.addProperty(medium + "_unit", stock.unit());
        });
        return out;
    }

    /**
     * 机器运行读数写成回答：在不在干活（working）、加工进度（progress，0 到 1，只加工机类有）、
     * 电量（energy_stored / energy_max，按 FE）、各格内容（slot_input / slot_output / slot_power / slot_extra，
     * 值是"物品 ID ×件数"连起来的字符串，组存在而空着写空串——说明这组格确实是空的；没有这一类格就不写）。
     * 字段名与客户端折读数的键一一对应，改任何一边都要两端一起改；公开是因为回答的形状就是客户端的读法，
     * 两端对齐的测试用同一份回答两边验。
     */
    public static JsonObject machineJson(MekanismMachineReads.MachineRuntime runtime) {
        JsonObject out = new JsonObject();
        out.addProperty("found", true);
        out.addProperty("working", runtime.working());
        runtime.progress().ifPresent(progress -> out.addProperty("progress", progress));
        runtime.energy().ifPresent(energy -> {
            out.addProperty("energy_stored", energy.stored());
            out.addProperty("energy_max", energy.max());
        });
        for (MekanismMachineReads.Slots slots : runtime.slots()) {
            out.addProperty("slot_" + slots.kind(), contentsOf(slots));
        }
        return out;
    }

    // 一组格的内容写成一句："minecraft:iron_ore ×3，minecraft:bucket ×1"；全空着给空串。
    private static String contentsOf(MekanismMachineReads.Slots slots) {
        StringBuilder joined = new StringBuilder();
        for (MekanismMachineReads.Stack stack : slots.stacks()) {
            if (joined.length() > 0) joined.append("，");
            joined.append(stack.itemId()).append(" ×").append(stack.count());
        }
        return joined.toString();
    }
}
