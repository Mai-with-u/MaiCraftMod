// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.ae2.machine;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.LongSupplier;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.world.level.Level;
import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.ability.machine.spi.LineMaterials;
import org.maiwithu.maicraft.ability.machine.spi.NetworkKind;
import org.maiwithu.maicraft.ability.machine.spi.NetworkReader;
import org.maiwithu.maicraft.ability.machine.spi.NetworkSummary;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.compat.ServerNetworkReadings;
import org.maiwithu.maicraft.compat.ae2.Ae2Compat;
import org.maiwithu.maicraft.compat.ae2.MeNetworkReplyFields;
import org.maiwithu.maicraft.compat.ae2.Ae2Grid;
import org.maiwithu.maicraft.game.player.PlayerContext;

/**
 * ME 网络的读法：哪几格连成一张网在客户端看（线缆画出来的连接、设备贴着设备），网络编号取那一片最小的一格；
 * 那张网怎样（控制器、频道、能量、存储总量、合成 CPU）只有服务端知道，经只读操作 ae2.network 问，
 * 问出去要过几刻才有回答。问、收、重问与数据时刻交给 {@link ServerNetworkReadings}：回答收下后一小段时间内直接复用，
 * 过了就重问，重问期间的读数写明是几秒前的数据，问话没收回时 summaryPending 为真，交付方等它到账再交。
 * 客户端看得见的也一起给：这一片里有没有控制器方块、控制器亮没亮。服务器没装 MaiCraft 的 AE2 读数时如实说读不到。
 */
public final class MeNetworkReader implements NetworkReader {

    static final NetworkKind KIND = new NetworkKind("me",
            "应用能源2 的 ME 网络：线缆把控制器、驱动器、接口、终端连起来的一张网，共用频道、能量与存储");
    /** 连通的片记多久（毫秒）：一次查看里反复问同一片不重算，过了重新数。 */
    private static final long COMPONENT_MILLIS = 1_000;

    private final Ae2Compat compat;
    private final PlayerServices services;
    /** 时刻从外面给：离线测试拨钟用，生产就是系统时钟；连通的片按它过期。 */
    private final LongSupplier now;
    private final Map<BlockPos, MeComponents.Component> components = new LinkedHashMap<>();
    private long componentsAt;
    /** 每张网的代表格：问服务端时报这一格。 */
    private final Map<String, BlockPos> representative = new LinkedHashMap<>();
    /** 向服务端要整网读数：问、收、没答上重问、标明数据时刻；问话按网编号区分。 */
    private final ServerNetworkReadings<String> server;

    public MeNetworkReader(Ae2Compat compat, PlayerServices services) {
        this(compat, services, System::currentTimeMillis);
    }

    public MeNetworkReader(Ae2Compat compat, PlayerServices services, LongSupplier now) {
        this.compat = Objects.requireNonNull(compat, "compat");
        this.services = Objects.requireNonNull(services, "services");
        this.now = Objects.requireNonNull(now, "now");
        this.server = new ServerNetworkReadings<>(Ae2Compat.NETWORK_OPERATION, services.serverReads(), now);
    }

    @Override public NetworkKind kind() {
        return KIND;
    }

    @Override public Optional<String> membership(BlockPos at) {
        Level level = level();
        if (level == null) return Optional.empty();
        long now = this.now.getAsLong();
        if (now - componentsAt > COMPONENT_MILLIS) {
            components.clear();
            componentsAt = now;
        }
        MeComponents.Component known = components.get(at);
        if (known == null) {
            Optional<MeComponents.Component> found = MeComponents.of(at, cell -> compat.gridCell(level, cell));
            if (found.isEmpty()) return Optional.empty();
            known = found.get();
            for (BlockPos cell : known.cells()) components.put(cell, known);
            representative.put(known.id(), at.immutable());
        }
        return Optional.of(known.id());
    }

