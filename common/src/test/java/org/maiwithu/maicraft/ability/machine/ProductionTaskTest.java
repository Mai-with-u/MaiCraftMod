// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import java.util.HashMap;
import java.util.List;

import com.google.gson.JsonParser;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import org.maiwithu.maicraft.ability.machine.MachineRunTaskTestDoubles.Rig;
import org.maiwithu.maicraft.behavior.experience.ActionExperience;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptLog;
import org.maiwithu.maicraft.behavior.experience.ExperienceMode;
import org.maiwithu.maicraft.kernel.goal.Goal;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.StepContext;
import org.maiwithu.maicraft.kernel.goal.StepDecision;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.CloseReason;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TickResult;

import static org.junit.jupiter.api.Assertions.*;
import static org.maiwithu.maicraft.ability.machine.MachineRunTaskTestDoubles.CELL;
import static org.maiwithu.maicraft.ability.machine.MachineRunTaskTestDoubles.PLATE;

/** 两台有各自输出格的压机，按真实的单机备料、投料和回看阶段推进同一张生产单。 */
class ProductionTaskTest {
    private static final BlockPos SECOND = CELL.east();
    private final Rig rig = new Rig();
    private MachineServices services;
    private final ActionExperience history = new ActionExperience();

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private ProductionTask start(int after, boolean same, int made, int seconds) {
        rig.world.playerAt = CELL;
        rig.menuMachineMakes(0);
        rig.world.blocks.put(SECOND, Blocks.FURNACE.defaultBlockState());
        rig.type.feedActions.clear();
        var other = same ? CELL : SECOND;
        for (var cell : List.of(CELL, other)) {
            var exit = rig.clicks.menus.computeIfAbsent(cell, key -> new HashMap<>());
            rig.type.feedActions.add(new MachineTestDoubles.Scripted(1, () -> exit.merge(PLATE, made, Integer::sum)));
        }
        var jobs = List.of(new ProductionInput.Job(CELL, PLATE, 2, 0),
                new ProductionInput.Job(other, PLATE, 2, after));
        var collector = new AttemptCollector(history, AttemptLog.NONE, () -> rig.ticks, ExperienceMode.APPLY);
        var s = rig.services;
        services = new MachineServices(s.context(), s.world(), s.machineTypes(), s.networkReaders(), s.area(),
                s.recipes(), s.needs(), s.close(), s.interactions(), s.seenTargets(), s.places(),
                s.blockLimits(), s.placementRules(), s.itemSettings(), collector);
        var task = new ProductionTask(new ProductionInput(jobs, seconds, Permissions.DEFAULT), services);
        task.start(rig.tick());
        return task;
    }

    private TaskResult finish(ProductionTask task) {
        for (int i = 0; i < 3000; i++) {
            if (task.tick(rig.tick()) instanceof TickResult.Finished done) return done.result();
        }
        throw new AssertionError(task.describe());
    }

    @Test
    void 两台同时加工_先后投料_暂停后按原出口各收一次() {
        var task = start(0, false, 2, 30);
        for (int i = 0; i < 80; i++) task.tick(rig.tick());
        assertEquals(List.of(false, false), rig.clicks.lookCollects);
        task.pause();
        rig.ticks += 10;
        var result = finish(task);
        assertEquals(TaskResult.Status.DONE, result.status(), result::toString);
        assertEquals(List.of(false, false, true, true), rig.clicks.lookCollects);
        assertTrue(rig.ticks < 2 * LookBackSchedule.DEFAULT_CYCLE_TICKS, "应在第二个完整周期之前交齐");
        var details = assertInstanceOf(ProductionDetails.class, result.details());
        for (var job : details.jobs()) {
            var run = assertInstanceOf(MachineRunDetails.class, job.machine());
            assertEquals(2, run.produced());
            assertEquals(2, run.collected());
            assertEquals(1, run.looks());
        }
        assertEquals(2, history.size());
        assertTrue(history.snapshot().stream().anyMatch(row -> row.parallelTicks() > 0));
        assertTrue(history.snapshot().stream().allMatch(row -> row.cost().ticks() >= 200
                && row.activeTicks() < 100 && row.elapsedTicks() >= row.cost().ticks()));
    }

