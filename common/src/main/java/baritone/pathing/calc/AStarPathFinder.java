/*
 * This file is part of Baritone.
 *
 * Baritone is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, version 3 only.
 *
 * Baritone is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with Baritone.  If not, see <https://www.gnu.org/licenses/>.
 */

package baritone.pathing.calc;


import java.util.concurrent.TimeUnit;

import baritone.Baritone;
import baritone.api.pathing.calc.IPath;
import baritone.api.pathing.goals.Goal;
import baritone.api.pathing.movement.ActionCosts;
import baritone.api.utils.BetterBlockPos;
import baritone.api.utils.SettingsUtil;
import baritone.pathing.calc.openset.BinaryHeapOpenSet;
import baritone.pathing.movement.CalculationContext;
import baritone.pathing.movement.Movement;
import baritone.pathing.movement.Moves;
import baritone.utils.pathing.BetterWorldBorder;
import baritone.utils.pathing.Favoring;
import baritone.utils.pathing.MutableMoveResult;

import java.util.Optional;
import org.maiwithu.maicraft.behavior.navigation.baritone.ProgressBudget;
import org.maiwithu.maicraft.behavior.navigation.baritone.PathPlannerPool;

/**
 * The actual A* pathfinding
 *
 * @author leijurv
 */
public final class AStarPathFinder extends AbstractNodeCostSearch {

    /** 一直没有像样分段时，总时长最多是失败预算的这么多倍。 */
    private static final long FAILING_CAP_FACTOR = 3;
    /** 一直没有像样分段时，总时长下限（毫秒）：慢机器上也给够算一会儿。 */
    private static final long FAILING_CAP_MIN_MS = 6_000;
    /** 极端复杂地形下单次算路允许考察的最大移动候选数，防止扩展节点永不停滞时自旋数百万次拖卡主逻辑。 */
    static final int MAX_MOVEMENTS_CONSIDERED = 500_000;

    private final Favoring favoring;
    private final CalculationContext calcContext;

    public AStarPathFinder(BetterBlockPos realStart, int startX, int startY, int startZ, Goal goal, Favoring favoring, CalculationContext context) {
        super(realStart, startX, startY, startZ, goal, context);
        this.favoring = favoring;
        this.calcContext = context;
    }