    @Override public NetworkSummary summary(String networkId) {
        BlockPos at = representative.get(networkId);
        if (at == null) return NetworkSummary.unreadable(networkId, "还没看到过这张网上的设备，先看一眼");
        Map<String, Object> seen = clientFacts(networkId);
        if (!server.available()) {
            return new NetworkSummary(networkId, false, seen,
                    "读不到：服务器没装 MaiCraft 的 AE2 读数（或所有者关了），只给看得见的");
        }
        ServerNetworkReadings.Latest latest = server.latest(networkId, requestOf(at));
        if (latest.reply() == null) {
            return new NetworkSummary(networkId, false, seen, "正在向服务端要这张网的读数，稍后再看");
        }
        NetworkSummary served = MeSummaries.of(networkId, latest.reply(), seen);
        // 这一答不是当拍的：读数照给，但写明数据时刻，等这一问到账再读就是新值。
        return latest.staleness().isEmpty() ? served : new NetworkSummary(networkId, served.readable(),
                served.readings(), served.note() + latest.staleness());
    }

    @Override public boolean summaryPending(String networkId) {
        return server.pending(networkId);
    }

    @Override public Optional<LineMaterials> lineMaterials() {
        return Optional.of(new MeLines());
    }

    // 看得见的事实：这一片里有几块控制器、亮没亮。
    private Map<String, Object> clientFacts(String networkId) {
        Level level = level();
        Map<String, Object> facts = new LinkedHashMap<>();
        if (level == null) return facts;
        long controllers = 0;
        long online = 0;
        for (Map.Entry<BlockPos, MeComponents.Component> entry : components.entrySet()) {
            if (!entry.getValue().id().equals(networkId)) continue;
            Optional<String> state = compat.gridCell(level, entry.getKey()).flatMap(Ae2Grid.GridCell::controllerState);
            if (state.isEmpty()) continue;
            controllers++;
            if (state.get().equals("online")) online++;
        }
        facts.put("controller_blocks", controllers);
        facts.put("controller_blocks_online", online);
        return facts;
    }

    /** 登记代表格：实机里 membership() 第一次认出这张网的设备时记；离线测试也经它登记。 */
    void seen(String networkId, BlockPos at) {
        representative.put(networkId, at.immutable());
    }

    /** 问服务端要这张网读数的请求体：报代表格坐标，服务端按它找到这张网。 */
    private static JsonObject requestOf(BlockPos at) {
        JsonObject body = new JsonObject();
        body.addProperty("x", at.getX());
        body.addProperty("y", at.getY());
        body.addProperty("z", at.getZ());
        return body;
    }

    private Level level() {
        PlayerContext current = services.context().get();
        return current == null ? null : current.gameLevel();
    }

    /** 把服务端的回答翻成网络汇总，纯函数。 */
    static final class MeSummaries {

        private MeSummaries() {
        }

        static NetworkSummary of(String networkId, JsonObject body, Map<String, Object> seen) {
            Map<String, Object> readings = new LinkedHashMap<>(seen);
            if (body.has("failed")) {
                return new NetworkSummary(networkId, false, readings, "服务端没答上：" + body.get("failed").getAsString());
            }
            if (!body.has("found") || !body.get("found").getAsBoolean()) {
                return new NetworkSummary(networkId, false, readings, "服务端说这一格不在任何 ME 网上");
            }
            for (Map.Entry<String, JsonElement> entry : body.entrySet()) {
                if (entry.getKey().equals("found") || !entry.getValue().isJsonPrimitive()) continue;
                var value = entry.getValue().getAsJsonPrimitive();
                readings.put(entry.getKey(), value.isBoolean() ? (Object) value.getAsBoolean()
                        : value.isNumber() ? (Object) value.getAsDouble() : value.getAsString());
            }
            // 服务端以数组出现的读数逐项折成一段可读文本写入网络读数（NetworkSummary 只收标量值）：
            // 认哪些键只在 ARRAY_READINGS 一处登记，服务端新加数组字段时在这里补一行，漏了整个字段会被丢。
            for (Map.Entry<String, Function<JsonObject, String>> array : ARRAY_READINGS.entrySet()) {
                String text = array.getValue().apply(body);
                if (!text.isEmpty()) {
                    readings.put(array.getKey(), text);
                }
            }
            return new NetworkSummary(networkId, true, readings, note(body));
        }

