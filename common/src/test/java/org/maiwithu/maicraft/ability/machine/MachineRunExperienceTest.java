// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.maiwithu.maicraft.ability.machine.MachineRunTaskTestDoubles.CELL;
import static org.maiwithu.maicraft.ability.machine.MachineRunTaskTestDoubles.INGOT;
import static org.maiwithu.maicraft.ability.machine.MachineRunTaskTestDoubles.PLATE;
import static org.maiwithu.maicraft.ability.machine.MachineRunTaskTestDoubles.Rig;
import static org.maiwithu.maicraft.ability.machine.MachineRunTaskTestDoubles.positionOf;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.ability.machine.MachineRunTaskTestDoubles.WholeRun;
import org.maiwithu.maicraft.ability.machine.spi.FuelUse;
import org.maiwithu.maicraft.ability.machine.spi.MachineState;
import org.maiwithu.maicraft.behavior.experience.ActionAttempt;
import org.maiwithu.maicraft.behavior.experience.ActionExperience;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.AttemptKey;
import org.maiwithu.maicraft.behavior.experience.AttemptLog;
import org.maiwithu.maicraft.behavior.experience.CostAmount;
import org.maiwithu.maicraft.behavior.experience.ExperienceMode;
import org.maiwithu.maicraft.behavior.experience.ExperienceModel;
import org.maiwithu.maicraft.behavior.recipe.RecipeLookup;
import org.maiwithu.maicraft.behavior.recipe.RecipeViewer;
import org.maiwithu.maicraft.behavior.recipe.ShownIngredient;
import org.maiwithu.maicraft.behavior.recipe.ShownRecipe;
import org.maiwithu.maicraft.behavior.recipe.ShownStack;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.TickResult;

/** 机器工序经历：工序身份、批量与真实加工先验分开记，旧粗粒度读数不冒充具体工序，任务链按证据收场。 */
class MachineRunExperienceTest {
    private static final String MILL = "create:millstone";
    private static final String TARGET = "minecraft:gravel";
    private static final String DIM = "minecraft:overworld";
    private static final long NOW = 2000;

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static ShownRecipe recipe(String id, String inputItem, JsonObject definition) {
        return new ShownRecipe(id, "create:milling", "研磨",
                List.of(ShownStack.item(MILL, "石磨", 1)),
                List.of(ShownIngredient.of(ShownStack.item(inputItem, inputItem, 1))),
                List.of(), List.of(ShownStack.item(TARGET, "砾石", 1)), definition);
    }

    private static MachineRunExperience learned(ActionExperience history) {
        var collector = new AttemptCollector(history, AttemptLog.NONE, () -> NOW, ExperienceMode.APPLY);
        var world = new MachineWorldView() {
            @Override public Optional<Spot> playerSpot() {
                return Optional.of(new Spot(CELL, DIM));
            }

            @Override public Optional<BlockState> stateAt(BlockPos at) {
                return Optional.empty();
            }
        };
        var viewer = new RecipeViewer() {
            @Override public String name() { return "test"; }
            @Override public boolean importsOtherViewers() { return false; }
            @Override public Readiness readiness() { return Readiness.yes(); }
            @Override public List<ShownRecipe> making(String id) { return List.of(); }
            @Override public List<ShownRecipe> using(String id) { return List.of(); }
            @Override public List<ShownRecipe> atWorkstation(String id) { return List.of(); }
        };
        var services = new MachineServices(() -> null, world, List.of(), List.of(),
                (dimension, center, radius) -> ReadsMachineArea.Round.empty(false),
                new RecipeLookup(List.of(), viewer), null, null, null, id -> Optional.empty(),
                name -> Optional.empty(), Map.of(), List.of(), List.of(), collector);
        return new MachineRunExperience(services);
    }

