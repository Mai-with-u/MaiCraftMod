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
    private final MekanismMachineReplyJson machineReplyJson;

    public MekanismServerCompat(MekanismNetworkReads reads, MekanismMachineReads machineReads,
            MekanismMachineReplyJson machineReplyJson) {
        super(MOD_ID, "通用机械");
        this.reads = Objects.requireNonNull(reads, "reads");
        this.machineReads = Objects.requireNonNull(machineReads, "machineReads");
        this.machineReplyJson = Objects.requireNonNull(machineReplyJson, "machineReplyJson");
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
    // 读数键由回答写出实现按 MekanismReplyFields 的登记写（实现在 NeoForge 模块）。
    private JsonObject answerMachine(ServerPlayer player, JsonObject body) {
        AskedCell cell = AskedCell.nearPlayer(player, body);
        Optional<MekanismMachineReads.MachineRuntime> runtime = call("读机器运行读数",
                () -> machineReads.machine(cell.level(), cell.at()));
        return runtime.map(machineReplyJson::json).map(body0 -> {
            JsonObject out = new JsonObject();
            out.addProperty("found", true);
            body0.entrySet().forEach(entry -> out.add(entry.getKey(), entry.getValue()));
            return out;
        }).orElseGet(() -> {
            JsonObject none = new JsonObject();
            none.addProperty("found", false);
            return none;
        });
    }

    /**
     * 汇总写成回答：字段名就是客户端读的名字。存量按介质起名（energy_stored、fluid_stored、chemical_stored……），
     * 流体与化学品再写装的是什么（fluid、chemical）和上一刻送出去多少（_flow）；不存东西的网没有这几项。
     * 管网回答的键按介质动态拼名，客户端也按同一条拼法读，没有逐键登记。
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
}
