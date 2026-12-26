// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceContext;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.behavior.experience.AttemptAtom;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.AttemptKey;
import org.maiwithu.maicraft.behavior.experience.CostAmount;
import org.maiwithu.maicraft.behavior.experience.CostView;
import org.maiwithu.maicraft.behavior.experience.RecoveryPlanner;
import org.maiwithu.maicraft.behavior.experience.ResourcePrices;
import org.maiwithu.maicraft.game.interaction.DigTool;

/**
 * 取货只剩一件时的失败恢复图：当前缺口、工具条件与同批合法来源是可见状态，
 * 每个来源的已确认成功率与已付代价取自真实来源尝试；某个来源受阻后转入其余来源的恢复路径。
 * 只比较整条路径的均值与最差尾部；未知箱、查找型报价、连走报价、证据不足或预算耗尽都保留原挑路。
 */
final class SourceRecovery {
    private static final int DEFAULT_BUDGET = 4000;
    private static final int MAX_SOURCES = 3;
    private static final Logger LOG = LoggerFactory.getLogger(SourceRecovery.class);

    private SourceRecovery() {}

    static List<QuoteRound.Chosen> refine(AttemptCollector attempts, ItemRequest request, SourceContext context,
                                          QuoteRound.Sorted sorted, int stillNeeded) {
        return refine(attempts, request, context, sorted, stillNeeded, DEFAULT_BUDGET);
    }

    static List<QuoteRound.Chosen> refine(AttemptCollector attempts, ItemRequest request, SourceContext context,
                                          QuoteRound.Sorted sorted, int stillNeeded, int budget) {
        List<QuoteRound.Chosen> original = sorted.candidates();
        if (!attempts.mode().applies() || stillNeeded != 1 || sorted.considered().size() < 2) return original;
        long asOf = attempts.now();
        if (asOf < 0) return original;
        List<SourceQuote.Offer> offers = new ArrayList<>();
        List<QuoteRound.Chosen> legal = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        for (QuoteRound.Chosen chosen : sorted.considered()) {
            SourceQuote.Offer offer = chosen.offer();
            if (offer.countUnknown() || offer.searching() || offer.probe() != null || offer.visit() != null
                    || offer.obtainableCount() < 1) return original;
            if (!keys.add(QuoteRound.offerKey(offer))) return original;
            legal.add(chosen);
            offers.add(offer);
        }
        if (legal.size() < 2 || legal.size() > MAX_SOURCES) return original;
        List<Move> moves = new ArrayList<>();
        boolean anyEvidence = false;
        for (int i = 0; i < legal.size(); i++) {
            QuoteRound.Chosen chosen = legal.get(i);
            SourceQuote.Offer offer = chosen.offer();
            double raw = Math.max(1, offer.cost().expectedTicks());
            AttemptKey key = AcquisitionAttempt.key(chosen.source(), request, context, offer);
            var prior = List.of(new AttemptAtom(1, CostAmount.time(raw), AttemptEnd.DONE));
            CostView view = attempts.predict(key, raw, prior, asOf);
            anyEvidence |= view.matched() > 0;
            Move move = read(i, offer, view, raw);
            if (move == null) return original;
            moves.add(move);
        }
        if (!anyEvidence) return original;
        String visible = context.characterAt().dimension() + "|item:" + request.wanted().specifier()
                + "|need:" + stillNeeded + "|tool:" + tool(context);
        int full = (1 << moves.size()) - 1;
        Map<String, List<RecoveryPlanner.Move>> graph = graph(moves, visible, full);
        double unfinished = offers.stream().mapToDouble(offer -> Math.max(1, offer.cost().expectedTicks()))
                .min().orElse(1);
        var goal = new RecoveryPlanner.Goal(ResourcePrices.timeOnly(), Math.max(1, unfinished), 0, 0, 0, .9, .3);
        String start = node(full, visible);
        try {
            var plans = RecoveryPlanner.exact(graph, start, goal, budget);
            double best = Double.POSITIVE_INFINITY;
            int chosen = -1;
            for (var plan : plans) {
                String move = plan.policy().get(start);
                if (move == null || !move.startsWith("s")) continue;
                int index = Integer.parseInt(move.substring(1));
                if (plan.score() < best - 1e-9 || index < chosen && Math.abs(plan.score() - best) <= 1e-9) {
                    best = plan.score();
                    chosen = index;
                }
            }
            if (chosen < 0) return original;
            if (!original.isEmpty() && legal.get(chosen).equals(original.getFirst())) return original;
            return List.of(legal.get(chosen));
        } catch (RecoveryPlanner.BudgetExhausted | IllegalArgumentException exhausted) {
            LOG.warn("取货恢复图退回原报价顺序：{}", exhausted.getMessage());
            return original;
        }
    }

    private static String node(int mask, String visible) {
        return "acquire|" + visible + "|rem:" + mask;
    }

    // 每种剩余来源集合都枚举先走哪一个：成功就结束，失手则带着这次已付转入剩余来源集合继续。
    private static Map<String, List<RecoveryPlanner.Move>> graph(List<Move> moves, String visible, int full) {
        Map<String, List<RecoveryPlanner.Move>> graph = new HashMap<>();
        for (int mask = 1; mask <= full; mask++) {
            List<RecoveryPlanner.Move> at = new ArrayList<>();
            for (int i = 0; i < moves.size(); i++) {
                if ((mask & (1 << i)) == 0) continue;
                Move move = moves.get(i);
                int rest = mask & ~(1 << i);
                Map<String, String> next = new HashMap<>();
                if (rest != 0 && move.failMass() > 0) next.put(AttemptEnd.BLOCKED.name(), node(rest, visible));
                List<RecoveryPlanner.Outcome> outcomes = new ArrayList<>();
                if (move.doneMass() > 0) outcomes.add(new RecoveryPlanner.Outcome(move.doneMass(),
                        CostAmount.time(move.doneTicks() / move.doneMass()), AttemptEnd.DONE));
                if (move.failMass() > 0) outcomes.add(new RecoveryPlanner.Outcome(move.failMass(),
                        CostAmount.time(move.failTicks() / move.failMass()), AttemptEnd.BLOCKED));
                at.add(new RecoveryPlanner.Move("s" + i, outcomes, next));
            }
            graph.put(node(mask, visible), at);
        }
        return graph;
    }

    private static String tool(SourceContext context) {
        DigTool tool = context.digTool();
        if (tool == null) return "auto";
        return tool instanceof DigTool.Item item ? item.itemId() : "hand";
    }

    private record Move(int index, double doneMass, double doneTicks, double failMass, double failTicks) {}

    private static Move read(int index, SourceQuote.Offer offer, CostView view, double raw) {
        double doneMass = 0;
        double doneTicks = 0;
        double failMass = 0;
        double failTicks = 0;
        for (AttemptAtom atom : view.atoms()) {
            if (atom.end() == AttemptEnd.DIED) return null;
            if (atom.end() == AttemptEnd.DONE) {
                doneMass += atom.probability();
                doneTicks += atom.probability() * atom.cost().ticks();
            } else {
                failMass += atom.probability();
                failTicks += atom.probability() * atom.cost().ticks();
            }
        }
        // 风险与缺料折算在原报价里已经单列，折成同尺度的刻加在两个分支上，不丢非时间代价。
        double extra = (offer.cost().riskBlocks() + offer.cost().shortfallBlocks()) * AcquisitionCost.ticksPerBlock();
        doneTicks += doneMass * extra;
        failTicks += failMass * extra;
        if (doneMass + failMass <= 0) return null;
        return new Move(index, doneMass, doneTicks, failMass, failTicks);
    }
}
