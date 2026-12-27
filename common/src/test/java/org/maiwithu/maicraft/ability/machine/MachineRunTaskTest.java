// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import org.maiwithu.maicraft.behavior.inventory.containers.BucketMenuDouble;
import java.time.Instant;
import java.util.Set;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.inventory.spi.NetworkStorage;
import org.maiwithu.maicraft.behavior.inventory.containers.FeedReport;
import org.maiwithu.maicraft.ability.machine.spi.FuelUse;
import org.maiwithu.maicraft.ability.machine.spi.IngredientFeed;
import org.maiwithu.maicraft.ability.machine.spi.FullRun;
import org.maiwithu.maicraft.ability.machine.spi.MachineRole;
import org.maiwithu.maicraft.ability.machine.spi.FeedPlan;
import org.maiwithu.maicraft.ability.machine.spi.MachineState;
import org.maiwithu.maicraft.ability.machine.spi.RunRequest;
import org.maiwithu.maicraft.behavior.recipe.GameRecipeTable;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.IdKind;
import org.maiwithu.maicraft.game.world.ReadsLocalizedNames;
import org.maiwithu.maicraft.behavior.recipe.RecipeLookup;
import org.maiwithu.maicraft.behavior.recipe.ShownIngredient;
import org.maiwithu.maicraft.behavior.recipe.ShownRecipe;
import org.maiwithu.maicraft.behavior.recipe.ShownStack;
import org.maiwithu.maicraft.kernel.goal.Goal;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.StepContext;
import org.maiwithu.maicraft.kernel.goal.StepDecision;
import org.maiwithu.maicraft.kernel.goal.Target;
import org.maiwithu.maicraft.kernel.param.ParseResult;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TickResult;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.maiwithu.maicraft.ability.machine.MachineRunTaskTestDoubles.CELL;
import static org.maiwithu.maicraft.ability.machine.MachineRunTaskTestDoubles.INGOT;
import static org.maiwithu.maicraft.ability.machine.MachineRunTaskTestDoubles.PLATE;
import static org.maiwithu.maicraft.ability.machine.MachineRunTaskTestDoubles.ReportedFeed;
import static org.maiwithu.maicraft.ability.machine.MachineRunTaskTestDoubles.Rig;
import static org.maiwithu.maicraft.ability.machine.MachineRunTaskTestDoubles.WholeRun;
import static org.maiwithu.maicraft.ability.machine.MachineRunTaskTestDoubles.infusingRecipe;
import static org.maiwithu.maicraft.ability.machine.MachineRunTaskTestDoubles.pressingRecipe;
import static org.maiwithu.maicraft.ability.machine.MachineRunTaskTestDoubles.positionOf;

/**
 * 用机器做东西的任务：选工序、备料、投料、开机只拨一次、出口只算新增、收产物按 collect；
 * 出口在界面里的投完料隔一个周期点开看、几回没出收手、被叫走回来接着等；产物掉地上的数那一块地、走过去捡。
 */