    @Override
    protected Optional<IPath> calculate0(long primaryTimeout, long failureTimeout) {
        int minY = calcContext.world.dimensionType().minY();
        int maxY = calcContext.world.getMaxBuildHeight();
        startNode = getNodeAtPosition(startX, startY, startZ, BetterBlockPos.longHash(startX, startY, startZ));
        startNode.cost = 0;
        startNode.combinedCost = startNode.estimatedCostToGoal;
        double minimumImprovement = Baritone.settings().minimumImprovementRepropagation.value ? MIN_IMPROVEMENT : 0;
        ranking = new PartialPathRanking(startX, startY, startZ, startNode, minimumImprovement);
        BinaryHeapOpenSet openSet = new BinaryHeapOpenSet();
        openSet.insert(startNode);
        MutableMoveResult res = new MutableMoveResult();
        BetterWorldBorder worldBorder = new BetterWorldBorder(calcContext.world.getWorldBorder());
        long startTime = System.currentTimeMillis();
        long nextPreviewTime = startTime;
        boolean slowPath = Baritone.settings().slowPath.value;
        if (slowPath) {
            logDebug("slowPath is on, path timeout will be " + Baritone.settings().slowPathTimeoutMS.value + "ms instead of " + primaryTimeout + "ms");
        }
        long primaryTimeoutTime = startTime + (slowPath ? Baritone.settings().slowPathTimeoutMS.value : primaryTimeout);
        long idleTimeout = slowPath ? Baritone.settings().slowPathTimeoutMS.value : failureTimeout;
        ProgressBudget expansionBudget = new ProgressBudget(TimeUnit.MILLISECONDS.toNanos(Math.max(1, idleTimeout)));
        // 一直找不到像样分段（failing）时节点照常展开就不算停滞，原先没有总上限：山顶允许挖垫时可达的格子无穷多，
        // 一次算路能连算七八分钟，人站在山顶一动不动。给它一个总上限，到点按"这次没算出来"交回去换办法。
        long failingDeadline = slowPath ? Long.MAX_VALUE
                : startTime + Math.max(idleTimeout * FAILING_CAP_FACTOR, FAILING_CAP_MIN_MS);
        expansionBudget.observe(System.nanoTime(), false);
        boolean failing = true;
        int numNodes = 0;
        int numMovementsConsidered = 0;
        int numEmptyChunk = 0;
        boolean isFavoring = !favoring.isEmpty();
        // 每个节点都看一次表：本来每展开一个节点就要读一次 nanoTime 续期；按 64 个节点看一次时，悬崖边一个节点要算
        // 好几种落地办法，64 个节点就能拖过十几秒才看到超时。
        int timeCheckInterval = 1;
        int pathingMaxChunkBorderFetch = Baritone.settings().pathingMaxChunkBorderFetch.value; // grab all settings beforehand so that changing settings during pathing doesn't cause a crash or unpredictable behavior
        Moves[] allMoves = Moves.values();
        while (!openSet.isEmpty() && numEmptyChunk < pathingMaxChunkBorderFetch && !cancelRequested
                && !movementCapReached(slowPath, numMovementsConsidered)) {
            if ((numNodes & (timeCheckInterval - 1)) == 0) { // only call this once every 64 nodes (about half a millisecond)
                long now = System.currentTimeMillis(); // since nanoTime is slow on windows (takes many microseconds)
                // 已有可走分段时按原切片交付路线；尚无分段时，只有节点展开停滞才消耗失败预算。
                if (idleTimeout <= 0 || expansionBudget.observe(System.nanoTime(), false)
                        || (!failing && now - primaryTimeoutTime >= 0) || (failing && now - failingDeadline >= 0)) {
                    break;
                }
                if (now >= nextPreviewTime) {
                    publishPathSnapshots(numNodes);
                    nextPreviewTime = now + 50L;
                }
            }
            if (slowPath) {
                try {
                    Thread.sleep(Baritone.settings().slowPathTimeDelayMS.value);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    cancel();
                    return Optional.empty();
                }
            }
            PathNode currentNode = openSet.removeLowest();
            mostRecentConsidered = currentNode;
            numNodes++;
            if (goal.isInGoal(currentNode.x, currentNode.y, currentNode.z)) {
                logDebug("Took " + (System.currentTimeMillis() - startTime) + "ms, " + numMovementsConsidered + " movements considered");
                return Optional.of(new Path(realStart, startNode, currentNode, numNodes, goal, calcContext));
            }
            for (Moves moves : allMoves) {
                int newX = currentNode.x + moves.xOffset;
                int newZ = currentNode.z + moves.zOffset;
                if ((newX >> 4 != currentNode.x >> 4 || newZ >> 4 != currentNode.z >> 4) && !calcContext.isLoaded(newX, newZ)) {
                    // only need to check if the destination is a loaded chunk if it's in a different chunk than the start of the movement
                    if (!moves.dynamicXZ) { // only increment the counter if the movement would have gone out of bounds guaranteed
                        numEmptyChunk++;
                    }
                    continue;
                }
                if (!moves.dynamicXZ && !worldBorder.entirelyContains(newX, newZ)) {
                    continue;
                }
                if (currentNode.y + moves.yOffset >= maxY || currentNode.y + moves.yOffset < minY) {
                    continue;
                }
                res.reset();
                moves.apply(calcContext, currentNode.x, currentNode.y, currentNode.z, res);
                numMovementsConsidered++;
                double actionCost = res.cost;
                if (actionCost >= ActionCosts.COST_INF) {
                    continue;
                }
                if (!calcContext.collisionGeometry.clear(currentNode.x, currentNode.y, currentNode.z, res.x, res.y, res.z)) {
                    continue;
                }
                if (crossesForbiddenBodyCell(moves,
                        currentNode.x, currentNode.y, currentNode.z,
                        res.x, res.y, res.z)) {
                    continue;
                }
                if (actionCost <= 0 || Double.isNaN(actionCost)) {
                    throw new IllegalStateException(String.format(
                            "%s from %s %s %s calculated implausible cost %s",
                            moves,
                            SettingsUtil.maybeCensor(currentNode.x),
                            SettingsUtil.maybeCensor(currentNode.y),
                            SettingsUtil.maybeCensor(currentNode.z),
                            actionCost));
                }
                // check destination after verifying it's not COST_INF -- some movements return COST_INF without adjusting the destination
                if (moves.dynamicXZ && !worldBorder.entirelyContains(res.x, res.z)) { // see issue #218
                    continue;
                }
                if (!moves.dynamicXZ && (res.x != newX || res.z != newZ)) {
                    throw new IllegalStateException(String.format(
                            "%s from %s %s %s ended at x z %s %s instead of %s %s",
                            moves,
                            SettingsUtil.maybeCensor(currentNode.x),
                            SettingsUtil.maybeCensor(currentNode.y),
                            SettingsUtil.maybeCensor(currentNode.z),
                            SettingsUtil.maybeCensor(res.x),
                            SettingsUtil.maybeCensor(res.z),
                            SettingsUtil.maybeCensor(newX),
                            SettingsUtil.maybeCensor(newZ)));
                }
                if (!moves.dynamicY && res.y != currentNode.y + moves.yOffset) {
                    throw new IllegalStateException(String.format(
                            "%s from %s %s %s ended at y %s instead of %s",
                            moves,
                            SettingsUtil.maybeCensor(currentNode.x),
                            SettingsUtil.maybeCensor(currentNode.y),
                            SettingsUtil.maybeCensor(currentNode.z),
                            SettingsUtil.maybeCensor(res.y),
                            SettingsUtil.maybeCensor(currentNode.y + moves.yOffset)));
                }
                long hashCode = BetterBlockPos.longHash(res.x, res.y, res.z);
                if (isFavoring) {
                    // see issue #18
                    actionCost *= favoring.calculate(hashCode);
                }
                PathNode neighbor = getNodeAtPosition(res.x, res.y, res.z, hashCode);
                double tentativeCost = currentNode.cost + actionCost;
                if (neighbor.cost - tentativeCost > minimumImprovement) {
                    neighbor.previous = currentNode;
                    neighbor.cost = tentativeCost;
                    neighbor.combinedCost = tentativeCost + neighbor.estimatedCostToGoal;
                    if (neighbor.isOpen()) {
                        openSet.update(neighbor);
                    } else {
                        openSet.insert(neighbor);//dont double count, dont insert into open set if it's already there
                    }
                    // 任一系数因这个节点走出了离起点够远的分段：搜索从"找像样分段"切换到"按时限交付路线"。
                    if (ranking.consider(neighbor)) {
                        failing = false;
                    }
                }
            }
            // 已核查完一个节点的移动候选才续期，等待区块锁或反复轮询不会伪造进展。
            expansionBudget.observe(System.nanoTime(), true);
            PathPlannerPool.madeProgress("node_expansion");
        }
        if (cancelRequested) {
            return Optional.empty();
        }
        publishPathSnapshots(numNodes);
        System.out.println(numMovementsConsidered + " movements considered");
        System.out.println("Open set size: " + openSet.size());
        System.out.println("PathNode map size: " + mapSize());
        System.out.println((int) (numNodes * 1.0 / ((System.currentTimeMillis() - startTime) / 1000F)) + " nodes per second");
        Optional<IPath> result = bestSoFar(true, numNodes);
        if (result.isPresent()) {
            logDebug("Took " + (System.currentTimeMillis() - startTime) + "ms, " + numMovementsConsidered + " movements considered");
        }
        return result;
    }