    private static void record(MachineRunExperience experience, ShownRecipe recipe, int ticks, long[] tick) {
        experience.begin(recipe, MILL, TARGET, 1, CELL, tick[0]++);
        for (int i = 0; i < ticks; i++) experience.advance(tick[0]++);
        experience.finish(AttemptEnd.DONE, "");
    }

    @Test
    void 同机同类同格数两配方分开记_按实测选快配方且对调历史与候选顺序都一致() {
        var slow = recipe("test:mill_cobblestone", "minecraft:cobblestone", null);
        var fast = recipe("test:mill_granite", "minecraft:granite", null);
        var history = new ActionExperience(() -> NOW, () -> {}, new ExperienceModel());
        var experience = learned(history);
        long[] tick = {1};
        for (int i = 0; i < 5; i++) {
            record(experience, slow, 200, tick);
            record(experience, fast, 10, tick);
        }
        assertEquals(10, history.size());
        assertEquals(2, history.snapshot().stream().map(ActionAttempt::key).distinct().count(),
                "两条配方不能再挤在同一个键下");
        double slowScore = experience.recipePreference(slow, MILL, TARGET, 1, CELL, NOW);
        double fastScore = experience.recipePreference(fast, MILL, TARGET, 1, CELL, NOW);
        assertTrue(slowScore > fastScore, slowScore + " vs " + fastScore);
        for (List<ShownRecipe> order : List.of(List.of(slow, fast), List.of(fast, slow))) {
            var chosen = MachineRecipeChoice.choose(order, TARGET, 1, wanted -> 0,
                    candidate -> experience.recipePreference(candidate, MILL, TARGET, 1, CELL, NOW));
            assertEquals("test:mill_granite", chosen.recipeId());
        }
        // 对调历史：圆石更快，花岗岩更慢；候选两种顺序都应选圆石。
        var swapped = new ActionExperience(() -> NOW, () -> {}, new ExperienceModel());
        var opposite = learned(swapped);
        long[] secondTick = {1};
        for (int i = 0; i < 5; i++) {
            record(opposite, slow, 10, secondTick);
            record(opposite, fast, 200, secondTick);
        }
        for (List<ShownRecipe> order : List.of(List.of(slow, fast), List.of(fast, slow))) {
            var chosen = MachineRecipeChoice.choose(order, TARGET, 1, wanted -> 0,
                    candidate -> opposite.recipePreference(candidate, MILL, TARGET, 1, CELL, NOW));
            assertEquals("test:mill_cobblestone", chosen.recipeId());
        }
    }

    @Test
    void 缺配方编号按可见原料与加工语义区分_旧粗粒度读数不参与新工序排序() {
        var granite = recipe(null, "minecraft:granite", null);
        var cobble = recipe(null, "minecraft:cobblestone", null);
        assertFalse(MachineRunExperience.identity(granite).equals(MachineRunExperience.identity(cobble)));
        var history = new ActionExperience(() -> NOW, () -> {}, new ExperienceModel());
        var experience = learned(history);
        long[] tick = {1};
        for (int i = 0; i < 5; i++) {
            record(experience, cobble, 200, tick);
            record(experience, granite, 10, tick);
        }
        assertEquals(2, history.snapshot().stream().map(ActionAttempt::key).distinct().count());
        for (List<ShownRecipe> order : List.of(List.of(cobble, granite), List.of(granite, cobble))) {
            var chosen = MachineRecipeChoice.choose(order, TARGET, 1, wanted -> 0,
                    candidate -> experience.recipePreference(candidate, MILL, TARGET, 1, CELL, NOW));
            assertEquals(MachineRunExperience.identity(granite), MachineRunExperience.identity(chosen));
        }
        // 旧粗粒度读数：只按类别与原料格数记的旧键，不匹配新工序，同档保持原顺序。
        var legacyHistory = new ActionExperience(() -> NOW, () -> {}, new ExperienceModel());
        legacyHistory.observe(new ActionAttempt("old-coarse", "", "",
                new AttemptKey(DIM, TARGET, "machine_run/create:milling/1", MILL, "6/64/6"),
                200, 1, 1, 1000, 5, 5, 999, 0, CostAmount.time(5), AttemptEnd.DONE, "",
                true, 1000, Map.of(), null, "", -1, "", Set.of()));
        var legacyExperience = learned(legacyHistory);
        assertTrue(Double.isNaN(legacyExperience.recipePreference(cobble, MILL, TARGET, 1, CELL, NOW)));
        var chosen = MachineRecipeChoice.choose(List.of(cobble, granite), TARGET, 1, wanted -> 0,
                candidate -> legacyExperience.recipePreference(candidate, MILL, TARGET, 1, CELL, NOW));
        assertEquals(MachineRunExperience.identity(cobble), MachineRunExperience.identity(chosen));
        // 可见加工时长也是配方语义的一部分：同原料同产物但加工时长不同，不共用一个键。
        JsonObject shortTime = new JsonObject();
        shortTime.addProperty("processing_time", 100);
        JsonObject longTime = new JsonObject();
        longTime.addProperty("processing_time", 200);
        assertFalse(MachineRunExperience.identity(recipe(null, "minecraft:cobblestone", shortTime))
                .equals(MachineRunExperience.identity(recipe(null, "minecraft:cobblestone", longTime))));
    }