class MachineRunTaskTest {

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void 出够数量拿回背包_按完成收场() {
        Rig rig = new Rig();
        rig.machineRunsAtFullSpeed();
        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), PLATE, 2, true, 5,
                Permissions.DEFAULT));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        MachineRunDetails details = (MachineRunDetails) result.details();
        assertEquals(2, details.produced());
        assertEquals(2, details.collected());
        assertEquals("test:pressing", details.recipe().category());
        assertEquals(2, details.batches());
        assertEquals(1, details.fed().size());
        assertEquals(2, details.fed().get(0).count());
        assertTrue(result.changes().stream().anyMatch(change -> change.kind() == Change.Kind.ITEM_GAINED
                && PLATE.equals(change.what()) && change.count() == 2));
        assertTrue(result.changes().stream().anyMatch(change -> change.kind() == Change.Kind.ITEM_CONSUMED
                && INGOT.equals(change.what())));
        assertEquals(1, rig.needs.requests.size(), "一种原料一次备料请求，按批次放大");
        assertEquals(2, rig.needs.requests.get(0).count());
    }

    @Test
    void 投料前机内有冲突占槽物_先自动开窗取回腾空再备料投料() {
        Rig rig = new Rig();
        rig.machineRunsAtFullSpeed();
        // 模拟压印器槽内原本占着上一轮遗留物：没腾空前计划带着冲突说明与腾空动作，
        // 腾空动作跑完后槽位空了，重算的计划不再拦。
        boolean[] occupied = {true};
        boolean[] cleared = {false};
        rig.type.planScript = (recipe, batches) -> occupied[0]
                ? new FeedPlan(List.of(new FeedPlan.Entry(INGOT, batches, false)), List.of(),
                        Optional.of("压印器里还放着 minecraft:old_press，与这次要做的配方不兼容"),
                        Optional.of(new MachineTestDoubles.Scripted(1, () -> {
                            occupied[0] = false;
                            cleared[0] = true;
                            rig.world.carried.put(INGOT, 1);
                        })))
                : null;

        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), PLATE, 2, true, 5,
                Permissions.DEFAULT));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertTrue(cleared[0], "选定配方后先执行冲突槽清理动作");
        assertEquals(1, rig.needs.requests.get(0).count(), "从机器取回身上的 1 件原料直接计入已有，只补差额 1 件");
        MachineRunDetails details = (MachineRunDetails) result.details();
        assertTrue(details.notes().stream().anyMatch(note -> note.contains("取出了占槽的不兼容物品")),
                details.notes().toString());
    }

    @Test
    void 机器停着_走近右键拨一次再等() {
        Rig rig = new Rig();
        rig.type.state = () -> new MachineState(MachineState.Activity.OFFLINE, null, null, List.of(),
                Map.of(), "");
        // 只开机：没给 item，拨完开关就算完成。
        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), null, 1, true, 5,
                Permissions.DEFAULT));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(1, rig.close.calls);
        assertEquals(List.of(CELL), rig.clicks.clicked);
        assertTrue(result.summary().contains("已拨过开关"), result.summary());
    }

    @Test
    void 机器本来在转_不拨开关() {
        Rig rig = new Rig();
        rig.machineRunsAtFullSpeed();
        rig.type.state = () -> new MachineState(MachineState.Activity.RUNNING, null, null, List.of(),
                Map.of(), "");
        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), null, 1, true, 5,
                Permissions.DEFAULT));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(0, rig.clicks.clicked.size(), "在转就不拨");
    }

    @Test
    void 到等待上限还没出够_按部分完成附读数() {
        Rig rig = new Rig();
        rig.machineRunsAtFullSpeed();
        // 只出得出一半：投两批的料，出口只长出一件。
        rig.type.feedActions.clear();
        rig.type.feedActions.add(new MachineTestDoubles.Scripted(1,
                () -> rig.type.output.put(PLATE, rig.type.output.getOrDefault(PLATE, 0) + 1)));
        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), PLATE, 2, true, 1,
                Permissions.DEFAULT));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        assertEquals(1, ((MachineRunDetails) result.details()).produced());
        assertTrue(result.problem().message().contains("没等到全部产物"), result.problem().message());
    }

    @Test
    void collect为假_出了货也留在出口() {
        Rig rig = new Rig();
        rig.machineRunsAtFullSpeed();
        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), PLATE, 1, false, 5,
                Permissions.DEFAULT));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        // 机器投一次料出满一批（替身一次出两件）：出了就算数，不收就不该有拿到东西的变化。
        assertEquals(2, ((MachineRunDetails) result.details()).produced());
        assertEquals(0, ((MachineRunDetails) result.details()).collected());
        assertTrue(result.changes().stream().noneMatch(change -> change.kind() == Change.Kind.ITEM_GAINED),
                "不收就不该有拿到东西的变化");
    }

    @Test
    void 查不到这台机器能做的配方_按做不了说() {
        Rig rig = new Rig();
        rig.machineRunsAtFullSpeed();
        // 查看器只认另一台机器：压板配方挂在工作站 test:other 上。
        rig.viewer.putMaking(PLATE, List.of(new ShownRecipe("other:plate", "other", "其它",
                List.of(ShownStack.item("test:other", "别的机器", 1)),
                List.of(ShownIngredient.of(ShownStack.item(INGOT, "铁锭", 1))),
                List.of(), List.of(ShownStack.item(PLATE, "铁板", 1)), null)));
        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), PLATE, 1, true, 5,
                Permissions.DEFAULT));
        assertEquals(TaskResult.Status.FAILED, result.status());
        assertEquals(Problem.Kind.NOT_POSSIBLE_HERE, result.problem().kind());
    }

    @Test
    void 认不出的机器_按不支持结束() {
        Rig rig = new Rig();
        rig.machineRunsAtFullSpeed();
        rig.world.blocks.put(CELL, Blocks.DISPENSER.defaultBlockState());
        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), PLATE, 1, true, 5,
                Permissions.DEFAULT));
        assertEquals(TaskResult.Status.FAILED, result.status());
        assertEquals(Problem.Kind.UNSUPPORTED, result.problem().kind());
    }

    @Test
    void 备料拿不齐_按缺东西收场() {
        Rig rig = new Rig();
        rig.machineRunsAtFullSpeed();
        rig.needs.fail = true;
        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), PLATE, 1, true, 5,
                Permissions.DEFAULT));
        assertEquals(TaskResult.Status.FAILED, result.status());
        assertEquals(Problem.Kind.NEED_ITEM, result.problem().kind());
    }

    @Test
    void 扔进去的投法按真进去的件数记_没进去的写进说明() {
        Rig rig = new Rig();
        rig.machineRunsAtFullSpeed();
        rig.type.feedActions.clear();
        rig.type.feedActions.add(new ReportedFeed(1, List.of("1 件落在 3,64,0，没落进 0,64,0"),
                () -> rig.type.output.put(PLATE, 2)));
        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), PLATE, 2, true, 5,
                Permissions.DEFAULT));
        MachineRunDetails details = (MachineRunDetails) result.details();
        assertEquals(1, details.fed().get(0).count(), "要投两件，进去一件就记一件");
        assertTrue(details.notes().contains("1 件落在 3,64,0，没落进 0,64,0"));
        assertTrue(result.changes().stream().anyMatch(change -> change.kind() == Change.Kind.ITEM_CONSUMED
                && INGOT.equals(change.what()) && change.count() == 1));
    }

    @Test
    void 出口在界面里_这里点不开界面_投料后就收手_不说做好了() {
        Rig rig = new Rig();
        rig.machineRunsAtFullSpeed();
        rig.type.outputVisible = false;
        // 替身没接界面：开工前看不了、回头也看不了，投完料照实收手。
        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), PLATE, 2, true, 5,
                Permissions.DEFAULT));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        assertEquals(Problem.Kind.UNSUPPORTED, result.problem().kind());
        MachineRunDetails details = (MachineRunDetails) result.details();
        assertEquals(2, details.fed().get(0).count(), "料照样投进去了");
        assertEquals(0, details.collected(), "看不见的出口不去收");
        assertTrue(details.notes().stream().anyMatch(note -> note.contains("use 打开")));
    }

    @Test
    void 点名水桶按桶数备料_逐桶收水取回空桶不计产物() {
        Rig rig = new Rig();
        rig.type.buckets = new BucketMenuDouble(2, 2).input();
        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), "minecraft:water_bucket", 2,
                true, 5, Permissions.DEFAULT));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(2, rig.needs.requests.getFirst().count());
        assertTrue(result.summary().contains("取回 2 个空桶"), result.summary());
        MachineRunDetails details = (MachineRunDetails) result.details();
        assertEquals(2, details.fed().getFirst().count());
        assertEquals(0, details.produced());
        assertEquals(0, details.collected());
        assertTrue(rig.clicks.clicked.isEmpty());
    }

    @Test
    void 第二桶留在机器里_第一桶收下和取回的数量仍然入账() {
        Rig rig = new Rig();
        rig.type.buckets = new BucketMenuDouble(2, 1).input();
        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), "minecraft:water_bucket", 2,
                false, 5, Permissions.DEFAULT));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        assertTrue(result.summary().contains("取回 1 个空桶"), result.summary());
        assertTrue(result.problem().message().contains("minecraft:water_bucket"));
        assertEquals(1, ((MachineRunDetails) result.details()).fed().getFirst().count());
        assertTrue(result.remaining().getFirst().contains("1 桶"));
    }

    @Test
    void 发电机烧燃料_item当燃料备齐直接投_不查配方不拨开关() {
        Rig rig = new Rig();
        rig.type.fuel = FuelUse.fuel("能在熔炉里烧的东西");
        rig.type.state = () -> MachineState.unknown("在不在发电要打开界面看");
        rig.type.feedActions.add(new MachineTestDoubles.Scripted(1, () -> { }));
        // 查看器里一条配方都没有：烧燃料的机器不该去查。
        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), "minecraft:coal", 8, true, 5,
                Permissions.DEFAULT));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertTrue(result.summary().contains("8 件 minecraft:coal 当燃料"), result.summary());
        assertEquals(1, rig.needs.requests.size(), "燃料先备齐");
        assertEquals(8, rig.needs.requests.get(0).count());
        MachineRunDetails details = (MachineRunDetails) result.details();
        assertEquals(8, details.fed().get(0).count());
        assertTrue(details.notes().stream().anyMatch(note -> note.contains("能在熔炉里烧的东西")), details.notes().toString());
        assertEquals(0, rig.clicks.clicked.size(), "发电机有燃料自己烧，不去右键");
        assertTrue(result.changes().stream().anyMatch(change -> change.kind() == Change.Kind.ITEM_CONSUMED
                && "minecraft:coal".equals(change.what()) && change.count() == 8));
    }

    @Test
    void 燃料格只放进去一部分_按部分完成说清() {
        Rig rig = new Rig();
        rig.type.fuel = FuelUse.fuel("能在熔炉里烧的东西");
        rig.type.feedActions.add(new ReportedFeed(5, List.of("界面里放进去 5 件，要的是 8 件"), () -> { }));
        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), "minecraft:coal", 8, true, 5,
                Permissions.DEFAULT));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        assertEquals(Problem.Kind.NOT_POSSIBLE_HERE, result.problem().kind());
        assertTrue(result.remaining().stream().anyMatch(line -> line.contains("3 件燃料")), result.remaining().toString());
    }

    @Test
    void 不吃料的发电机给了item_照实说不用投() {
        Rig rig = new Rig();
        rig.type.fuel = FuelUse.noFuel("靠阳光发电");
        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), "minecraft:coal", 1, true, 5,
                Permissions.DEFAULT));
        assertEquals(TaskResult.Status.FAILED, result.status(), result.summary());
        assertEquals(Problem.Kind.NOT_POSSIBLE_HERE, result.problem().kind());
        assertTrue(result.problem().message().contains("靠阳光发电"), result.problem().message());
        assertEquals(0, rig.needs.requests.size(), "不用投就不去备料");
    }

    @Test
    void 化学品能用物品换_换料排在主料前面先备先投() {
        Rig rig = new Rig();
        rig.viewer.putMaking(PLATE, List.of(infusingRecipe()));
        rig.type.ingredientFeed = ingredient -> Optional.of(new IngredientFeed("test:coal", 2, "往附加格投 test:coal"));
        rig.type.feedActions.add(new MachineTestDoubles.Scripted(1, () -> { }));
        rig.type.feedActions.add(new MachineTestDoubles.Scripted(1, () -> rig.type.output.put(PLATE, 2)));
        rig.type.takeActions.add(new MachineTestDoubles.Scripted(1, () -> { }));
        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), PLATE, 2, true, 5,
                Permissions.DEFAULT));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(List.of(20L), rig.type.ingredientAmounts, "要的量是配方的 10 份乘两批");
        assertEquals(List.of("test:coal", INGOT), rig.needs.requests.stream().map(request -> request.wanted().specifier())
                .toList(), "换料先备");
        assertEquals(List.of("test:coal", INGOT), rig.type.fedItems, "换料先投，再投主料");
        MachineRunDetails details = (MachineRunDetails) result.details();
        assertTrue(details.notes().contains("往附加格投 test:coal"), details.notes().toString());
        assertTrue(details.notes().stream().noneMatch(note -> note.contains("带不进机器")), details.notes().toString());
    }

    @Test
    void 化学品换不了_照旧写带不进机器() {
        Rig rig = new Rig();
        rig.viewer.putMaking(PLATE, List.of(infusingRecipe()));
        rig.type.feedActions.add(new MachineTestDoubles.Scripted(1, () -> rig.type.output.put(PLATE, 2)));
        rig.type.takeActions.add(new MachineTestDoubles.Scripted(1, () -> { }));
        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), PLATE, 1, true, 5,
                Permissions.DEFAULT));
        MachineRunDetails details = (MachineRunDetails) result.details();
        assertTrue(details.notes().stream().anyMatch(note -> note.contains("test:carbon") && note.contains("带不进机器")),
                details.notes().toString());
        assertEquals(List.of(INGOT), rig.type.fedItems);
    }

    @Test
    void 出口在界面里_投完料等一个周期再点开看_出了就收() {
        Rig rig = new Rig();
        long[] fedAt = rig.menuMachineMakes(2);
        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), PLATE, 2, true, 300,
                Permissions.DEFAULT));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        MachineRunDetails details = (MachineRunDetails) result.details();
        assertEquals(2, details.produced());
        assertEquals(2, details.collected());
        assertEquals(1, details.looks(), "出了就收，一回就够");
        assertEquals(List.of(false, true), rig.clicks.lookCollects, "开工前看一眼不收，回头看的那一眼收");
        assertTrue(rig.clicks.lookTicks.get(1) - fedAt[0] >= LookBackSchedule.DEFAULT_CYCLE_TICKS,
                "投完料至少等一个加工周期才回去看：" + rig.clicks.lookTicks + "，投料在第 " + fedAt[0] + " 刻");
        assertTrue(result.changes().stream().anyMatch(change -> change.kind() == Change.Kind.ITEM_GAINED
                && PLATE.equals(change.what()) && change.count() == 2));
    }

    @Test
    void 出口在界面里_开工前就有的不算这次做的() {
        Rig rig = new Rig();
        rig.menuMachineMakes(2);
        rig.clicks.menu.put(PLATE, 3);
        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), PLATE, 2, true, 300,
                Permissions.DEFAULT));
        MachineRunDetails details = (MachineRunDetails) result.details();
        assertEquals(2, details.produced(), "开工前看到的三件是旧货");
        assertEquals(5, details.collected(), "收的时候连旧货一起拿走了");
        assertTrue(details.notes().stream().anyMatch(note -> note.contains("开工前就在出口里")),
                details.notes().toString());
    }

    @Test
    void 只附最新完整终端读数_多台终端不相加_缺记录不报零() {
        var first = NetworkStorage.RememberedNetwork.wireless("a", true, true,
                Map.of(PLATE, 1L), Set.of(), Instant.EPOCH);
        var later = NetworkStorage.RememberedNetwork.wireless("b", true, true,
                Map.of(PLATE, 4L), Set.of(), Instant.EPOCH.plusSeconds(1));
        var partial = NetworkStorage.RememberedNetwork.wireless("c", true, false,
                Map.of(), Set.of(), Instant.EPOCH.plusSeconds(2));
        String line = MachineRunSummaries.lastStock(List.of(later, first, partial), PLATE);
        assertTrue(line.contains("终端 b") && line.contains(PLATE + " ×4") && line.contains("历史读数"), line);
        assertEquals("", MachineRunSummaries.lastStock(List.of(partial), PLATE));
    }

    @Test
    void 出口在界面里_连着三回都没出_按部分完成收场附读数() {
        Rig rig = new Rig();
        rig.menuMachineMakes(0);
        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), PLATE, 2, true, 300,
                Permissions.DEFAULT));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        assertEquals(Problem.Kind.STUCK, result.problem().kind());
        assertTrue(result.problem().message().contains("连着 " + LookBackSchedule.EMPTY_LOOKS_LIMIT + " 回"),
                result.problem().message());
        assertTrue(result.problem().message().contains("机器读数"), result.problem().message());
        MachineRunDetails details = (MachineRunDetails) result.details();
        assertEquals(LookBackSchedule.EMPTY_LOOKS_LIMIT, details.looks());
        assertTrue(details.waitedSeconds()
                        >= LookBackSchedule.EMPTY_LOOKS_LIMIT * LookBackSchedule.DEFAULT_CYCLE_TICKS / 20,
                "等了 " + details.waitedSeconds() + " 秒");
        assertEquals(1, rig.needs.requests.size(), "料只备一回、投一回");
        assertTrue(result.summary().contains("看了 3 回"), result.summary());
        assertTrue(result.summary().contains("出口观察到新增 0 / 2 件"), result.summary());
        assertTrue(result.summary().contains("实际产量未知"), result.summary());
        assertTrue(result.summary().contains("收进背包 0 件"), result.summary());
    }

    @Test
    void 出口在界面里_新出零件但收走开工前原有的两件_摘要写明新出零件与收进既有存货() {
        Rig rig = new Rig();
        rig.menuMachineMakes(0);
        rig.clicks.menu.put(PLATE, 2);
        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), PLATE, 4, true, 300,
                Permissions.DEFAULT));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        MachineRunDetails details = (MachineRunDetails) result.details();
        assertEquals(0, details.produced());
        assertEquals(2, details.collected());
        assertTrue(result.summary().contains("出口观察到新增 0 / 4 件"), result.summary());
        assertTrue(result.summary().contains("收进背包 2 件（含开工前出口里原有的 2 件）"), result.summary());
    }

    @Test
    void 出口在两次看之间变少_说明产出可能被外部抽走了() {
        Rig rig = new Rig();
        rig.menuMachineMakes(0);
        // 开工前出口里就有 2 件旧货；collect=false，回头看只数不收。
        rig.clicks.menu.put(PLATE, 2);
        MachineRunTask task = rig.start(new MachineRunInput(positionOf(CELL), PLATE, 2, false, true, 300,
                Permissions.DEFAULT));
        // 走到回头看的第一眼：这两眼里出口都是那 2 件。
        for (int i = 0; i < 3000 && rig.clicks.lookTicks.size() < 2; i++) {
            rig.step(task);
        }
        // 两眼之间被外部（ME 输入总线这类）抽走了：下一眼只看到 0 件。
        rig.clicks.menu.clear();
        TaskResult result = rig.finish(task);
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        MachineRunDetails details = (MachineRunDetails) result.details();
        assertTrue(details.notes().stream().anyMatch(note -> note.contains("出口在两次看之间少了 2 件")
                && note.contains("外部抽走")), details.notes().toString());
        assertEquals(0, details.produced(), "被抽走的旧货不算这次做的");
    }

    @Test
    void 出口在界面里_等的时候被叫走_回来接着等同一批() {
        Rig rig = new Rig();
        rig.menuMachineMakes(2);
        MachineRunTask task = rig.start(new MachineRunInput(positionOf(CELL), PLATE, 2, true, 300,
                Permissions.DEFAULT));
        for (int i = 0; i < 50; i++) {
            rig.step(task);
        }
        // 投完料在等：手上没有动作，饿了吃一口、天黑去睡都插得进来。
        assertEquals(Interruptibility.BETWEEN_ACTIONS, task.interruptibility(rig.tick()));
        assertEquals(1, rig.clicks.lookTicks.size(), "还没到回头看的时候，只有开工前那一眼");
        task.pause();
        // 去吃饭、睡觉的这段时间游戏照走，机器照做。
        rig.ticks += 400;
        TaskResult result = rig.finish(task);
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        MachineRunDetails details = (MachineRunDetails) result.details();
        assertEquals(2, details.collected());
        assertEquals(1, details.looks(), "回来到点了直接看一眼");
        assertEquals(1, details.fed().size(), "接着等同一批，不重投料");
        assertEquals(1, rig.needs.requests.size());
    }

    @Test
    void 产物掉在地上_数那一块地新多出来的_走过去捡() {
        Rig rig = new Rig();
        rig.machineRunsAtFullSpeed();
        rig.type.dropArea = new AABB(4, 63, 4, 9, 66, 9);
        rig.clicks.ground = rig.world.onGround;
        rig.world.onGround.put(PLATE, 1);
        rig.type.feedActions.clear();
        rig.type.feedActions.add(new MachineTestDoubles.Scripted(1,
                () -> rig.world.onGround.merge(PLATE, 2, Integer::sum)));
        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), PLATE, 2, true, 5,
                Permissions.DEFAULT));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        MachineRunDetails details = (MachineRunDetails) result.details();
        assertEquals(2, details.produced(), "地上原有的那件不算");
        assertEquals(3, details.collected(), "捡的时候原有的那件一起捡起来了");
        assertEquals(1, rig.type.takeActions.size(), "掉地上的不走机器类型的拿法");
        assertTrue(rig.world.onGround.isEmpty());
    }

    @Test
    void 机器自己从头做到尾_按它交回的件数结算() {
        Rig rig = new Rig();
        List<RunRequest> asked = new ArrayList<>();
        rig.type.fullRun = request -> {
            asked.add(request);
            return Optional.of(new WholeRun(1, true, List.of("上传完了")));
        };
        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), "create:schematic", 1, true, 5,
                Permissions.DEFAULT, "house.nbt", null, 0));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals("house.nbt", asked.getFirst().file());
        MachineRunDetails details = (MachineRunDetails) result.details();
        assertEquals(1, details.produced());
        assertTrue(details.notes().contains("上传完了"));
        assertTrue(result.changes().stream().anyMatch(change -> change.kind() == Change.Kind.ITEM_GAINED
                && "create:schematic".equals(change.what())));
    }

    @Test
    void 机器自己做到一半_按部分完成收场() {
        Rig rig = new Rig();
        rig.type.fullRun = request -> Optional.of(new WholeRun(5, false, List.of("缺 minecraft:stone")));
        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), null, 1, true, 5,
                Permissions.DEFAULT, "house.nbt", new BlockPos(10, 64, 10), 90));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        assertEquals(Problem.Kind.STUCK, result.problem().kind());
        assertEquals(5, ((MachineRunDetails) result.details()).produced());
    }

    @Test
    void 给了蓝图却不是收蓝图的机器_当场说() {
        Rig rig = new Rig();
        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), null, 1, true, 5,
                Permissions.DEFAULT, "house.nbt", null, 0));
        assertEquals(TaskResult.Status.FAILED, result.status(), result.summary());
        assertEquals(Problem.Kind.NOT_POSSIBLE_HERE, result.problem().kind());
    }

    @Test
    void 机器当前朝向或摆法接不了投料_备料前直接报清摆法原因_不误报不收这种料() {
        Rig rig = new Rig();
        rig.viewer.putMaking(PLATE, List.of(pressingRecipe()));
        rig.type.cannotFeedWhy = itemId -> Optional.of("锯齿当前朝 south（只砍切正前方的树木与方块），要投喂散料加工需把锯齿朝上（facing=up）");
        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), PLATE, 1, true, 5,
                Permissions.DEFAULT));
        assertEquals(TaskResult.Status.FAILED, result.status(), result.summary());
        assertEquals(Problem.Kind.NOT_POSSIBLE_HERE, result.problem().kind());
        assertTrue(result.problem().message().contains("facing=up"), result.problem().message());
        assertEquals(0, rig.needs.requests.size(), "朝向不对接不了散料，不白跑一趟去备料");
    }

    @Test
    void 机器类型没接投料方法_按不支持如实说并指出手动放料的出路() {
        Rig rig = new Rig();
        rig.viewer.putMaking(PLATE, List.of(pressingRecipe()));
        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), PLATE, 1, true, 5,
                Permissions.DEFAULT));
        assertEquals(TaskResult.Status.FAILED, result.status(), result.summary());
        assertEquals(Problem.Kind.UNSUPPORTED, result.problem().kind());
        assertTrue(result.problem().message().contains("没接它的投料方法"), result.problem().message());
        assertTrue(result.problem().message().contains(INGOT), result.problem().message());
        assertTrue(result.problem().suggestion() != null && result.problem().suggestion().contains("手动放料"),
                String.valueOf(result.problem().suggestion()));
    }

    @Test
    void 机器没有自动投料本事_备料前直接失败并引导改用配置而不白跑备料() {
        Rig rig = new Rig();
        rig.type.supportsFeeding = false;
        rig.viewer.putMaking(PLATE, List.of(pressingRecipe()));
        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), PLATE, 1, true, 5,
                Permissions.DEFAULT));
        assertEquals(TaskResult.Status.FAILED, result.status(), result.summary());
        assertEquals(Problem.Kind.UNSUPPORTED, result.problem().kind());
        assertEquals(0, rig.needs.requests.size(), "无自动投料能力的机器进备料前直接失败，不发起备料");
        assertTrue(result.problem().suggestion() != null
                        && result.problem().suggestion().contains("machine_configure"),
                String.valueOf(result.problem().suggestion()));
    }

    @Test
    void 配方多格重复同名原料_备料合并一次取齐而投料仍逐格投放() {
        Rig rig = new Rig();
        List<ShownIngredient> sixteenSlots = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            sixteenSlots.add(ShownIngredient.of(ShownStack.item(INGOT, "安山合金", 1)));
            int index = i;
            rig.type.feedActions.add(new MachineTestDoubles.Scripted(1, () -> {
                if (index == 15) rig.type.output.put(PLATE, 1);
            }));
        }
        ShownRecipe gridRecipe = new ShownRecipe("test:grid/plate", "test:crafting", "动力合成",
                List.of(ShownStack.item("test:press", "测试压机", 1)),
                sixteenSlots, List.of(), List.of(ShownStack.item(PLATE, "产物", 1)), null);
        rig.viewer.putMaking(PLATE, List.of(gridRecipe));
        rig.type.takeActions.add(new MachineTestDoubles.Scripted(1, () -> { }));

        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), PLATE, 1, true, 5,
                Permissions.DEFAULT));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(1, rig.needs.requests.size(), "16 格同名原料备料阶段合并为 1 条请求，不拆成 16 次单件抓箱");
        assertEquals(16, rig.needs.requests.getFirst().count(), "合并后的备料总量应为 16");
        assertEquals(16, rig.type.fedItems.size(), "投料阶段仍保留逐格投放");
    }

    @Test
    void 多候选配方优先选随身已有常规原料而非列表第零条虫蚀方块() {
        Rig rig = new Rig();
        ShownRecipe infested = new ShownRecipe("test:infested_gravel", "test:milling", "研磨",
                List.of(ShownStack.item("test:press", "测试压机", 1)),
                List.of(ShownIngredient.of(ShownStack.item("minecraft:infested_cobblestone", "虫蚀圆石", 1))),
                List.of(), List.of(ShownStack.item(PLATE, "砾石", 1)), null);
        ShownRecipe cobble = new ShownRecipe("test:cobble_gravel", "test:milling", "研磨",
                List.of(ShownStack.item("test:press", "测试压机", 1)),
                List.of(ShownIngredient.of(ShownStack.item("minecraft:cobblestone", "圆石", 1))),
                List.of(), List.of(ShownStack.item(PLATE, "砾石", 1)), null);
        rig.viewer.putMaking(PLATE, List.of(infested, cobble));
        rig.world.carried.put("minecraft:cobblestone", 8);
        rig.type.feedActions.add(new MachineTestDoubles.Scripted(1, () -> rig.type.output.put(PLATE, 2)));
        rig.type.takeActions.add(new MachineTestDoubles.Scripted(1, () -> { }));

        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), PLATE, 2, true, 5,
                Permissions.DEFAULT));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(List.of("minecraft:cobblestone"), rig.type.fedItems, "应选随身圆石配方而非第 0 条虫蚀圆石");
        assertEquals(0, rig.needs.requests.size(), "随身圆石足够，无需额外备料");
    }

    @Test
    void 随身已有足够原料时不重复备料_差一部分时只请求差额件数() {
        // 身上已有 435 件原料、做两批只要 2 件：一次备料都不发，直接投 2 件。
        Rig enough = new Rig();
        enough.machineRunsAtFullSpeed();
        enough.world.carried.put(INGOT, 435);
        TaskResult enoughResult = enough.run(new MachineRunInput(positionOf(CELL), PLATE, 2, true, 5,
                Permissions.DEFAULT));
        assertEquals(TaskResult.Status.DONE, enoughResult.status(), enoughResult.summary());
        assertEquals(0, enough.needs.requests.size(), "随身够数直接进投料队");
        assertEquals(2, ((MachineRunDetails) enoughResult.details()).fed().getFirst().count());

        // 身上已有 5 件原料、做 9 批要 9 件：只向取物请求差额 4 件，投料仍投满 9 件。
        Rig partialCarry = new Rig();
        partialCarry.viewer.putMaking(PLATE, List.of(pressingRecipe()));
        partialCarry.type.feedActions.add(new MachineTestDoubles.Scripted(1,
                () -> partialCarry.type.output.put(PLATE, 9)));
        partialCarry.type.takeActions.add(new MachineTestDoubles.Scripted(1, () -> { }));
        partialCarry.world.carried.put(INGOT, 5);
        TaskResult partialResult = partialCarry.run(new MachineRunInput(positionOf(CELL), PLATE, 9, true, 5,
                Permissions.DEFAULT));
        assertEquals(TaskResult.Status.DONE, partialResult.status(), partialResult.summary());
        assertEquals(1, partialCarry.needs.requests.size());
        assertEquals(4, partialCarry.needs.requests.getFirst().count(), "只补差额 4 件");
        assertEquals(9, ((MachineRunDetails) partialResult.details()).fed().getFirst().count(), "投料按配方全量 9 件投");
    }

    @Test
    void 压印器类不消耗催化剂跑多批只备一张并先投_机内已有模板时跳过备料与投料() {
        ShownIngredient pressPlate = ShownIngredient.of(ShownStack.item("ae2:silicon_press", "硅压印模板", 1));
        ShownIngredient silicon = new ShownIngredient("c:silicon",
                List.of(ShownStack.item("ae2:silicon", "硅", 1)), 1);
        ShownRecipe recipe = new ShownRecipe("ae2:inscriber/silicon_print", "ae2:inscriber", "压印器",
                List.of(ShownStack.item("test:press", "测试压机", 1)),
                List.of(silicon), List.of(pressPlate),
                List.of(ShownStack.item(PLATE, "印制硅", 1)), null);

        // 机内还没有模板：做 4 批也只备 1 张硅压印模板、4 份 #c:silicon，且模板排在主料前先备先投。
        Rig emptyRig = new Rig();
        emptyRig.viewer.putMaking(PLATE, List.of(recipe));
        emptyRig.type.planScript = (planned, batches) -> new FeedPlan(List.of(
                new FeedPlan.Entry("ae2:silicon_press", 1, true),
                new FeedPlan.Entry("#c:silicon", batches, false)), List.of(), Optional.empty(), Optional.empty());
        emptyRig.type.feedActions.add(new MachineTestDoubles.Scripted(1, () -> {}));
        emptyRig.type.feedActions.add(new MachineTestDoubles.Scripted(1, () -> emptyRig.type.output.put(PLATE, 4)));
        emptyRig.type.takeActions.add(new MachineTestDoubles.Scripted(1, () -> {}));

        TaskResult result = emptyRig.run(new MachineRunInput(positionOf(CELL), PLATE, 4, true, 5,
                Permissions.DEFAULT));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(List.of("ae2:silicon_press", "#c:silicon"),
                emptyRig.needs.requests.stream().map(req -> req.wanted().specifier()).toList());
        assertEquals(1, emptyRig.needs.requests.get(0).count(), "4 批也只拿 1 张模板");
        assertEquals(4, emptyRig.needs.requests.get(1).count(), "消耗料照乘 4 批");
        assertEquals(List.of("ae2:silicon_press", "#c:silicon"), emptyRig.type.fedItems, "模板先投，主料后投");

        // 机内已有匹配模板：计划里没有模板这项、只投主料，说明写明不用再放。
        Rig loadedRig = new Rig();
        loadedRig.viewer.putMaking(PLATE, List.of(recipe));
        loadedRig.type.planScript = (planned, batches) -> new FeedPlan(
                List.of(new FeedPlan.Entry("#c:silicon", batches, false)),
                List.of("机器里已有匹配的 ae2:silicon_press，不用再放"), Optional.empty(), Optional.empty());
        loadedRig.type.feedActions.add(new MachineTestDoubles.Scripted(1, () -> loadedRig.type.output.put(PLATE, 4)));
        loadedRig.type.takeActions.add(new MachineTestDoubles.Scripted(1, () -> {}));

        TaskResult loadedResult = loadedRig.run(new MachineRunInput(positionOf(CELL), PLATE, 4, true, 5,
                Permissions.DEFAULT));
        assertEquals(TaskResult.Status.DONE, loadedResult.status(), loadedResult.summary());
        assertEquals(List.of("#c:silicon"),
                loadedRig.needs.requests.stream().map(req -> req.wanted().specifier()).toList());
        assertEquals(List.of("#c:silicon"), loadedRig.type.fedItems);
        MachineRunDetails details = (MachineRunDetails) loadedResult.details();
        assertTrue(details.notes().stream().anyMatch(note -> note.contains("ae2:silicon_press") && note.contains("不用再放")),
                details.notes().toString());
    }

    @Test
    void wait为假时投料开机后立刻返回成功且跳过等待与收货并附加工周期提示() {
        Rig rig = new Rig();
        JsonObject def = new JsonObject();
        def.addProperty("processing_time", 100);
        ShownRecipe timedRecipe = new ShownRecipe("test:pressing/plate", "test:pressing", "压制",
                List.of(ShownStack.item("test:press", "测试压机", 1)),
                List.of(ShownIngredient.of(ShownStack.item(INGOT, "铁锭", 1))),
                List.of(), List.of(ShownStack.item(PLATE, "铁板", 1)), def);
        rig.viewer.putMaking(PLATE, List.of(timedRecipe));
        // 机器开工时处于停机状态，投料后仍照常走近拨开关启动，随后不等出货立刻收场。
        rig.type.state = () -> new MachineState(MachineState.Activity.OFFLINE, null, null, List.of(), Map.of(), "");
        rig.type.feedActions.add(new MachineTestDoubles.Scripted(1, () -> { }));
        rig.type.takeActions.add(new MachineTestDoubles.Scripted(1, () -> { }));

        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), PLATE, 3, true, false, 300,
                Permissions.DEFAULT));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(1, rig.needs.requests.size(), "照常备齐原料");
        assertEquals(3, rig.needs.requests.getFirst().count());
        assertEquals(List.of(CELL), rig.clicks.clicked, "停着的机器照常拨开关启动");
        assertEquals(1, rig.type.takeActions.size(), "wait=false 时跳过本次收货，不消耗取货动作");
        MachineRunDetails details = (MachineRunDetails) result.details();
        assertEquals(3, details.fed().getFirst().count());
        assertEquals(0, details.produced());
        assertEquals(0, details.collected());
        assertEquals(0, details.waitedSeconds());
        assertEquals(0, details.looks());
        assertTrue(result.summary().contains("已把料放进测试压机"), result.summary());
        assertFalse(result.summary().contains("并启动"), result.summary());
        assertTrue(result.summary().contains("不等待出货"), result.summary());
        assertTrue(result.summary().contains("跳过本次收货"), result.summary());
        assertTrue(result.summary().contains("单轮约 5 秒") && result.summary().contains("共 3 批约 15 秒"),
                "摘要按配方 processing_time 给出单轮与总周期秒数提示：" + result.summary());
        assertTrue(result.changes().stream().anyMatch(change -> change.kind() == Change.Kind.ITEM_CONSUMED
                && INGOT.equals(change.what()) && change.count() == 3));
        assertTrue(result.changes().stream().noneMatch(change -> change.kind() == Change.Kind.ITEM_GAINED));
    }

    @Test
    void wait为假且出口在界面里_跳过开工前窥视与回头看立即完成() {
        Rig rig = new Rig();
        rig.menuMachineMakes(2);
        rig.type.state = () -> MachineState.unknown("");
        // 即使出口在界面里且未打开过界面看基线，wait=false 投料启动后也立即成功返回，不阻塞回头看。
        TaskResult result = rig.run(new MachineRunInput(positionOf(CELL), PLATE, 2, false, false, 300,
                Permissions.DEFAULT));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertTrue(rig.clicks.lookTicks.isEmpty(), "wait=false 时既不先点开窥视出口基线，也不回头看：" + rig.clicks.lookTicks);
        MachineRunDetails details = (MachineRunDetails) result.details();
        assertEquals(2, details.fed().getFirst().count());
        assertTrue(result.summary().contains("未确认出货"), result.summary());
        assertFalse(result.summary().contains("启动"), result.summary());
        assertEquals(0, details.looks());
        assertEquals(0, details.waitedSeconds());
        assertTrue(result.summary().contains("单轮约 10 秒") && result.summary().contains("共 2 批约 20 秒"),
                "配方未标时长时按默认 10 秒周期提示：" + result.summary());
    }

    @Test
    void 模块解析wait参数_默认真且显式false正确透传() {
        Rig rig = new Rig();
        MachineRunModule module = new MachineRunModule(rig.services);
        ParseResult defaultParsed = module.spec().paramSpecs().parse(
                JsonParser.parseString("{\"item\":\"minecraft:iron_ingot\",\"count\":2}").getAsJsonObject());
        assertTrue(defaultParsed.ok(), () -> defaultParsed.errors().toString());
        StepDecision defaultDecision = module.decide(new StepContext() {
            @Override public Goal goal() {
                return Goal.of("maicraft:machine_run", positionOf(CELL), defaultParsed.params());
            }
            @Override public int stepIndex() { return 0; }
            @Override public TickContext tick() { return null; }
        });
        MachineRunInput defaultInput = assertInstanceOf(MachineRunInput.class,
                assertInstanceOf(StepDecision.Run.class, defaultDecision).input());
        assertTrue(defaultInput.waitForOutput(), "未传 wait 时默认为 true");
        assertTrue(defaultInput.collect());

        ParseResult noWaitParsed = module.spec().paramSpecs().parse(
                JsonParser.parseString("{\"item\":\"minecraft:iron_ingot\",\"count\":2,\"wait\":false}").getAsJsonObject());
        assertTrue(noWaitParsed.ok(), () -> noWaitParsed.errors().toString());
        StepDecision noWaitDecision = module.decide(new StepContext() {
            @Override public Goal goal() {
                return Goal.of("maicraft:machine_run", positionOf(CELL), noWaitParsed.params());
            }
            @Override public int stepIndex() { return 0; }
            @Override public TickContext tick() { return null; }
        });
        MachineRunInput noWaitInput = assertInstanceOf(MachineRunInput.class,
                assertInstanceOf(StepDecision.Run.class, noWaitDecision).input());
        assertFalse(noWaitInput.waitForOutput(), "显式 wait=false 正确透传");
        assertTrue(noWaitInput.collect());
    }

    @Test
    void 结果摘要末尾追加物品名对照行() {
        // 正文一字不动，末尾按摘要里出现的注册 ID 追加“物品名对照：注册ID=当前语言显示名”。
        Rig rig = new Rig();
        rig.machineRunsAtFullSpeed();
        TaskResult result = run(rig, new MachineRunTask(new MachineRunInput(positionOf(CELL), PLATE, 2, true, 5,
                Permissions.DEFAULT), withNames(rig, namesOf(PLATE, "金属板", INGOT, "金属锭"))));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertTrue(result.summary().contains("\n物品名对照：" + PLATE + "=金属板"), result.summary());
    }

    @Test
    void 名称接口查不到名字时机器摘要保持原样() {
        Rig rig = new Rig();
        rig.machineRunsAtFullSpeed();
        TaskResult result = run(rig, new MachineRunTask(new MachineRunInput(positionOf(CELL), PLATE, 2, true, 5,
                Permissions.DEFAULT), withNames(rig, namesOf(INGOT, "金属锭"))));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertFalse(result.summary().contains("物品名对照"), result.summary());
    }

    private static TaskResult run(Rig rig, MachineRunTask task) {
        task.start(rig.tick());
        for (int i = 0; i < 3000; i++) {
            if (rig.step(task) instanceof TickResult.Finished finished) return finished.result();
        }
        throw new AssertionError("机器任务没有在三千刻内收尾");
    }

    /** 重建一束机器服务：只把名称读取接口换成给的这份，其余沿用替身现场。 */
    private static MachineServices withNames(Rig rig, ReadsLocalizedNames names) {
        MachineServices services = rig.services;
        return new MachineServices(services.context(), services.world(), services.machineTypes(),
                services.networkReaders(), services.area(), services.recipes(), services.needs(), services.close(),
                services.interactions(), services.seenTargets(), services.places(), services.blockLimits(),
                services.placementRules(), services.itemSettings(), services.attempts(), names);
    }

    /** 替身：一张固定的注册 ID → 当前语言显示名表，供摘要对照行解析。 */
    private static ReadsLocalizedNames namesOf(String... pairs) {
        Map<String, String> labels = new HashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            labels.put(pairs[i], pairs[i + 1]);
        }
        return new ReadsLocalizedNames() {
            @Override public Optional<String> labelOf(IdKind kind, String id) {
                return kind == IdKind.ITEM ? Optional.ofNullable(labels.get(id)) : Optional.empty();
            }

            @Override public List<ReadsLocalizedNames.NamedId> entries(IdKind kind) {
                return List.of();
            }
        };
    }

}
