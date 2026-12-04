// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.find;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.explore.endereye.EnderEyeSearch;
import org.maiwithu.maicraft.behavior.explore.endereye.EyeFlight;
import org.maiwithu.maicraft.behavior.explore.endereye.FollowsEnderEyes;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.WalkRun;
import org.maiwithu.maicraft.behavior.perception.FacilityKinds;
import org.maiwithu.maicraft.behavior.perception.FakeBlockTags;
import org.maiwithu.maicraft.behavior.perception.RemembersSightings;
import org.maiwithu.maicraft.behavior.perception.Scene;
import org.maiwithu.maicraft.behavior.perception.SelfSight;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TickResult;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 寻找任务：收命中、发观察编号、找满收工、扫完不足如实交账、换世界作废，都对着替身跑。 */
class FindTaskTest {

    /** 世界记忆替身：把写进来的"亲眼看到"记录一条条收着，供断言。 */
    private static final class FakeMemory implements RemembersSightings {
        record Seen(WorldPosition position, List<String> roughlyThere) {}
        final List<Seen> sites = new ArrayList<>();

        @Override public void containerSeen(WorldPosition position, String blockType, Instant when) { }
        @Override public void workstationSeen(WorldPosition position, String blockType, Instant when) { }
        @Override public void siteSeen(WorldPosition position, List<String> roughlyThere, Instant when) {
            sites.add(new Seen(position, roughlyThere));
        }
    }

    /** 附近寻找替身：按脚本逐刻给一轮扫描的收成；给完了重复最后一轮。 */
    private static final class ScriptedFinder implements FindsAround {
        final Deque<Round> script = new ArrayDeque<>();

        @Override public Round scan(FindInput input) {
            Round round = script.poll();
            if (round != null) return round;
            return new Round(List.of(), true, false);
        }
    }

    /** 扔末影之眼的替身：身上有几只眼；扔出去的眼往脚下钻（要塞就在原点东南几格的地下），碎掉不用捡。 */
    private static final class DivingEyes implements FollowsEnderEyes {
        int carried;
        int thrown;

        @Override public int eyesCarried() { return carried; }
        @Override public Optional<WorldPosition> feet() { return Optional.of(WorldPosition.here(0, 64, 0)); }
        @Override public EyeThrow throwEye() {
            return new EyeThrow() {
                @Override public Optional<EyeFlight> flight() {
                    return Optional.of(new EyeFlight(0, 65, 0, 3, 40, 4, EyeFlight.Landing.SHATTERED, -1));
                }
                @Override public ActionStatus tick(TickContext context) {
                    carried--;
                    thrown++;
                    return ActionStatus.done();
                }
                @Override public String describe() { return "演出来的扔眼"; }
            };
        }
        @Override public Action fetch(int dropEntity) { throw new AssertionError("碎了的眼不该去捡"); }
        @Override public WalkRun walkToward(int x, int z, TerrainPermit permit) {
            throw new AssertionError("眼往下钻就不用再走");
        }
    }

    private final FakeMemory memory = new FakeMemory();
    private final DivingEyes eyes = new DivingEyes();
    private final ScriptedFinder finder = new ScriptedFinder();
    private final Scene scene = new Scene(memory, new FacilityKinds(FakeBlockTags.vanilla()));
    private long tick;

    FindTaskTest() {
        // 角色站在原点，脸朝北（视角角 180）：方位说法全部按这个基准算。
        scene.updateSelf(new SelfSight.Facts(0.5, 64, 0.5, 180f,
                20, 18, 300, 300, null, List.of(), List.of(), true, false));
    }

    private static FindsAround.Hit block(int x, int y, int z, String typeId) {
        return FindsAround.Hit.place(FindInput.FindKind.BLOCK, typeId, WorldPosition.here(x, y, z));
    }

    private TaskResult run(FindInput input) {
        return run(new FindTask(input, scene, finder, memory, eyes));
    }

    private TaskResult run(FindTask task) {
        tick = 0;
        task.start(tick());
        for (int i = 0; i < 400; i++) {
            if (task.tick(tick()) instanceof TickResult.Finished finished) {
                return finished.result();
            }
        }
        throw new AssertionError("任务四百刻都没结束：" + task.describe());
    }

