// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.ae2;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

import appeng.api.networking.GridHelper;
import appeng.api.networking.IGrid;
import appeng.api.networking.IGridNode;
import appeng.api.networking.IInWorldGridNodeHost;
import appeng.api.networking.crafting.ICraftingCPU;
import appeng.api.networking.pathing.IPathingService;
import appeng.api.stacks.AEKey;
import appeng.me.service.PathingService;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;

import org.maiwithu.maicraft.compat.ae2.MeNetworkReplyFields;
import org.maiwithu.maicraft.server.compat.ae2.Ae2GridReads;
import org.maiwithu.maicraft.server.compat.ae2.Ae2NetworkServerExtras;
import org.maiwithu.maicraft.server.compat.ae2.MeNetworkReplyJson;

/**
 * 在服务端读 ME 网络的读写实现：找到这一格上的网格节点（线缆格取中间的线缆、设备取任一面），
 * 从它所在那张网的寻路、能量、存储、合成服务里读汇总，并按 {@link MeNetworkReplyJson}
 * 把汇总与扩展明细写成 ae2.network 的回答。存储只数有几种、一共多少，不列是什么。
 * 键名与客户端读回答共用 MeNetworkReplyFields 那一条登记。只翻译，不判断。
 */
public final class AppliedEnergisticsGridReads implements Ae2GridReads, MeNetworkReplyJson {

    @Override public Optional<GridSummary> summarize(ServerLevel level, BlockPos at) {
        IInWorldGridNodeHost host = GridHelper.getNodeHost(level, at);
        if (host == null) return Optional.empty();
        IGridNode node = nodeOf(host);
        if (node == null || node.getGrid() == null) return Optional.empty();
        IGrid grid = node.getGrid();
        IPathingService pathing = grid.getPathingService();
        String adHocProblem = pathing instanceof PathingService service && service.getAdHocNetworkError() != null
                ? service.getAdHocNetworkError().name().toLowerCase(Locale.ROOT) : "";
        long amount = 0;
        int types = 0;
        for (var entry : grid.getStorageService().getCachedInventory()) {
            AEKey key = entry.getKey();
            if (key == null) continue;
            types++;
            amount += entry.getLongValue();
        }
        int busy = 0;
        int cpus = 0;
        for (ICraftingCPU cpu : grid.getCraftingService().getCpus()) {
            cpus++;
            if (cpu.isBusy()) busy++;
        }
        return Optional.of(new GridSummary(Integer.toHexString(System.identityHashCode(grid)), grid.size(),
                controllerOf(pathing), pathing.isNetworkBooting(),
                pathing.getChannelMode().name().toLowerCase(Locale.ROOT), pathing.getUsedChannels(),
                pathing.getChannelMode().getAdHocNetworkChannels(), adHocProblem,
                grid.getEnergyService().isNetworkPowered(), grid.getEnergyService().getStoredPower(),
                grid.getEnergyService().getMaxStoredPower(), types, amount, cpus, busy));
    }

