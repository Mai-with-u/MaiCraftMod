// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.maiwithu.maicraft.behavior.acquire.FakeBackpack;
import org.maiwithu.maicraft.behavior.acquire.StubTick;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquireVia;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemSource;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceContext;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/** 问价记忆测试（ItemAcquisitionPriceMemoryTest）的离线替身：箱子、做剑来源与问价工厂都从这里拿。 */
final class ItemAcquisitionPriceMemoryTestDoubles {

    static final Permissions PERMISSIONS = Permissions.DEFAULT;
    static final String SWORD = "minecraft:wooden_sword";
    static final String PLANKS = "minecraft:oak_planks";

    static ItemRequest want(String item, int count) {
        return new ItemRequest(WantedItem.ofItem(item), count, "测试");
    }

    /** 一刻一刻推进，直到动作定局，返回终态。 */
    static ActionStatus runToSettlement(Action action) {
        for (int tick = 1; tick <= 50; tick++) {
            ActionStatus status = action.tick(new StubTick(tick));
            if (!(status instanceof ActionStatus.Running)) return status;
        }
        throw new AssertionError("五十刻还没定局");
    }

    /** 记得的箱子替身：只答木板，按给定的答案依次答（用完重复最后一条），记下每样东西被问了几次。 */
    static final class CountingChest implements ItemSource {
        final Map<String, Integer> asked = new HashMap<>();
        private final Deque<SourceQuote> answers = new ArrayDeque<>();
        private SourceQuote lastAnswer;
        /** 木板要得比这多时答不够；不限为 0。 */
        int onlyUpTo;

        CountingChest(SourceQuote... answers) {
            this.answers.addAll(List.of(answers));
        }

        @Override public String describe() {
            return "记得的箱子";
        }

        @Override public AcquireVia via() {
            return AcquireVia.CONTAINER;
        }

        @Override public SourceQuote quote(ItemRequest request, SourceContext context) {
            asked.merge(request.wanted().specifier(), 1, Integer::sum);
            if (!request.wanted().specifier().equals(PLANKS)) {
                return new SourceQuote.Unavailable("记得的箱子", "只有木板");
            }
            if (onlyUpTo > 0 && request.count() > onlyUpTo) {
                return new SourceQuote.Unavailable("记得的箱子", "只有 " + onlyUpTo + " 块");
            }
            if (!answers.isEmpty()) lastAnswer = answers.poll();
            return lastAnswer;
        }

        @Override public Optional<Action> begin(ItemRequest request, SourceQuote.Offer offer, SourceContext context) {
            return Optional.empty();
        }
    }

    /**
     * 做剑的来源替身：报价时像做法类来源排做法那样回头问木板的价——两条做法各问一遍，问不出时再问是不是还没看完；
     * 头几次报价答还在看现场，让引擎等一刻再问一轮。动手就把剑放进背包。
     */
    static class SwordCrafting implements ItemSource {
        ItemAcquisition engine;
        /** 每一轮报价时问到的木板价，按先后记。 */
        final List<Optional<Double>> plankPrices = new ArrayList<>();
        private final int notYetFirst;
        private final FakeBackpack backpack;

        SwordCrafting(int notYetFirst, FakeBackpack backpack) {
            this.notYetFirst = notYetFirst;
            this.backpack = backpack;
        }

        @Override public String describe() {
            return "自己做";
        }

        @Override public AcquireVia via() {
            return AcquireVia.CRAFT;
        }

        @Override public SourceQuote quote(ItemRequest request, SourceContext context) {
            if (!request.wanted().specifier().equals(SWORD)) {
                return new SourceQuote.Unavailable("自己做", "只做剑");
            }
            plankPrices.add(askPlanks());
            if (plankPrices.size() <= notYetFirst) {
                return new SourceQuote.NotYet("自己做", "木板附近还没看完");
            }
            return new SourceQuote.Offer("自己做", request.count(), new AcquisitionCost(0, 6), null);
        }

        // 两条做法都缺两块木板，各问一遍；问不出价时再问一遍是不是还没看完。
        protected Optional<Double> askPlanks() {
            engine.cheapestCost(want(PLANKS, 2), PERMISSIONS, true);
            Optional<Double> price = engine.cheapestCost(want(PLANKS, 2), PERMISSIONS, true);
            if (price.isEmpty()) engine.priceStillLooking(want(PLANKS, 2), PERMISSIONS, true);
            return price;
        }

        @Override public Optional<Action> begin(ItemRequest request, SourceQuote.Offer offer, SourceContext context) {
            return Optional.of(new Action() {
                @Override public ActionStatus tick(TickContext tick) {
                    backpack.add(SWORD, request.count());
                    return ActionStatus.done();
                }

                @Override public String describe() {
                    return "做剑";
                }
            });
        }
    }
}
