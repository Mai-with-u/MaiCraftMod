// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.acquire.FakeBackpack;
import org.maiwithu.maicraft.behavior.acquire.FakeOffhand;
import org.maiwithu.maicraft.behavior.acquire.FakeTags;
import org.maiwithu.maicraft.behavior.acquire.FixedSpot;
import org.maiwithu.maicraft.behavior.acquire.StubTick;
import org.maiwithu.maicraft.behavior.acquire.observe.DecisionLog;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquireVia;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.acquire.spi.AlongTheWaySpending;
import org.maiwithu.maicraft.behavior.acquire.spi.CookingLeftBehind;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemSource;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceContext;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.inventory.ReadsReserveShortages;
import org.maiwithu.maicraft.behavior.inventory.ReserveShortage;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.maiwithu.maicraft.behavior.acquire.engine.ItemAcquisitionTestDoubles.PERMISSIONS;

/**
 * 引擎这一侧的顺路采集接线：为主需求启动一步采掘时，把同一张要货单里还缺的几样连同
 * 预留还差的几样经 alsoWanted 交给采掘来源，并带上顺路采集的预算账；别的来源（开箱顺路取货）
 * 不掺预留的东西；重新问价再动手是同一本预算账，不重新领。
 */
class AlongTheWayEngineTest {

    private final FakeBackpack backpack = new FakeBackpack(36);
    private final FakeOffhand offhand = new FakeOffhand();
    private final FakeTags tags = new FakeTags();

    /** 采掘来源替身：记下每次动手拿到的缺口清单与预算账，往背包里放一点要的东西好让引擎再回来。 */
    private final class MiningFake implements ItemSource {
        final List<List<String>> gapsSeen = new ArrayList<>();
        final List<AlongTheWaySpending> spendingSeen = new ArrayList<>();

        @Override public String describe() {
            return "采掘替身";
        }

        @Override public AcquireVia via() {
            return AcquireVia.MINE;
        }

        @Override public SourceQuote quote(ItemRequest request, SourceContext context) {
            return new SourceQuote.Offer(describe(), request.count(), new AcquisitionCost(4, 2), null);
        }

        @Override public Optional<Action> begin(ItemRequest request, SourceQuote.Offer offer, SourceContext context) {
            gapsSeen.add(context.alsoWanted().stream().map(gap -> gap.wanted().specifier() + "×" + gap.count()).toList());
            spendingSeen.add(context.alongTheWay());
            return Optional.of(new Action() {
                private boolean spent;

                @Override public ActionStatus tick(TickContext tick) {
                    // 像真来源一样把这次顺路采集的绕行记上账，再往背包里放一件要的东西。
                    if (!spent) {
                        spent = true;
                        if (context.alongTheWay() != null) context.alongTheWay().spend(50);
                        backpack.add(request.wanted().specifier(), 1);
                    }
                    return ActionStatus.done();
                }

                @Override public String describe() {
                    return "挖一点";
                }
            });
        }
    }

    /** 容器来源替身：问价时记下看到的缺口清单，自己永远没货（好让单子落到采掘来源头上时对比）。 */
    private static final class ContainerFake implements ItemSource {
        final List<List<String>> gapsSeen = new ArrayList<>();

        @Override public String describe() {
            return "容器替身";
        }

        @Override public AcquireVia via() {
            return AcquireVia.CONTAINER;
        }

        @Override public SourceQuote quote(ItemRequest request, SourceContext context) {
            gapsSeen.add(context.alsoWanted().stream().map(gap -> gap.wanted().specifier()).toList());
            return new SourceQuote.Unavailable(describe(), "替身没有货");
        }

        @Override public Optional<Action> begin(ItemRequest request, SourceQuote.Offer offer, SourceContext context) {
            return Optional.empty();
        }
    }

    private ItemAcquisition engine(ReadsReserveShortages reserveShortages, ItemSource... sources) {
        return new ItemAcquisition(List.of(sources), backpack, offhand, tags, new FixedSpot(0, 64, 0),
                Optional.empty(), ItemAcquisition.DEFAULT_MAX_DEPTH, CookingLeftBehind.NONE,
                DecisionLog.NONE, reserveShortages);
    }

    private ActionStatus runToSettlement(Action action) {
        for (int tick = 1; tick <= 200; tick++) {
            ActionStatus status = action.tick(new StubTick(tick));
            if (!(status instanceof ActionStatus.Running)) return status;
        }
        throw new AssertionError("两百刻还没定局，引擎在原地打转");
    }

    @Test
    void 采掘动手时缺口清单带单子里还缺的几样_预算账两趟是同一本() {
        MiningFake mining = new MiningFake();
        ItemRequest iron = new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 2, "工具准备");
        runToSettlement(engine(ReadsReserveShortages.NONE, mining).need(iron, PERMISSIONS));

        assertEquals(2, mining.gapsSeen.size(), "第一次挖到一件不够，重新问价再动手一次");
        // 单子里没有别样，缺口清单为空；预算账两趟是同一本，已花的刻累计不归零。
        assertTrue(mining.gapsSeen.getFirst().isEmpty());
        assertEquals(2, mining.spendingSeen.size());
        assertSame(mining.spendingSeen.getFirst(), mining.spendingSeen.getLast(), "重新问价不重新领预算");
        assertEquals(100, mining.spendingSeen.getLast().usedTicks(), "两趟各记 50 刻");
    }

    @Test
    void 预留还差的几样_只进采掘来源的缺口清单_容器来源不掺() {
        MiningFake mining = new MiningFake();
        ContainerFake container = new ContainerFake();
        ReadsReserveShortages reserves = () -> List.of(
                new ReserveShortage(WantedItem.ofItem("minecraft:coal"), 8));
        ItemRequest iron = new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 1, "工具准备");
        runToSettlement(engine(reserves, container, mining).need(iron, PERMISSIONS));

        // 采掘来源动手时看到预留还差的煤；容器来源（开箱顺路取货）问价时看不到它。
        assertTrue(mining.gapsSeen.stream().anyMatch(gaps -> gaps.contains("minecraft:coal×8")),
                "采掘的缺口清单带预留还差的煤：" + mining.gapsSeen);
        assertFalse(container.gapsSeen.stream().anyMatch(gaps -> gaps.contains("minecraft:coal")),
                "开箱顺路取货不掺预留的东西：" + container.gapsSeen);
    }

    @Test
    void 一次要几样_逐样各起一场_顺路采集的预算账整张单子一本() {
        MiningFake mining = new MiningFake();
        ItemRequest iron = new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 1, "工具准备");
        ItemRequest coal = new ItemRequest(WantedItem.ofItem("minecraft:coal"), 1, "工具准备");
        runToSettlement(engine(ReadsReserveShortages.NONE, mining).needSeveral(List.of(iron, coal), PERMISSIONS,
                ItemAcquisition.Scope.ALL, null, null));

        // 两样各起一场、各自动手一次：预算账是同一本，第一样花过的刻第二样接着算，不重新领。
        assertEquals(2, mining.spendingSeen.size());
        assertSame(mining.spendingSeen.getFirst(), mining.spendingSeen.getLast(), "换到下一样不重新领预算");
        assertEquals(100, mining.spendingSeen.getLast().usedTicks(), "两场各记 50 刻，累计不归零");
    }
}
