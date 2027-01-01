// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.planning;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.behavior.experience.RouteCost;
import org.maiwithu.maicraft.behavior.experience.ActionCosts.Activity;
import org.maiwithu.maicraft.behavior.experience.ActionCosts;
import org.maiwithu.maicraft.behavior.travel.spi.TravelOffer;
import org.maiwithu.maicraft.behavior.travel.spi.TravelVia;
import org.maiwithu.maicraft.kernel.result.Problem;

/**
 * 行程规划的取舍，纯函数：这一段走路、坐哪种方式，还是哪条路都走不了。
 * 不指定方式时近处（水平 32 格内、高差 6 格内）直接走；远处或走路刚走不通就比报价，挑预计最快的那份
 * （所以同一层有电梯能到目标层时坐电梯，不硬爬楼）。指定了方式就只用它，它给不出报价如实结束，不悄悄改走路；
 * 它已经送过一段、剩下的就是首尾的步行。试过的报价（方式、起点、终点）这一趟不再试。
 */
public final class TravelPlanner {

    /** 近处：水平这么多格内、高差这么多格内直接走。 */
    static final int NEAR_HORIZONTAL = 32;
    static final int NEAR_VERTICAL = 6;
    /** 走路估速：每刻多少格（每秒 4.3 格）。 */
    static final double WALK_BLOCKS_PER_TICK = 4.3 / 20.0;

    private TravelPlanner() {}

    /** 规划的结论。 */
    public sealed interface Plan {
        /** 这一段走路。 */
        record Walk() implements Plan {}

        /** 这一段用这份报价。 */
        record Ride(TravelOffer offer) implements Plan {}

        /** 哪条路都走不了：原因写在问题里。 */
        record DeadEnd(Problem problem) implements Plan {}
    }

    /** 一种方式答不出的原因：哪一种送不了（不支持、送不到、话说错了）和一句原因。 */
    public record Declined(TravelVia via, Problem.Kind kind, String reason) {}

    /**
     * 挑这一段怎么走。
     * 仅供测试：动作经验不带世界时钟（时刻一直是 -1），不接经验学习，各方式的耗时只按原始估算比较。
     *
     * @param via             指定的方式；没指定为 null
     * @param from            角色脚下
     * @param to              目的地中心；只用指定的方式、不往别处去时为 null
     * @param walkFailedHere  从这里走路刚走不通（无路、地形挡住、困住、缺垫料）
     * @param rodeAlready     这一趟已经用指定的方式送过一段
     * @param offers          各方式这一轮给的报价
     * @param declined        各方式这一轮说送不了的原因
     * @param tried           这一趟试过的报价（{@link #key}）
     */
    public static Plan choose(String via, BlockPos from, BlockPos to, boolean walkFailedHere, boolean rodeAlready,
            List<TravelOffer> offers, List<Declined> declined, Set<String> tried) {
        return choose(via, from, to, walkFailedHere, rodeAlready, offers, declined, tried, new ActionCosts(), null);
    }

    /** 经验只改可行路线间的时间比较，是否在向目标靠近仍按实际几何距离。 */
    static Plan choose(String via, BlockPos from, BlockPos to, boolean walkFailedHere, boolean rodeAlready,
            List<TravelOffer> offers, List<Declined> declined, Set<String> tried, ActionCosts costs, String dimension) {
        // 试过的不再试；送完离目的地反而不近的不算往前送（电梯往下、车往反方向开）。
        // 没有目的地（只坐电梯换楼层）：只看指定的方式自己挑的那份。
        List<TravelOffer> fresh = offers.stream().filter(offer -> !tried.contains(key(offer)))
                .filter(offer -> to == null || walkTicks(offer.to(), to) < walkTicks(from, to)).toList();
        if (TravelVia.WALK.name().equals(via)) return new Plan.Walk();
        if (via != null) {
            // 指定的方式送过一段，剩下的就是首尾的步行；还没送过就只看它的报价，给不出就如实结束。
            if (rodeAlready) return new Plan.Walk();
            Optional<TravelOffer> mine = fresh.stream().filter(offer -> offer.via().name().equals(via))
                    .min(Comparator.comparingDouble(offer -> total(offer, from, to, costs, dimension)));
            if (mine.isPresent()) return new Plan.Ride(mine.get());
            if (offers.stream().anyMatch(offer -> offer.via().name().equals(via))) {
                return new Plan.DeadEnd(Problem.of(Problem.Kind.UNREACHABLE, "指定的 " + via + " 这一趟能试的都试过了，没送到",
                        "看 segments 里每段停在哪、为什么，换别的方式或不指定 via"));
            }
            Optional<Declined> why = declined.stream().filter(answer -> answer.via().name().equals(via)).findFirst();
            return new Plan.DeadEnd(why.map(answer -> Problem.of(answer.kind(), "指定的 " + via + " 送不了：" + answer.reason(),
                            answer.kind() == Problem.Kind.INVALID_PARAMETER ? "照原因里说的改一下再试"
                                    : "换别的方式，或不指定 via 让它自己挑"))
                    .orElse(Problem.of(Problem.Kind.UNSUPPORTED, "指定的 " + via + " 这里用不上（没有回答）",
                            "换别的方式，或不指定 via 让它自己挑")));
        }
        if (to == null) {
            return new Plan.DeadEnd(Problem.of(Problem.Kind.INVALID_PARAMETER, "没说去哪，也没指定用什么方式",
                    "给 target，或给 via 与这种方式的参数（例如 via=elevator 加 floor）"));
        }
        // 没指定：近处只问也适合短途的方式；远处比"走过去"和"坐这段再走完剩下的"谁快，走路刚走不通就只比别的方式。
        if (near(from, to) && !walkFailedHere) {
            // 仅让近处也值得比较的方式参与，仍按包括首尾步行的总时间挑。
            fresh = fresh.stream().filter(offer -> offer.via().compareNearby()).toList();
        }
        Optional<TravelOffer> fastest = fresh.stream().min(Comparator.comparingDouble(offer -> total(offer, from, to, costs, dimension)));
        if (!walkFailedHere && (fastest.isEmpty() || walk(dimension, from, to).price(costs) <= total(fastest.get(), from, to, costs, dimension))) {
            return new Plan.Walk();
        }
        if (fastest.isPresent()) return new Plan.Ride(fastest.get());
        return new Plan.DeadEnd(Problem.of(Problem.Kind.UNREACHABLE, "从这里走不过去，也没有别的方式能送"
                + reasons(declined), null));
    }