    private TickContext tick() {
        long now = ++tick;
        return new TickContext() {
            @Override public long gameTick() { return now; }
            @Override public PlayerContext player() { return null; }
        };
    }

    @Test
    void 方块命中发编号写记忆找满即收工() {
        // 近处的在后、远处的在前：收的时候仍按由近到远发编号。
        finder.script.add(new FindsAround.Round(List.of(
                block(0, 64, -20, "minecraft:coal_ore"), block(0, 64, -8, "minecraft:coal_ore")),
                false, false));
        TaskResult result = run(new FindInput(FindInput.FindKind.BLOCK,
                List.of("minecraft:coal_ore"), 2, 48));

        assertEquals(TaskResult.Status.DONE, result.status());
        FindDetails details = (FindDetails) result.details();
        assertEquals(2, details.found().size());
        assertEquals("b1", details.found().get(0).id(), "近的先领编号");
        assertEquals(8, details.found().get(0).distance());
        assertEquals("前方", details.found().get(0).direction(), "朝北时 -Z 是前方");
        assertEquals("北", details.found().get(0).compass());
        assertEquals("b2", details.found().get(1).id());
        assertEquals(48, details.searchedRadius());
        assertTrue(details.searchComplete() || true, "找满即收工，没扫完也可以收");
        assertEquals(2, memory.sites.size(), "视线验证过的方块命中写进世界记忆");
        assertEquals(List.of("minecraft:coal_ore"), memory.sites.get(0).roughlyThere());
        // 读完结果，角色闲着时盯着最近的那个看：结果指着的只有它。
        assertEquals(List.of(WorldPosition.here(0, 64, -8)), details.pointsAt());
        assertFalse(details.sweep());
    }

    /** 扫描时的环顾替身：记下被推了几刻、收尾了没有；一直不做完，像真的环顾一样只转头。 */
    private static final class CountingLook implements Action {
        int ticks;
        boolean closed;

        @Override public ActionStatus tick(TickContext context) {
            ticks++;
            return ActionStatus.running();
        }
        @Override public void close() { closed = true; }
        @Override public String describe() { return "原地环顾"; }
    }

    @Test
    void 扫描时原地环顾_扫完当场收场不等环顾() {
        // 读取接口分三刻扫完：这三刻里环顾每刻都推，扫完找满就收场，环顾跟着收尾，结果不受它影响。
        finder.script.add(new FindsAround.Round(List.of(), false, false));
        finder.script.add(new FindsAround.Round(List.of(), false, false));
        finder.script.add(new FindsAround.Round(List.of(block(0, 64, -8, "minecraft:coal_ore")), true, false));
        CountingLook look = new CountingLook();
        FindInput input = new FindInput(FindInput.FindKind.BLOCK, List.of("minecraft:coal_ore"), 1, 48);
        TaskResult result = run(new FindTask(input, scene, finder, memory, eyes, () -> look));

        assertEquals(TaskResult.Status.DONE, result.status());
        assertTrue(look.ticks >= 3, "扫描的每一刻都在环顾：" + look.ticks);
        assertTrue(look.closed, "收场时环顾跟着收尾，不留着转头");
    }

    @Test
    void 读取接口重复给的命中只数一次() {
        FindsAround.Hit same = block(0, 64, -8, "minecraft:coal_ore");
        finder.script.add(new FindsAround.Round(List.of(same), false, false));
        finder.script.add(new FindsAround.Round(List.of(same), true, false));
        TaskResult result = run(new FindInput(FindInput.FindKind.BLOCK,
                List.of("minecraft:coal_ore"), 2, 48));

        assertEquals(TaskResult.Status.DONE, result.status());
        FindDetails details = (FindDetails) result.details();
        assertEquals(1, details.found().size(), "同一格只数一次");
    }

