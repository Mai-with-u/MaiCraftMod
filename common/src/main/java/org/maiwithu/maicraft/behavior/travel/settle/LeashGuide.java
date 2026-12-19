// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.settle;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.behavior.navigation.calc.NavGoal;
import org.maiwithu.maicraft.behavior.navigation.calc.StandingDry;
import org.maiwithu.maicraft.behavior.travel.LeashCompanion;
import org.maiwithu.maicraft.behavior.travel.planning.TravelWorldView;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Problem;

/** 拴绳牵行时角色这一步落在哪、等随行实体时看向谁：从出行任务抽出的落点与镜头辅助。 */
final class LeashGuide {

    private LeashGuide() {}

    /**
     * 下一步完成后角色会在哪：有真实角色时按当前位置与本刻位移外推；
     * 读不到角色对象时退回走到报告的最后脚位格中心，再退回世界位置与目的地。
     */
    static double[] nextHolderSpot(TravelWorldView world, PlayerContext playerContext,
            BlockPos lastFeet, BlockPos destinationCenter) {
        if (world != null) {
            TravelWorldView.Motion motion = world.currentMotion();
            if (motion != null) {
                return new double[] {motion.x() + motion.dx(), motion.y() + motion.dy(), motion.z() + motion.dz()};
            }
        }
        if (playerContext != null && playerContext.player() != null) {
            var player = playerContext.player();
            return new double[] {player.getX() + player.getDeltaMovement().x,
                    player.getY() + player.getDeltaMovement().y,
                    player.getZ() + player.getDeltaMovement().z};
        }
        if (lastFeet != null) {
            return new double[] {lastFeet.getX() + 0.5, lastFeet.getY(), lastFeet.getZ() + 0.5};
        }
        WorldPosition spot = world == null ? null : world.currentSpot();
        if (spot != null) {
            return new double[] {spot.x() + 0.5, spot.y(), spot.z() + 0.5};
        }
        return new double[] {destinationCenter.getX() + 0.5, destinationCenter.getY(),
                destinationCenter.getZ() + 0.5};
    }

    /** 收步等随行实体或到目的地等收拢时转向离得最远的那只，让镜头里看得见它和拴绳。 */
    static void faceFarthest(PlayerContext playerContext, List<LeashCompanion> companions) {
        if (playerContext == null || playerContext.player() == null) return;
        LeashCompanion far = null;
        for (LeashCompanion companion : companions) {
            if (far == null || companion.distance() > far.distance()) {
                far = companion;
            }
        }
        if (far == null) return;
        playerContext.input().lookAt(playerContext.player(),
                new Vec3(far.x(), far.y() + 0.8, far.z()));
    }

    /** 倒退接随行实体时的目标：站到它身边一格以内，且必须站在干地上。 */
    static NavGoal retreatGoal(LeashCompanion companion) {
        return new StandingDry(NavGoal.near(BlockPos.containing(companion.x(), companion.y(), companion.z()), 1));
    }

    /** 退到身边仍没有路时，只有还在水里或恐慌的随行实体值得继续等。 */
    static boolean waitingOnWaterOrPanic(List<LeashCompanion> companions) {
        for (LeashCompanion companion : companions) {
            if (companion.inWater() || companion.panicking()) return true;
        }
        return false;
    }

    /** 走不下去的终态里逐只写清类型与最后目击位置。 */
    static String trackedWhere(List<LeashCompanion> companions) {
        return String.join("、", companions.stream()
                .map(companion -> companion.type() + "（最后在 " + companion.at() + "）").toList());
    }

    /**
     * 随行实体过不去原路线时，在脚边 2~3 格找一块它也能寻路跟到的干地落脚点，
     * 换过去绕开原来的拐角、窄口或水边；找不到返回 null，照原路线继续。
     */
    static NavGoal detourGoal(TravelWorldView world, BlockPos from, BlockPos aim, LeashFollow follow) {
        if (world == null || from == null || aim == null) return null;
        double base = Math.hypot(aim.getX() - from.getX(), aim.getZ() - from.getZ());
        if (base < 2.0) return null;
        List<BlockPos> candidates = new ArrayList<>();
        for (int radius = 2; radius <= 3; radius++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
                    int x = from.getX() + dx;
                    int z = from.getZ() + dz;
                    if (Math.hypot(aim.getX() - x, aim.getZ() - z) > base - 1.0) continue;
                    var y = world.surfaceFeet(x, z);
                    if (y.isEmpty() || Math.abs(y.getAsInt() - from.getY()) > 1
                            || !world.standable(x, y.getAsInt(), z)) continue;
                    candidates.add(new BlockPos(x, y.getAsInt(), z));
                }
            }
        }
        candidates.sort((a, b) -> Double.compare(
                Math.hypot(aim.getX() - a.getX(), aim.getZ() - a.getZ()),
                Math.hypot(aim.getX() - b.getX(), aim.getZ() - b.getZ())));
        int tried = 0;
        for (BlockPos cell : candidates) {
            if (++tried > 6) break;
            if (follow.canAllFollowTo(cell.getX() + 0.5, cell.getY(), cell.getZ() + 0.5)) {
                return new StandingDry(NavGoal.near(cell, 1));
            }
        }
        return null;
    }

    /** 走不下去的终态问题：写明退回接它也接不成，逐只列随行实体最后在哪、人停在哪。 */
    static Problem unreachableProblem(BlockPos lastFeet, List<LeashCompanion> tracked) {
        String where = trackedWhere(tracked);
        return Problem.of(Problem.Kind.UNREACHABLE,
                "牵着随行实体走不下去：退回去接它也没能走到它身边，" + where
                        + "；停在 " + TravelProgress.spot(lastFeet),
                "回去接它，或把拴绳解了再重新下达 travel");
    }
}
