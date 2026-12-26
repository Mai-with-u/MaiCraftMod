// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.construction;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.approach.PlacementSpots;
import org.maiwithu.maicraft.behavior.experience.AttemptAtom;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.AttemptKey;
import org.maiwithu.maicraft.behavior.experience.AttemptRun;
import org.maiwithu.maicraft.behavior.experience.CostAmount;
import org.maiwithu.maicraft.behavior.experience.CostPart;
import org.maiwithu.maicraft.behavior.experience.CostView;
import org.maiwithu.maicraft.behavior.experience.RecoveryPlanner;
import org.maiwithu.maicraft.behavior.experience.ResourcePrices;

/**
 * 放置受阻后的换面恢复：每一次试面按真实推进留档；换面前把还合法的候选面、目标格、
 * 随身材料与所站位置做成可观察小图，只要还剩的面里已有匹配读数，就用完整枚举比较整套换面顺序；
 * 没有读数的面保留按几何与工具算出的先验。冷启动、关闭与观察档或预算耗尽都保留原候选顺序。
 */
final class PlacementRecovery {
    private static final int DEFAULT_BUDGET = 4000;
    private static final int MAX_FACES = 3;
    private static final Logger LOG = LoggerFactory.getLogger(PlacementRecovery.class);

    private final AttemptCollector attempts;
    private final AttemptRun run;
    private final int budget;

    PlacementRecovery(AttemptCollector attempts) {
        this(attempts, DEFAULT_BUDGET);
    }

    PlacementRecovery(AttemptCollector attempts, int budget) {
        this.attempts = attempts;
        this.run = new AttemptRun(attempts);
        this.budget = budget;
    }

    void begin(PlannedCell cell, PlacementAttempt.Candidate candidate, String itemId,
               ConstructionServices services, long gameTick) {
        failed(gameTick);
        run.begin(key(cell, candidate, itemId, services.site().dimension()), raw(candidate, services), gameTick);
        run.markUnobserved(CostPart.HP, CostPart.HUNGER, CostPart.WEAR, CostPart.ITEMS);
    }

    void advance(long gameTick) {
        run.advance(gameTick);
    }

    void placed(long gameTick) {
        if (run.active()) run.finish(gameTick, AttemptEnd.DONE, "");
    }

    void failed(long gameTick) {
        if (run.active()) run.finish(gameTick, AttemptEnd.BLOCKED, "face_failed");
    }

    /**
     * 在还剩下的合法候选面里挑下一面；返回空表示保留原顺序。
     * 状态只含当前可见的目标格、随身材料、站点位置、候选面集合与工具物品，不读取隐藏的方块内容或掉落。
     */
    PlacementAttempt.Candidate choose(ConstructionServices services, PlannedCell cell,
                                      List<PlacementAttempt.Candidate> remaining, String itemId) {
        if (!attempts.mode().applies() || remaining.size() < 2 || remaining.size() > MAX_FACES) return null;
        if (services.site().creative() || services.site().carried(itemId) <= 0) return null;
        long asOf = attempts.now();
        if (asOf < 0) return null;
        String dimension = services.site().dimension();
        String visible = cell.pos().getX() + "/" + cell.pos().getY() + "/" + cell.pos().getZ()
                + "|item:" + itemId + "|stock:" + services.site().carried(itemId)
                + "|feet:" + feet(services.site().feet());
        List<Face> faces = new ArrayList<>();
        boolean anyEvidence = false;
        for (int i = 0; i < remaining.size(); i++) {
            PlacementAttempt.Candidate candidate = remaining.get(i);
            double raw = raw(candidate, services);
            AttemptKey key = key(cell, candidate, itemId, dimension);
            var prior = List.of(new AttemptAtom(1, CostAmount.time(raw), AttemptEnd.DONE));
            CostView view = attempts.predict(key, raw, prior, asOf);
            anyEvidence |= view.matched() > 0;
            Face face = readFace(i, candidate, raw, view);
            if (face == null) return null;
            faces.add(face);
        }
        if (!anyEvidence) return null;
        int full = (1 << faces.size()) - 1;
        Map<String, List<RecoveryPlanner.Move>> graph = new HashMap<>();
        for (int mask = 1; mask <= full; mask++) {
            List<RecoveryPlanner.Move> moves = new ArrayList<>();
            for (int i = 0; i < faces.size(); i++) {
                if ((mask & (1 << i)) == 0) continue;
                Face face = faces.get(i);
                int rest = mask & ~(1 << i);
                Map<String, String> next = new HashMap<>();
                if (rest != 0 && face.failMass() > 0) {
                    next.put(AttemptEnd.BLOCKED.name(), node(rest, visible));
                }
                List<RecoveryPlanner.Outcome> outcomes = new ArrayList<>();
                if (face.doneMass() > 0) {
                    outcomes.add(new RecoveryPlanner.Outcome(face.doneMass(),
                            CostAmount.time(face.doneTicks() / face.doneMass()), AttemptEnd.DONE));
                }
                if (face.failMass() > 0) {
                    outcomes.add(new RecoveryPlanner.Outcome(face.failMass(),
                            CostAmount.time(face.failTicks() / face.failMass()), AttemptEnd.BLOCKED));
                }
                moves.add(new RecoveryPlanner.Move("f" + i, outcomes, next));
            }
            graph.put(node(mask, visible), moves);
        }
        double unfinished = faces.stream().mapToDouble(Face::raw).min().orElse(1);
        var goal = new RecoveryPlanner.Goal(ResourcePrices.timeOnly(), Math.max(1, unfinished), 0, 0, 0, .9, .3);
        String start = node(full, visible);
        try {
            var plans = RecoveryPlanner.exact(graph, start, goal, budget);
            if (plans.isEmpty()) return null;
            double best = Double.POSITIVE_INFINITY;
            int chosen = -1;
            for (var plan : plans) {
                String move = plan.policy().get(start);
                if (move == null || !move.startsWith("f")) continue;
                int index = Integer.parseInt(move.substring(1));
                if (plan.score() < best - 1e-9 || index < chosen && Math.abs(plan.score() - best) <= 1e-9) {
                    best = plan.score();
                    chosen = index;
                } else if (plan.score() < best) {
                    best = plan.score();
                    chosen = index;
                }
            }
            return chosen <= 0 ? null : remaining.get(chosen);
        } catch (RecoveryPlanner.BudgetExhausted | IllegalArgumentException exhausted) {
            LOG.warn("放置换面恢复图退回原候选顺序：{}", exhausted.getMessage());
            return null;
        }
    }