    /** 各方式说送不了的原因，接在说明后面；都没说就是空串。 */
    public static String reasons(List<Declined> declined) {
        List<String> reasons = new ArrayList<>();
        for (Declined answer : declined) reasons.add(answer.via().name() + "：" + answer.reason());
        return reasons.isEmpty() ? "" : "（" + String.join("；", reasons) + "）";
    }

    /** 坐这一段再走完剩下的，一共要多少刻；没有目的地时只算这一段。 */
    public static long total(TravelOffer offer, BlockPos to) {
        return offer.estimatedTicks() + (to == null ? 0 : walkTicks(offer.to(), to));
    }

    /** 单独步行也从真实站位起算。只给目的柱时不把占位的高度当作要下挖的深度。 */
    public static RouteCost walk(WorldPosition at, TravelDestination destination) {
        if (at == null) return null;
        BlockPos from = new BlockPos(at.x(), at.y(), at.z());
        return walk(at.dimension(), from, destination.aimFrom(from));
    }

    public static RouteCost walk(String dimension, BlockPos from, BlockPos to) {
        return RouteCost.of(Activity.TRAVEL, dimension, TravelVia.WALK.name(), from, to, walkTicks(from, to));
    }

    static RouteCost ride(String dimension, BlockPos from, TravelOffer offer) {
        return RouteCost.of(Activity.TRAVEL, dimension, offer.via().name(), from, offer.to(), offer.estimatedTicks());
    }

    /** 乘坐报价含从脚下到上车点的路，下车后另问当地的步行经验。 */
    static double total(TravelOffer offer, BlockPos from, BlockPos to, ActionCosts costs, String dimension) {
        return ride(dimension, from, offer).price(costs)
                + (to == null ? 0 : walk(dimension, offer.to(), to).price(costs));
    }

    /** 近处：水平 32 格内、高差 6 格内。 */
    public static boolean near(BlockPos from, BlockPos to) {
        double dx = to.getX() - from.getX();
        double dz = to.getZ() - from.getZ();
        return Math.sqrt(dx * dx + dz * dz) <= NEAR_HORIZONTAL && Math.abs(to.getY() - from.getY()) <= NEAR_VERTICAL;
    }

    /** 平地用同一套步速把多花的时间折回格数，供探索比较走这一段的收益。 */
    public static double walkBlocks(double ticks) {
        return ticks * WALK_BLOCKS_PER_TICK;
    }

    /** 走路要多少刻的估计：水平距离加两倍高差，按每秒 4.3 格。 */
    public static long walkTicks(BlockPos from, BlockPos to) {
        double dx = to.getX() - from.getX();
        double dz = to.getZ() - from.getZ();
        double length = Math.sqrt(dx * dx + dz * dz) + 2.0 * Math.abs(to.getY() - from.getY());
        return Math.round(length / WALK_BLOCKS_PER_TICK);
    }

    /** 一份报价的身份：方式、起点、终点；试过的这一趟不再试。 */
    public static String key(TravelOffer offer) {
        return offer.via().name() + "|" + offer.from().toShortString() + "|" + offer.to().toShortString();
    }
}
