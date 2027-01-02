// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.construction;

import net.minecraft.world.item.Items;
import net.minecraft.world.item.Item;
import org.maiwithu.maicraft.behavior.interaction.spi.DismantleTool;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import net.minecraft.core.BlockPos;
import org.maiwithu.maicraft.behavior.permission.StructureProtection;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.approach.ProtectedCells;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.Task;
import org.maiwithu.maicraft.kernel.task.TaskRecords;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TickResult;
import static org.maiwithu.maicraft.behavior.construction.ConstructionTaskTestDoubles.STONE;
import static org.maiwithu.maicraft.behavior.construction.ConstructionTaskTestDoubles.AIR;
import static org.maiwithu.maicraft.behavior.construction.ConstructionTaskTestDoubles.DIM;
import org.maiwithu.maicraft.behavior.construction.ConstructionTaskTestDoubles.Chain;
import org.maiwithu.maicraft.behavior.construction.ConstructionTaskTestDoubles.Fake;
import org.maiwithu.maicraft.behavior.construction.ConstructionTaskTestDoubles.Immediate;
import org.maiwithu.maicraft.behavior.construction.ConstructionTaskTestDoubles.Landing;
import org.maiwithu.maicraft.behavior.construction.ConstructionTaskTestDoubles.Rule;
import org.maiwithu.maicraft.behavior.construction.ConstructionTaskTestDoubles.挖着不动;
import org.maiwithu.maicraft.behavior.construction.ConstructionTaskTestDoubles.走着不动;

/**
 * 施工任务用替身跑完整个流程：已满足不动手、砌与清障、受保护的格、材料尽头、垫临时方块再收回、倒桶、开关门；
 * 先到安全处再停转给手上那一下。
 */
class ConstructionTaskTest {

    @BeforeAll
    static void bootMinecraft() {
        ConstructionTaskTestDoubles.bootMinecraft();
    }

    private static TaskResult run(Fake fake, Blueprint blueprint) {
        return run(fake, blueprint, null);
    }

    private static TaskResult run(Fake fake, Blueprint blueprint, SurveyRequest request) {
        Task task = new ConstructionTask(new ConstructionInput(blueprint, Permissions.DEFAULT, "施工", null, null, null, request), fake.services());
        for (long tick = 1; tick <= 5000; tick++) {
            long now = tick;
            TickResult result = task.tick(new TickContext() {
                @Override public long gameTick() { return now; }
                @Override public PlayerContext player() { return null; }
            });
            if (result instanceof TickResult.Finished finished) return finished.result();
        }
        throw new AssertionError("五千刻还没做完");
    }

    private static TickContext at(long tick) {
        return new TickContext() {
            @Override public long gameTick() { return tick; }
            @Override public PlayerContext player() { return null; }
        };
    }

    private static Blueprint wall(BlockState state, BlockPos... cells) {
        List<PlannedCell> planned = new ArrayList<>();
        for (BlockPos pos : cells) planned.add(PlannedCell.block(pos, state, Set.of()));
        return new Blueprint(DIM, cells[0], planned);
    }

    /** 全是清空格的蓝图：格里有东西就先清掉。 */
    private static Blueprint clearCells(BlockPos... cells) {
        List<PlannedCell> planned = new ArrayList<>();
        for (BlockPos pos : cells) planned.add(PlannedCell.air(pos));
        return new Blueprint(DIM, cells[0], planned);
    }

    private static long count(TaskResult result, Change.Kind kind) {
        return result.changes().stream().filter(change -> change.kind() == kind).count();
    }

    private static ConstructionDetails details(TaskResult result) {
        return (ConstructionDetails) result.details();
    }

    @Test
    void 开始时已满足_一个动作都不做() {
        Fake fake = new Fake().ground(63);
        fake.world.put(new BlockPos(0, 64, 0), STONE);
        TaskResult result = run(fake, wall(STONE, new BlockPos(0, 64, 0)));
        assertEquals(TaskResult.Status.DONE, result.status());
        assertTrue(result.changes().isEmpty());
        assertEquals(1, details(result).cells().get("matches"));
        assertEquals(List.of("开工"), fake.siteNotes);
    }

    @Test
    void 先到安全处再停转给手上那一下_落地前不报停稳_做完不开始下一下() {
        // 施工正悬空走向第一格：叫它先到安全处再停，转给走着的那一下去落地，落地前施工不报停稳；
        // 那一下落地做完了也不去放方块，站着等；暂停后接着做，两格照样砌完。
        Fake fake = new Fake().ground(63);
        fake.carried.put("minecraft:stone", 2);
        Landing landing = new Landing();
        fake.approach = landing;
        Task task = new ConstructionTask(new ConstructionInput(
                wall(STONE, new BlockPos(0, 64, 0), new BlockPos(1, 64, 0)), Permissions.DEFAULT, "施工"), fake.services());
        long tick = 1;
        for (; tick <= 400 && landing.ticks == 0; tick++) {
            assertFalse(task.tick(at(tick)) instanceof TickResult.Finished, "施工没走到第一格就收场了");
        }
        assertTrue(landing.ticks > 0, "施工走在半路");
        assertEquals(Interruptibility.UNSAFE_TO_STOP, task.interruptibility(at(tick)), "悬空走着，施工停不得");

        assertTrue(task.stopSafely(), "手上那一下要先落地，施工开始收尾");
        assertEquals(1, landing.stops, "走着的那一下收到先停稳");
        assertFalse(task.stoppedSafely(), "还在空中，施工没停稳");
        for (int i = 0; i < 6; i++) task.tick(at(tick++));
        assertTrue(landing.landed(), "接着推进它，落地了");
        assertTrue(task.stoppedSafely(), "落地了，施工停稳");
        assertTrue(fake.clicks.isEmpty(), "收尾途中不开始下一下");

        task.pause();
        TaskResult result = null;
        for (; tick <= 5000 && result == null; tick++) {
            if (task.tick(at(tick)) instanceof TickResult.Finished finished) result = finished.result();
        }
        assertTrue(result != null, "五千刻还没做完");
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(2, fake.placedOrder.size(), "接着做时照原样往下，两格都砌上");
    }

    @Test
    void 只有蹲着放得出要的样子_就蹲着点() {
        // 机械动力的方向机器蹲着朝视线、站着背着视线：试算说蹲着才对，出手就蹲着；别的格照常站着点。
        Fake fake = new Fake().ground(63);
        fake.carried.put("minecraft:stone", 2);
        fake.crouchOnly.add(new BlockPos(0, 65, 0));
        TaskResult result = run(fake, wall(STONE, new BlockPos(0, 64, 0), new BlockPos(0, 65, 0)));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(Boolean.TRUE, fake.sneakedAt.get(new BlockPos(0, 65, 0)));
        assertEquals(Boolean.FALSE, fake.sneakedAt.get(new BlockPos(0, 64, 0)));
    }

    @Test
    void 放出来朝向不对_能拿扳手转到位就照放再转() {
        // 机械动力的方向机器：站着蹲着都放不出要的朝向，放下后拿扳手点一面转到位，记一笔转动。
        Fake fake = new Fake().ground(63);
        BlockPos at = new BlockPos(0, 64, 0);
        BlockState wanted = Blocks.OBSERVER.defaultBlockState().setValue(BlockStateProperties.FACING, Direction.DOWN);
        BlockState placed = wanted.setValue(BlockStateProperties.FACING, Direction.SOUTH);
        fake.carried.put("minecraft:observer", 1);
        fake.carried.put("minecraft:stick", 1);
        fake.placesAs.put(at, placed);
        fake.turnTo.put(at, wanted);
        // 蓝图写明了朝向：没写的属性不比，写了的才要转到位。
        TaskResult result = run(fake, new Blueprint(DIM, at, List.of(PlannedCell.block(at, wanted, Set.of("facing")))));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(wanted, fake.world.get(at));
        assertEquals(List.of(Direction.EAST), fake.turnedFaces);
        assertTrue(result.changes().stream().anyMatch(change -> change.kind() == Change.Kind.BLOCK_CHANGED));
    }

    @Test
    void 砌两格_用掉两块石头() {
        Fake fake = new Fake().ground(63);
        fake.carried.put("minecraft:stone", 2);
        TaskResult result = run(fake, wall(STONE, new BlockPos(0, 64, 0), new BlockPos(0, 65, 0)));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(2, count(result, Change.Kind.BLOCK_PLACED));
        assertEquals(2, details(result).cells().get("placed"));
        assertEquals(2, details(result).materialsUsed().get("minecraft:stone"));
        assertEquals(0, fake.carried("minecraft:stone"));
        assertTrue(details(result).materialsSupplemented().isEmpty(), "开工料够，结果里不写补料");
    }

    @Test
    void 缺的料自己去拿_补进来的件数写进结果() {
        // 包里只有 2 块石头，蓝图要 4 格：备料去补 2 块，收场把"这 2 块是施工中自己补的"写进结果，
        // 用掉合计照旧 4 块——补料与开工背包里的料在结果里分得开。
        Fake fake = new Fake().ground(63);
        fake.carried.put("minecraft:stone", 2);
        TaskResult result = run(fake, wall(STONE, new BlockPos(0, 64, 0), new BlockPos(0, 65, 0),
                new BlockPos(0, 66, 0), new BlockPos(0, 67, 0)));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(4, details(result).materialsUsed().get("minecraft:stone"), "用掉的合计不变");
        assertEquals(Map.of("minecraft:stone", 2), details(result).materialsSupplemented(), "补进来几件如实记");
        assertEquals(0, fake.carried("minecraft:stone"));
    }

