// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.use;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntPredicate;
import java.util.function.Predicate;

import net.minecraft.core.BlockPos;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.approach.ApproachTarget;
import org.maiwithu.maicraft.behavior.approach.BringsPlayerClose;
import org.maiwithu.maicraft.behavior.interaction.InteractionResult;
import org.maiwithu.maicraft.behavior.interaction.ItemUseAim;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.Target;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TickResult;

/**
 * UseTask 对物理结构子世界方块（如载具上的 #create:seats 坐垫）的端到端离线回归测试：
 * 验证邻域标签查找与世界坐标反查均可透传结构身份与局部坐标，并走子世界靠近动作而非主世界空气寻路。
 */
class SubWorldUseTaskTest {

    private static final String SHIP_ID = "ship-uuid-1";
    private static final BlockPos LOCAL_SEAT = new BlockPos(10002, 65, 10001);
    private static final BlockPos WORLD_SEAT = new BlockPos(12, 71, -8);

    @Test
    void 附近标签检索命中子世界坐垫_走子世界靠近并按局部坐标交互成功() {
        AtomicBoolean usedSubWorldApproach = new AtomicBoolean();
        AtomicBoolean usedLandApproach = new AtomicBoolean();
        AtomicReference<ResolvedTarget> interactedTarget = new AtomicReference<>();

        UseServices services = servicesWithSubWorld(
                // 邻域标签检索返回子世界坐垫命中。
                new SearchesNearby() {
                    @Override public BlockResult nearestBlock(String blockOrTag, BlockPos center, int radius,
                                                              Predicate<BlockPos> skip) {
                        assertEquals("#create:seats", blockOrTag);
                        SubWorldHit hit = new SubWorldHit(SHIP_ID, LOCAL_SEAT, WORLD_SEAT, "create:red_seat");
                        return new BlockResult(Optional.of(WORLD_SEAT), true, Optional.of(hit));
                    }

                    @Override public EntityResult nearestEntity(String entityTypeId, BlockPos center, int radius,
                                                                IntPredicate skip) {
                        return new EntityResult(OptionalInt.empty(), true);
                    }
                },
                Optional.empty(),
                usedSubWorldApproach,
                usedLandApproach,
                interactedTarget);

        UseInput input = new UseInput(null, null, "#create:seats", null, 1, 16, List.of(),
                Permissions.DEFAULT, null, 0, false);
        TaskResult result = run(new UseTask(input, services));

        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertTrue(usedSubWorldApproach.get(), "子世界坐垫必须走子世界专用靠近动作");
        assertTrue(!usedLandApproach.get(), "不应退回主世界空气格靠近");
        assertNotNull(interactedTarget.get());
        assertTrue(interactedTarget.get().isSubWorld());
        assertEquals(SHIP_ID, interactedTarget.get().structureId());
        assertEquals(LOCAL_SEAT, interactedTarget.get().localCell());
        assertEquals("create:red_seat", interactedTarget.get().typeId());
    }

    @Test
    void 世界坐标指向主世界空气但落在子世界坐垫上_自动反查子世界目标并交互成功() {
        AtomicBoolean usedSubWorldApproach = new AtomicBoolean();
        AtomicBoolean usedLandApproach = new AtomicBoolean();
        AtomicReference<ResolvedTarget> interactedTarget = new AtomicReference<>();
        SearchesNearby.SubWorldHit subHit = new SearchesNearby.SubWorldHit(SHIP_ID, LOCAL_SEAT, WORLD_SEAT,
                "create:red_seat");

        UseServices services = servicesWithSubWorld(null, Optional.of(subHit),
                usedSubWorldApproach, usedLandApproach, interactedTarget);

        UseInput input = new UseInput(new Target.Position(WORLD_SEAT.getX(), WORLD_SEAT.getY(), WORLD_SEAT.getZ(), null),
                null, null, null, 1, 16, List.of(), Permissions.DEFAULT, null, 0, false);
        TaskResult result = run(new UseTask(input, services));

        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertTrue(usedSubWorldApproach.get(), "坐标反查命中的子世界方块应走子世界靠近");
        assertNotNull(interactedTarget.get());
        assertEquals(LOCAL_SEAT, interactedTarget.get().localCell());
        assertEquals(SHIP_ID, interactedTarget.get().structureId());
    }

