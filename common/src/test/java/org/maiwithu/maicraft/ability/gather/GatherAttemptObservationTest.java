// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.gather;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.ability.gather.GatherTaskTestDoubles.FakeActions;
import org.maiwithu.maicraft.ability.gather.GatherTaskTestDoubles.FakeBackpack;
import org.maiwithu.maicraft.ability.gather.GatherTaskTestDoubles.FakeWorld;
import org.maiwithu.maicraft.ability.gather.GatherTaskTestDoubles.NoToolsNeeded;
import org.maiwithu.maicraft.behavior.acquire.mining.ChainMiningLedger;
import org.maiwithu.maicraft.behavior.experience.ActionAttempt;
import org.maiwithu.maicraft.behavior.experience.ActionExperience;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.CostPart;
import org.maiwithu.maicraft.behavior.experience.ExperienceMode;
import org.maiwithu.maicraft.behavior.experience.ExperienceModel;
import org.maiwithu.maicraft.behavior.permission.PermissionCheck;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.game.interaction.DigToolUse;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.task.CloseReason;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TickResult;
import org.maiwithu.maicraft.game.player.PlayerContext;

/** 直接采集的真实任务链：动过手才记，挖穿与没掉落入包的证据不同，取消不冒充失败。 */
class GatherAttemptObservationTest {
    private static final WorldPosition AT = WorldPosition.here(10, 64, 10);
    private static final Permissions PERMS = Permissions.DEFAULT;
    private long tick;

    private TickContext at(long gameTick) {
        return new TickContext() {
            @Override public long gameTick() { return gameTick; }
            @Override public PlayerContext player() { return null; }
        };
    }

    private PermissionCheck permission() {
        return new PermissionCheck(new Protection((dimension, x, y, z) -> Optional.empty(), () -> List.of(),
                name -> Optional.empty(), "self"), entityId -> Optional.empty());
    }

    private AttemptCollector collector(ActionExperience history) {
        return new AttemptCollector(history, attempt -> {}, () -> tick, ExperienceMode.OBSERVE);
    }

    private GatherSpot blockSpot(String expected) {
        return new GatherSpot(AT, false, null, expected, PERMS, false, "采集测试方块");
    }

    private GatherTask task(FakeBackpack bag, FakeActions actions, String expected, AttemptCollector collector) {
        return new GatherTask(blockSpot(expected), actions, actions, new NoToolsNeeded(),
                new FakeWorld("minecraft:stone", false), null, actions, permission(), bag, null, null, PERMS,
                new ChainMiningLedger(), collector);
    }

    private void run(GatherTask task) {
        task.start(at(0));
        for (int i = 1; i <= 200; i++) {
            TickResult result = task.tick(at(i));
            if (result instanceof TickResult.Finished) {
                task.close(CloseReason.FINISHED);
                return;
            }
        }
        throw new AssertionError("采集没有跑完");
    }

    @Test
    void 直接采集成功记录工具磨损与未知资源_重复收尾只留一条() {
        var bag = new FakeBackpack();
        var actions = new FakeActions(bag, "minecraft:cobblestone", 1);
        actions.dugWith = List.of(new DigToolUse("石镐", "minecraft:stone_pickaxe", 1, 3, 4, 10, false));
        var history = new ActionExperience(() -> tick, () -> {}, new ExperienceModel());
        var task = task(bag, actions, "minecraft:cobblestone", collector(history));
        run(task);
        task.close(CloseReason.FINISHED);
        assertEquals(1, history.size());
        ActionAttempt attempt = history.snapshot().getFirst();
        assertEquals(AttemptEnd.DONE, attempt.end());
        assertEquals("minecraft:cobblestone", attempt.key().task());
        assertEquals("dig", attempt.key().method());
        assertEquals(3, attempt.cost().wear(), 1e-12);
        assertTrue(attempt.activeTicks() > 0);
        assertTrue(attempt.unobserved().contains(CostPart.HP));
        assertTrue(attempt.unobserved().contains(CostPart.ITEMS));
        assertFalse(attempt.unobserved().contains(CostPart.WEAR));
        assertTrue(attempt.remaining().isEmpty());
    }

    @Test
    void 挖开但目标没进包记失败和缺口_取消记取消且不动手不记() {
        var bag = new FakeBackpack();
        var actions = new FakeActions(bag, "minecraft:dirt", 1);
        var history = new ActionExperience(() -> tick, () -> {}, new ExperienceModel());
        run(task(bag, actions, "minecraft:cobblestone", collector(history)));
        assertEquals(1, history.size());
        var failed = history.snapshot().getFirst();
        assertEquals(AttemptEnd.BLOCKED, failed.end());
        assertEquals("NEED_ITEM", failed.failure());
        assertEquals(1.0, failed.remaining().get("minecraft:cobblestone"), 1e-12);
        assertFalse(failed.unobserved().contains(CostPart.WEAR));

        var idleHistory = new ActionExperience(() -> tick, () -> {}, new ExperienceModel());
        var idle = task(new FakeBackpack(), new FakeActions(new FakeBackpack(), "minecraft:dirt", 1),
                "minecraft:cobblestone", collector(idleHistory));
        idle.start(at(0));
        idle.close(CloseReason.CANCELLED);
        assertEquals(0, idleHistory.size());

        var cancelHistory = new ActionExperience(() -> tick, () -> {}, new ExperienceModel());
        var cancelBag = new FakeBackpack();
        var cancel = task(cancelBag, new FakeActions(cancelBag, "minecraft:cobblestone", 1),
                "minecraft:cobblestone", collector(cancelHistory));
        cancel.start(at(0));
        cancel.tick(at(1));
        cancel.close(CloseReason.CANCELLED);
        assertEquals(1, cancelHistory.size());
        assertEquals(AttemptEnd.CANCELLED, cancelHistory.snapshot().getFirst().end());
    }

    @Test
    void 关闭扩展学习后采集原结果与动作序列保持原样且历史为空() {
        var onBag = new FakeBackpack();
        var onActions = new FakeActions(onBag, "minecraft:cobblestone", 1);
        var onHistory = new ActionExperience(() -> tick, () -> {}, new ExperienceModel());
        run(task(onBag, onActions, "minecraft:cobblestone", collector(onHistory)));
        var offBag = new FakeBackpack();
        var offActions = new FakeActions(offBag, "minecraft:cobblestone", 1);
        var offHistory = new ActionExperience(() -> tick, () -> {}, new ExperienceModel());
        run(task(offBag, offActions, "minecraft:cobblestone", AttemptCollector.disabled()));
        assertEquals(onActions.log, offActions.log);
        assertEquals(onBag.stacks.getFirst().count(), offBag.stacks.getFirst().count());
        assertEquals(1, onHistory.size());
        assertEquals(0, offHistory.size());
    }
}