    @Test
    void 同一层先放离人近的_站一处放完再挪() {
        // 施工顺序本来是 x 从小到大；人站在 x=5 那头，先放够得着的 x=4，再去 x=0。
        Fake fake = new Fake().ground(63);
        fake.feet = new BlockPos(5, 64, 1);
        fake.carried.put("minecraft:stone", 2);
        TaskResult result = run(fake, wall(STONE, new BlockPos(0, 64, 0), new BlockPos(4, 64, 0)));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(List.of(new BlockPos(4, 64, 0), new BlockPos(0, 64, 0)), fake.placedOrder);
    }

    private static SurveyRequest survey(boolean only, String confirmation) {
        return new SurveyRequest(only, confirmation, StructureProtection.NONE, null);
    }

    @Test
    void 整批先停手_改了原物要再问_确认后仍过圈地许可() {
        Fake fake = new Fake().ground(63);
        BlockPos p = new BlockPos(1, 64, 0);
        fake.world.put(p, Blocks.FURNACE.defaultBlockState());
        fake.world.put(p.east(), Blocks.DIRT.defaultBlockState());
        Blueprint plan = wall(STONE, p, p.east());
        TaskResult first = run(fake, plan, survey(false, null));
        assertEquals(Problem.Kind.NEED_APPROVAL, first.problem().kind());
        SiteSurvey.Report report = (SiteSurvey.Report) first.details();
        assertEquals(1, report.clear().get("minecraft:furnace"));
        assertEquals(1, report.clear().get("minecraft:dirt"));
        assertFalse(report.alternatives().isEmpty());
        assertTrue(fake.siteNotes.isEmpty());
        assertTrue(fake.state(p.east()).is(Blocks.DIRT));
        fake.world.put(p, Blocks.CHEST.defaultBlockState());
        TaskResult changed = run(fake, plan, survey(false, report.confirmSite()));
        assertEquals(Problem.Kind.NEED_APPROVAL, changed.problem().kind());
        fake.protectedCells.add(p);
        fake.carried.put("minecraft:stone", 2);
        run(fake, plan, survey(false, ((SiteSurvey.Report) changed.details()).confirmSite()));
        assertTrue(fake.state(p).is(Blocks.CHEST));
    }

    @Test
    void 天然地形直接清_有机器档案则询问_确认后按图改() {
        BlockPos p = new BlockPos(1, 64, 0);
        for (boolean archived : List.of(false, true)) {
            Fake fake = new Fake().ground(63);
            fake.world.put(p, Blocks.DIRT.defaultBlockState());
            fake.carried.put("minecraft:stone", 1);
            if (archived) fake.archives.put(p, StructureProtection.machine("动力系统"));
            Blueprint plan = wall(STONE, p);
            TaskResult result = run(fake, plan, survey(false, null));
            if (archived) {
                SiteSurvey.Report report = (SiteSurvey.Report) result.details();
                assertTrue(report.impacts().toString().contains("动力系统"));
                result = run(fake, plan, survey(false, report.confirmSite()));
            }
            assertEquals(TaskResult.Status.DONE, result.status(), result.toString());
            assertTrue(fake.state(p).is(Blocks.STONE));
        }
    }

    @Test
    void 只放不拆也会封门_侧边不拦_勘查不记工地() {
        Fake fake = new Fake().ground(63);
        BlockPos door = new BlockPos(1, 64, 0);
        fake.world.put(door, Blocks.OAK_DOOR.defaultBlockState());
        TaskResult first = run(fake, wall(STONE, door.north()), survey(false, null));
        assertEquals(Problem.Kind.NEED_APPROVAL, first.problem().kind());
        SiteSurvey.Report report = (SiteSurvey.Report) first.details();
        assertTrue(report.impacts().toString().contains("门口"));
        assertTrue(report.siteMap().overlay().toString().contains("!"));
        assertTrue(fake.state(door.north()).isAir());
        TaskResult side = run(fake, wall(STONE, door.east()), survey(true, null));
        assertEquals(TaskResult.Status.DONE, side.status());
        assertTrue(((SiteSurvey.Report) side.details()).impacts().isEmpty());
        assertTrue(fake.siteNotes.isEmpty());
    }

    @Test
    void 走近垫的方块豁免现场复核_没登记的仍拦下() {
        // 走近要爬高时带人走位的走路引擎会垫方块：清障拆掉熔炉后垫的圆石落在这格上，
        // 复核把它当施工自己人的动作（登记进工地后），不因它停手；没登记的现场变化照常拦下。
        Fake fake = new Fake().ground(63);
        BlockPos p = new BlockPos(1, 64, 0);
        fake.world.put(p, Blocks.FURNACE.defaultBlockState());
        Blueprint plan = wall(STONE, p);
        ConstructionSite site = new ConstructionSite(plan);
        SiteSurvey.Report report = site.survey(survey(false, null), fake.services());
        assertNotNull(report, "要拆熔炉，勘查给出影响");
        PlannedCell cell = plan.cellAt(p).orElseThrow();
        fake.world.put(p, Blocks.COBBLESTONE.defaultBlockState());
        assertTrue(site.changed(cell), "没登记的现场变化照常拦下");
        site.noteApproachPlaced(p);
        assertFalse(site.changed(cell), "走近垫的方块是施工自己人的动作，不算被外人动过");
        // 清障把熔炉拆了等着放（记清掉等放的结局），也是施工自己的动作，不再拦。
        site.cleared(cell);
        fake.world.put(p, Blocks.AIR.defaultBlockState());
        assertFalse(site.changed(cell), "清障自己清掉的格不算被外人动过");
        // 施工动过方块之后，现场此后由施工自己改：哪怕这格又被换成箱子也不再跑快照复核，
        // 挖不得由许可与保护如实拦。
        fake.world.put(p, Blocks.CHEST.defaultBlockState());
        assertFalse(site.changed(cell), "开工后快照复核退场，现场由许可与保护兜底");
    }

    @Test
    void 两遍施工共用勘查_第二遍承接已动工后开工前不再复核() {
        // 一台机器分两遍施工共用勘查：复核保护的「勘查到开工」这一段在前一遍就用掉了。
        // 第二遍的工地账承接「前一遍已动过工」后，哪怕自己还没动手，现场被外人动过也不再拦；
        // 前一遍一个方块都没动过时（没什么可承接的），第二遍开工前快照复核照跑。
        Fake fake = new Fake().ground(63);
        BlockPos p = new BlockPos(1, 64, 0);
        fake.world.put(p, Blocks.FURNACE.defaultBlockState());
        Blueprint plan = wall(STONE, p);
        SiteSurvey whole = new SiteSurvey(plan, survey(false, null), fake.services());
        PlannedCell cell = plan.cellAt(p).orElseThrow();
        fake.world.put(p, Blocks.COBBLESTONE.defaultBlockState());
        ConstructionSite second = new ConstructionSite(plan);
        second.shareSurvey(whole, false);
        assertFalse(second.touchedWorld(), "前一遍没动过工，第二遍没承接已动工");
        assertTrue(second.changed(cell), "前一遍没动过工，第二遍开工前快照复核照跑");
        ConstructionSite later = new ConstructionSite(plan);
        later.shareSurvey(whole, true);
        assertTrue(later.touchedWorld(), "承接了前一遍的已动工");
        assertFalse(later.changed(cell), "承接已动工后不再重跑快照复核");
        // 「动过工」由工地账自己的记账置位：放好、清掉、倒过都算，走近垫下的格不算。
        ConstructionSite first = new ConstructionSite(plan);
        assertFalse(first.touchedWorld(), "还没动工");
        first.placed(cell, 0);
        assertTrue(first.touchedWorld(), "放好第一块方块就算动过工");
    }

    @Test
    void 要清的格现场复核不拦_被换成别的方块也照清() {
        // 清障推进中现场空气一片片多出来，通行影响随之变化是清障的正常副产品：
        // 要清的格不做「现场被换」复核，被换成什么（哪怕树叶换成熔炉）都照清，挖不动由许可与工具拦。
        Fake fake = new Fake().ground(63);
        fake.world.put(new BlockPos(1, 64, 0), Blocks.OAK_LEAVES.defaultBlockState());
        Blueprint plan = wall(Blocks.AIR.defaultBlockState(), new BlockPos(1, 64, 0));
        ConstructionSite site = new ConstructionSite(plan);
        SiteSurvey.Report report = site.survey(survey(false, null), fake.services());
        assertNotNull(report, "要清树叶，勘查给出影响");
        PlannedCell cell = plan.cellAt(new BlockPos(1, 64, 0)).orElseThrow();
        fake.world.put(new BlockPos(1, 64, 0), Blocks.FURNACE.defaultBlockState());
        assertFalse(site.changed(cell), "要清的格不做现场复核，被换成本也照清");
    }

    @Test
    void 头顶封路_箱盖_楼梯_旁边能绕过的空地分别处理() {
        BlockPos p = new BlockPos(1, 64, 1);
        Fake fake = new Fake().ground(63);
        fake.world.put(p.west(), STONE);
        fake.world.put(p.east(), STONE);
        for (int i = -3; i <= 3; i++) {
            fake.world.put(p.west().north(i), STONE);
            fake.world.put(p.east().north(i), STONE);
        }
        SiteSurvey.Report passage = (SiteSurvey.Report) run(fake, wall(STONE, p.above()), survey(true, null)).details();
        assertTrue(passage.impacts().toString().contains("通道"), passage.toString());
        fake = new Fake().ground(63);
        fake.world.put(p, Blocks.CHEST.defaultBlockState());
        SiteSurvey.Report chest = (SiteSurvey.Report) run(fake, wall(STONE, p.above()), survey(true, null)).details();
        assertTrue(chest.impacts().toString().contains("箱盖"));
        fake.world.put(p, Blocks.OAK_STAIRS.defaultBlockState());
        SiteSurvey.Report stairs = (SiteSurvey.Report) run(fake, wall(STONE, p.above()), survey(true, null)).details();
        assertTrue(stairs.impacts().toString().contains("楼梯"));
        fake.world.remove(p);
        SiteSurvey.Report free = (SiteSurvey.Report) run(fake, wall(STONE, p), survey(true, null)).details();
        assertTrue(free.impacts().isEmpty());
    }