    @Test
    void 批量进工序键且先验按加工时长乘批次_未记过的批量不借别的批次读数() {
        JsonObject definition = new JsonObject();
        definition.addProperty("processing_time", 100);
        var timed = recipe("test:timed", "minecraft:cobblestone", definition);
        var history = new ActionExperience(() -> NOW, () -> {}, new ExperienceModel());
        var experience = learned(history);
        long[] tick = {1};
        experience.begin(timed, MILL, TARGET, 3, CELL, tick[0]++);
        for (int i = 0; i < 5; i++) experience.advance(tick[0]++);
        experience.finish(AttemptEnd.DONE, "");
        var row = history.snapshot().getFirst();
        assertEquals(300.0, row.rawTicks(), 1e-9, "先验按单批加工时长乘批次");
        assertTrue(row.key().method().contains("id:test:timed") && row.key().method().endsWith("/b3"),
                row.key().method());
        assertTrue(Double.isNaN(experience.recipePreference(timed, MILL, TARGET, 1, CELL, NOW)),
                "一批的先验不能直接顶替三批的经历");
        assertTrue(Double.isFinite(experience.recipePreference(timed, MILL, TARGET, 3, CELL, NOW)));
    }

    @Test
    void 存量与稀有度等硬档优先_经历评分只在同档里起作用() {
        var infested = recipe("test:mill_infested", "minecraft:infested_cobblestone", null);
        var cobble = recipe("test:mill_cobble", "minecraft:cobblestone", null);
        var history = new ActionExperience(() -> NOW, () -> {}, new ExperienceModel());
        var experience = learned(history);
        long[] tick = {1};
        for (int i = 0; i < 5; i++) {
            record(experience, infested, 5, tick);
            record(experience, cobble, 200, tick);
        }
        double infestedScore = experience.recipePreference(infested, MILL, TARGET, 1, CELL, NOW);
        double cobbleScore = experience.recipePreference(cobble, MILL, TARGET, 1, CELL, NOW);
        assertTrue(infestedScore < cobbleScore);
        var byRarity = MachineRecipeChoice.choose(List.of(infested, cobble), TARGET, 1, wanted -> 0,
                candidate -> experience.recipePreference(candidate, MILL, TARGET, 1, CELL, NOW));
        assertEquals(MachineRunExperience.identity(cobble), MachineRunExperience.identity(byRarity),
                "稀有原料档不能被更快的历史推翻");
        // 存量档：身上有圆石、没有花岗岩，即使花岗岩经历更快也先选身上够料的。
        var granite = recipe("test:mill_granite", "minecraft:granite", null);
        var stockedByStock = MachineRecipeChoice.choose(List.of(granite, cobble), TARGET, 1,
                wanted -> wanted.specifier().equals("minecraft:cobblestone") ? 2 : 0,
                candidate -> experience.recipePreference(candidate, MILL, TARGET, 1, CELL, NOW));
        assertEquals(MachineRunExperience.identity(cobble), MachineRunExperience.identity(stockedByStock),
                "存量满足档优先于经历评分");
    }