    private static String node(int mask, String visible) {
        return "place|" + visible + "|rem:" + mask;
    }

    private static String feet(BlockPos feet) {
        return feet == null ? "none" : feet.getX() + "/" + feet.getY() + "/" + feet.getZ();
    }

    private record Face(int index, PlacementAttempt.Candidate candidate, double raw,
                        double doneMass, double doneTicks, double failMass, double failTicks) {}

    private static Face readFace(int index, PlacementAttempt.Candidate candidate, double raw, CostView view) {
        double doneMass = 0;
        double doneTicks = 0;
        double failMass = 0;
        double failTicks = 0;
        for (AttemptAtom atom : view.atoms()) {
            if (atom.end() == AttemptEnd.DIED) return null;
            if (atom.end() == AttemptEnd.DONE) {
                doneMass += atom.probability();
                doneTicks += atom.probability() * atom.cost().ticks();
            } else {
                failMass += atom.probability();
                failTicks += atom.probability() * atom.cost().ticks();
            }
        }
        if (doneMass + failMass <= 0) return null;
        return new Face(index, candidate, raw, doneMass, doneTicks, failMass, failTicks);
    }

    static AttemptKey key(PlannedCell cell, PlacementAttempt.Candidate candidate, String itemId, String dimension) {
        BlockPos offset = candidate.clicked().offset(-cell.pos().getX(), -cell.pos().getY(), -cell.pos().getZ());
        String method = "face/" + candidate.face().getName() + (candidate.direct() ? "/direct" : "/support")
                + "/" + offset.getX() + "/" + offset.getY() + "/" + offset.getZ();
        String area = cell.pos().getX() + "/" + cell.pos().getY() + "/" + cell.pos().getZ();
        return new AttemptKey(dimension == null || dimension.isBlank() ? "unknown" : dimension,
                "place", method, itemId, area);
    }

    /** 试这一面的可见原价：从站的位置到那一面中心的直走按现有每格刻数折算，再按一次点击动作算。 */
    static double raw(PlacementAttempt.Candidate candidate, ConstructionServices services) {
        BlockPos feet = services.site().feet();
        double distance = 0;
        if (feet != null) {
            Vec3 face = PlacementSpots.faceBox(candidate.clicked(), candidate.face()).getCenter();
            double dx = face.x - (feet.getX() + 0.5);
            double dy = face.y - (feet.getY() + 1.62);
            double dz = face.z - (feet.getZ() + 0.5);
            distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
        }
        return Math.max(1, distance * AcquisitionCost.ticksPerBlock() + AcquisitionCost.ticksPerAction());
    }
}