    @Test
    void 选址地图分层_遮挡只报档案_上层设备不漏到脚下() {
        Fake fake = new Fake().ground(63);
        BlockPos p = new BlockPos(1, 64, 1);
        fake.world.put(p.above(3), Blocks.CHEST.defaultBlockState());
        SiteMap low = SiteMap.draw(fake, p, 2, false, null, Set.of());
        assertEquals('.', low.rows().get(2).charAt(2));
        SiteMap high = SiteMap.draw(fake, p.above(3), 2, false, null, Set.of());
        assertEquals('F', high.rows().get(2).charAt(2));
        fake.hidden.add(p.above(3));
        fake.archives.put(p.above(3), StructureProtection.machine("上层设备"));
        SiteMap hidden = SiteMap.draw(fake, p.above(3), 2, false, null, Set.of());
        assertEquals('M', hidden.rows().get(2).charAt(2));
        assertFalse(hidden.toString().contains("minecraft:chest"));
    }

    @Test
    void 只允许改建点名那一台_换成其他机器仍需确认() {
        Fake fake = new Fake().ground(63);
        BlockPos p = new BlockPos(1, 64, 0);
        fake.world.put(p, Blocks.FURNACE.defaultBlockState());
        StructureProtection target = StructureProtection.machine("甲");
        fake.archives.put(p, target);
        SurveyRequest request = survey(true, null).renovating(target, wall(fake.state(p), p));
        assertTrue(((SiteSurvey.Report) run(fake, wall(STONE, p), request).details()).impacts().isEmpty());
        fake.archives.put(p, StructureProtection.machine("乙"));
        assertFalse(((SiteSurvey.Report) run(fake, wall(STONE, p), request).details()).impacts().isEmpty());
    }

    @Test
    void 走近后才换成箱子也不挖() {
        Fake fake = new Fake().ground(63);
        BlockPos p = new BlockPos(1, 64, 0);
        fake.world.put(p, Blocks.DIRT.defaultBlockState());
        fake.carried.put("minecraft:stone", 1);
        Task task = new ConstructionTask(new ConstructionInput(wall(STONE, p), Permissions.DEFAULT,
                "施工", null, null, null, survey(false, null)), fake.services());
        for (int i = 1; i < 100; i++) {
            if (fake.towardCalls > 0) fake.world.put(p, Blocks.CHEST.defaultBlockState());
            if (task.tick(at(i)) instanceof TickResult.Finished end) {
                assertEquals(Problem.Kind.NEED_APPROVAL, end.result().problem().kind());
                assertTrue(fake.state(p).is(Blocks.CHEST));
                assertEquals(0, count(end.result(), Change.Kind.BLOCK_BROKEN));
                return;
            }
        }
        throw new AssertionError("换成箱子后未停手");
    }

    @Test
    void 挡着的先清掉再放() {
        Fake fake = new Fake().ground(63);
        fake.world.put(new BlockPos(0, 64, 0), Blocks.DIRT.defaultBlockState());
        fake.carried.put("minecraft:stone", 1);
        TaskResult result = run(fake, wall(STONE, new BlockPos(0, 64, 0)));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(1, count(result, Change.Kind.BLOCK_BROKEN));
        assertEquals(1, count(result, Change.Kind.BLOCK_PLACED));
    }

    @Test
    void 受保护的格不动_一次列出() {
        Fake fake = new Fake().ground(63);
        fake.world.put(new BlockPos(1, 64, 0), Blocks.DIRT.defaultBlockState());
        fake.protectedCells.add(new BlockPos(1, 64, 0));
        fake.carried.put("minecraft:stone", 2);
        TaskResult result = run(fake, wall(STONE, new BlockPos(0, 64, 0), new BlockPos(1, 64, 0)));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        assertEquals(Problem.Kind.NEED_APPROVAL, result.problem().kind());
        assertEquals("有 1 格是玩家的东西或在玩家的地盘里，没动：1, 64, 0", result.problem().message());
        assertEquals(1, details(result).cells().get("protected"));
        assertEquals(1, details(result).cells().get("placed"), "其余照建");
        assertEquals(Blocks.DIRT, fake.state(new BlockPos(1, 64, 0)).getBlock(), "受保护的格没动");
        assertNull(result.problem().suggestion(), "许可检查没给建议就不编一条");
    }

    @Test
    void 圈地挡住的格_建议照许可检查给的转述_不再教把档位提到any() {
        // 实机问题反馈 34：地盘拒绝的建议原来是固定的"把 change_blocks 设为 any"，照做被同因再拒，
        // 最后只能 forget 整块地盘换施工——建议要跟着拒绝的路数走，圈地不受许可档位影响。
        Fake fake = new Fake().ground(63);
        BlockPos guarded = new BlockPos(1, 64, 0);
        fake.world.put(guarded, Blocks.DIRT.defaultBlockState());
        fake.protectedCells.add(guarded);
        fake.protectedRefusal = Problem.of(Problem.Kind.NEED_APPROVAL,
                "(1, 64, 0)在记住的玩家地盘「新家工作站」里，任何许可档位都不动它",
                "那一块是圈地记忆，要动就先撤掉那块区域，或明确点名这个目标");
        fake.carried.put("minecraft:stone", 2);
        TaskResult result = run(fake, wall(STONE, new BlockPos(0, 64, 0), guarded));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        assertEquals(Problem.Kind.NEED_APPROVAL, result.problem().kind());
        String suggestion = result.problem().suggestion();
        assertTrue(suggestion.contains("撤掉那块区域"), suggestion);
        assertFalse(suggestion.contains("change_blocks"), "地盘拒绝不给提档位的指引：" + suggestion);
        assertTrue(suggestion.contains("再下达一次同样的目标"), suggestion);
    }

    @Test
    void 档位不够挡住的格_建议说提档位() {
        Fake fake = new Fake().ground(63);
        BlockPos guarded = new BlockPos(1, 64, 0);
        fake.world.put(guarded, Blocks.DIRT.defaultBlockState());
        fake.protectedCells.add(guarded);
        fake.protectedRefusal = Problem.of(Problem.Kind.NEED_APPROVAL,
                "要挖(1, 64, 0)，但这次任务的 change_blocks 只是 temporary，动不了它",
                "把 change_blocks 提到 natural 或 any；只是要搭临时方块再收回的话，提到 temporary 也能收");
        fake.carried.put("minecraft:stone", 2);
        TaskResult result = run(fake, wall(STONE, new BlockPos(0, 64, 0), guarded));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        String suggestion = result.problem().suggestion();
        assertTrue(suggestion.contains("change_blocks"), suggestion);
        assertTrue(suggestion.contains("再下达一次同样的目标"), suggestion);
    }

    @Test
    void 圈地与档位两种拒绝混着来_建议逐句都给() {
        Fake fake = new Fake().ground(63);
        BlockPos byRegion = new BlockPos(1, 64, 0);
        BlockPos byTier = new BlockPos(2, 64, 0);
        fake.world.put(byRegion, Blocks.DIRT.defaultBlockState());
        fake.protectedCells.add(byRegion);
        fake.protectedCells.add(byTier);
        fake.refusalsByCell.put(byRegion, Problem.of(Problem.Kind.NEED_APPROVAL,
                "(1, 64, 0)在记住的玩家地盘「新家工作站」里，任何许可档位都不动它",
                "那一块是圈地记忆，要动就先撤掉那块区域，或明确点名这个目标"));
        fake.refusalsByCell.put(byTier, Problem.of(Problem.Kind.NEED_APPROVAL,
                "要在 (2, 64, 0) 放方块，但这次任务的 change_blocks=none，一格都不能动",
                "把 change_blocks 提到 temporary 或更高"));
        fake.carried.put("minecraft:stone", 3);
        TaskResult result = run(fake, wall(STONE, new BlockPos(0, 64, 0), byRegion, byTier));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        String suggestion = result.problem().suggestion();
        assertTrue(suggestion.contains("撤掉那块区域"), suggestion);
        assertTrue(suggestion.contains("change_blocks"), suggestion);
    }

    @Test
    void 材料用完停在材料尽头() {
        Fake fake = new Fake().ground(63);
        fake.carried.put("minecraft:stone", 1);
        fake.unobtainable.add("minecraft:stone");
        TaskResult result = run(fake, wall(STONE, new BlockPos(0, 64, 0), new BlockPos(1, 64, 0)));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        assertEquals(Problem.Kind.NEED_ITEM, result.problem().kind());
        assertEquals("材料用完了：minecraft:stone 还缺 1 格的量", result.problem().message());
        assertEquals(1, details(result).cells().get("placed"));
        assertEquals(1, details(result).cells().get("missing"));
        assertTrue(details(result).problems().stream().anyMatch(group -> group.reason().equals("缺 minecraft:stone")));
        assertTrue(result.attempts().stream().anyMatch(attempt -> attempt.result().contains("找不到")), "备料失败记在尝试里");
    }