    private static MachineServices withAttempts(Rig rig, AttemptCollector collector) {
        MachineServices s = rig.services;
        return new MachineServices(s.context(), s.world(), s.machineTypes(), s.networkReaders(), s.area(),
                s.recipes(), s.needs(), s.close(), s.interactions(), s.seenTargets(), s.places(),
                s.blockLimits(), s.placementRules(), s.itemSettings(), collector);
    }

    private static TaskResult run(Rig rig, MachineRunTask task) {
        task.start(rig.tick());
        for (int i = 0; i < 3000; i++) {
            if (rig.step(task) instanceof TickResult.Finished finished) return finished.result();
        }
        throw new AssertionError("机器任务没有在三千刻内收尾");
    }

    /** 从真实机器任务采集一笔，没有配方的动作也能结算，但不会混到某种工序的预测里。 */
    private static ActionAttempt observed(Rig rig, MachineRunInput input, TaskResult.Status expected) {
        var history = new ActionExperience();
        var collector = new AttemptCollector(history, AttemptLog.NONE, () -> rig.ticks, ExperienceMode.APPLY);
        var result = run(rig, new MachineRunTask(input, withAttempts(rig, collector)));
        assertEquals(expected, result.status(), result.summary());
        assertEquals(1, history.size());
        var row = history.snapshot().getFirst();
        assertTrue(row.cost().ticks() > 0);
        assertEquals(0, row.parallelTicks());
        return row;
    }

    @Test
    void 整段施工按实际完成情况结算_不把蓝图名作为工序身份() {
        for (boolean complete : List.of(true, false)) {
            var rig = new Rig();
            rig.type.fullRun = request -> Optional.of(new WholeRun(5, complete, List.of()));
            var input = new MachineRunInput(positionOf(CELL), null, 1, true, 5,
                    Permissions.DEFAULT, "house.nbt", CELL, 90);
            var row = observed(rig, input, complete ? TaskResult.Status.DONE : TaskResult.Status.PARTIAL);
            assertEquals(complete ? AttemptEnd.DONE : AttemptEnd.BLOCKED, row.end());
            assertEquals(1, row.cost().ticks());
            assertEquals(0, row.rawTicks());
            assertFalse(row.key().toString().contains("house.nbt"));
            assertEquals("machine_run/full", row.key().method());
        }
    }

    @Test
    void 投燃料与开机分开计时_不要求等待产物() {
        var fuel = new Rig();
        fuel.type.fuel = FuelUse.fuel("煤");
        fuel.type.feedActions.add(new MachineTestDoubles.Scripted(1, () -> {}));
        var row = observed(fuel, new MachineRunInput(positionOf(CELL), "minecraft:coal", 8, true, false, 5,
                Permissions.DEFAULT), TaskResult.Status.DONE);
        assertEquals(AttemptEnd.DONE, row.end());
        assertEquals("machine_run/fuel", row.key().method());
        assertEquals(1, fuel.needs.requests.size());
        var power = new Rig();
        power.type.state = () -> new MachineState(MachineState.Activity.OFFLINE, null, null, List.of(), Map.of(), "");
        var switched = observed(power, new MachineRunInput(positionOf(CELL), null, 1, true, 5,
                Permissions.DEFAULT), TaskResult.Status.DONE);
        assertEquals("machine_run/switch", switched.key().method());
        assertEquals(List.of(CELL), power.clicks.clicked);
    }

