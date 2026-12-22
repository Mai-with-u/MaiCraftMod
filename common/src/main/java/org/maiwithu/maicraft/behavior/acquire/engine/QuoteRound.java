// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.ToIntFunction;

import org.maiwithu.maicraft.behavior.acquire.observe.EvidenceEntry;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemSource;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;

/**
 * 一轮问价的判断：把各来源对同一次请求的回答分好类，给得了的按总代价排成候选去处。
 * 动手挑路（引擎问遍来源后选路）与估算挑路（只问价不拿）共用这一份判断；
 * 有来源还没看清现场时是等是如实说不知道、做砸过的来源划不划掉，由两条路径各自决定，这里只做纯计算。
 */
final class QuoteRound {

    private QuoteRound() {}

    /** 一个来源对这次问询的回答：判断只看回答本身，动手时按来源找到执行的人。 */
    record Answered(ItemSource source, SourceQuote quote) {}

    /** 排进候选的一处：报价连同报价来自的来源，执行时按它找动手的人。 */
    record Chosen(ItemSource source, SourceQuote.Offer offer) {}

    /**
     * 一轮问价的判断结果：{@code candidates} 是按总代价排好、凑够件数的候选，顺序就是执行的顺序；
     * {@code refusals} 是其余来源没给成的回答，按问的先后排——超出愿意走的距离的报价在原位转成"给不了"。
     */
    record Sorted(List<Chosen> candidates, List<SourceQuote> refusals, List<Chosen> considered) {

        Sorted {
            candidates = List.copyOf(candidates);
            refusals = List.copyOf(refusals);
            considered = List.copyOf(considered);
        }

        /** 有来源还没看清现场（回答里带着"再问"）：等不等、怎么向调用方说，由挑路的路径自己定。 */
        boolean stillLooking() {
            return refusals.stream().anyMatch(SourceQuote.NotYet.class::isInstance);
        }
    }

    /**
     * 从一轮回答里挑出值得去试的来源并分好类：
     * 报价上的名字在 {@code excludedOffers} 里的（做砸了划掉的）整条跳过，不进候选也不算给不了；
     * 超出 {@code maxDistanceBlocks} 的报价转成"在愿意走的几格之外"的给不了，挡在候选之外；
     * 余下给不了的按原样收进 refusals，给得了的经 {@link AcquisitionSelector#choose} 排序凑够件数。
     */
    static Sorted sort(List<Answered> answers, int stillNeeded, Double maxDistanceBlocks, Set<String> excludedOffers) {
        return sort(answers, stillNeeded, maxDistanceBlocks, excludedOffers, ignored -> 0);
    }

    /** 扑空过几处就少推演几处，不能把已经不会再试的那一站当成退路。 */
    static Sorted sort(List<Answered> answers, int stillNeeded, Double maxDistanceBlocks, Set<String> excludedOffers,
            ToIntFunction<String> failures) {
        List<Answered> flat = new ArrayList<>();
        for (Answered answered : answers) {
            if (answered.quote() instanceof SourceQuote.Offers many) {
                for (SourceQuote.Offer offer : many.offers()) flat.add(new Answered(answered.source(), offer));
            } else {
                flat.add(answered);
            }
        }
        List<Answered> offerable = new ArrayList<>();
        List<SourceQuote> refusals = new ArrayList<>();
        for (Answered answered : flat) {
            switch (answered.quote()) {
                // 报价写的来源名和来源自称的不一样时（同一来源分好几路报价），也按报价上的名字认划掉的：
                // 不然做砸了划掉的名字对不上，又来问价、又去跑同一趟，原地转圈。划掉的来源必另有当时的经过。
                case SourceQuote.Offer offer -> {
                    if (excludedOffers.contains(offer.source()) || excludedOffers.contains(offerKey(offer))) continue;
                    if (maxDistanceBlocks != null && offer.cost().distanceBlocks() > maxDistanceBlocks) {
                        refusals.add(new SourceQuote.Unavailable(offer.source(),
                                "在愿意走的 " + blocks(maxDistanceBlocks) + " 格之外"));
                    } else {
                        offerable.add(answered);
                    }
                }
                default -> refusals.add(answered.quote());
            }
        }
        // 每份报价都绑定出价的那一处，不能按内容合并。候选很多时也只需遍历一遍。
        var byOffer = new IdentityHashMap<SourceQuote.Offer, Chosen>();
        List<Chosen> considered = new ArrayList<>();
        for (Answered answer : offerable) {
            SourceQuote.Offer offer = (SourceQuote.Offer) answer.quote();
            Chosen choice = new Chosen(answer.source(), offer);
            considered.add(choice);
            byOffer.put(offer, choice);
        }
        List<Chosen> candidates = AcquisitionSelector.choose(
                considered.stream().map(Chosen::offer).toList(), stillNeeded).stream().map(byOffer::get).toList();
        // 开箱顺序改变了实际走的路。确定能凑齐时比较整段，只有试箱时才用开箱经验。
        candidates = StockedRoute.choose(candidates, considered, stillNeeded);
        if (candidates.size() == 1 && candidates.getFirst().offer().probe() != null) {
            Chosen first = candidates.getFirst();
            int attempts = ItemAcquisition.MAX_SPOT_FAILURES - failures.applyAsInt(first.offer().source());
            candidates = List.of(ProbeRoute.first(first, considered, attempts));
        }
        return new Sorted(candidates, refusals, considered);
    }

    /** 距离给人看的写法：整数不带小数点，例如 50 而不是 50.0。 */
    private static String blocks(double distance) {
        return distance == Math.floor(distance) ? String.valueOf((long) distance) : String.valueOf(distance);
    }

    /** 候选来源的一句说明：来源、能给几件、总代价，原样写进旁路记录供复查。 */
    static List<String> describe(List<Chosen> candidates) {
        return candidates.stream().map(chosen -> {
            SourceQuote.Offer offer = chosen.offer();
            String count = offer.countUnknown() ? "数量未知" : offer.obtainableCount() + "件";
            return chosen.source().describe() + "｜" + offer.source() + "｜" + count + "｜代价"
                    + Math.round(offer.cost().total());
        }).toList();
    }

    /**
     * 问价时看见的报价的旁路记录条目：说明照 describe 的写法，另带给得出几件与箱子位置，
     * 离线回放按位置把同一只箱子的重复询问归成一个样本；出去找的来源没位置，留空。
     */
    static List<EvidenceEntry> evidenceOf(List<Chosen> considered) {
        return considered.stream().map(chosen -> {
            SourceQuote.Offer offer = chosen.offer();
            String count = offer.countUnknown() ? "数量未知" : offer.obtainableCount() + "件";
            return new EvidenceEntry(chosen.source().describe() + "｜" + offer.source() + "｜" + count + "｜代价"
                            + Math.round(offer.cost().total()),
                    offer.countUnknown() ? -1 : offer.obtainableCount(),
                    EvidenceEntry.positionText(offer.at()), "", "");
        }).toList();
    }

    /** 同一来源下某一份具体报价的键：来源名加线索，用于只划掉做不成的那一处而不牵连同来源别的候选。 */
    static String offerKey(SourceQuote.Offer offer) {
        return offer.source() + "\u0000" + offer.hint();
    }
}