    // 一张网的汇总与扩展明细写成回答：键按 MeNetworkReplyFields 的登记写，
    // 基础字段全部保留，有扩展明细时向后兼容地追加耗电、CPU 与样板容器字段；
    // 网里没统计出化学品库存时不写化学品键，保持回答形状干净。
    @Override public JsonObject json(Ae2GridReads.GridSummary summary,
            Optional<Ae2NetworkServerExtras.NetworkDetail> detail) {
        JsonObject out = new JsonObject();
        out.addProperty("found", true);
        out.addProperty(MeNetworkReplyFields.GRID.name(), summary.gridKey());
        out.addProperty(MeNetworkReplyFields.NODES.name(), summary.nodes());
        out.addProperty(MeNetworkReplyFields.CONTROLLER.name(), summary.controller());
        out.addProperty(MeNetworkReplyFields.BOOTING.name(), summary.booting());
        out.addProperty(MeNetworkReplyFields.CHANNEL_MODE.name(), summary.channelMode());
        out.addProperty(MeNetworkReplyFields.CHANNELS_USED.name(), summary.channelsUsed());
        out.addProperty(MeNetworkReplyFields.AD_HOC_LIMIT.name(), summary.adHocLimit());
        out.addProperty(MeNetworkReplyFields.AD_HOC_PROBLEM.name(), summary.adHocProblem());
        out.addProperty(MeNetworkReplyFields.POWERED.name(), summary.powered());
        out.addProperty(MeNetworkReplyFields.ENERGY_STORED.name(), summary.energyStored());
        out.addProperty(MeNetworkReplyFields.ENERGY_MAX.name(), summary.energyMax());
        out.addProperty(MeNetworkReplyFields.STORED_TYPES.name(), summary.storedTypes());
        out.addProperty(MeNetworkReplyFields.STORED_AMOUNT.name(), summary.storedAmount());
        out.addProperty(MeNetworkReplyFields.CRAFTING_CPUS.name(), summary.craftingCpus());
        out.addProperty(MeNetworkReplyFields.CRAFTING_BUSY.name(), summary.craftingBusy());
        detail.ifPresent(extra -> appendDetail(out, extra));
        return out;
    }

    // 把扩展明细并入回答：不覆盖已有基础字段，保持完全向后兼容。
    private static void appendDetail(JsonObject target, Ae2NetworkServerExtras.NetworkDetail detail) {
        target.addProperty(MeNetworkReplyFields.POWER_INJECTION.name(), detail.powerInjection());
        target.addProperty(MeNetworkReplyFields.POWER_USAGE.name(), detail.powerUsage());
        target.addProperty(MeNetworkReplyFields.CHANNEL_POWER.name(), detail.channelPower());
        target.add(MeNetworkReplyFields.MACHINES.name(), machinesJson(detail.machines()));
        target.add(MeNetworkReplyFields.CPUS.name(), cpusJson(detail.cpus()));
        target.add(MeNetworkReplyFields.PATTERN_CONTAINERS.name(), patternContainersJson(detail.patternContainers()));
        if (detail.chemicalTypes() > 0 || !detail.storedChemicals().isEmpty()) {
            target.addProperty(MeNetworkReplyFields.CHEMICAL_TYPES.name(), detail.chemicalTypes());
            target.add(MeNetworkReplyFields.STORED_CHEMICALS.name(), stocksJson(detail.storedChemicals()));
        }
    }

    // 按设备分组的耗电与发电清单：item 是注册 ID，客户端折行按展示名报，不在登记之列，照字面量写。
    private static JsonArray machinesJson(List<Ae2NetworkServerExtras.MachineEntry> machines) {
        JsonArray array = new JsonArray();
        for (Ae2NetworkServerExtras.MachineEntry entry : machines) {
            JsonObject obj = new JsonObject();
            obj.addProperty("item", entry.itemId());
            obj.addProperty(MeNetworkReplyFields.MACHINE_NAME.name(), entry.displayName());
            obj.addProperty(MeNetworkReplyFields.MACHINE_COUNT.name(), entry.count());
            obj.addProperty(MeNetworkReplyFields.MACHINE_IDLE_POWER.name(), entry.idlePowerUsage());
            obj.addProperty(MeNetworkReplyFields.MACHINE_GENERATION_CAPACITY.name(), entry.powerGenerationCapacity());
            obj.addProperty(MeNetworkReplyFields.MACHINE_MISSING_CHANNEL.name(), entry.missingChannel());
            array.add(obj);
        }
        return array;
    }

