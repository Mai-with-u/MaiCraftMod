// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.construction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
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
        final ConstructionSite site;
        final PlannedCell cell;
        final ConstructionServices services;
        int placeClicks;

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
                    (action, pos, blockType) -> Optional.empty(), ledger(), null, List.of(), List.of(), collector);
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
                @Override public ActionStatus tick(TickContext context) { return ActionStatus.done(); }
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
                    Action action = new Action() {
                        @Override public ActionStatus tick(TickContext context) {
                            placeClicks++;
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

    private static ActionAttempt row(String id, AttemptKey key, double raw, int ticks, AttemptEnd end) {
        return new ActionAttempt(id, "", "", key, raw, 100, 100, 1000, ticks, ticks, ticks, 0,
                CostAmount.time(ticks), end, end == AttemptEnd.DONE ? "" : "face_failed", true, 1000,
                Map.of(), null, "", -1, "", Set.of());
    }

    private static void seed(ActionExperience history, Rig rig, List<PlacementAttempt.Candidate> candidates) {
        for (int i = 0; i < candidates.size(); i++) {
            var candidate = candidates.get(i);
            double raw = PlacementRecovery.raw(candidate, rig.services);
            AttemptKey key = PlacementRecovery.key(rig.cell, candidate, ITEM, DIM);
            for (int n = 0; n < 5; n++) {
                if (i == 0) {
                    history.observe(row("f0-" + n, key, raw, 1, AttemptEnd.BLOCKED));
                } else {
                    int ticks = i == 1 ? 5 : 40;
                    history.observe(row("f" + i + "-" + n, key, raw, ticks, AttemptEnd.DONE));
                }
            }
        }
    }

    @Test
    void 真实放砖遇到坏面时按经历换到更快更可靠的面并留档_冷启动观察档与预算耗尽保持原序() {
        var history = new ActionExperience(() -> 5000, () -> {}, new ExperienceModel());
        Rig rig = new Rig(history, ExperienceMode.APPLY, null);
        List<PlacementAttempt.Candidate> candidates = rig.candidates();
        assertTrue(candidates.size() >= 3, "这一格至少有三个能点的面：" + candidates);
        seed(history, rig, candidates);
        int before = history.size();
        ActionStatus status = rig.build(history, null);
        assertTrue(status instanceof ActionStatus.Done, "放砖应完成：" + status);
        assertEquals(1, rig.placeClicks);
        assertEquals(candidates.get(1), rig.predicted.getFirst(), "换面恢复应按经历先试更快更可靠的那一面");
        assertEquals(before + 1, history.size(), "真实任务里成功的这一面也要留档");
        var recorded = history.snapshot().stream().filter(attempt -> attempt.key().equals(
                PlacementRecovery.key(rig.cell, candidates.get(1), ITEM, DIM))).toList();
        assertTrue(recorded.stream().anyMatch(attempt -> attempt.end() == AttemptEnd.DONE),
                "新记下的成功应落在实际试的那一面键下");
        // 预算耗尽保留原顺序。
        var tight = new PlacementRecovery(rig.services.attempts(), 1);
        assertNull(tight.choose(rig.services, rig.cell, candidates, ITEM));
        assertEquals(candidates.get(1), new PlacementRecovery(rig.services.attempts())
                .choose(rig.services, rig.cell, candidates, ITEM));
        // 冷启动（无经历）保留原顺序。
        var coldHistory = new ActionExperience(() -> 5000, () -> {}, new ExperienceModel());
        Rig cold = new Rig(coldHistory, ExperienceMode.APPLY, null);
        assertTrue(cold.build(coldHistory, null) instanceof ActionStatus.Done);
        assertEquals(candidates.getFirst(), cold.predicted.getFirst());
        // 关闭与观察档保留原顺序。
        for (ExperienceMode mode : List.of(ExperienceMode.OFF, ExperienceMode.OBSERVE)) {
            var copy = new ActionExperience(() -> 5000, () -> {}, new ExperienceModel());
            copy.restore(history.snapshot());
            Rig frozen = new Rig(copy, mode, null);
            assertTrue(frozen.build(copy, null) instanceof ActionStatus.Done);
            assertEquals(candidates.getFirst(), frozen.predicted.getFirst(), mode + " 仍按原候选顺序");
        }
    }
}