    @Test
    void 出口连续没有增量只记一次受阻_不重复投料() {
        var rig = new Rig();
        rig.menuMachineMakes(0);
        var row = observed(rig, new MachineRunInput(positionOf(CELL), PLATE, 2, true, 300,
                Permissions.DEFAULT), TaskResult.Status.PARTIAL);
        assertEquals(AttemptEnd.BLOCKED, row.end());
        assertEquals(1, rig.needs.requests.size());
    }

    @Test
    void 等够产物才算完工_不等出货保留预计周期且不编造加工实绩() {
        Rig full = new Rig();
        full.machineRunsAtFullSpeed();
        var doneHistory = new ActionExperience(() -> full.ticks, () -> {}, new ExperienceModel());
        var doneCollector = new AttemptCollector(doneHistory, AttemptLog.NONE, () -> full.ticks,
                ExperienceMode.APPLY);
        TaskResult result = run(full, new MachineRunTask(
                new MachineRunInput(positionOf(CELL), PLATE, 2, true, true, 5, Permissions.DEFAULT),
                withAttempts(full, doneCollector)));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        var finished = doneHistory.snapshot().stream()
                .filter(row -> !row.key().area().isEmpty()).findFirst().orElseThrow();
        assertEquals(AttemptEnd.DONE, finished.end());
        assertEquals(0, finished.parallelTicks());
        assertEquals(400.0, finished.rawTicks(), 1e-9, "两批按默认周期各 200 刻");
        assertEquals("FINISHED", finished.failure());

        Rig noWait = new Rig();
        JsonObject definition = new JsonObject();
        definition.addProperty("processing_time", 100);
        ShownRecipe timed = new ShownRecipe("test:pressing/plate", "test:pressing", "压制",
                List.of(ShownStack.item("test:press", "测试压机", 1)),
                List.of(ShownIngredient.of(ShownStack.item(INGOT, "铁锭", 1))),
                List.of(), List.of(ShownStack.item(PLATE, "铁板", 1)), definition);
        noWait.viewer.putMaking(PLATE, List.of(timed));
        noWait.type.state = () -> new MachineState(MachineState.Activity.OFFLINE, null, null, List.of(),
                Map.of(), "");
        noWait.type.feedActions.add(new MachineTestDoubles.Scripted(1, () -> { }));
        noWait.type.takeActions.add(new MachineTestDoubles.Scripted(1, () -> { }));
        var leftHistory = new ActionExperience(() -> noWait.ticks, () -> {}, new ExperienceModel());
        var leftCollector = new AttemptCollector(leftHistory, AttemptLog.NONE, () -> noWait.ticks,
                ExperienceMode.APPLY);
        TaskResult left = run(noWait, new MachineRunTask(
                new MachineRunInput(positionOf(CELL), PLATE, 3, true, false, 300, Permissions.DEFAULT),
                withAttempts(noWait, leftCollector)));
        assertEquals(TaskResult.Status.DONE, left.status(), left.summary());
        var row = leftHistory.snapshot().stream().filter(attempt -> !attempt.key().area().isEmpty())
                .findFirst().orElseThrow();
        assertEquals(AttemptEnd.UNKNOWN, row.end(), "没等出货不能当成完工");
        assertEquals("left_running", row.failure());
        assertEquals(0, row.parallelTicks(), "没看到出货，不能凭三批各一百刻的预计周期填实测");
        assertEquals(300.0, row.rawTicks(), 1e-9);
        assertTrue(row.cost().ticks() < 300, "身体只付了投料与开机，没有把无人值守加工混进已等时间");
    }

    private static ShownRecipe pressing(String id, int cycleTicks) {
        JsonObject definition = new JsonObject();
        definition.addProperty("processing_time", cycleTicks);
        return new ShownRecipe(id, "test:pressing", "压制",
                List.of(ShownStack.item("test:press", "测试压机", 1)),
                List.of(ShownIngredient.of(ShownStack.item(INGOT, "铁锭", 1))),
                List.of(), List.of(ShownStack.item(PLATE, "铁板", 1)), definition);
    }