    // 各台合成 CPU 的状态与作业明细：progress 是总计划数、active/pending 是物料对象数组，
    // 客户端折行不按名读这三键，不在登记之列，照字面量写。
    private static JsonArray cpusJson(List<Ae2NetworkServerExtras.CpuEntry> cpus) {
        JsonArray array = new JsonArray();
        for (Ae2NetworkServerExtras.CpuEntry cpu : cpus) {
            JsonObject obj = new JsonObject();
            obj.addProperty(MeNetworkReplyFields.CPU_SERIAL.name(), cpu.serial());
            obj.addProperty(MeNetworkReplyFields.CPU_NAME.name(), cpu.name());
            obj.addProperty(MeNetworkReplyFields.CPU_STORAGE.name(), cpu.storage());
            obj.addProperty(MeNetworkReplyFields.CPU_CO_PROCESSORS.name(), cpu.coProcessors());
            obj.addProperty(MeNetworkReplyFields.CPU_MODE.name(), cpu.mode());
            obj.addProperty(MeNetworkReplyFields.CPU_BUSY.name(), cpu.busy());
            obj.addProperty(MeNetworkReplyFields.CPU_SUSPENDED.name(), cpu.suspended());
            obj.addProperty(MeNetworkReplyFields.CPU_CANT_STORE.name(), cpu.cantStore());
            obj.addProperty(MeNetworkReplyFields.CPU_CURRENT_JOB.name(), cpu.currentJob());
            obj.addProperty("progress", cpu.progress());
            obj.addProperty(MeNetworkReplyFields.CPU_TOTAL_ITEMS.name(), cpu.totalItems());
            obj.add("active", stocksJson(cpu.active()));
            obj.add("pending", stocksJson(cpu.pending()));
            array.add(obj);
        }
        return array;
    }

    // 在途或待产物料清单：id 与 amount 两个行键。
    private static JsonArray stocksJson(List<Ae2NetworkServerExtras.StockAmount> items) {
        JsonArray array = new JsonArray();
        for (Ae2NetworkServerExtras.StockAmount item : items) {
            JsonObject obj = new JsonObject();
            obj.addProperty(MeNetworkReplyFields.STOCK_ID.name(), item.keyId());
            obj.addProperty(MeNetworkReplyFields.STOCK_AMOUNT.name(), item.amount());
            array.add(obj);
        }
        return array;
    }

    // 样板容器分组汇总：icon 是注册 ID，客户端折行按展示名报，不在登记之列，照字面量写。
    private static JsonArray patternContainersJson(List<Ae2NetworkServerExtras.PatternGroupEntry> groups) {
        JsonArray array = new JsonArray();
        for (Ae2NetworkServerExtras.PatternGroupEntry group : groups) {
            JsonObject obj = new JsonObject();
            obj.addProperty(MeNetworkReplyFields.PATTERN_NAME.name(), group.name());
            obj.addProperty("icon", group.iconItemId());
            obj.addProperty(MeNetworkReplyFields.PATTERN_TOTAL_SLOTS.name(), group.totalSlots());
            obj.addProperty(MeNetworkReplyFields.PATTERN_USED_SLOTS.name(), group.usedSlots());
            JsonArray outputs = new JsonArray();
            for (String output : group.outputs()) {
                outputs.add(output);
            }
            obj.add(MeNetworkReplyFields.PATTERN_OUTPUTS.name(), outputs);
            array.add(obj);
        }
        return array;
    }

    // 线缆格的中间那根线缆是主节点；设备方块每一面多半是同一个节点，取第一面有的。
    private static IGridNode nodeOf(IInWorldGridNodeHost host) {
        IGridNode center = host.getGridNode(null);
        if (center != null) return center;
        for (Direction side : Direction.values()) {
            IGridNode node = host.getGridNode(side);
            if (node != null) return node;
        }
        return null;
    }

    private static String controllerOf(IPathingService pathing) {
        return switch (pathing.getControllerState()) {
            case NO_CONTROLLER -> "none";
            case CONTROLLER_ONLINE -> "online";
            case CONTROLLER_CONFLICT -> "conflict";
        };
    }
}