        /** 回答里以数组出现、要逐项折成一段可读文本的读数键：键名登记在 MeNetworkReplyFields，保持服务端回答里的字段顺序。 */
        private static final Map<String, Function<JsonObject, String>> ARRAY_READINGS;
        static {
            Map<String, Function<JsonObject, String>> keys = new LinkedHashMap<>();
            keys.put(MeNetworkReplyFields.MACHINES.name(), MeSummaries::foldMachines);
            keys.put(MeNetworkReplyFields.CPUS.name(), MeSummaries::foldCpus);
            keys.put(MeNetworkReplyFields.PATTERN_CONTAINERS.name(), MeSummaries::foldPatternContainers);
            keys.put(MeNetworkReplyFields.STORED_CHEMICALS.name(), MeSummaries::foldStoredChemicals);
            ARRAY_READINGS = Collections.unmodifiableMap(keys);
        }

        /**
         * 把回答里某一项数组逐个折成一小段话、用", "连成一行：某项折不出（返回 null）就跳过，
         * 字段缺失、不是数组或一项都折不出时返回空串（读数里不写这个键）。
         */
        private static String foldList(JsonObject body, String field, Function<JsonObject, String> row) {
            if (!body.has(field) || !body.get(field).isJsonArray()) return "";
            StringBuilder out = new StringBuilder();
            for (JsonElement element : body.getAsJsonArray(field)) {
                if (!element.isJsonObject()) continue;
                String text = row.apply(element.getAsJsonObject());
                if (text == null || text.isEmpty()) continue;
                if (!out.isEmpty()) out.append(", ");
                out.append(text);
            }
            return out.toString();
        }

        /** 化学品存量一行：先逐项折"id 数量 mB"，总数超过列出的再补"等共 n 种"。 */
        private static String foldStoredChemicals(JsonObject body) {
            String rows = foldList(body, MeNetworkReplyFields.STORED_CHEMICALS.name(), MeSummaries::chemicalRow);
            if (rows.isEmpty()) return "";
            int listed = body.getAsJsonArray(MeNetworkReplyFields.STORED_CHEMICALS.name()).size();
            int totalTypes = body.has(MeNetworkReplyFields.CHEMICAL_TYPES.name())
                    && body.get(MeNetworkReplyFields.CHEMICAL_TYPES.name()).isJsonPrimitive()
                    ? body.get(MeNetworkReplyFields.CHEMICAL_TYPES.name()).getAsInt() : listed;
            return totalTypes > listed ? rows + " 等共 " + totalTypes + " 种" : rows;
        }

        /** 一项化学品存量："氢 64000 mB"；缺 id 或数量时折不出。 */
        private static String chemicalRow(JsonObject stock) {
            if (!stock.has(MeNetworkReplyFields.STOCK_ID.name())
                    || !stock.has(MeNetworkReplyFields.STOCK_AMOUNT.name())) return null;
            return stock.get(MeNetworkReplyFields.STOCK_ID.name()).getAsString() + " "
                    + stock.get(MeNetworkReplyFields.STOCK_AMOUNT.name()).getAsLong() + " mB";
        }