    /** 非慢路径模式下单次算路考察的移动候选数达到上限时提前收口，交出当前最好分段或重试。 */
    static boolean movementCapReached(boolean slowPath, int movementsConsidered) {
        return !slowPath && movementsConsidered >= MAX_MOVEMENTS_CONSIDERED;
    }

    /**
     * Dynamic falls and parkour moves can traverse more than their terminal node in one
     * expansion. A forbidden first-person body cell is a hard boundary, not merely a terminal
     * preference, so sample the complete lattice segment conservatively.
     */
    private boolean crossesForbiddenBodyCell(
            Moves move, int fromX, int fromY, int fromZ, int toX, int toY, int toZ) {
        if (!calcContext.hasForbiddenBodyCells()) {
            return false;
        }

        BetterBlockPos source = new BetterBlockPos(fromX, fromY, fromZ);
        Movement concrete = move.apply0(calcContext, source);
        if (concrete.getDest().getX() == toX
                && concrete.getDest().getY() == toY
                && concrete.getDest().getZ() == toZ) {
            // Movement implementations already define their real swept/valid body lattice. This
            // includes diagonal corner cells, both parkour-height bands, fall columns, and the
            // backing-up cell used by an ascend — details an endpoint line cannot reconstruct.
            // Ignore only the source feet cell so a newly protected source remains escapable;
            // every possible feet cell ahead remains a hard boundary.
            for (BetterBlockPos cell : concrete.getValidPositions()) {
                if (!cell.equals(source)
                        && calcContext.isBodyCellForbidden(
                        cell.getX(), cell.getY(), cell.getZ())) {
                    return true;
                }
            }
            return false;
        }

        // Defensive fallback for a dynamic movement whose second calculation no longer produced
        // the same terminal cell. Path post-processing will reject that movement too; until then,
        // conservatively protect every lattice cell after the source.
        int steps = Math.max(Math.abs(toX - fromX),
                Math.max(Math.abs(toY - fromY), Math.abs(toZ - fromZ)));
        for (int i = 1; i <= steps; i++) {
            double ratio = (double) i / steps;
            int x = (int) Math.round(fromX + (toX - fromX) * ratio);
            int y = (int) Math.round(fromY + (toY - fromY) * ratio);
            int z = (int) Math.round(fromZ + (toZ - fromZ) * ratio);
            if (calcContext.isBodyCellForbidden(x, y, z)) {
                return true;
            }
        }
        return false;
    }
}