    @Test
    void 够不着就垫临时方块_完了收回() {
        Fake fake = new Fake().ground(66);
        fake.carried.put("minecraft:stone", 1);
        fake.carried.put("minecraft:cobblestone", 8);
        TaskResult result = run(fake, wall(STONE, new BlockPos(0, 70, 0)));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(STONE, fake.state(new BlockPos(0, 70, 0)));
        assertEquals(4, count(result, Change.Kind.BLOCK_PLACED), "三块垫的加一块目标");
        assertEquals(3, count(result, Change.Kind.BLOCK_BROKEN), "垫的三块都收回");
        assertTrue(fake.temporaries.isEmpty());
        assertEquals(AIR, fake.state(new BlockPos(0, 68, 0)));
        assertTrue(details(result).temporaryBlocksLeft().isEmpty());
    }

    @Test
    void 格全建好_临时方块没收回来_总结只说遗留不说零格没做成() {
        // 垫的三块临时方块一块都拆不下来：格全部建好了，总结不再说"按图建了一部分：0 格没做成"的自相矛盾话，
        // 改说还有几块临时方块没收回；状态仍是部分完成、问题仍是临时方块没收回。
        Fake fake = new Fake().ground(66);
        fake.digsFail = true;
        fake.carried.put("minecraft:stone", 1);
        fake.carried.put("minecraft:cobblestone", 8);
        TaskResult result = run(fake, wall(STONE, new BlockPos(0, 70, 0)));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        assertEquals("按图建好了，还有 3 块临时方块没收回（下次施工会接着收）", result.summary());
        assertEquals(Problem.Kind.STUCK, result.problem().kind());
        assertEquals("有 3 块临时方块没收回", result.problem().message());
        assertEquals(3, details(result).temporaryBlocksLeft().size());
    }

    private static final String MAID = "阿缕（touhou_little_maid:maid）";

    @Test
    void 生物站在要放的格里_过一会儿回头_走开了就放上() {
        Fake fake = new Fake().ground(63);
        fake.carried.put("minecraft:stone", 1);
        fake.carried.put("minecraft:cobblestone", 8);
        fake.creatures.put(new BlockPos(0, 64, 0), MAID);
        fake.creatureStaysFor = 2;
        TaskResult result = run(fake, wall(STONE, new BlockPos(0, 64, 0)));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(STONE, fake.state(new BlockPos(0, 64, 0)));
        assertEquals(1, count(result, Change.Kind.BLOCK_PLACED), "等生物走开再放，不垫临时方块");
        assertEquals(8, fake.carried("minecraft:cobblestone"));
    }

    @Test
    void 生物一直站在要放的格里_不垫方块_写明被谁挡着() {
        Fake fake = new Fake().ground(63);
        fake.carried.put("minecraft:stone", 1);
        fake.carried.put("minecraft:cobblestone", 8);
        fake.creatures.put(new BlockPos(0, 64, 0), MAID);
        TaskResult result = run(fake, wall(STONE, new BlockPos(0, 64, 0)));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        assertEquals(0, count(result, Change.Kind.BLOCK_PLACED), "垫方块挪不走生物，一块也不垫");
        assertEquals(8, fake.carried("minecraft:cobblestone"));
        assertTrue(details(result).problems().stream().anyMatch(group -> group.reason().contains("站在这一格里的 " + MAID)
                && group.reason().contains("15 秒")), result.summary());
    }

    @Test
    void 生物挡在人和要点的那一面之间_不垫方块_写明被谁挡着() {
        Fake fake = new Fake().ground(63);
        fake.carried.put("minecraft:stone", 1);
        fake.carried.put("minecraft:cobblestone", 8);
        fake.creatureInView = MAID;
        TaskResult result = run(fake, wall(STONE, new BlockPos(0, 64, 0)));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        assertEquals(0, count(result, Change.Kind.BLOCK_PLACED), "垫方块挪不走生物，一块也不垫");
        assertTrue(details(result).problems().stream()
                .anyMatch(group -> group.reason().contains("挡在人和要点的那一面之间的 " + MAID)), result.summary());
    }

    @Test
    void 不许垫临时方块的工地_够不着照实记() {
        // 组装好的物理结构上不垫：垫上去就成了船的一部分。
        Fake fake = new Fake().ground(66);
        fake.temporariesAllowed = false;
        fake.carried.put("minecraft:stone", 1);
        fake.carried.put("minecraft:cobblestone", 8);
        TaskResult result = run(fake, wall(STONE, new BlockPos(0, 70, 0)));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        assertEquals(0, count(result, Change.Kind.BLOCK_PLACED), "一块也不垫");
        assertTrue(details(result).problems().stream().anyMatch(group -> group.reason().contains("不垫临时方块")));
    }

    @Test
    void 一格视线被挡_垫过临时方块还放不上_问题直接说原因算到不了() {
        // 实机 11-05 那格橡木栅栏：每一面点下去射线都先碰上别的方块，垫了临时方块再试还是被挡。
        // 问题要直接说出这一句原因、算到不了，不写成"原因见结果细节"的不支持。
        Fake fake = new Fake().ground(63);
        BlockPos at = new BlockPos(0, 64, 0);
        fake.carried.put("minecraft:stone", 1);
        fake.carried.put("minecraft:cobblestone", 8);
        fake.hiddenCells.add(at);
        TaskResult result = run(fake, wall(STONE, at));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        assertEquals(Problem.Kind.UNREACHABLE, result.problem().kind());
        assertEquals("1 格没做成：要贴的那一面站到跟前也被挡住或看不见", result.problem().message());
        // 总结一句摊平卡住的格与原因：宿主转述里程碑不再为一格卡住专门查结果细节。
        assertEquals("按图建了一部分：1 格没做成（要贴的那一面站到跟前也被挡住或看不见：0, 64, 0）",
                result.summary());
        assertTrue(result.attempts().stream().anyMatch(attempt -> attempt.tried().equals("为 0, 64, 0 垫临时方块")),
                "垫过临时方块的经过在试过的办法里：" + result.attempts());
        assertTrue(fake.temporaries.isEmpty(), "垫的临时方块收回了");
    }

    @Test
    void 两种原因各几格_都点名带格数_种类跟着格数多的() {
        // 三格视线被挡、两格原版放出来朝向不对身上又没扳手：两种原因都说到、各带格数，格数多的在前，
        // 种类跟着它；说明里不逐格列坐标，格再多也不变长。
        Fake fake = new Fake().ground(63);
        fake.carried.put("minecraft:stone", 3);
        fake.carried.put("minecraft:observer", 2);
        fake.carried.put("minecraft:cobblestone", 32);
        List<PlannedCell> cells = new ArrayList<>();
        for (int x = 0; x <= 4; x += 2) {
            BlockPos at = new BlockPos(x, 64, 0);
            fake.hiddenCells.add(at);
            cells.add(PlannedCell.block(at, STONE, Set.of()));
        }
        BlockState wanted = Blocks.OBSERVER.defaultBlockState().setValue(BlockStateProperties.FACING, Direction.DOWN);
        for (int x = 0; x <= 2; x += 2) {
            BlockPos at = new BlockPos(x, 64, 4);
            fake.placesAs.put(at, wanted.setValue(BlockStateProperties.FACING, Direction.SOUTH));
            cells.add(PlannedCell.block(at, wanted, Set.of("facing")));
        }
        TaskResult result = run(fake, new Blueprint(DIM, new BlockPos(0, 64, 0), cells));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        assertEquals(Problem.Kind.UNREACHABLE, result.problem().kind());
        assertEquals("5 格没做成：3 格要贴的那一面站到跟前也被挡住或看不见、2 格原版从能点的面都放不成要的样子",
                result.problem().message());
        assertEquals(2, details(result).problems().size(), details(result).problems().toString());
    }

    @Test
    void 没做成的格超过八格_总结点名前八格再给总数() {
        // 十格都点不到那一面：总结最多逐格点名 8 格，再多的给总数指到结果细节，总结不随格数无限变长。
        Fake fake = new Fake().ground(63);
        fake.carried.put("minecraft:stone", 10);
        List<PlannedCell> cells = new ArrayList<>();
        for (int x = 0; x < 10; x++) {
            BlockPos at = new BlockPos(x * 3, 64, 0);
            fake.hiddenCells.add(at);
            cells.add(PlannedCell.block(at, STONE, Set.of()));
        }
        TaskResult result = run(fake, new Blueprint(DIM, new BlockPos(0, 64, 0), cells));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        assertTrue(result.summary().startsWith("按图建了一部分：10 格没做成（"), result.summary());
        assertTrue(result.summary().endsWith("……共 10 格，全表在结果细节 problems）"), result.summary());
        assertEquals(8, result.summary().split(", 64, 0", -1).length - 1, result.summary());
    }