    @Test
    void 多次走近投料和回看占用身体不算作机器独自加工() {
        finish(start(0, true, 2, 30));
        var job = new ProductionInput.Job(CELL, PLATE, 2, 0);
        var estimate = new MachineRunExperience(services).estimate(job);
        assertTrue(estimate.feed() + estimate.collect() > 2, estimate.toString());
        assertTrue(estimate.processing() > 0);
    }

    @Test
    void 有依赖时收完再开下一台() {
        assertEquals(TaskResult.Status.DONE, finish(start(1, false, 2, 30)).status());
        assertEquals(List.of(false, true, false, true), rig.clicks.lookCollects);
        assertTrue(rig.ticks >= 2 * LookBackSchedule.DEFAULT_CYCLE_TICKS);
    }

    @Test
    void 同一台不同时投两回() {
        assertEquals(TaskResult.Status.DONE, finish(start(0, true, 2, 30)).status());
        assertEquals(List.of(false, true, false, true), rig.clicks.lookCollects);
    }

    @Test
    void 到上限没出货_依赖项不开工_另一台照做() {
        var first = start(0, false, 0, 1);
        first.close(CloseReason.CANCELLED);
        rig.type.feedActions.clear();
        rig.type.feedActions.add(new MachineTestDoubles.Scripted(1, () -> {}));
        rig.type.feedActions.add(new MachineTestDoubles.Scripted(1, () -> rig.clicks.menus.get(SECOND).put(PLATE, 2)));
        var task = new ProductionTask(new ProductionInput(List.of(
                new ProductionInput.Job(CELL, PLATE, 2, 0),
                new ProductionInput.Job(SECOND, PLATE, 2, 1),
                new ProductionInput.Job(SECOND, PLATE, 2, 2),
                new ProductionInput.Job(SECOND, PLATE, 2, 0)), 1, Permissions.DEFAULT), rig.services);
        task.start(rig.tick());
        var result = finish(task);
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result::toString);
        var jobs = assertInstanceOf(ProductionDetails.class, result.details()).jobs();
        assertEquals(TaskResult.Status.PARTIAL, jobs.getFirst().status());
        assertTrue(jobs.get(1).reason().contains("第 1 项"));
        assertTrue(jobs.get(2).reason().contains("第 2 项"));
        assertEquals(TaskResult.Status.DONE, jobs.getLast().status());
        assertEquals(3, result.remaining().size());
    }

    @Test
    void 取消保留两份实际投料且不在后台收货() {
        var task = start(0, false, 2, 30);
        for (int i = 0; i < 80; i++) task.tick(rig.tick());
        var result = task.close(CloseReason.CANCELLED);
        assertEquals(2, result.changes().stream().filter(c -> c.kind() == Change.Kind.ITEM_CONSUMED).count());
        assertEquals(2, history.size());
        assertTrue(history.snapshot().stream().noneMatch(row -> row.resolved()));
        assertEquals(List.of(false, false), rig.clicks.lookCollects);
    }

    @Test
    void 从模块接单_可引用后项_错误依赖与坐标不开工() {
        var module = new ProductionModule(rig.services);
        String row = "{'x':6,'y':64,'z':6,'item':'test:plate'}";
        String dependent = row.replace("6,'item'", "6,'after':[2],'item'");
        var parsed = module.spec().paramSpecs().parse(JsonParser.parseString(
                "{'jobs':[" + dependent + "," + row + "]}").getAsJsonObject());
        assertTrue(parsed.ok());
        var decision = module.decide(new StepContext() {
            @Override public Goal goal() { return Goal.of(module.spec().id(), null, parsed.params()); }
            @Override public int stepIndex() { return 0; }
            @Override public TickContext tick() { return null; }
        });
        var input = assertInstanceOf(ProductionInput.class, assertInstanceOf(StepDecision.Run.class, decision).input());
        assertEquals(2, input.jobs().getFirst().after());
        for (String invalid : List.of(dependent, dependent + "," + dependent.replace("[2]", "[1]"),
                row.replace("64", "2147483648"), row.replace("64", "1.5"), row.replace("item", "itme"))) {
            assertThrows(IllegalArgumentException.class, () ->
                    ProductionModule.parse(JsonParser.parseString("[" + invalid + "]").getAsJsonArray()));
        }
    }
}