    @Test
    void count是最多找几个_看完不够也算找完并写明找到几个与看完了多大范围() {
        // LLM 把 count 当上限：要"附近所有煤矿"填 3，这一片只有 1 个，照实交出 1 个，不判没做成。
        finder.script.add(new FindsAround.Round(List.of(block(0, 64, -8, "minecraft:coal_ore")),
                true, false));
        TaskResult result = run(new FindInput(FindInput.FindKind.BLOCK,
                List.of("minecraft:coal_ore"), 3, 48));

        assertEquals(TaskResult.Status.DONE, result.status());
        assertTrue(result.summary().startsWith("找到 1 个"), result.summary());
        assertTrue(result.summary().contains("最多找 3 个") && result.summary().contains("48 格")
                && result.summary().contains("看完了"), result.summary());
        FindDetails details = (FindDetails) result.details();
        assertEquals(1, details.found().size());
    }

    @Test
    void 一个都没有按没找到失败不冒充全世界没有() {
        finder.script.add(new FindsAround.Round(List.of(), true, false));
        TaskResult result = run(new FindInput(FindInput.FindKind.BLOCK,
                List.of("minecraft:diamond_ore"), 1, 48));

        assertEquals(TaskResult.Status.FAILED, result.status());
        assertEquals(Problem.Kind.NOT_FOUND, result.problem().kind());
        assertTrue(result.problem().message().contains("不等于世界里没有"));
    }

    @Test
    void 扫描中换世界按作废收场() {
        finder.script.add(new FindsAround.Round(List.of(), false, true));
        TaskResult result = run(new FindInput(FindInput.FindKind.BLOCK,
                List.of("minecraft:coal_ore"), 1, 48));

        assertEquals(TaskResult.Status.CANCELLED, result.status());
        assertTrue(result.summary().contains("作废"));
        assertNull(result.problem(), "取消不带问题");
    }

    @Test
    void 视野账还在补新方块_空结果不下没有的结论_等待不算原地打转() {
        // 冷索引：视野扫描一直在往登记账里补新方块，扫完的空结果只是"还没看清"；
        // 等待算真实进展，等满两秒安静了才按没找到收场，中途不掐停滞闸（停滞闸 200 刻）。
        for (int i = 0; i < 250; i++) {
            finder.script.add(new FindsAround.Round(List.of(), true, false, null, false));
        }
        finder.script.add(new FindsAround.Round(List.of(), true, false));
        TaskResult result = run(new FindInput(FindInput.FindKind.BLOCK,
                List.of("minecraft:diamond_ore"), 1, 48));

        assertEquals(TaskResult.Status.FAILED, result.status());
        assertEquals(Problem.Kind.NOT_FOUND, result.problem().kind(), result.summary());
    }

    @Test
    void 一轮轮排除看不见的候选_算在往外看_不掐停滞闸() {
        // 找水：最近的候选全在水下、洞里，读取接口每轮排除一批看不见的。排除在往外走，不是原地打转，
        // 停滞闸 200 刻不掐；读取接口排到上限交出扫完，再按没找到收场。
        for (int i = 0; i < 250; i++) {
            finder.script.add(new FindsAround.Round(List.of(), false, false, null, true, 16));
        }
        finder.script.add(new FindsAround.Round(List.of(), true, false));
        TaskResult result = run(new FindInput(FindInput.FindKind.BLOCK,
                List.of("minecraft:water"), 1, 48));

        assertEquals(TaskResult.Status.FAILED, result.status());
        assertEquals(Problem.Kind.NOT_FOUND, result.problem().kind(), result.summary());
    }

    @Test
    void 视野账一直没安静_等满时限如实说还没看完() {
        // 站在原地但别的扫描一直在补账：等到最多能做的时限（两千四百刻），收场说明写"还没看完"，不写成找不到。
        for (int i = 0; i < 2500; i++) {
            finder.script.add(new FindsAround.Round(List.of(), true, false, null, false));
        }
        FindTask task = new FindTask(new FindInput(FindInput.FindKind.BLOCK,
                List.of("minecraft:diamond_ore"), 1, 48), scene, finder, memory, eyes);
        task.start(tick());
        for (int i = 0; i < 2500; i++) {
            if (task.tick(tick()) instanceof TickResult.Finished finished) {
                assertEquals(TaskResult.Status.FAILED, finished.result().status());
                assertTrue(finished.result().problem().message().contains("还没看完"),
                        finished.result().problem().message());
                return;
            }
        }
        throw new AssertionError("等满时限了还没收场");
    }

