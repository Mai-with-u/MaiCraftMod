// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.acquire.FakeBackpack;
import org.maiwithu.maicraft.behavior.acquire.FakeOffhand;
import org.maiwithu.maicraft.behavior.acquire.FakeTags;
import org.maiwithu.maicraft.behavior.acquire.StubTick;
import org.maiwithu.maicraft.behavior.acquire.mining.ToolMaking;
import org.maiwithu.maicraft.behavior.acquire.observe.DecisionLog;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquireVia;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.acquire.spi.CookingLeftBehind;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemSource;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceContext;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.experience.ActionCosts;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/** 让引擎实际走完一次，再看问价和动手是否一起换路。 */
class AcquisitionAttemptTest {
    private static final String DIM = "minecraft:overworld";
    private static final ItemRequest ORE = new ItemRequest(WantedItem.ofItem("minecraft:raw_iron"), 1, "烧铁");
    private final FakeBackpack bag = new FakeBackpack(36);
    private final List<String> visits = new ArrayList<>();
    private int tick;
    private final ActionCosts costs = new ActionCosts(() -> tick, () -> {});

    private ItemAcquisition engine(ItemSource... sources) {
        return new ItemAcquisition(List.of(sources), bag, new FakeOffhand(), new FakeTags(),
                () -> new WorldPosition(0, 64, 0, DIM), Optional.empty(), 12, CookingLeftBehind.NONE,
                DecisionLog.NONE, ReadsReserveShortages.NONE, costs);
    }

    private ItemSource source(AcquireVia via, double walk, int duration, boolean fail) {
        return new ItemSource() {
            @Override public String describe() { return via.name(); }
            @Override public AcquireVia via() { return via; }
            @Override public SourceQuote quote(ItemRequest request, SourceContext context) {
                return new SourceQuote.Offer(describe(), 1, new AcquisitionCost(walk, 1), null);
            }
            @Override public Optional<Action> begin(ItemRequest request, SourceQuote.Offer offer, SourceContext context) {
                visits.add(describe());
                return Optional.of(new Action() {
                    private int spent;
                    @Override public String describe() { return via.name(); }
                    @Override public ActionStatus tick(TickContext context) {
                        if (++spent < duration) return ActionStatus.progressed();
                        if (fail) return ActionStatus.failed(Problem.of(Problem.Kind.UNREACHABLE, "路断了"));
                        bag.add(request.wanted().itemId(), 1);
                        return ActionStatus.done();
                    }
                });
            }
        };
    }

    private void perform(Action action) {
        for (int i = 0; i < 800; i++) {
            var result = action.tick(new StubTick(++tick));
            if (result instanceof ActionStatus.Running) continue;
            assertInstanceOf(ActionStatus.Done.class, result);
            return;
        }
        throw new AssertionError("取货没有收尾");
    }

    @Test
    void 挖矿绕远或白跑都能改变下一次选择_回退的后继独立计时() {
        var mine = source(AcquireVia.MINE, 0, 150, true);
        var box = source(AcquireVia.CONTAINER, 2, 55, false);
        var engine = engine(mine, box);
        perform(engine.need(ORE, Permissions.DEFAULT));
        assertEquals(List.of("mine", "container"), visits);
        var attempts = costs.snapshot();
        assertEquals(150, attempts.getFirst().actual());
        assertTrue(attempts.getFirst().failed());
        assertEquals(55, attempts.getLast().actual());
        bag.stacks.clear();
        visits.clear();
        assertTrue(engine.estimate(ORE, Permissions.DEFAULT).how().contains("container"));
        assertEquals(attempts, costs.snapshot());
        perform(engine.need(ORE, Permissions.DEFAULT));
        assertEquals(List.of("container"), visits);
    }

    @Test
    void 确实挖到后只校准成功耗时_跨过暂停不扣时间_估算与行动都用新价() {
        var engine = engine(source(AcquireVia.MINE, 0, 170, false), source(AcquireVia.CONTAINER, 2, 50, false));
        Action action = engine.need(ORE, Permissions.DEFAULT);
        for (int i = 0; i < 20; i++) action.tick(new StubTick(++tick));
        action.pause();
        tick += 200;
        perform(action);
        assertEquals(170, costs.snapshot().getFirst().actual());
        assertEquals(47, costs.snapshot().getFirst().expected());
        bag.stacks.clear();
        assertTrue(engine.estimate(ORE, Permissions.DEFAULT).how().contains("container"));
        perform(engine.need(ORE, Permissions.DEFAULT));
        assertEquals(List.of("mine", "container"), visits);
    }

    @Test
    void 备工具整趟计时_没有开工就取消不学习() {
        var engine = engine(source(AcquireVia.CRAFT, 0, 350, false));
        String pick = "minecraft:wooden_pickaxe";
        var need = new ItemRequest(WantedItem.ofItem(pick), 1, "现做镐子");
        engine.actionForTool(need, Permissions.DEFAULT, null).close();
        assertTrue(costs.snapshot().isEmpty());
        perform(engine.actionForTool(need, Permissions.DEFAULT, null));
        assertTrue(ToolMaking.ticks(costs, DIM, pick) > 127);
        assertEquals(120, ToolMaking.ticks(costs, DIM, "minecraft:stone_pickaxe"));
    }
}
