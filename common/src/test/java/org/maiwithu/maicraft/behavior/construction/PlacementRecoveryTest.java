// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.construction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.approach.BringsPlayerClose;
import org.maiwithu.maicraft.behavior.construction.spi.PlacementRules;
import org.maiwithu.maicraft.behavior.experience.ActionAttempt;
import org.maiwithu.maicraft.behavior.experience.ActionExperience;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.navigation.SealedPocket;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.AttemptKey;
import org.maiwithu.maicraft.behavior.experience.AttemptLog;
import org.maiwithu.maicraft.behavior.experience.CostAmount;
import org.maiwithu.maicraft.behavior.experience.ExperienceMode;
import org.maiwithu.maicraft.behavior.experience.ExperienceModel;
import org.maiwithu.maicraft.behavior.interaction.InteractionResult;
import org.maiwithu.maicraft.behavior.permission.PermissionCheck;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TaskRecords;
import org.maiwithu.maicraft.kernel.task.TickContext;

/** 放置受阻换面恢复：真实放砖任务按经历把更快更可靠的面提到前面，冷启动、观察档与预算耗尽保持原序。 */
class PlacementRecoveryTest {
    private static BlockState STONE;
    private static final String DIM = "minecraft:overworld";
    private static final String ITEM = "minecraft:stone";

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        STONE = Blocks.STONE.defaultBlockState();
    }

    private static final class Rig {
        final BlockPos target = new BlockPos(0, 64, 0);
        final Map<BlockPos, BlockState> world = new HashMap<>();
        final Map<String, Integer> carried = new HashMap<>();
        final List<Change> changes = new ArrayList<>();
        final List<PlacementAttempt.Candidate> predicted = new ArrayList<>();
        final Set<PlacementAttempt.Candidate> failing = new HashSet<>();
        final ConstructionSite site;
        final PlannedCell cell;
        final ConstructionServices services;
        int placeClicks;
        int blockedWalkTicks;

        Rig(ActionExperience history, ExperienceMode mode, AttemptCollector collectorOverride) {
            world.put(target.below(), STONE);
            world.put(target.east(), STONE);
            world.put(target.west(), STONE);
            carried.put(ITEM, 8);
            cell = PlannedCell.block(target, STONE, Set.of());
            Blueprint blueprint = new Blueprint(DIM, target, List.of(cell));
            site = new ConstructionSite(blueprint);
            site.check(reads());
            var collector = collectorOverride != null ? collectorOverride
                    : new AttemptCollector(history, AttemptLog.NONE, () -> 5000, mode);
            services = new ConstructionServices(reads(), close(), plans(), clicks(), null, null,
                    itemId -> new ConstructionApi.HoldPlan.Ready(),
                    (action, pos, blockType) -> Optional.empty(), ledger(), null, SealedPocket.NONE,
                    List.of(), List.of(), collector);
        }

        List<PlacementAttempt.Candidate> candidates() {
            return PlacementAttempt.candidates(reads(), cell, target);
        }

        private ConstructionApi.ReadsSite reads() {
            return new ConstructionApi.ReadsSite() {
                @Override public boolean loaded(BlockPos pos) { return true; }
                @Override public BlockState state(BlockPos pos) {
                    return world.getOrDefault(pos, Blocks.AIR.defaultBlockState());
                }
                @Override public String dimension() { return DIM; }
                @Override public BlockPos feet() { return new BlockPos(0, 64, 2); }
                @Override public int carried(String itemId) { return carried.getOrDefault(itemId, 0); }
                @Override public boolean creative() { return false; }
                @Override public boolean unbreakable(BlockPos pos) { return false; }
                @Override public Optional<String> temporaryMaterial() { return Optional.empty(); }
            };
        }

        private BringsPlayerClose close() {
            return (target, permissions) -> new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    // 首面走了几刻仍够不到，下一面能到达并点击成功。
                    if (blockedWalkTicks == 0) return ActionStatus.done();
                    if (--blockedWalkTicks > 0) return ActionStatus.running();
                    return ActionStatus.failed(Problem.of(Problem.Kind.UNREACHABLE, "首面走不到"));
                }
                @Override public String describe() { return "走到站位"; }
            };
        }

        private ConstructionApi.PlansPlacement plans() {
            return new ConstructionApi.PlansPlacement() {
                @Override public Optional<PlacementPrediction.Placement> predict(PlannedCell planned, BlockPos clicked,
                                                                                  Direction face) {
                    predicted.add(new PlacementAttempt.Candidate(clicked, face, false));
                    return Optional.of(new PlacementPrediction.Placement(clicked, face, STONE, false));
                }
                @Override public boolean requiresSneak(BlockPos clicked) { return false; }
                @Override public Optional<PlacementRules.Turns> turnsTo(BlockState placed, Predicate<BlockState> ok) {
                    return Optional.empty();
                }
            };
        }

        private ConstructionApi.Clicks clicks() {
            return new ConstructionApi.Clicks() {
                @Override public Click place(PlannedCell planned, PlacementPrediction.Placement placement, boolean sneak,
                                             PlacementConfirmation confirmation) {
                    InteractionResult[] out = {null};
                    boolean blocked = failing.stream().anyMatch(c -> c.clicked().equals(placement.clicked())
                            && c.face().equals(placement.face()));
                    Action action = new Action() {
                        @Override public ActionStatus tick(TickContext context) {
                            placeClicks++;
                            if (blocked) {
                                out[0] = InteractionResult.notApplied("这一面被挡");
                                return ActionStatus.failed(Problem.of(Problem.Kind.STUCK, "这一面被挡"));
                            }
                            world.put(target, STONE);
                            carried.merge(ITEM, -1, Integer::sum);
                            out[0] = InteractionResult.applied("放好");
                            return ActionStatus.done();
                        }
                        @Override public String describe() { return "放方块"; }
                    };
                    return new Click(action, () -> out[0]);
                }
                @Override public Click turn(BlockPos block, Direction face, InteractionConfirmation confirmation) {
                    throw new UnsupportedOperationException();
                }
                @Override public Click pour(PlannedCell planned, InteractionConfirmation confirmation) {
                    throw new UnsupportedOperationException();
                }
                @Override public Click scoop(BlockPos source, InteractionConfirmation confirmation) {
                    throw new UnsupportedOperationException();
                }
                @Override public Click use(BlockPos block, InteractionConfirmation confirmation) {
                    throw new UnsupportedOperationException();
                }
            };
        }

        private ConstructionApi.Ledger ledger() {
            return new ConstructionApi.Ledger() {
                @Override public void siteStarted(Blueprint blueprint) {}
                @Override public void temporaryPlaced(BlockPos pos, String blockType, String purpose) {}
                @Override public void temporaryRemoved(BlockPos pos) {}
                @Override public List<BlockPos> temporaries() { return List.of(); }
            };
        }

        ActionStatus build(ActionExperience history, AttemptCollector collector) {
            PlacingWork work = new PlacingWork(services, site, new TaskRecords() {
                @Override public void change(Change change) { changes.add(change); }
                @Override public void unconfirmed(Change change) {}
                @Override public void attempt(String tried, String whatHappened) {}
            }, Permissions.DEFAULT, "测试砌筑", List.of(cell));
            ActionStatus status = ActionStatus.running();
            for (int i = 1; i <= 80 && !(status instanceof ActionStatus.Done); i++) {
                long tick = i;
                status = work.tick(new TickContext() {
                    @Override public long gameTick() { return tick; }
                    @Override public PlayerContext player() { return null; }
                });
            }
            return status;
        }
    }

    @Test
    void 首面靠近失败也要留下走过的刻数() {
        var history = new ActionExperience(() -> 5000, () -> {}, new ExperienceModel());
        var rig = new Rig(history, ExperienceMode.APPLY, null);
        rig.blockedWalkTicks = 35;
        assertTrue(rig.build(history, null) instanceof ActionStatus.Done);
        var failed = history.snapshot().stream().filter(row -> row.end() == AttemptEnd.BLOCKED)
                .findFirst().orElseThrow();
        assertEquals(35, failed.includedTicks());
        assertEquals(35, failed.cost().ticks());
        assertEquals(1, rig.placeClicks);
        assertEquals(2, history.size());
    }

    @Test
    void 真实放砖先试坏两面再成_保存恢复后再次施工把成过的面换到坏面前_冷启动观察档与预算耗尽保持原序() {
        var history = new ActionExperience(() -> 5000, () -> {}, new ExperienceModel());
        Rig first = new Rig(history, ExperienceMode.APPLY, null);
        List<PlacementAttempt.Candidate> candidates = first.candidates();
        assertTrue(candidates.size() >= 3, "这一格至少有三个能点的面：" + candidates);
        first.failing.add(candidates.get(0));
        first.failing.add(candidates.get(1));
        assertTrue(first.build(history, null) instanceof ActionStatus.Done, "第三次试面应放成");
        assertEquals(List.of(candidates.get(0), candidates.get(1), candidates.get(2)), first.predicted,
                "第一次施工没有正式经历，按原顺序试前两面，第三面放成");
        assertEquals(3, history.size(), "真实任务里坏面与成面各留一笔确认记录");
        // 模拟保存并重进：把确认读数装进新的经验窗口，再在新的现场里做决策。
        var reloaded = new ActionExperience(() -> 5000, () -> {}, new ExperienceModel());
        reloaded.restore(history.snapshot());
        Rig second = new Rig(reloaded, ExperienceMode.APPLY, null);
        second.failing.add(candidates.get(0));
        assertTrue(second.build(reloaded, null) instanceof ActionStatus.Done);
        assertEquals(List.of(candidates.get(2)), second.predicted,
                "重进后按经历直接选择成过的第三面，不再试前两个坏面");
        assertEquals(1, second.placeClicks);
        // 预算耗尽保留原顺序。
        var tight = new PlacementRecovery(second.services.attempts(), 1);
        assertNull(tight.choose(second.services, second.cell, List.of(candidates.get(1), candidates.get(2)), ITEM));
        // 冷启动（无经历）与关闭/观察档保留原顺序。
        var coldHistory = new ActionExperience(() -> 5000, () -> {}, new ExperienceModel());
        Rig cold = new Rig(coldHistory, ExperienceMode.APPLY, null);
        cold.failing.add(candidates.get(0));
        assertTrue(cold.build(coldHistory, null) instanceof ActionStatus.Done);
        assertEquals(List.of(candidates.get(0), candidates.get(1)), cold.predicted);
        for (ExperienceMode mode : List.of(ExperienceMode.OFF, ExperienceMode.OBSERVE)) {
            var copy = new ActionExperience(() -> 5000, () -> {}, new ExperienceModel());
            copy.restore(history.snapshot());
            Rig frozen = new Rig(copy, mode, null);
            frozen.failing.add(candidates.get(0));
            assertTrue(frozen.build(copy, null) instanceof ActionStatus.Done);
            assertEquals(List.of(candidates.get(0), candidates.get(1)), frozen.predicted,
                    mode + " 仍按原候选顺序");
        }
    }
}
