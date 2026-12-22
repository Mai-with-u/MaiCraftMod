// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.spi;

import java.util.List;

import org.maiwithu.maicraft.kernel.ability.GoalEstimate;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Problem;

/**
 * 来源对一次问询的回答：能给多少、代价多少、有什么风险；给不了就说清为什么。
 * 引擎收集所有来源的回答再挑最省事的路，回答本身不决定先后。
 */
public sealed interface SourceQuote {

    /** 来源的名字，写进结果让 LLM 看到问过谁，例如"身上的背包""记得的箱子"。 */
    String source();

    /** 首次开箱经验给的界：一处就能拿够的概率下界、至少见到一件的概率上界。 */
    record Probe(double enoughLower, double anyUpper) {}

    /** 开过前一只箱子后，下一站仍按本次范围和两处落差算。没有开箱经验时只算路。 */
    record Visit(double reachBlocks, Probe probe) {

        /** 落差大的箱子要绕路，只加到排序代价，不能冒充实际距离。 */
        public static double depthPenalty(WorldPosition here, WorldPosition at) {
            if (at.dimension() != null && here.dimension() != null && !at.dimension().equals(here.dimension())) {
                return 0;
            }
            double drop = Math.abs((double) at.y() - here.y());
            return drop <= 24 ? 0 : drop;
        }

        /** 连走时去掉从起点量的路费和落差，保留这一处的开箱动作。 */
        public double from(WorldPosition here, Offer stop) {
            double distance = GoalEstimate.Ending.at(here, 0).distanceTo(stop.at());
            if (distance > reachBlocks) return Double.POSITIVE_INFINITY;
            return distance + depthPenalty(here, stop.at()) + stop.cost().workBlocks() - stop.cost().distanceBlocks()
                    + stop.cost().fallbackTicks() / AcquisitionCost.ticksPerBlock();
        }
    }

    /**
     * 能给：从这里能拿到多少、要走多远做多少动作。
     *
     * @param source          来源的名字，写进结果让 LLM 看到问过谁
     * @param obtainableCount 能拿到的数量；-1 表示还没打开看过、不知道有多少（例如只记得那里有只箱子）
     * @param cost            拿到它的代价
     * @param risk            要留意的事，例如"没开过，不确定里面有什么"；没有就为 null
     * @param hint            来源自己认的线索（哪个箱子、哪条配方），引擎原样带回去不解读
     * @param searching       要出去找：只知道往哪去找、走着看碰上才有（出去找猎物、沿矿层挖通道碰矿）；
     *                        知道东西在哪一格的（看得见、记得、网络里查得到、就在脚下）为假。估算按它分档
     * @param at              拿到东西时角色会在哪一格（箱子、站点、资源点）；来源不报精确位置时为 null，
     *                        估算只保留"从出发点到目标最远这么远"的范围，不把它当成回到原地
     * @param visit           连续开箱时从前一处走来的取货范围与开箱经验；其他来源留空
     * @param digging         照这份报价动手要挖的方块与格数；不挖方块的报价为 null。
     *                        只算主需求要挖的格，不含动手那一趟顺手采并进来的格——顺路采的取舍在动手时另算
     */
    record Offer(String source, int obtainableCount, AcquisitionCost cost, String risk,
            String hint, boolean searching, WorldPosition at, Digging digging, Visit visit) implements SourceQuote {

        /** 不提供连续取货的来源仍按普通报价参与。 */
        public Offer(String source, int obtainableCount, AcquisitionCost cost, String risk,
                String hint, boolean searching, WorldPosition at, Digging digging) {
            this(source, obtainableCount, cost, risk, hint, searching, at, digging, null);
        }

        /** 连续取货时这份报价能从上一站重算，其他来源不假设路线能拼起来。 */
        public Offer withVisit(double reach, Probe evidence) {
            return new Offer(source, obtainableCount, cost, risk, hint, searching, at, digging, new Visit(reach, evidence));
        }

        /** 有经验也不把未开箱算成确定有货。 */
        public Probe probe() {
            return visit == null ? null : visit.probe();
        }

        public Offer {
            if (obtainableCount != UNKNOWN_COUNT && obtainableCount <= 0) {
                throw new IllegalArgumentException("能拿到 0 件就不该报价，应回答给不了：" + source);
            }
        }

        /** 不带估算终点的报价：来源只报代价，多步估算按最远走了多少保留位置范围。 */
        public Offer(String source, int obtainableCount, AcquisitionCost cost, String risk,
                String hint, boolean searching) {
            this(source, obtainableCount, cost, risk, hint, searching, null, null);
        }

        /** 知道东西在哪的报价：绝大多数来源都是这样。 */
        public Offer(String source, int obtainableCount, AcquisitionCost cost, String risk, String hint) {
            this(source, obtainableCount, cost, risk, hint, false, null, null);
        }

        /** 数量明确、没有线索的报价。 */
        public Offer(String source, int obtainableCount, AcquisitionCost cost, String risk) {
            this(source, obtainableCount, cost, risk, "");
        }

        /** 同一份报价，改说成"要出去找、碰上才有"：出去找猎物、长程挖矿这类走着看的来源用。 */
        public Offer outToSearch() {
            return new Offer(source, obtainableCount, cost, risk, hint, true, at, digging, visit);
        }

        /** 同一份报价，补上拿到东西时角色会在哪一格；只给多步估算推演用。 */
        public Offer at(WorldPosition at) {
            return new Offer(source, obtainableCount, cost, risk, hint, searching, at, digging, visit);
        }

        /** 同一份报价，补上动手要挖的方块与格数；只给估算算工具耐久用。 */
        public Offer digging(Digging digging) {
            return new Offer(source, obtainableCount, cost, risk, hint, searching, at, digging, visit);
        }

        /** 数量未知的报价：只记得有个箱子、没开过的时候给。 */
        public static final int UNKNOWN_COUNT = -1;

        public boolean countUnknown() {
            return obtainableCount == UNKNOWN_COUNT;
        }
    }

