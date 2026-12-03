// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.ae2.machine;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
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
    /** 向服务端要整网读数：问、收、没答上重问、标明数据时刻。 */
    private final ServerNetworkReadings server;

    public MeNetworkReader(Ae2Compat compat, PlayerServices services) {
        this(compat, services, System::currentTimeMillis);
    }

    public MeNetworkReader(Ae2Compat compat, PlayerServices services, LongSupplier now) {
        this.compat = Objects.requireNonNull(compat, "compat");
        this.services = Objects.requireNonNull(services, "services");
        this.now = Objects.requireNonNull(now, "now");
        this.server = new ServerNetworkReadings(Ae2Compat.NETWORK_OPERATION, services.serverReads(), now);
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
        ServerNetworkReadings.Latest latest = server.latest(networkId, at);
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
            // 服务端附带网络化学品存量列表时，折成可读摘要字符串写入网络读数（NetworkSummary 只收标量值）。
            String chemicals = formatStoredChemicals(body);
            if (!chemicals.isEmpty()) {
                readings.put("stored_chemicals", chemicals);
            }
            // 合成 CPU 明细与样板容器分组同样只以数组形式出现，这里折成逐台可读文本供外部查询。
            String cpus = formatCpus(body);
            if (!cpus.isEmpty()) {
                readings.put("cpus", cpus);
            }
            String patterns = formatPatternContainers(body);
            if (!patterns.isEmpty()) {
                readings.put("pattern_containers", patterns);
            }
            // 按设备分组的耗电与发电清单同样只以数组形式出现，折成逐组可读文本供外部查询。
            String machines = formatMachines(body);
            if (!machines.isEmpty()) {
                readings.put("machines", machines);
            }
            return new NetworkSummary(networkId, true, readings, note(body));
        }

        private static String formatStoredChemicals(JsonObject body) {
            if (!body.has("stored_chemicals") || !body.get("stored_chemicals").isJsonArray()) return "";
            JsonArray array = body.getAsJsonArray("stored_chemicals");
            if (array.isEmpty()) return "";
            StringBuilder out = new StringBuilder();
            for (JsonElement element : array) {
                if (!element.isJsonObject()) continue;
                JsonObject obj = element.getAsJsonObject();
                if (!obj.has("id") || !obj.has("amount")) continue;
                if (!out.isEmpty()) out.append(", ");
                out.append(obj.get("id").getAsString()).append(' ').append(obj.get("amount").getAsLong()).append(" mB");
            }
            if (out.isEmpty()) return "";
            int totalTypes = body.has("chemical_types") && body.get("chemical_types").isJsonPrimitive()
                    ? body.get("chemical_types").getAsInt() : array.size();
            if (totalTypes > array.size()) {
                out.append(" 等共 ").append(totalTypes).append(" 种");
            }
            return out.toString();
        }

        /** 把各台合成 CPU 的状态折成逐台一行文本；字段缺失、非数组或数组为空时返回空串（读数里不写这个键）。 */
        private static String formatCpus(JsonObject body) {
            if (!body.has("cpus") || !body.get("cpus").isJsonArray()) return "";
            StringBuilder out = new StringBuilder();
            for (JsonElement element : body.getAsJsonArray("cpus")) {
                if (!element.isJsonObject()) continue;
                JsonObject cpu = element.getAsJsonObject();
                if (!cpu.has("serial")) continue;
                if (!out.isEmpty()) out.append(", ");
                out.append("CPU#").append(cpu.get("serial").getAsInt()).append("（");
                // CPU 有自定义名时一并报出，方便外部按名字认这台机器。
                if (cpu.has("name") && !cpu.get("name").getAsString().isEmpty()) {
                    out.append(cpu.get("name").getAsString()).append("，");
                }
                out.append("存储 ").append(cpu.has("storage") ? cpu.get("storage").getAsLong() : 0L).append("B")
                        .append("，协同处理器 ").append(cpu.has("co_processors") ? cpu.get("co_processors").getAsInt() : 0)
                        .append("，").append(cpu.has("mode") ? cpu.get("mode").getAsString() : "any").append(" 模式，");
                if (!cpu.has("busy") || !cpu.get("busy").getAsBoolean()) {
                    out.append("空闲");
                } else {
                    out.append("作业中");
                    if (cpu.has("current_job") && !cpu.get("current_job").getAsString().isEmpty()) {
                        out.append("：产物 ").append(cpu.get("current_job").getAsString());
                        if (cpu.has("total_items") && cpu.get("total_items").getAsLong() > 0) {
                            out.append('/').append(cpu.get("total_items").getAsLong());
                        }
                    }
                    // 暂停调度与网络存储满溢都是作业卡住时需要立刻知道的事实，追加在状态尾部。
                    if (cpu.has("suspended") && cpu.get("suspended").getAsBoolean()) {
                        out.append("，已暂停");
                    }
                    if (cpu.has("cant_store") && cpu.get("cant_store").getAsBoolean()) {
                        out.append("，存储满退不回");
                    }
                }
                out.append('）');
            }
            return out.toString();
        }

        /** 把按设备分组的耗电与发电清单折成"设备名 ×台数，空载 n AE/t，发电 n AE/t"逐组文本；缺组名、字段缺失、非数组或为空时返回空串。 */
        private static String formatMachines(JsonObject body) {
            if (!body.has("machines") || !body.get("machines").isJsonArray()) return "";
            StringBuilder out = new StringBuilder();
            for (JsonElement element : body.getAsJsonArray("machines")) {
                if (!element.isJsonObject()) continue;
                JsonObject machine = element.getAsJsonObject();
                if (!machine.has("name")) continue;
                if (!out.isEmpty()) out.append(", ");
                out.append(machine.get("name").getAsString())
                        .append(" ×").append(machine.has("count") ? machine.get("count").getAsInt() : 0)
                        .append("，空载 ").append(machine.has("idle_power") ? machine.get("idle_power").getAsDouble() : 0.0)
                        .append(" AE/t，发电 ")
                        .append(machine.has("generation_capacity") ? machine.get("generation_capacity").getAsDouble() : 0.0)
                        .append(" AE/t");
                // 缺频道离线的设备耗电发电都算不上数，紧跟在组后面点出来。
                if (machine.has("missing_channel") && machine.get("missing_channel").getAsBoolean()) {
                    out.append("，缺频道离线");
                }
            }
            return out.toString();
        }

        /** 把样板容器分组汇总折成"组名：已用/总槽；主产出 a、b"文本；字段缺失、非数组或为空时返回空串。 */
        private static String formatPatternContainers(JsonObject body) {            if (!body.has("pattern_containers") || !body.get("pattern_containers").isJsonArray()) return "";
            StringBuilder out = new StringBuilder();
            for (JsonElement element : body.getAsJsonArray("pattern_containers")) {
                if (!element.isJsonObject()) continue;
                JsonObject group = element.getAsJsonObject();
                if (!group.has("name")) continue;
                if (!out.isEmpty()) out.append(", ");
                out.append(group.get("name").getAsString()).append("：")
                        .append(group.has("used_slots") ? group.get("used_slots").getAsInt() : 0)
                        .append('/').append(group.has("total_slots") ? group.get("total_slots").getAsInt() : 0);
                if (group.has("outputs") && group.get("outputs").isJsonArray() && !group.getAsJsonArray("outputs").isEmpty()) {
                    out.append("；主产出 ");
                    JsonArray outputs = group.getAsJsonArray("outputs");
                    for (int i = 0; i < outputs.size(); i++) {
                        if (i > 0) out.append('、');
                        out.append(outputs.get(i).getAsString());
                    }
                }
            }
            return out.toString();
        }

        // 一句话点出要紧的：没控制器、频道超了、没电。
        private static String note(JsonObject body) {
            StringBuilder line = new StringBuilder();
            if (body.has("controller") && body.get("controller").getAsString().equals("none")) {
                line.append("这张网没有控制器：最多 ").append(body.has("ad_hoc_limit")
                        ? body.get("ad_hoc_limit").getAsInt() : 8).append(" 个频道");
            }
            if (body.has("ad_hoc_problem") && body.get("ad_hoc_problem").getAsString().equals("too_many_channels")) {
                line.append(line.isEmpty() ? "" : "；").append("频道不够：设备超过了没有控制器时的上限，全网停摆");
            }
            if (body.has("powered") && !body.get("powered").getAsBoolean()) {
                line.append(line.isEmpty() ? "" : "；").append("网络没电");
            }
            return line.toString();
        }
    }
}
