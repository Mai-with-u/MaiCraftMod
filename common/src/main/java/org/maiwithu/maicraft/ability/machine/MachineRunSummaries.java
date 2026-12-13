// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.ability.machine.spi.MachineState;
import org.maiwithu.maicraft.ability.machine.spi.NetworkReader;
import org.maiwithu.maicraft.behavior.inventory.spi.NetworkStorage;
import org.maiwithu.maicraft.behavior.recipe.ShownRecipe;

/**
 * 用机器做东西时的运行状态、所属网络读数与周期提示拼装：把机器当刻的活动状态、转速、进度、网络汇总与预估加工时长写成给结果阅读的一句话。
 */
final class MachineRunSummaries {

    private MachineRunSummaries() {}

    /** 机器读数的一句话：在干什么、转速、进度，读不到的把原因带上。 */
    static String describeState(MachineState state) {
        String activity = state.activity().name().toLowerCase(Locale.ROOT);
        StringBuilder line = new StringBuilder(activity);
        if (state.speed() != null) {
            line.append("，转速 ").append(state.speed());
        }
        if (state.progress() != null) {
            line.append("，进度 ").append(Math.round(state.progress() * 100)).append("%");
        }
        if (!state.note().isEmpty()) {
            line.append("（").append(state.note()).append("）");
        }
        return line.toString();
    }

    /** 结束时把机器挂着的网络读数带上：转速 0、过载、没电这些一眼能对上原因。 */
    static String describeNetworks(List<NetworkReader> readers, BlockPos cell) {
        StringBuilder line = new StringBuilder();
        for (NetworkReader reader : readers) {
            Optional<String> id = reader.membership(cell);
            if (id.isEmpty()) {
                continue;
            }
            var summary = reader.summary(id.get());
            line.append(line.isEmpty() ? "；网络：" : "，").append(reader.kind().id());
            if (!summary.readable()) {
                line.append("读不到（").append(summary.note()).append("）");
                continue;
            }
            String readings = summary.readingsAsText();
            if (!readings.isEmpty()) {
                line.append("（").append(readings).append("）");
            }
        }
        return line.toString();
    }

    /**
     * 预估加工时长的一句话：按配方原始定义给出的周期刻数换算成秒，读不到按常规 10 秒一轮估，
     * 方便 wait=false 投料开机即走时配 timer 回头收货。
     */
    static String describeCycleHint(ShownRecipe recipe, int batches) {
        int cycleTicks = LookBackSchedule.cycleTicks(recipe == null ? null : recipe.definition());
        int singleSeconds = Math.max(1, (cycleTicks + 19) / 20);
        int totalBatches = Math.max(1, batches);
        int totalSeconds = (int) Math.max(1, ((long) cycleTicks * totalBatches + 19) / 20);
        if (totalBatches == 1) {
            return "预计单轮约 " + singleSeconds + " 秒，可配 timer 回头收货";
        }
        return "预计单轮约 " + singleSeconds + " 秒，共 " + totalBatches + " 批约 " + totalSeconds
                + " 秒，可配 timer 回头收货";
    }

    static String stockNote(MachineWorldView world, MachineRunInput input, int observed) {
        return observed < input.count() ? lastStock(world.rememberedNetworks(), input.item()) : "";
    }

    // 同一网络可能有多个终端，只附最新一次完整读数，不相加，也不据此推算这台机器的产量。
    static String lastStock(List<NetworkStorage.RememberedNetwork> readings, String item) {
        return readings.stream().filter(entry -> entry.linked() && entry.complete())
                .max(Comparator.comparing(NetworkStorage.RememberedNetwork::recordedAt))
                .map(entry -> "；终端 " + entry.terminal() + " 在 " + entry.recordedAt()
                        + " 记录的网络库存 " + item + " ×" + entry.storedByItem().getOrDefault(item, 0L)
                        + "（历史读数，来源未确认）")
                .orElse("");
    }

    /** 出口可能被管道或其他玩家取空，看到的新增、实际收到的件数和网络库存要分别说明。 */
    static String outputSummary(String machine, MachineRunInput input, int seen, int collected, int previous) {
        String pickup = input.collect() ? "收进背包 " + collected + " 件" : "按要求未收取";
        if (previous > 0) pickup += "（含开工前出口里原有的 " + previous + " 件）";
        String uncertainty = seen < input.count() ? "，实际产量未知，可能已被转运，可另查网络库存" : "";
        return machine + "出口观察到新增 " + seen + " / " + input.count() + " 件 " + input.item()
                + "，" + pickup + uncertainty;
    }

    /** 投完料即走时只确认实际动作，运行状态看读数，出货需另查。 */
    static String noWaitSummary(String machineName, boolean fedAny, boolean collectRequested,
            String cycleHint, String machineReading) {
        String lead = (fedAny ? "已把料放进" + machineName : machineName + "本次未投料") + "，未确认出货";
        String tail = collectRequested ? "（不等待出货，已跳过本次收货，稍后自行来取）" : "（不等待出货）";
        return lead + tail + "；" + cycleHint + "；机器读数：" + machineReading;
    }
}
