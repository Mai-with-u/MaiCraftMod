// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.experience.LongTermValue;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/**
 * 顺路采集的取舍判断：手上有一趟必须去的地方（下一站）和一份还缺的东西，路过看得见能补缺口的矿时，
 * 比「现在路过不采、以后专门补齐」和「现在顺手采了、回到主线、以后补齐剩下的」两边谁省时间，
 * 决定这一趟顺手采哪几处。只算给结论，不动手；采不采都不挡主任务——不采时主需求照常进行。
 *
 * <p>比较的两边：不采，以后补齐要付每样的替代方案代价；采，现在多付一段绕行（按绕行整段减去
 * 本来要走的直取那段算：多走的路加挖加换手，两边同一把尺子折刻）。采的那边省下的就是不再要付的那部分替代方案代价；保守情形（按每格掉一件的
 * 保底产出、只认采够整份缺口的批次）仍然省时间才采，打平不采，并列时继续走。
 *
 * <p>几样合拿能省一趟时要联算：铁和煤一起要时，两处矿挨着，一趟拿两样可能才划算，
 * 分开各估一次会漏掉。候选不超过 {@link #MAX_CANDIDATES} 处时把各种采法一起比
 * （每处最多去一次，最多二的十二次方种，一次估得完）；超过就不估，如实说没估完。
 * 出行刻按直线距离折刻，再乘保守放大（ {@link #STRAIGHT_LINE_ALLOWANCE}）：仓库还没有
 * 逐格路程的读数，直线是下界，不能拿它冒充路程说省时间。
 *
 * <p>余料不按无限价值加分：产出超过缺口的部分不给这趟加分，只采到够补缺口为止。
 * 余空位、扣掉主任务要用的之后剩下的耐久不够，或者以后怎么补不知道（替代方案代价未知）、
 * 主线还要多久估不出来，都不采。
 */
public final class AlongTheWayMining {

    /**
     * 一次估得完的顺路候选上限：超过就如实说没估完，不硬着头皮比。
     * 类别：C 玩家常识（顺路的事扫一眼就比完，没人为一桩顺手的小忙排一长串清单）；
     * 来源：「一次取足与顺路采矿」定的示例上限，未经实机校准，改动须用户拍板。
     */
    public static final int MAX_CANDIDATES = 12;
    /**
     * 单次绕行最多净增加多少刻：超过就不顺手采——顺路的事不多绕，绕多了就不是顺手而是另一趟活。
     * 类别：C 玩家常识；来源：执行决策的试验值（20 TPS 时约 12 秒），尚未实机校准，改动须用户拍板。
     */
    public static final int PER_DETOUR_MAX_TICKS = 240;
    /**
     * 整段顺路采集累计最多多少刻：封顶值。
     * 类别：C 玩家常识（一桩活里顺手帮的忙有个总数）；来源：执行决策的试验值（20 TPS 时约 30 秒），
     * 尚未实机校准，改动须用户拍板。
     */
    public static final long TOTAL_CAP_TICKS = 600;
    /**
     * 累计上限占最初主线剩余耗时的比例：与 {@link #TOTAL_CAP_TICKS} 取小作累计上限。
     * 类别：C 玩家常识（顺手占的功夫别超过主线的一成）；来源：执行决策的试验值，尚未实机校准。
     */
    public static final double MAIN_REMAINING_SHARE = 0.10;
    /**
     * 出行刻的保守放大：只有直线距离可用时，按它的倍数折刻——直线是路径长的下界，绕行、爬坡、
     * 垫桥都只会更久，保守情形要按更坏的算才敢说省时间。
     * 类别：C 玩家常识（看一眼的直线距离当两倍的路走）；来源：执行决策要求不拿直线格数当路程，
     * 本仓尚无逐格路程读数，取翻倍作保守留量，未经实机校准，改动须用户拍板。
     */
    public static final double STRAIGHT_LINE_ALLOWANCE = 2.0;
    /** 走路折刻：从拿东西代价的等待折算推出来（每秒约 4.3 格的倒数），全仓同一把尺子。 */
    static final double TICKS_PER_BLOCK = AcquisitionCost.ticksPerBlock();

    /**
     * 一份还缺的东西：现在缺几件、以后专门补齐它一趟大约多少刻（保守的替代方案代价）。
     * {@code laterCostTicks} 为 null 是以后怎么补不知道（问不出价、要出门找），这样不参与省时的账。
     */
    public record Gap(String item, String describe, int missing, Long laterCostTicks,
            WorldPosition container, long walkTicks) {
        /** 没有可同取的箱位时，每样按自己的完整报价算。 */
        public Gap(String item, String describe, int missing, Long laterCostTicks) {
            this(item, describe, missing, laterCostTicks, null, 0);
        }

        public Gap {
            if (missing < 1) throw new IllegalArgumentException("缺口至少缺 1 件：" + describe);
        }
    }

    /**
     * 一处顺路采的候选：看得见的一片会掉缺的东西的方块。
     *
     * @param describe    说给人听的这一处（哪种矿）
     * @param at          这一处在哪
     * @param mineTicks   挖下来、捡起来大约多少刻
     * @param switchTicks 换手（换到合用的工具再换回来）大约多少刻；不用换为 0
     * @param yield       保底产出：每样东西能采到几件（一格掉一件的保守算法）
     * @param slots       采完要占几个背包格
     * @param durability  要磨掉多少工具耐久
     */
    public record Batch(String describe, WorldPosition at, int mineTicks, int switchTicks,
            Map<String, Integer> yield, int slots, int durability, List<WorldPosition> cells) {
        /** 只有折算量、没有逐格位置的离线报价。现场采集始终传入真实矿格。 */
        public Batch(String describe, WorldPosition at, int mineTicks, int switchTicks,
                     Map<String, Integer> yield, int slots, int durability) {
            this(describe, at, mineTicks, switchTicks, yield, slots, durability, List.of());
        }

        public Batch {
            cells = List.copyOf(cells);
            yield = Map.copyOf(yield);
        }
    }

    /**
     * 这次顺路采集的预算：主线最初还要多久（拿不到为 null，那样不采）与整段已经用掉的刻。
     * 已用刻由拿东西的那次任务一路记着，重新问价、被打断回来都不重新领。
     */
    public record Budget(Long mainRemainingTicks, long usedTicks) {
        /** 累计上限：最初主线剩余耗时的 10% 与封顶值取小。 */
        public long capTicks() {
            return Math.min((long) (mainRemainingTicks * MAIN_REMAINING_SHARE), TOTAL_CAP_TICKS);
        }
    }

    /**
     * 结论：这一趟采哪几处（按顺路的先后）、约多花多少刻，与一句话理由。
     * 一处都不采时 taken 为空，reason 写清为什么不采（包括候选太多没估完）。
     */
    public record Choice(List<Batch> taken, long addedTicks, String reason) {
    }

    private AlongTheWayMining() {}

    /**
     * 比一遍：这一趟顺手采哪几处。
     *
     * @param here             角色此刻在哪
     * @param nextStop         主线必须去的那一处（下一站）
     * @param gaps             现在还缺的东西，各带以后补齐的替代方案代价
     * @param batches          路过得见的候选，每处一片
     * @param freeSlots        背包还空几格
     * @param spareDurability  扣掉主任务与已知返程要用的之后还剩多少工具耐久；说不准为 null，那样不采
     * @param budget           这次顺路采集的预算
     */
    public static Choice choose(WorldPosition here, WorldPosition nextStop, List<Gap> gaps,
            List<Batch> batches, int freeSlots, Integer spareDurability, Budget budget) {
        if (budget.mainRemainingTicks() == null) {
            return new Choice(List.of(), 0, "主线还要多久估不出来，不顺路采，先记下这些矿的位置");
        }
        if (spareDurability == null) {
            return new Choice(List.of(), 0, "要用的工具还剩多少耐久说不准，不顺路采");
        }
        if (batches.size() > MAX_CANDIDATES) {
            return new Choice(List.of(), 0, "顺路候选有 " + batches.size() + " 处，一次估得完的只有 "
                    + MAX_CANDIDATES + " 处，没估完，先不采");
        }
        // 只认采了能补整份缺口的候选：补不满的（产出不够）、以后怎么补不知道的，都不给这趟加分。
        List<Integer> worthwhile = new ArrayList<>();
        for (int i = 0; i < batches.size(); i++) {
            if (coversWholeGap(gaps, batches.get(i).yield())) worthwhile.add(i);
        }
        if (worthwhile.isEmpty()) {
            return new Choice(List.of(), 0, "路过的矿都补不上现在还缺的东西，不顺手采");
        }
        long cap = budget.capTicks();
        Plan best = new Plan(List.of(), 0, 0);
        // 各种采法一起比：选「省下的替代方案代价 − 多付的绕行」最大的一种；
        // 保守情形打平或亏就不采，并列时按先少绕、再少采几处挑一种，再并列就取先看到的。
        // 完全平手时保留先看到的矿，尤其是同一格同时符合物品名和标签的情况。
        for (int mask = 1; mask < (1 << worthwhile.size()); mask++) {
            List<Integer> picked = new ArrayList<>();
            for (int i = 0; i < worthwhile.size(); i++) {
                if ((mask & (1 << i)) != 0) picked.add(worthwhile.get(i));
            }
            List<Batch> route = visitOrder(here, picked.stream().map(batches::get).toList());
            long added = addedTicks(here, nextStop, route);
            if (added > PER_DETOUR_MAX_TICKS || budget.usedTicks() + added > cap) continue;
            if (!fits(route, freeSlots, spareDurability)) continue;
            long saving = detourSaving(gaps, unionYield(route));
            long profit = saving - added;
            boolean better = profit > best.profit()
                    || profit == best.profit() && profit > 0
                    && (added < best.addedTicks() || added == best.addedTicks()
                        && picked.size() < best.batches().size());
            if (better) best = new Plan(route, added, profit);
        }
        if (best.profit() <= 0) {
            return new Choice(List.of(), 0, "顺路采要绕的刻数不比以后专门补齐省，先不采");
        }
        StringBuilder describes = new StringBuilder();
        for (Batch batch : best.batches()) {
            if (!describes.isEmpty()) describes.append("、");
            describes.append(batch.describe());
        }
        return new Choice(best.batches(), best.addedTicks(), "顺路采 " + describes + "，约多花 "
                + seconds(best.addedTicks()) + " 秒，省下以后专门补齐的约 " + seconds(best.profit()) + " 秒");
    }

    /** 一种采法的账：采哪几处、多付多少刻、净省多少刻。profit 大于零才值得采。 */
    private record Plan(List<Batch> batches, long addedTicks, long profit) {}

    // 核对一组尚未排好顺序的候选，返回沿报价路线走到主矿的总刻数。
    static long wholeTicks(WorldPosition here, WorldPosition nextStop, List<Batch> picked) {
        return routeTicks(here, nextStop, visitOrder(here, picked));
    }

    // 报价和实际交给挖掘的清单沿用同一顺序，避免先越过脚边的矿、再从主矿折返。
    private static List<Batch> visitOrder(WorldPosition here, List<Batch> picked) {
        WorldPosition from = here;
        List<Batch> remaining = new ArrayList<>(picked);
        List<Batch> order = new ArrayList<>(picked.size());
        while (!remaining.isEmpty()) {
            int nearest = 0;
            double nearestDistance = Double.MAX_VALUE;
            for (int i = 0; i < remaining.size(); i++) {
                double distance = from == null ? 0 : distanceBlocks(from, remaining.get(i).at());
                if (distance < nearestDistance) {
                    nearestDistance = distance;
                    nearest = i;
                }
            }
            Batch batch = remaining.remove(nearest);
            order.add(batch);
            from = batch.at();
        }
        return List.copyOf(order);
    }

    // 走路各段的距离（double）先累计，最后折刻舍入一次：分段各舍各的会把每段的零头都各自进位或丢掉，
    // 累计后再舍只对总账舍一次。挖与换手本来就是整数刻，直接加。
    // 直取与绕行必须有可比较的起止位置，缺一端时只保留主任务。
    private static long routeTicks(WorldPosition here, WorldPosition nextStop, List<Batch> picked) {
        if (here == null || nextStop == null) return Long.MAX_VALUE;
        WorldPosition from = here;
        double travel = 0;
        long work = 0;
        for (Batch batch : picked) {
            travel += distanceBlocks(from, batch.at()) * TICKS_PER_BLOCK * STRAIGHT_LINE_ALLOWANCE;
            work += (long) batch.mineTicks() + batch.switchTicks();
            from = batch.at();
        }
        travel += distanceBlocks(from, nextStop) * TICKS_PER_BLOCK * STRAIGHT_LINE_ALLOWANCE;
        // 跨维度等无法比较的路程不能与挖掘时间相加后溢出成负数。
        long walking = Math.round(travel);
        return walking > Long.MAX_VALUE - work ? Long.MAX_VALUE : work + walking;
    }

    // 多付的绕行：绕行整段减去本来要走的直取那段（两边同一把尺子折刻，差值就是多走的路加挖加换手）。
    // 跨维度没有可比较的直取段，不能把两个无法量出的距离相减。
    private static long addedTicks(WorldPosition here, WorldPosition nextStop, List<Batch> picked) {
        long whole = routeTicks(here, nextStop, picked);
        if (whole == Long.MAX_VALUE) return whole;
        if (here.dimension() != null && nextStop.dimension() != null
                && !here.dimension().equals(nextStop.dimension())) return Long.MAX_VALUE;
        long direct = Math.round(distanceBlocks(here, nextStop) * TICKS_PER_BLOCK * STRAIGHT_LINE_ALLOWANCE);
        return Math.max(0, whole - direct);
    }

    // 余空位与剩下的耐久装不装得下这一批：装不下就不采，不为可选的顺手采挤占主任务要用的。
    private static boolean fits(List<Batch> route, int freeSlots, int spareDurability) {
        int slots = 0;
        int durability = 0;
        // 同一格既能掉指定物品又能补标签欠账时，两批只能取其一，不能靠重复开采同一格赚两次路费。
        Set<WorldPosition> cells = new HashSet<>();
        for (Batch batch : route) {
            for (var cell : batch.cells()) if (!cells.add(cell)) return false;
            slots += batch.slots();
            durability += batch.durability();
        }
        return slots <= freeSlots && durability <= spareDurability;
    }

    // 顺路带回的有限库存逐项抵扣未来缺口：补齐的件数按每件操作代价省下，整趟同箱路费只在
    // 同箱缺口全部补齐时免一次；只补一部分仍要为剩下的跑这趟，不走整趟路费。
    private static long detourSaving(List<Gap> gaps, Map<String, Integer> taken) {
        double saved = 0;
        Map<String, Integer> left = new LinkedHashMap<>(taken);
        Map<WorldPosition, Long> sharedWalk = new LinkedHashMap<>();
        Map<WorldPosition, Boolean> allCovered = new LinkedHashMap<>();
        for (Gap gap : gaps) {
            if (gap.laterCostTicks() == null) continue;
            // 同一份顺采收获按清单依次分配。只有分给前一项后剩下的件数能继续抵下一项。
            int available = left.getOrDefault(gap.item(), 0);
            int have = Math.min(available, gap.missing());
            left.put(gap.item(), available - have);
            long walk = gap.container() == null ? 0 : Math.min(gap.walkTicks(), gap.laterCostTicks());
            double perItem = (double) (gap.laterCostTicks() - walk) / Math.max(1, gap.missing());
            saved += LongTermValue.detour(List.of(new LongTermValue.Demand(1, new int[] {gap.missing()})),
                    have, 0, perItem, 0, 0, 1);
            if (gap.container() != null) {
                sharedWalk.putIfAbsent(gap.container(), walk);
                allCovered.merge(gap.container(), have >= gap.missing(), Boolean::logicalAnd);
            }
        }
        for (var entry : sharedWalk.entrySet()) {
            if (!allCovered.get(entry.getKey())) continue;
            saved += LongTermValue.detour(List.of(new LongTermValue.Demand(1, new int[] {1})), 1,
                    entry.getValue(), 0, 0, 0, 1);
        }
        return Math.round(saved);
    }

    // 单独采一种可能省不下一趟，仍要保留，连同另一样一起比。
    private static boolean coversWholeGap(List<Gap> gaps, Map<String, Integer> yield) {
        for (Gap gap : gaps) {
            if (gap.laterCostTicks() != null && yield.getOrDefault(gap.item(), 0) >= gap.missing()) return true;
        }
        return false;
    }

    // 几处合起来的产出：每样按几处加起来的件数算。
    private static Map<String, Integer> unionYield(List<Batch> route) {
        Map<String, Integer> union = new LinkedHashMap<>();
        for (Batch batch : route) {
            batch.yield().forEach((item, count) -> union.merge(item, count, Integer::sum));
        }
        return union;
    }

    // 两点直线距离（格）；跨维度没法直接量，当最远算，这样的候选不会被选中。
    private static double distanceBlocks(WorldPosition a, WorldPosition b) {
        if (a.dimension() != null && b.dimension() != null && !a.dimension().equals(b.dimension())) {
            return Double.MAX_VALUE / 4;
        }
        double dx = (double) a.x() - b.x();
        double dy = (double) a.y() - b.y();
        double dz = (double) a.z() - b.z();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private static long seconds(long ticks) {
        return Math.round(ticks / 20.0);
    }
}