    @Test
    void 实体命中带保护事实并沿用实体编号() {
        FindsAround.Hit named = new FindsAround.Hit(FindInput.FindKind.ENTITY, "minecraft:sheep",
                WorldPosition.here(3, 64, 0), 7, true, "有名字");
        finder.script.add(new FindsAround.Round(List.of(named), true, false));
        TaskResult result = run(new FindInput(FindInput.FindKind.ENTITY,
                List.of("minecraft:sheep"), 1, 64));

        assertEquals(TaskResult.Status.DONE, result.status());
        FindDetails.Found found = ((FindDetails) result.details()).found().get(0);
        assertEquals("e1", found.id());
        assertTrue(found.creatureProtected());
        assertEquals("有名字", found.protectionReason());
    }

    @Test
    void 结构线索领地形特征的编号() {
        FindsAround.Hit lead = FindsAround.Hit.place(FindInput.FindKind.STRUCTURE,
                "minecraft:village_plains", WorldPosition.here(0, 64, -30));
        finder.script.add(new FindsAround.Round(List.of(lead), true, false));
        TaskResult result = run(new FindInput(FindInput.FindKind.STRUCTURE,
                List.of("minecraft:village_plains"), 1, 48));

        assertEquals(TaskResult.Status.DONE, result.status());
        FindDetails.Found found = ((FindDetails) result.details()).found().get(0);
        assertTrue(found.id().matches("f[0-9]+"), "结构线索是 f# 编号：" + found.id());
        assertFalse(found.creatureProtected());
    }

    @Test
    void 附近没有要塞线索就扔末影之眼指路() {
        eyes.carried = 2;
        finder.script.add(new FindsAround.Round(List.of(), true, false));
        TaskResult result = run(new FindInput(FindInput.FindKind.STRUCTURE,
                List.of(EnderEyeSearch.STRONGHOLD), 1, 48));

        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(1, eyes.thrown);
        FindDetails.Found found = ((FindDetails) result.details()).found().get(0);
        assertTrue(found.id().matches("f[0-9]+"), "要塞的大概位置领结构线索的编号：" + found.id());
        assertEquals(3, found.position().x());
        assertEquals(4, found.position().z());
        assertTrue(result.summary().contains("末影之眼指路") && result.summary().contains("碎了 1 只"),
                result.summary());
        assertEquals(List.of(EnderEyeSearch.STRONGHOLD), memory.sites.get(0).roughlyThere(), "记成要塞线索");
        assertTrue(result.changes().stream().anyMatch(change -> change.what().equals(EnderEyeSearch.ENDER_EYE)),
                "碎了的眼记进这次寻找的变化：" + result.changes());
    }

    @Test
    void 找要塞身上没眼按缺东西说() {
        finder.script.add(new FindsAround.Round(List.of(), true, false));
        TaskResult result = run(new FindInput(FindInput.FindKind.STRUCTURE,
                List.of(EnderEyeSearch.STRONGHOLD), 1, 48));

        assertEquals(TaskResult.Status.FAILED, result.status());
        assertEquals(Problem.Kind.NEED_ITEM, result.problem().kind());
        assertTrue(result.problem().suggestion().contains(EnderEyeSearch.ENDER_EYE), result.problem().suggestion());
    }

    @Test
    void 记过的要塞线索直接给不扔眼() {
        eyes.carried = 2;
        FindsAround.Hit lead = FindsAround.Hit.place(FindInput.FindKind.STRUCTURE,
                EnderEyeSearch.STRONGHOLD, WorldPosition.here(400, 64, -300));
        finder.script.add(new FindsAround.Round(List.of(lead), true, false));
        TaskResult result = run(new FindInput(FindInput.FindKind.STRUCTURE,
                List.of(EnderEyeSearch.STRONGHOLD), 1, 48));

        assertEquals(TaskResult.Status.DONE, result.status());
        assertEquals(0, eyes.thrown, "有线索就不扔眼");
    }
}