    /**
     * 一段动手要挖的方块与格数：采掘按要挖几格（一挖就掉的每格一件）、碰运气挖按期望要挖几块、
     * 挖楼梯按要几件。只算主需求要挖的格，不含动手时顺手采并进来的格。
     * 估算用它问"这一段会用工具磨掉多少耐久"；不放进报价文字，动手以现场为准。
     *
     * @param blocks    要挖的格数
     * @param blockType 要挖的方块（用哪种工具按它算）
     */
    record Digging(int blocks, String blockType) {
    }

    /** 给不了：这次问询下这个来源没有货，reason 写清游戏里的事实。 */
    record Unavailable(String source, String reason) implements SourceQuote {
    }

    /** 超出许可：货可能有，但这次任务的许可不让动，problem 里写清要哪一项许可。 */
    record NeedsApproval(String source, Problem problem) implements SourceQuote {
    }

    /** 不支持：这类来源还没有实现或需要的模组没装；引擎不会在它身上空转。 */
    record Unsupported(String source, String reason) implements SourceQuote {
    }

    /**
     * 再问：来源还在看现场（附近的方块还没扫完），这一刻说不准有没有；
     * 引擎等一会儿再问遍，不把"还没看完"当成"没有"，等太久才按给不了收场。
     */
    record NotYet(String source, String reason) implements SourceQuote {
    }

    /**
     * 一个来源同时对几处候选报价：例如同一档里的几只箱子各带着自己的位置、库存和一次性成本。
     * 引擎按每份报价分别挑，不会因为只留第一只而把同档其余候选丢掉；每份报价报的来源名应一致。
     */
    record Offers(List<Offer> offers) implements SourceQuote {

        public Offers {
            offers = List.copyOf(offers);
            if (offers.isEmpty()) throw new IllegalArgumentException("几处报价至少要有一处");
        }

        @Override public String source() {
            return offers.getFirst().source();
        }
    }
}