    @Test
    void 挖不动的格也算没做成_总述和问题开头的格数一样() {
        // 一格底下是基岩挖不动、一格视线被挡放不上：两格都没做成。总述和问题开头都说 2 格，
        // 调用方拿哪一处的数字都一样；种类按格数并列时先记下的基岩算在这里做不到。
        Fake fake = new Fake().ground(63);
        BlockPos bedrock = new BlockPos(0, 64, 0);
        BlockPos hidden = new BlockPos(2, 64, 0);
        fake.world.put(bedrock, Blocks.BEDROCK.defaultBlockState());
        fake.hiddenCells.add(hidden);
        fake.carried.put("minecraft:stone", 2);
        fake.carried.put("minecraft:cobblestone", 8);
        List<PlannedCell> cells = List.of(PlannedCell.block(bedrock, STONE, Set.of()), PlannedCell.block(hidden, STONE, Set.of()));
        TaskResult result = run(fake, new Blueprint(DIM, bedrock, cells));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        // 总结一句带两种原因各自的格坐标；问题里仍是合并计数不带坐标。
        assertEquals("按图建了一部分：2 格没做成（挖不动（基岩或世界边界）：0, 64, 0；"
                        + "要贴的那一面站到跟前也被挡住或看不见：2, 64, 0）",
                result.summary());
        assertTrue(result.problem().message().startsWith("2 格没做成："), result.problem().message());
        assertTrue(result.problem().message().contains("挖不动（基岩或世界边界）"), result.problem().message());
        assertEquals(Problem.Kind.NOT_POSSIBLE_HERE, result.problem().kind());
    }

    @Test
    void 同一层按蓝图里写的先后倒桶() {
        // 刷石机写了先岩浆后水：照写的先后倒，不按坐标排（按坐标是先倒 x=0 的水）。
        Fake fake = new Fake().ground(63);
        fake.carried.put("minecraft:water_bucket", 1);
        fake.carried.put("minecraft:lava_bucket", 1);
        Blueprint blueprint = new Blueprint(DIM, new BlockPos(0, 64, 0), List.of(
                PlannedCell.block(new BlockPos(2, 64, 0), Blocks.LAVA.defaultBlockState(), Set.of()),
                PlannedCell.block(new BlockPos(0, 64, 0), Blocks.WATER.defaultBlockState(), Set.of())));
        TaskResult result = run(fake, blueprint);
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(List.of("lava_bucket", "water_bucket"), fake.pouredItems);
    }

    @Test
    void 倒岩浆_先挑岩浆流不到的站位_倒水不挑() {
        // 平地上倒一格岩浆：源格外三格内的地上站不得，脚下那层往下一格、头伸进流路的也站不得；第四格、高一层的站得。
        Fake fake = new Fake().ground(63);
        fake.carried.put("minecraft:lava_bucket", 1);
        fake.carried.put("minecraft:water_bucket", 1);
        Blueprint blueprint = new Blueprint(DIM, new BlockPos(0, 64, 0), List.of(
                PlannedCell.block(new BlockPos(0, 64, 0), Blocks.LAVA.defaultBlockState(), Set.of()),
                PlannedCell.block(new BlockPos(0, 64, 5), Blocks.WATER.defaultBlockState(), Set.of())));
        TaskResult result = run(fake, blueprint);
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());

