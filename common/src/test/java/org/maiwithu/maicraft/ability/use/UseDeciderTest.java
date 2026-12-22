// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.use;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.interaction.InteractionResult;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 用东西的手势判断：参数组合、会炸的组合、交互结论怎么变成任务结果。 */
class UseDeciderTest {

    @Test
    void reportsAllInvalidCombinationsAtOnce() {
        // block 与 entity 同时给、text 与 item 同时给、什么都不给，一次报全。
        List<String> both = UseDecider.invalidCombinations(true, "minecraft:bucket",
                "minecraft:chest", "minecraft:horse", List.of());
        assertEquals(1, both.size());
        List<String> textAndItem = UseDecider.invalidCombinations(true, "minecraft:stick",
                null, null, List.of("第一行"));
        assertEquals(1, textAndItem.size());
        List<String> nothing = UseDecider.invalidCombinations(false, null, null, null, List.of());
        assertEquals(1, nothing.size());
    }

    @Test
    void timedReleaseItemsAreRejectedWithDirection() {
        assertTrue(UseDecider.rejectedItem("minecraft:bow").isPresent());
        assertEquals("钓鱼用 fish", UseDecider.rejectedItem("minecraft:fishing_rod").orElseThrow().suggestion());
        assertTrue(UseDecider.rejectedItem("minecraft:bucket").isEmpty());
    }

    @Test
    void bedsAndRespawnAnchorsInWrongDimensionsAreDanger() {
        assertTrue(UseDecider.explosionDanger("minecraft:the_nether", "minecraft:red_bed").isPresent());
        assertTrue(UseDecider.explosionDanger("minecraft:the_end", "minecraft:white_bed").isPresent());
        assertTrue(UseDecider.explosionDanger("minecraft:overworld", "minecraft:respawn_anchor").isPresent());
        // 主世界的床、下界的重生锚不会炸。
        assertTrue(UseDecider.explosionDanger("minecraft:overworld", "minecraft:red_bed").isEmpty());
        // 读不到维度时不冒充知道。
        assertTrue(UseDecider.explosionDanger(null, "minecraft:red_bed").isEmpty());
        assertTrue(UseDecider.explosionDanger("minecraft:the_nether", "minecraft:respawn_anchor").isEmpty());
        assertTrue(UseDecider.explosionDanger("minecraft:overworld", "minecraft:chest").isEmpty());
    }

    @Test
    void outcomesSettleIntoResultDirections() {
        // 生效：做满次数就完成。
        assertTrue(UseDecider.settle(InteractionResult.applied("生效"), Optional.empty())
                instanceof UseDecider.Settlement.Applied);
        // 出手后动作栏冒出了提示语的没生效：按被游戏拒绝，附原话。
        UseDecider.Settlement refused = UseDecider.settle(
                InteractionResult.notApplied("现场纹丝没动"), Optional.of("箱子已上锁"));
        Problem refusal = ((UseDecider.Settlement.NotApplied) refused).problem();
        assertEquals(Problem.Kind.REFUSED_BY_GAME, refusal.kind());
        assertTrue(refusal.message().contains("箱子已上锁"));
        // 游戏什么都没说、目标也没变：这样用没有效果。
        UseDecider.Settlement noEffect = UseDecider.settle(
                InteractionResult.notApplied("现场纹丝没动"), Optional.empty());
        assertEquals(Problem.Kind.NOT_POSSIBLE_HERE,
                ((UseDecider.Settlement.NotApplied) noEffect).problem().kind());
        // 出乎预料（水倒进岩浆变成黑曜石）：照样算完成，changes 照实写。
        assertTrue(UseDecider.settle(InteractionResult.unexpected("出现了黑曜石"), Optional.empty())
                instanceof UseDecider.Settlement.Unexpected);
        // 没能确认：部分完成，不再试。
        assertTrue(UseDecider.settle(InteractionResult.unconfirmed("确认没等到"), Optional.empty())
                instanceof UseDecider.Settlement.Unconfirmed);
    }

    @Test
    void stoppingAfterSomeSuccessesIsPartialWithTheCount() {
        Problem noEffect = Problem.of(Problem.Kind.NOT_POSSIBLE_HERE, "这样用没有效果", null);
        // 一次都没做成：失败。
        assertEquals(TaskResult.Status.FAILED, UseDecider.stopped(0, 3, noEffect).status());
        // 做成过一次，第二次没效果：部分完成，写明做成了 1 次。
        TaskResult partial = UseDecider.stopped(1, 3, noEffect);
        assertEquals(TaskResult.Status.PARTIAL, partial.status());
        assertTrue(partial.summary().contains("确认生效了 1 次"));
        assertEquals(TaskResult.Status.PARTIAL, UseDecider.unconfirmed(0, "确认没等到").status());
    }