        /** 一台合成 CPU："CPU#0（名字，存储 nB，协同处理器 n，模式 模式，空闲/作业中…）"；缺编号时折不出。 */
        private static String cpuRow(JsonObject cpu) {
            if (!cpu.has(MeNetworkReplyFields.CPU_SERIAL.name())) return null;
            StringBuilder out = new StringBuilder();
            out.append("CPU#").append(cpu.get(MeNetworkReplyFields.CPU_SERIAL.name()).getAsInt()).append("（");
            // CPU 有自定义名时一并报出，方便外部按名字认这台机器。
            if (cpu.has(MeNetworkReplyFields.CPU_NAME.name())
                    && !cpu.get(MeNetworkReplyFields.CPU_NAME.name()).getAsString().isEmpty()) {
                out.append(cpu.get(MeNetworkReplyFields.CPU_NAME.name()).getAsString()).append("，");
            }
            out.append("存储 ").append(cpu.has(MeNetworkReplyFields.CPU_STORAGE.name())
                            ? cpu.get(MeNetworkReplyFields.CPU_STORAGE.name()).getAsLong() : 0L).append("B")
                    .append("，协同处理器 ").append(cpu.has(MeNetworkReplyFields.CPU_CO_PROCESSORS.name())
                            ? cpu.get(MeNetworkReplyFields.CPU_CO_PROCESSORS.name()).getAsInt() : 0)
                    .append("，").append(cpu.has(MeNetworkReplyFields.CPU_MODE.name())
                            ? cpu.get(MeNetworkReplyFields.CPU_MODE.name()).getAsString() : "any").append(" 模式，");
            if (!cpu.has(MeNetworkReplyFields.CPU_BUSY.name())
                    || !cpu.get(MeNetworkReplyFields.CPU_BUSY.name()).getAsBoolean()) {
                out.append("空闲");
            } else {
                out.append("作业中");
                if (cpu.has(MeNetworkReplyFields.CPU_CURRENT_JOB.name())
                        && !cpu.get(MeNetworkReplyFields.CPU_CURRENT_JOB.name()).getAsString().isEmpty()) {
                    out.append("：产物 ").append(cpu.get(MeNetworkReplyFields.CPU_CURRENT_JOB.name()).getAsString());
                    if (cpu.has(MeNetworkReplyFields.CPU_TOTAL_ITEMS.name())
                            && cpu.get(MeNetworkReplyFields.CPU_TOTAL_ITEMS.name()).getAsLong() > 0) {
                        out.append('/').append(cpu.get(MeNetworkReplyFields.CPU_TOTAL_ITEMS.name()).getAsLong());
                    }
                }
                // 暂停调度与网络存储满溢都是作业卡住时需要立刻知道的事实，追加在状态尾部。
                if (cpu.has(MeNetworkReplyFields.CPU_SUSPENDED.name())
                        && cpu.get(MeNetworkReplyFields.CPU_SUSPENDED.name()).getAsBoolean()) {
                    out.append("，已暂停");
                }
                if (cpu.has(MeNetworkReplyFields.CPU_CANT_STORE.name())
                        && cpu.get(MeNetworkReplyFields.CPU_CANT_STORE.name()).getAsBoolean()) {
                    out.append("，存储满退不回");
                }
            }
            out.append('）');
            return out.toString();
        }

        /** 各台合成 CPU 的状态折成逐台一行文本；数组缺失、为空或逐台都折不出时返回空串（读数里不写这个键）。 */
        private static String foldCpus(JsonObject body) {
            return foldList(body, "cpus", MeSummaries::cpuRow);
        }

        /** 一组设备："能量接收器 ×4，空载 16.0 AE/t，发电 0.0 AE/t"；缺组名时折不出。 */
        private static String machineRow(JsonObject machine) {
            if (!machine.has(MeNetworkReplyFields.MACHINE_NAME.name())) return null;
            StringBuilder out = new StringBuilder();
            out.append(machine.get(MeNetworkReplyFields.MACHINE_NAME.name()).getAsString())
                    .append(" ×").append(machine.has(MeNetworkReplyFields.MACHINE_COUNT.name())
                            ? machine.get(MeNetworkReplyFields.MACHINE_COUNT.name()).getAsInt() : 0)
                    .append("，空载 ").append(machine.has(MeNetworkReplyFields.MACHINE_IDLE_POWER.name())
                            ? machine.get(MeNetworkReplyFields.MACHINE_IDLE_POWER.name()).getAsDouble() : 0.0)
                    .append(" AE/t，发电 ")
                    .append(machine.has(MeNetworkReplyFields.MACHINE_GENERATION_CAPACITY.name())
                            ? machine.get(MeNetworkReplyFields.MACHINE_GENERATION_CAPACITY.name()).getAsDouble() : 0.0)
                    .append(" AE/t");
            // 缺频道离线的设备耗电发电都算不上数，紧跟在组后面点出来。
            if (machine.has(MeNetworkReplyFields.MACHINE_MISSING_CHANNEL.name())
                    && machine.get(MeNetworkReplyFields.MACHINE_MISSING_CHANNEL.name()).getAsBoolean()) {
                out.append("，缺频道离线");
            }
            return out.toString();
        }