        assertEquals(1, fake.avoided.size(), "只有倒岩浆那一下带着避开的格去靠近，倒水照常靠近");
        ProtectedCells avoid = fake.avoided.getFirst();
        assertTrue(avoid.contains(new BlockPos(3, 64, 0)), "源格外第 3 格流得到");
        assertTrue(avoid.contains(new BlockPos(1, 63, 0)), "脚在下一层、头在流路里也不行");
        assertTrue(!avoid.contains(new BlockPos(4, 64, 0)), "第 4 格流不到，站得");
        assertTrue(!avoid.contains(new BlockPos(1, 65, 0)), "站在源格那一层之上不受限");
    }

    @Test
    void 岩浆流不到的站位一个都站不了_照常站位倒并记下试过() {
        // 只是挑站位的先后：圈外站不了就照常靠近倒下去，不为预计会流到脚下就不倒。
        Fake fake = new Fake().ground(63);
        fake.noSpotOutsideAvoided = true;
        fake.carried.put("minecraft:lava_bucket", 1);
        Blueprint blueprint = new Blueprint(DIM, new BlockPos(0, 64, 0), List.of(
                PlannedCell.block(new BlockPos(0, 64, 0), Blocks.LAVA.defaultBlockState(), Set.of())));
        TaskResult result = run(fake, blueprint);

        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(List.of("lava_bucket"), fake.pouredItems);
        assertTrue(result.attempts().stream().anyMatch(attempt -> attempt.tried().startsWith("站到岩浆流不到的地方倒")
                && attempt.result().contains("照常挑站位倒")), result.attempts().toString());
    }

    @Test
    void 下界倒岩浆流得更远_圈不清时先挑源格那一层之上() {
        // 下界流 7 格：替身的地只铺到 x=-3，往西流出地面一路往下落，算不完，先挑高处。
        Fake fake = new Fake().ground(63);
        fake.nether = true;
        fake.carried.put("minecraft:lava_bucket", 1);
        Blueprint blueprint = new Blueprint(DIM, new BlockPos(0, 64, 0), List.of(
                PlannedCell.block(new BlockPos(0, 64, 0), Blocks.LAVA.defaultBlockState(), Set.of())));
        run(fake, blueprint);

        ProtectedCells avoid = fake.avoided.getFirst();
        assertTrue(avoid.contains(new BlockPos(8, 64, 8)), "源格那一层哪里都不站");
        assertTrue(!avoid.contains(new BlockPos(1, 65, 0)), "高一层的站得");
    }

    @Test
    void 倒桶() {
        Fake fake = new Fake().ground(63);
        fake.carried.put("minecraft:water_bucket", 1);
        Blueprint blueprint = new Blueprint(DIM, new BlockPos(0, 64, 0), List.of(PlannedCell.block(new BlockPos(0, 64, 0), Blocks.WATER.defaultBlockState(), Set.of())));
        TaskResult result = run(fake, blueprint);
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(1, details(result).cells().get("poured"));
        assertEquals(1, count(result, Change.Kind.ITEM_CONSUMED));
        assertEquals(1, fake.carried("minecraft:bucket"));
    }

    @Test
    void 门其实装上了只是交互报出岔子_先认对上不当受保护也不垫临时方块() {
        // 直播里第一扇门装在了这一格，结果却说出乎预料，又在旁边垫了一块，最后说这格是玩家放的不动。
        Fake fake = new Fake().ground(63);
        BlockPos at = new BlockPos(0, 64, 0);
        fake.carried.put("minecraft:spruce_door", 2);
        fake.carried.put("minecraft:cobblestone", 8);
        fake.clickFailsAfterPlacing.add(at);
        fake.doorsLookPlayerMade = true;
        TaskResult result = run(fake, new Blueprint(DIM, at, List.of(PlannedCell.block(at, Blocks.SPRUCE_DOOR.defaultBlockState(), Set.of()))));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(0, details(result).cells().get("protected"), "自己刚装好的门不算玩家的东西");
        assertTrue(details(result).problems().isEmpty(), "对上了的格不留问题");
        assertEquals(1, fake.clicks.size(), "门已经在了，不从别的面再点");
        assertEquals(1, details(result).cells().get("placed"), "这一下点成的，照放好记");
        assertEquals(1, count(result, Change.Kind.BLOCK_PLACED));
        assertEquals(8, fake.carried("minecraft:cobblestone"), "不为它垫临时方块");
        assertTrue(fake.temporaries.isEmpty());
    }

    @Test
    void 早先记成受保护的格_验收时现场对上了就按对上收下() {
        // 开工时那一格挡着、被当成别人的；后来别人换成了要的方块：验收先认对上，不再报受保护。
        Fake fake = new Fake().ground(63);
        BlockPos at = new BlockPos(0, 64, 0);
        fake.world.put(at, Blocks.DIRT.defaultBlockState());
        fake.protectedCells.add(at);
        Blueprint blueprint = wall(STONE, at);
        ConstructionSite site = new ConstructionSite(blueprint);
        site.check(fake);
        site.exclude(at, CellEnding.PROTECTED, Problem.Kind.NEED_APPROVAL, "是玩家的东西");
        fake.world.put(at, STONE);
        site.check(fake);
        assertEquals(CellEnding.MATCHES, site.ending(at));
        assertTrue(site.allSettled());
        assertTrue(site.problemGroups().isEmpty());
    }

    @Test
    void 受保护的格后来对上了_它那句拒绝建议一起撤掉() {
        Fake fake = new Fake().ground(63);
        BlockPos at = new BlockPos(0, 64, 0);
        fake.world.put(at, Blocks.DIRT.defaultBlockState());
        Blueprint blueprint = wall(STONE, at);
        ConstructionSite site = new ConstructionSite(blueprint);
        site.check(fake);
        site.excludeProtected(at, Problem.of(Problem.Kind.NEED_APPROVAL,
                "(0, 64, 0)在记住的玩家地盘「新家工作站」里，任何许可档位都不动它",
                "那一块是圈地记忆，要动就先撤掉那块区域，或明确点名这个目标"));
        assertFalse(site.protectedSuggestions().isEmpty());
        fake.world.put(at, STONE);
        site.check(fake);
        assertEquals(CellEnding.MATCHES, site.ending(at));
        assertTrue(site.protectedSuggestions().isEmpty(), "格对上了，它那句拒绝建议不再转述");
    }

    @Test
    void 点名了开着的门_放好后按一下() {
        Fake fake = new Fake().ground(63);
        fake.carried.put("minecraft:oak_door", 1);
        BlockState open = Blocks.OAK_DOOR.defaultBlockState().setValue(BlockStateProperties.OPEN, true);
        Blueprint blueprint = new Blueprint(DIM, new BlockPos(0, 64, 0), List.of(PlannedCell.block(new BlockPos(0, 64, 0), open, Set.of("open"))));
        TaskResult result = run(fake, blueprint);
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertTrue(fake.state(new BlockPos(0, 64, 0)).getValue(BlockStateProperties.OPEN));
        assertEquals(1, count(result, Change.Kind.BLOCK_CHANGED), "按了一次开关");
    }

    @Test
    void 连锁清障_先挑整片中心对准顶面() {
        // 3×3 一层土要换成石头：先挑中间那格对准顶面挖，模组的 3×3 正好是这一片，一下挖掉，不从角上挖起。
        Fake fake = new Fake().ground(63);
        Chain chain = new Chain();
        chain.square = true;
        fake.chain = chain;
        List<BlockPos> cells = new ArrayList<>();
        for (int x = 0; x <= 2; x++) {
            for (int z = 0; z <= 2; z++) {
                BlockPos pos = new BlockPos(x, 64, z);
                fake.world.put(pos, Blocks.DIRT.defaultBlockState());
                cells.add(pos);
            }
        }
        fake.carried.put("minecraft:stone", 9);
        TaskResult result = run(fake, wall(STONE, cells.toArray(BlockPos[]::new)));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(1, chain.batches, "整片一下挖掉");
        assertEquals(0, fake.digCalls, "没有逐格挖");
        assertEquals(9, count(result, Change.Kind.BLOCK_BROKEN));
    }

    @Test
    void 连锁挖_整批都是要清的格才用() {
        Fake fake = new Fake().ground(63);
        Chain chain = new Chain();
        fake.chain = chain;
        for (int x = 0; x <= 1; x++) fake.world.put(new BlockPos(x, 64, 0), Blocks.DIRT.defaultBlockState());
        fake.carried.put("minecraft:stone", 2);
        TaskResult result = run(fake, wall(STONE, new BlockPos(0, 64, 0), new BlockPos(1, 64, 0)));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(1, chain.batches, "两格都要清，一批挖掉");
        assertEquals(0, fake.digCalls, "没有逐格挖");
        assertEquals(2, count(result, Change.Kind.BLOCK_BROKEN), "连锁顺带挖掉的那一格也逐格结算");
        assertEquals(2, count(result, Change.Kind.BLOCK_PLACED));
    }

    @Test
    void 连锁挖的批里有一格不是要清的_整批不用() {
        Fake fake = new Fake().ground(63);
        Chain chain = new Chain();
        fake.chain = chain;
        for (int x = 0; x <= 1; x++) fake.world.put(new BlockPos(x, 64, 0), Blocks.DIRT.defaultBlockState());
        fake.carried.put("minecraft:stone", 1);
        // 蓝图只要第一格，东边那格泥土不是要清的：模组按形状一起挖没法跳过它，所以整批不用。
        TaskResult result = run(fake, wall(STONE, new BlockPos(0, 64, 0)));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(0, chain.batches);
        assertEquals(1, fake.digCalls, "退回只挖这一格");
        assertEquals(Blocks.DIRT, fake.state(new BlockPos(1, 64, 0)).getBlock(), "不该挖的格没动");
    }

    @Test
    void 模组工具认领的方块整块拆下() {
        Fake fake = new Fake().ground(63);
        fake.world.put(new BlockPos(0, 64, 0), Blocks.DIRT.defaultBlockState());
        fake.carried.put("minecraft:stone", 1);
        fake.dismantlers.add(new DismantleTool() {
            @Override public Optional<Item> toolFor(BlockState state) {
                return state.is(Blocks.DIRT) ? Optional.of(Items.STICK) : Optional.empty();
            }
            @Override public Optional<Action> dismantle(BlockPos cell) {
                return Optional.of(new Immediate(() -> {
                    fake.world.put(cell, AIR);
                    fake.carried.merge("minecraft:dirt", 1, Integer::sum);
                }));
            }
        });
        TaskResult result = run(fake, wall(STONE, new BlockPos(0, 64, 0)));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(0, fake.digCalls, "认领了就用工具拆，不挖");
        assertEquals(1, count(result, Change.Kind.BLOCK_BROKEN));
        assertEquals(1, fake.carried("minecraft:dirt"), "拆下的东西进了背包");
    }

    @Test
    void 清障挖到一半被打断_回来先重新走到跟前再挖() {
        // 自卫、吃饭这类事插队把人带离了跟前：回来不能隔着老远接着挖（挖掘射线够不着，一格吃满施工的停滞闸），
        // 先重新走近这一格再挖，这一格照常清掉。
        Fake fake = new Fake().ground(63);
        fake.world.put(new BlockPos(0, 64, 0), Blocks.DIRT.defaultBlockState());
        fake.carried.put("minecraft:stone", 1);
        fake.nextDig = new 挖着不动();
        Task task = new ConstructionTask(new ConstructionInput(
                wall(STONE, new BlockPos(0, 64, 0)), Permissions.DEFAULT, "施工"), fake.services());
        long tick = 1;
        for (; tick <= 100 && fake.digCalls == 0; tick++) task.tick(at(tick++));
        assertTrue(fake.digCalls > 0, "挖已经开始了");
        int towardBeforePause = fake.towardCalls;
        task.pause();
        // 恢复推进：先看到重新走近的这一趟，再轮到第二次挖。
        for (; tick <= 5000 && fake.towardCalls <= towardBeforePause; tick++) task.tick(at(tick++));
        assertEquals(towardBeforePause + 1, fake.towardCalls, "回来先重新走近了一趟");
        TaskResult result = null;
        for (; tick <= 5000 && result == null; tick++) {
            if (task.tick(at(tick++)) instanceof TickResult.Finished finished) result = finished.result();
        }
        assertTrue(result != null, "五千刻还没做完");
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(2, fake.digCalls, "回来后重新挖");
        assertEquals(STONE, fake.state(new BlockPos(0, 64, 0)), "这一格清掉后砌上了");
        assertEquals(1, count(result, Change.Kind.BLOCK_PLACED), "清完照常砌上");
    }

    @Test
    void 挖不下来的格限时让路_换下一格不再吃满停滞闸() {
        // 够不着也挖不下来的一格：到点记做不了，整阶段收场交出问题，不在这一格上耗到停滞闸熔断。
        Fake fake = new Fake().ground(63);
        fake.world.put(new BlockPos(0, 64, 0), Blocks.DIRT.defaultBlockState());
        fake.nextDig = new 挖着不动();
        fake.unobtainable.add("minecraft:stone");
        TaskResult result = run(fake, wall(STONE, new BlockPos(0, 64, 0)));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        assertEquals(Blocks.DIRT, fake.state(new BlockPos(0, 64, 0)).getBlock(), "挖不动的格没动");
        assertTrue(details(result).problems().stream().anyMatch(group -> group.reason().contains("做了 300 刻还没做成")),
                details(result).problems().toString());
    }

    @Test
    void 走不到的格换站位再走近_换遍站位放一放_什么都没变按走不到交代() {
        // 走到跟前的路走不通（人掉进深坑、站位在够不着的高处）：不再一次就判死这一格——
        // 先换个站位再走近（最多两次），还不行先放一放；人没站高、旁边也没清出新路就不再空走，
        // 按走不到交代这一格，整个清障不吃满停滞闸。
        Fake fake = new Fake().ground(63);
        fake.world.put(new BlockPos(0, 64, 0), Blocks.DIRT.defaultBlockState());
        fake.stuckApproach = new 走着不动();
        TaskResult result = run(fake, clearCells(new BlockPos(0, 64, 0)));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        // 一格走近限时有三次（头一回加两次换站位），同样的结果在试过的办法里合成一条带次数。
        assertEquals(3, fake.towardCalls, "走近失败后换了两次站位，没有别的靠近");
        assertTrue(result.attempts().stream().anyMatch(attempt -> attempt.result()
                .contains("换个站位再走 0, 64, 0 跟前做了 400 刻还没做成（同样的结果又出现 1 次）")), result.attempts().toString());
        // 结果里只说结论（走不到，算到不了）。
        assertTrue(details(result).problems().stream().anyMatch(group -> group.reason().equals("走不到能挖这一格的位置")),
                details(result).problems().toString());
        assertEquals(Problem.Kind.UNREACHABLE, result.problem().kind());
    }

    @Test
    void 走不到的格放一放_旁边清出新路回头走通了() {
        // 换过站位也走不到的一格先放一放：清掉旁边那格（多了一条能走的路）情况就变了，
        // 回头再走近，这一格照常清掉，不再一次判死。
        Fake fake = new Fake().ground(63);
        BlockPos stuck = new BlockPos(0, 64, 0);
        BlockPos beside = new BlockPos(1, 64, 0);
        fake.world.put(stuck, Blocks.DIRT.defaultBlockState());
        fake.world.put(beside, Blocks.DIRT.defaultBlockState());
        fake.approachBlocked.put(stuck, 3);
        TaskResult result = run(fake, clearCells(stuck, beside));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(AIR, fake.state(stuck), "放一放的格回头清掉了");
        assertEquals(2, count(result, Change.Kind.BLOCK_BROKEN));
        // 头一回加两次换站位拦了三次，同样的结果合成一条带次数；回头那一次走近就到了。
        assertEquals(5, fake.towardCalls, "走近失败三次（含两次换站位），旁边清完后回头一次");
        assertTrue(result.attempts().stream().anyMatch(attempt -> attempt.result()
                .contains("附近没有能站的位置（同样的结果又出现 2 次）")), result.attempts().toString());
    }

    @Test
    void 规则说拿别的物品放_备料换手记账都认它() {
        Fake fake = new Fake().ground(63);
        fake.rules.add(new Rule(Blocks.TINTED_GLASS.defaultBlockState(), Items.GLASS, BlockPos.ZERO, List.of()));
        fake.carried.put("minecraft:glass", 1);
        TaskResult result = run(fake, wall(Blocks.TINTED_GLASS.defaultBlockState(), new BlockPos(0, 64, 0)));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(Blocks.TINTED_GLASS, fake.state(new BlockPos(0, 64, 0)).getBlock());
        assertEquals(1, details(result).materialsUsed().get("minecraft:glass"));
        assertEquals(0, fake.carried("minecraft:glass"));
    }

    @Test
    void 要等的格先放_等它的格回头再放() {
        Fake fake = new Fake().ground(63);
        // 木板要等东边的火把先放好：照常的顺序木板是骨架、先放，有了规则就先放一放。
        fake.rules.add(new Rule(Blocks.OAK_PLANKS.defaultBlockState(), Items.OAK_PLANKS, BlockPos.ZERO, List.of(new BlockPos(1, 0, 0))));
        fake.carried.put("minecraft:oak_planks", 1);
        fake.carried.put("minecraft:torch", 1);
        List<PlannedCell> cells = List.of(PlannedCell.block(new BlockPos(0, 64, 0), Blocks.OAK_PLANKS.defaultBlockState(), Set.of()),
                PlannedCell.block(new BlockPos(1, 64, 0), Blocks.TORCH.defaultBlockState(), Set.of()));
        TaskResult result = run(fake, new Blueprint(DIM, new BlockPos(0, 64, 0), cells));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(List.of(new BlockPos(1, 64, 0), new BlockPos(0, 64, 0)), fake.placedOrder);
    }

    @Test
    void 等的格没放成_等它的格如实记下() {
        Fake fake = new Fake().ground(63);
        fake.rules.add(new Rule(Blocks.OAK_PLANKS.defaultBlockState(), Items.OAK_PLANKS, BlockPos.ZERO, List.of(new BlockPos(1, 0, 0))));
        fake.carried.put("minecraft:oak_planks", 1);
        fake.unobtainable.add("minecraft:torch");
        List<PlannedCell> cells = List.of(PlannedCell.block(new BlockPos(0, 64, 0), Blocks.OAK_PLANKS.defaultBlockState(), Set.of()),
                PlannedCell.block(new BlockPos(1, 64, 0), Blocks.TORCH.defaultBlockState(), Set.of()));
        TaskResult result = run(fake, new Blueprint(DIM, new BlockPos(0, 64, 0), cells));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        assertTrue(fake.placedOrder.isEmpty(), "等的火把没有，木板也没放");
        assertTrue(details(result).problems().stream().anyMatch(group -> group.reason().equals("要等别的格先放好，那些格没放成")));
    }

    @Test
    void 规则说对着下面一格放_点的是再下面那格的顶面() {
        Fake fake = new Fake().ground(63);
        // 像动力辊：落在 y=65，要对着 y=64 那一格放（原版以为放在那里，物品自己抬高一格），点的是地面的顶面。
        fake.rules.add(new Rule(Blocks.OAK_PLANKS.defaultBlockState(), Items.OAK_PLANKS, new BlockPos(0, -1, 0), List.of()));
        fake.carried.put("minecraft:oak_planks", 1);
        TaskResult result = run(fake, wall(Blocks.OAK_PLANKS.defaultBlockState(), new BlockPos(0, 65, 0)));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(new BlockPos(0, 63, 0), fake.clicks.getFirst().clicked());
        assertEquals(Direction.UP, fake.clicks.getFirst().face());
        assertEquals(AIR, fake.state(new BlockPos(0, 64, 0)), "对着放的那一格还空着");
    }

    @Test
    void 对着放的那一格被占着_记做不了不出手() {
        Fake fake = new Fake().ground(64);
        fake.rules.add(new Rule(Blocks.OAK_PLANKS.defaultBlockState(), Items.OAK_PLANKS, new BlockPos(0, -1, 0), List.of()));
        fake.carried.put("minecraft:oak_planks", 1);
        TaskResult result = run(fake, wall(Blocks.OAK_PLANKS.defaultBlockState(), new BlockPos(0, 65, 0)));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        assertTrue(fake.clicks.isEmpty());
        assertEquals(1, details(result).cells().get("impossible"));
    }

    @Test
    void 清完一格后掉进沙子重占_放砖前识别重占并重清后顺利放上() {
        // 模拟黑沙山坡施工：清障挖掉原格沙子后上方沙子随即塌落填实原格，施工应连清干净再放上石砖。
        Fake direct = new Fake().ground(63);
        BlockPos cell = new BlockPos(0, 64, 0);
        direct.carried.put("minecraft:stone_bricks", 1);
        direct.world.put(cell, Blocks.SAND.defaultBlockState());
        direct.refillAfterDig.put(cell, new ArrayList<>(List.of(Blocks.SAND.defaultBlockState())));
        TaskResult result = run(direct, wall(Blocks.STONE_BRICKS.defaultBlockState(), cell));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(Blocks.STONE_BRICKS, direct.state(cell).getBlock(), "重清塌落沙子后石砖应顺利放上");
        assertEquals(2, direct.digCalls, "第一次清障后沙子塌落重填原格，紧接着清掉塌落沙子共挖 2 次");
        assertTrue(details(result).problems().isEmpty(), "不应把重占格永久放弃");
    }

    @Test
    void 砌筑阶段原格被塌落沙子重占_退回重清后不自锁顺利放砖() {
        // 跳过清障直接让砌筑面对一格已经被沙子重占的目标格：PlacingWork 不应轮询贴面或自锁，而是退回重清后放上石砖。
        Fake fake = new Fake().ground(63);
        BlockPos cell = new BlockPos(0, 64, 0);
        fake.world.put(cell, Blocks.SAND.defaultBlockState());
        fake.carried.put("minecraft:stone_bricks", 1);
        Blueprint blueprint = wall(Blocks.STONE_BRICKS.defaultBlockState(), cell);
        ConstructionSite site = new ConstructionSite(blueprint);
        site.check(fake);
        // 把结局手动置成清障已完成（MISSING），模拟清完之后、砌筑开始前上方黑沙掉进该格的竞态。
        site.cleared(blueprint.cells().getFirst());
        ConstructionServices services = fake.services();
        PlacingWork work = new PlacingWork(services, site, new TaskRecords() {
            @Override public void change(Change change) {}
            @Override public void unconfirmed(Change change) {}
            @Override public void attempt(String tried, String whatHappened) {}
        }, Permissions.DEFAULT, "建墙", List.of(blueprint.cells().getFirst()));
        ActionStatus status = ActionStatus.running();
        for (int i = 0; i < 40 && !(status instanceof ActionStatus.Done); i++) {
            status = work.tick(new TickContext() {
                @Override public long gameTick() { return 1; }
                @Override public PlayerContext player() { return null; }
            });
        }
        assertTrue(status instanceof ActionStatus.Done, "重清后砌筑应正常完成：" + status);
        assertEquals(Blocks.STONE_BRICKS, fake.state(cell).getBlock(), "重清后应放上目标石砖");
        assertEquals(1, fake.digCalls, "应触发一次重清");
    }

    @Test
    void 单层上方沙子第2刻实体化第10刻落回原格_等满落定窗捕获重清后放砖() {
        // 复现真实原版重力方块节奏：目标格 (0,64,0) 上方只有单层沙子 (0,65,0)；
        // 挖断后第 2 刻上方沙子转为下落实体导致 (0,65,0) 瞬间变空气，直到第 10 刻才自由落体填回原格。
        // ClearingWork 必须凭开挖前快照等满落定窗（不因上方变空气早退），捕获第 10 刻重填并重清后顺利放砖。
        Fake fake = new Fake().ground(63);
        BlockPos cell = new BlockPos(0, 64, 0);
        BlockPos above = cell.above();
        fake.world.put(cell, Blocks.DIRT.defaultBlockState());
        fake.world.put(above, Blocks.SAND.defaultBlockState());
        fake.carried.put("minecraft:stone_bricks", 1);
        Task task = new ConstructionTask(new ConstructionInput(wall(Blocks.STONE_BRICKS.defaultBlockState(), cell),
                Permissions.DEFAULT, "施工"), fake.services());

        long dugTick = -1;
        TaskResult finished = null;
        for (long tick = 1; tick <= 200 && finished == null; tick++) {
            // 模拟原版重力方块实体化与落地时序：第 2 刻上方变空气，第 10 刻原格被塌落沙子填实。
            if (dugTick > 0 && tick == dugTick + 2) {
                fake.world.put(above, AIR);
            }
            if (dugTick > 0 && tick == dugTick + 10) {
                fake.world.put(cell, Blocks.SAND.defaultBlockState());
            }
            long now = tick;
            TickResult step = task.tick(new TickContext() {
                @Override public long gameTick() { return now; }
                @Override public PlayerContext player() { return null; }
            });
            if (dugTick < 0 && fake.digCalls == 1 && fake.state(cell).isAir()) {
                dugTick = tick;
            }
            if (step instanceof TickResult.Finished done) finished = done.result();
        }
        assertNotNull(finished, "应在 200 刻内完成施工");
        assertEquals(TaskResult.Status.DONE, finished.status(), finished.summary());
        assertEquals(2, fake.digCalls, "第 1 次挖泥土 + 第 10 刻捕获塌落单层沙子后重清共挖 2 次");
        assertEquals(Blocks.STONE_BRICKS, fake.state(cell).getBlock(), "重清塌落沙子后石砖应顺利放上");
        assertTrue(fake.state(above).isAir(), "上方单层沙子已落完清空");
    }

    @Test
    void 挖断确认跨多刻期间单层沙子已实体化_仍凭开挖前快照等满落定窗重清() {
        // 模拟挖掘确认耗时 3 刻：第 1 刻挖掉泥土，第 2 刻上方单层沙子即转为实体变成空气，第 3 刻挖掘动作才返回完成。
        // 进入 settle() 时 pos.above() 已是空气，必须依靠开挖前快照进入落定窗，等到第 10 刻原格重填后继续清净。
        Fake fake = new Fake().ground(63);
        BlockPos cell = new BlockPos(0, 64, 0);
        BlockPos above = cell.above();
        fake.world.put(cell, Blocks.DIRT.defaultBlockState());
        fake.world.put(above, Blocks.SAND.defaultBlockState());
        fake.carried.put("minecraft:stone_bricks", 1);
        long[] dugAt = {-1};
        fake.nextDig = new Action() {
            private int elapsed;

            @Override public ActionStatus tick(TickContext context) {
                elapsed++;
                if (elapsed == 1) {
                    fake.world.put(cell, AIR);
                    dugAt[0] = context.gameTick();
                }
                return elapsed >= 3 ? ActionStatus.done() : ActionStatus.running();
            }

            @Override public String describe() { return "跨三刻挖断确认"; }
        };
        Task task = new ConstructionTask(new ConstructionInput(wall(Blocks.STONE_BRICKS.defaultBlockState(), cell),
                Permissions.DEFAULT, "施工"), fake.services());

        TaskResult finished = null;
        for (long tick = 1; tick <= 200 && finished == null; tick++) {
            if (dugAt[0] > 0 && tick == dugAt[0] + 2) {
                fake.world.put(above, AIR);
            }
            if (dugAt[0] > 0 && tick == dugAt[0] + 10) {
                fake.world.put(cell, Blocks.SAND.defaultBlockState());
            }
            long now = tick;
            TickResult step = task.tick(new TickContext() {
                @Override public long gameTick() { return now; }
                @Override public PlayerContext player() { return null; }
            });
            if (step instanceof TickResult.Finished done) finished = done.result();
        }
        assertNotNull(finished, "应在 200 刻内完成施工");
        assertEquals(TaskResult.Status.DONE, finished.status(), finished.summary());
        assertEquals(2, fake.digCalls, "开挖前快照应触发等待并在第 10 刻捕获重填共挖 2 次");
        assertEquals(Blocks.STONE_BRICKS, fake.state(cell).getBlock());
    }

    @Test
    void 施工运行中描述带出已完成总格数与剩余格数() {
        // 4 格蓝图（离散布置走常规就近序）：1 格开工已满足，1 格受保护跳过（离脚位最近先判断排除），2 格待砌；
        // 核对前报总格数，砌筑途中实时更新已完成/总格数、剩余格数，并真实断言到跳过格数输出分支。
        Fake fake = new Fake().ground(63);
        BlockPos matched = new BlockPos(0, 64, 0);
        BlockPos guarded = new BlockPos(0, 64, 3);
        BlockPos first = new BlockPos(3, 64, 0);
        BlockPos second = new BlockPos(6, 64, 0);
        fake.world.put(matched, STONE);
        fake.protectedCells.add(guarded);
        fake.carried.put("minecraft:stone", 4);
        fake.feet = new BlockPos(0, 64, 4);
        // 每次走近停留 2 刻，确保放每一格前都能读到实时 doing() 快照。
        fake.stuckApproach = new Action() {
            private int ticks;

            @Override public ActionStatus tick(TickContext context) {
                return ++ticks % 2 == 0 ? ActionStatus.done() : ActionStatus.running();
            }

            @Override public String describe() { return "走向工地站位"; }
        };
        Blueprint blueprint = wall(STONE, matched, guarded, first, second);
        Task task = new ConstructionTask(new ConstructionInput(blueprint, Permissions.DEFAULT, "建石墙"), fake.services());

        // 核对前尚未盘点各格结局，只写总格数，不误报已完成 0 格。
        assertTrue(task.describe().contains("共 4 格"), task.describe());

        boolean sawSkippedInitial = false;
        boolean sawSkippedAdvance = false;
        TaskResult finished = null;
        for (long tick = 1; tick <= 200 && finished == null; tick++) {
            TickResult step = task.tick(at(tick));
            if (step instanceof TickResult.Finished done) {
                finished = done.result();
                break;
            }
            String doing = task.currentProgress().orElseThrow().doing();
            if (doing.contains("砌筑") && doing.contains("已完成 1/4 格（剩 2 格，跳过 1 格）")) {
                sawSkippedInitial = true;
            }
            if (doing.contains("砌筑") && doing.contains("已完成 2/4 格（剩 1 格，跳过 1 格）")) {
                sawSkippedAdvance = true;
            }
        }
        assertNotNull(finished, "施工应在 200 刻内收尾");
        assertTrue(sawSkippedInitial, "受保护格排除后应真实显示已完成 1/4 格（剩 2 格，跳过 1 格）");
        assertTrue(sawSkippedAdvance, "放下一格后应推进到已完成 2/4 格（剩 1 格，跳过 1 格）");
        assertEquals(TaskResult.Status.PARTIAL, finished.status(), finished.summary());
    }

    @Test
    void 未加载格前往加载途中不把未加载格错报为跳过() {
        // 蓝图两格初始均未加载：CHECK 阶段先走过去加载区块，途中未加载格仍待核对，
        // doing 应显示已完成 0/2 格（剩 2 格），绝不能错算成“跳过 2 格”。
        Fake fake = new Fake().ground(63);
        BlockPos a = new BlockPos(0, 64, 0);
        BlockPos b = new BlockPos(2, 64, 0);
        fake.unloadedCells.add(a);
        fake.unloadedCells.add(b);
        fake.carried.put("minecraft:stone", 2);
        fake.travel = (where, perms) -> Optional.of(new Action() {
            private int ticks;

            @Override public ActionStatus tick(TickContext context) {
                if (++ticks >= 3) {
                    fake.unloadedCells.clear();
                    return ActionStatus.done();
                }
                return ActionStatus.running();
            }

            @Override public String describe() { return "走向未加载工地"; }
        });
        Task task = new ConstructionTask(new ConstructionInput(wall(STONE, a, b), Permissions.DEFAULT, "建石墙"),
                fake.services());

        boolean sawLoadingProgress = false;
        TaskResult finished = null;
        for (long tick = 1; tick <= 200 && finished == null; tick++) {
            TickResult step = task.tick(at(tick));
            if (step instanceof TickResult.Finished done) {
                finished = done.result();
                break;
            }
            String doing = task.currentProgress().orElseThrow().doing();
            if (doing.contains("走向未加载工地")) {
                assertTrue(doing.contains("已完成 0/2 格（剩 2 格）"), doing);
                assertFalse(doing.contains("跳过"), "未加载格前往加载途中绝不能报为跳过：" + doing);
                sawLoadingProgress = true;
            }
        }
        assertNotNull(finished, "加载区块后施工应在 200 刻内完成");
        assertTrue(sawLoadingProgress, "应观察到前往加载区块阶段的进度文案");
        assertEquals(TaskResult.Status.DONE, finished.status(), finished.summary());
    }

    @Test
    void 悬空柱开工就记够不着_不逐面试站位() {
        // 柱子悬在半空（下面几层也没有蓝图的格）：开工就记进结果，照建其余，不进队列每一面去找站位。
        Fake fake = new Fake().ground(63);
        fake.carried.put("minecraft:stone", 2);
        TaskResult result = run(fake, wall(STONE, new BlockPos(3, 64, 0), new BlockPos(0, 66, 0)));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        assertTrue(details(result).problems().stream().anyMatch(group -> group.reason().contains("够不着，也没有能贴的面")),
                result.summary());
        assertEquals(1, details(result).cells().get("placed"), "其余照建");
        assertEquals(1, fake.placedOrder.size());
        assertEquals(new BlockPos(3, 64, 0), fake.placedOrder.getFirst(), "悬空格没有逐面空试");
    }

    @Test
    void 悬空柱下面的格砌好了_柱子放回队列接着砌() {
        // 二层柱格等一层的先放（先砌一层的顶）；生物挡了地面那一格一下就走开，放成后柱格放回队列正常砌。
        Fake fake = new Fake().ground(63);
        fake.carried.put("minecraft:stone", 2);
        fake.creatures.put(new BlockPos(0, 64, 0), MAID);
        fake.creatureStaysFor = 1;
        TaskResult result = run(fake, wall(STONE, new BlockPos(0, 64, 0), new BlockPos(0, 65, 0)));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(2, fake.placedOrder.size(), "两格都放成，柱格没有逐面空试");
        assertTrue(fake.placedOrder.contains(new BlockPos(0, 65, 0)));
    }

    @Test
    void 柱子等的那层格一直放不成_柱子照实记要等下面的() {
        // 生物一直挡着地面那一格，三次等它走开都没等到：地面格记被挡，等它的柱格跟着结算，原因写等下面的没放成。
        Fake fake = new Fake().ground(63);
        fake.carried.put("minecraft:stone", 2);
        fake.creatures.put(new BlockPos(0, 64, 0), MAID);
        TaskResult result = run(fake, wall(STONE, new BlockPos(0, 64, 0), new BlockPos(0, 65, 0)));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        Set<String> reasons = new HashSet<>();
        for (ConstructionDetails.ProblemGroup group : details(result).problems()) {
            reasons.add(group.reason());
        }
        assertTrue(reasons.stream().anyMatch(reason -> reason.contains("阿缕")), reasons.toString());
        assertEquals(0, fake.placedOrder.size(), "一格都没硬砌");
        assertEquals(2, details(result).cells().get("missing"), "地面格与等它的柱格都没做成");
    }
}