    @Test
    void brushNeedsATargetButIsOtherwiseAccepted() {
        // 刷子没有对着空气的使用方式：只给 item 不给目标，计划阶段说清要对着一格刷。
        List<String> withoutTarget = UseDecider.invalidCombinations(false, "minecraft:brush", null, null, List.of());
        assertEquals(1, withoutTarget.size());
        assertTrue(withoutTarget.getFirst().contains("刷子"));
        // 点名了目标就正常接：刷子不再被计划阶段拒绝，按住刷写在交互动作里。
        assertTrue(UseDecider.invalidCombinations(true, "minecraft:brush", null, null, List.of()).isEmpty());
        assertTrue(UseDecider.invalidCombinations(false, "minecraft:brush", "minecraft:suspicious_sand", null, List.of())
                .isEmpty());
        assertTrue(UseDecider.rejectedItem("minecraft:brush").isEmpty());
    }

    @Test
    void usingItemOnAirWithoutEffectExplainsTargetUsage() {
        UseDecider.Settlement settled = UseDecider.settle(
                InteractionResult.notApplied("数量和世界都没变"), Optional.empty(), List.of(),
                true, "minecraft:bone_meal");
        Problem problem = ((UseDecider.Settlement.NotApplied) settled).problem();
        assertEquals(Problem.Kind.NOT_POSSIBLE_HERE, problem.kind());
        assertTrue(problem.message().startsWith("对着空气用了 minecraft:bone_meal 没有效果"), problem.message());
        assertTrue(problem.suggestion().contains("target=here") && problem.suggestion().contains("face=up"),
                problem.suggestion());
    }

    @Test
    void faceWithoutTargetOrBlockIsRejectedWhileHereOrBlockWithFacePasses() {
        // 没传 target 也没传 block 却给了 face：空气没有面，计划阶段直接说清矛盾。
        List<String> orphanFace = UseDecider.invalidCombinations(false,
                "touhou_little_maid:smart_slab_has_maid", null, null, List.of(), true);
        assertEquals(1, orphanFace.size());
        assertTrue(orphanFace.getFirst().contains("face") && orphanFace.getFirst().contains("target=here"),
                orphanFace.getFirst());
        // target=here（hasTarget=true）配 face，或按 block 搜索配 face，都放行。
        assertTrue(UseDecider.invalidCombinations(true,
                "touhou_little_maid:smart_slab_has_maid", null, null, List.of(), true).isEmpty());
        assertTrue(UseDecider.invalidCombinations(false,
                "minecraft:bone_meal", "minecraft:grass_block", null, List.of(), true).isEmpty());
    }

    @Test
    void basinAcceptsFluidContainersSpongeAndWrenchWhileExplainingSolidItemPitfall() {
        assertTrue(UseDecider.interactsWithBasinById(null));
        assertTrue(UseDecider.interactsWithBasinById("minecraft:water_bucket"));
        assertTrue(UseDecider.interactsWithBasinById("minecraft:bucket"));
        assertTrue(UseDecider.interactsWithBasinById("minecraft:sponge"));
        assertTrue(UseDecider.interactsWithBasinById("create:wrench"));
        assertTrue(UseDecider.interactsWithBasinById("minecraft:potion"));
        assertTrue(!UseDecider.interactsWithBasinById("minecraft:iron_nugget"));
        assertTrue(!UseDecider.interactsWithBasinById("minecraft:kelp"));
        assertTrue(!UseDecider.interactsWithBasinById("create:filter"));

        Problem solidProblem = UseDecider.basinSolidUseProblem("minecraft:iron_nugget");
        assertEquals(Problem.Kind.NOT_POSSIBLE_HERE, solidProblem.kind());
        assertTrue(solidProblem.message().contains("产物过滤"), solidProblem.message());
        assertTrue(solidProblem.suggestion().contains("drop")
                && solidProblem.suggestion().contains("machine_configure"), solidProblem.suggestion());
    }

    @Test
    void campfireEmptyHandProblemExplainsAutoPopRule() {
        Problem problem = UseDecider.campfireEmptyHandProblem();
        assertEquals(Problem.Kind.NOT_POSSIBLE_HERE, problem.kind());
        assertTrue(problem.message().contains("不支持右键取物") && problem.message().contains("自动弹出"),
                problem.message());
        assertTrue(problem.suggestion().contains("gather"), problem.suggestion());
    }

    @Test
    void blockEntityEffectBlocksRecognizeCrankAndDepotOnly() {
        // 手摇曲柄的旋转、置物台上的存货都只落在方块实体里：确认窗要补方块实体数据这条证据，过期不再断言没生效。
        assertTrue(UseDecider.isBlockEntityEffectBlock("create:hand_crank"));
        assertTrue(UseDecider.isBlockEntityEffectBlock("create:depot"));
        assertTrue(UseDecider.isBlockEntityEffectBlock("CREATE:DEPOT"), "大小写不敏感");
        assertTrue(!UseDecider.isBlockEntityEffectBlock("create:basin"), "工作盆走自己的投料确认");
        assertTrue(!UseDecider.isBlockEntityEffectBlock("minecraft:furnace"));
        assertTrue(!UseDecider.isBlockEntityEffectBlock(null));
    }
}