        /** 按设备分组的耗电与发电清单折成逐组一行文本；数组缺失、为空或逐组都折不出时返回空串。 */
        private static String foldMachines(JsonObject body) {
            return foldList(body, "machines", MeSummaries::machineRow);
        }

        /** 一组样板容器："组名：已用/总槽；主产出 a、b"；缺组名时折不出。 */
        private static String patternGroupRow(JsonObject group) {
            if (!group.has(MeNetworkReplyFields.PATTERN_NAME.name())) return null;
            StringBuilder out = new StringBuilder();
            out.append(group.get(MeNetworkReplyFields.PATTERN_NAME.name()).getAsString()).append("：")
                    .append(group.has(MeNetworkReplyFields.PATTERN_USED_SLOTS.name())
                            ? group.get(MeNetworkReplyFields.PATTERN_USED_SLOTS.name()).getAsInt() : 0)
                    .append('/').append(group.has(MeNetworkReplyFields.PATTERN_TOTAL_SLOTS.name())
                            ? group.get(MeNetworkReplyFields.PATTERN_TOTAL_SLOTS.name()).getAsInt() : 0);
            if (group.has(MeNetworkReplyFields.PATTERN_OUTPUTS.name())
                    && group.get(MeNetworkReplyFields.PATTERN_OUTPUTS.name()).isJsonArray()
                    && !group.getAsJsonArray(MeNetworkReplyFields.PATTERN_OUTPUTS.name()).isEmpty()) {
                out.append("；主产出 ");
                JsonArray outputs = group.getAsJsonArray(MeNetworkReplyFields.PATTERN_OUTPUTS.name());
                for (int i = 0; i < outputs.size(); i++) {
                    if (i > 0) out.append('、');
                    out.append(outputs.get(i).getAsString());
                }
            }
            return out.toString();
        }

        /** 样板容器分组汇总折成逐组一行文本；数组缺失、为空或逐组都折不出时返回空串。 */
        private static String foldPatternContainers(JsonObject body) {
            return foldList(body, "pattern_containers", MeSummaries::patternGroupRow);
        }

        // 一句话点出要紧的：没控制器、频道超了、没电。
        private static String note(JsonObject body) {
            StringBuilder line = new StringBuilder();
            if (body.has(MeNetworkReplyFields.CONTROLLER.name())
                    && body.get(MeNetworkReplyFields.CONTROLLER.name()).getAsString().equals("none")) {
                line.append("这张网没有控制器：最多 ").append(body.has(MeNetworkReplyFields.AD_HOC_LIMIT.name())
                        ? body.get(MeNetworkReplyFields.AD_HOC_LIMIT.name()).getAsInt() : 8).append(" 个频道");
            }
            if (body.has(MeNetworkReplyFields.AD_HOC_PROBLEM.name())
                    && body.get(MeNetworkReplyFields.AD_HOC_PROBLEM.name()).getAsString().equals("too_many_channels")) {
                line.append(line.isEmpty() ? "" : "；").append("频道不够：设备超过了没有控制器时的上限，全网停摆");
            }
            if (body.has(MeNetworkReplyFields.POWERED.name())
                    && !body.get(MeNetworkReplyFields.POWERED.name()).getAsBoolean()) {
                line.append(line.isEmpty() ? "" : "；").append("网络没电");
            }
            return line.toString();
        }
    }
}