    private static UseServices servicesWithSubWorld(SearchesNearby search,
                                                    Optional<SearchesNearby.SubWorldHit> worldFallback,
                                                    AtomicBoolean usedSubWorldApproach,
                                                    AtomicBoolean usedLandApproach,
                                                    AtomicReference<ResolvedTarget> interactedTarget) {
        UseSeams.ReadsWorld world = new UseSeams.ReadsWorld() {
            @Override public String dimension() { return "minecraft:overworld"; }
            @Override public BlockPos feet() { return new BlockPos(12, 70, -7); }
            @Override public boolean loaded(BlockPos cell) { return true; }
            // 主世界该坐标是空气；子世界读取返回真实坐垫 ID。
            @Override public Optional<String> blockId(BlockPos cell) { return Optional.of("minecraft:air"); }
            @Override public Optional<String> blockId(ResolvedTarget target) {
                return target.isSubWorld() ? Optional.of("create:red_seat") : blockId(target.cell());
            }
            @Override public boolean blockIs(BlockPos cell, String blockOrTag) { return false; }
            @Override public Optional<SearchesNearby.SubWorldHit> subWorldBlockAt(BlockPos cell, String blockOrTag) {
                return cell.equals(WORLD_SEAT) ? worldFallback : Optional.empty();
            }
            @Override public Optional<Action> subWorldApproach(ResolvedTarget target, Permissions permissions) {
                return Optional.of(instantDone(() -> usedSubWorldApproach.set(true)));
            }
            @Override public Optional<BlockPos> ground(int x, int z) { return Optional.empty(); }
            @Override public Fluid fluid(BlockPos cell) { return Fluid.NONE; }
            @Override public Optional<BlockPos> nearestSource(BlockPos near, int radius) { return Optional.empty(); }
            @Override public Sign sign(BlockPos cell) { return Sign.NOT_A_SIGN; }
            @Override public Optional<SeenEntity> entity(int entityId) { return Optional.empty(); }
            @Override public boolean riding(int entityId) { return false; }
            @Override public Optional<Held> heldItem() { return Optional.empty(); }
            @Override public Optional<ApproachTarget> approachTarget(ResolvedTarget target, boolean writesSign) {
                return Optional.of(ApproachTarget.ofBlock(target.cell()));
            }
        };
        UseSeams.BuildsInteraction interactions = (target, writesSign) -> {
            interactedTarget.set(target);
            InteractionResult applied = InteractionResult.applied("坐上了载具坐垫");
            return new UseSeams.Built.Ready(instantDone(() -> {}), () -> applied,
                    ItemUseAim.Gesture.EMPTY_HAND, null, 0, target.cell());
        };
        BringsPlayerClose close = (target, permissions) -> instantDone(() -> usedLandApproach.set(true));
        UseSeams.PreparesHand hand = item -> new UseSeams.HandPlan.Ready();
        UseSeams.OthersThings others = new UseSeams.OthersThings() {
            @Override public boolean changesWorld(String heldItem, ResolvedTarget target) { return false; }
            @Override public boolean someoneElses(ResolvedTarget target, Set<String> protectedLandmarks) { return false; }
        };
        return new UseServices(world, interactions, close, hand, null, null, search, null, null, null, null, null,
                null, others);
    }

    private static Action instantDone(Runnable onTick) {
        return new Action() {
            @Override public ActionStatus tick(TickContext tick) {
                onTick.run();
                return ActionStatus.done();
            }
            @Override public void pause() {}
            @Override public void close() {}
            @Override public Interruptibility interruptibility() { return Interruptibility.WORKING; }
            @Override public String describe() { return "替身动作"; }
        };
    }

    private static TaskResult run(UseTask task) {
        for (int tick = 1; tick <= 20; tick++) {
            TickResult step = task.tick(TickContext.of(tick, null));
            if (step instanceof TickResult.Finished finished) {
                return finished.result();
            }
        }
        throw new AssertionError("测试任务 20 刻内未结束");
    }
}