    private static String runFor(ActionExperience history, List<ShownRecipe> order, long base,
                                 ExperienceMode mode) {
        Rig rig = new Rig();
        rig.machineRunsAtFullSpeed();
        rig.viewer.putMaking(PLATE, order);
        rig.viewer.putAtWorkstation("test:press", order);
        var collector = new AttemptCollector(history, AttemptLog.NONE, () -> base + rig.ticks, mode);
        TaskResult result = run(rig, new MachineRunTask(
                new MachineRunInput(positionOf(CELL), PLATE, 1, true, true, 60, Permissions.DEFAULT),
                withAttempts(rig, collector)));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        return ((MachineRunDetails) result.details()).recipe().recipeId();
    }

    @Test
    void 真实机器任务链先跑出两条同档配方读数后才翻转_无读数与观察档保持排头() {
        var slow = pressing("test:pressing/slow", 200);
        var fast = pressing("test:pressing/fast", 10);
        var history = new ActionExperience(() -> 0L, () -> {}, new ExperienceModel());
        assertEquals("test:pressing/slow", runFor(history, List.of(slow, fast), 0, ExperienceMode.APPLY),
                "冷启动没有读数保持列表排头");
        assertEquals(1, history.size());
        // 下一次把另一条排到前面：它还没有读数，顺序不变，但真实跑完后也留下自己的确认读数。
        assertEquals("test:pressing/fast", runFor(history, List.of(fast, slow), 1000, ExperienceMode.APPLY));
        assertEquals(2, history.size());
        assertEquals(2, history.snapshot().stream().map(ActionAttempt::key).distinct().count());
        // 两条都有真实任务读数后，候选恢复原顺序也会按实测把更快的配方换到前面。
        assertEquals("test:pressing/fast", runFor(history, List.of(slow, fast), 2000, ExperienceMode.APPLY),
                "真实任务链积累两条读数后经验翻转同档选择");
        // 关闭与观察档保留原排头；观察档仍可记录这一次真实运行。
        for (ExperienceMode mode : List.of(ExperienceMode.OFF, ExperienceMode.OBSERVE)) {
            var copy = new ActionExperience(() -> 0L, () -> {}, new ExperienceModel());
            copy.restore(history.snapshot());
            assertEquals("test:pressing/slow", runFor(copy, List.of(slow, fast), 3000, mode),
                    mode + " 应保持原排头配方");
        }
    }

    @Test
    void 断电且没有产物按受阻记一笔_只投一次料且不冒充并行加工() {
        Rig rig = new Rig();
        rig.machineRunsAtFullSpeed();
        rig.type.feedActions.clear();
        int[] feeds = {0};
        rig.type.feedActions.add(new MachineTestDoubles.Scripted(1, () -> feeds[0]++));
        rig.type.state = () -> new MachineState(MachineState.Activity.OFFLINE, null, null,
                List.of(), Map.of(), "");
        var history = new ActionExperience(() -> rig.ticks, () -> {}, new ExperienceModel());
        var collector = new AttemptCollector(history, AttemptLog.NONE, () -> rig.ticks, ExperienceMode.APPLY);
        TaskResult result = run(rig, new MachineRunTask(
                new MachineRunInput(positionOf(CELL), PLATE, 1, true, true, 1, Permissions.DEFAULT),
                withAttempts(rig, collector)));
        assertTrue(result.status() != TaskResult.Status.DONE, "断电没有产物不能报完成：" + result.summary());
        assertEquals(1, feeds[0], "只投一次料，不能因没看到产物重复投");
        var row = history.snapshot().stream().filter(attempt -> !attempt.key().area().isEmpty())
                .findFirst().orElseThrow();
        assertEquals(AttemptEnd.BLOCKED, row.end());
        assertEquals(0, row.parallelTicks(), "没等到产出也没有开工后的并行窗口证据");
        assertTrue(row.cost().ticks() > 0);
    }
}
