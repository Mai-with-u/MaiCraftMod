// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.survival;

import java.util.function.Supplier;

import net.minecraft.world.entity.player.Player;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Inventory;

import org.maiwithu.maicraft.behavior.survival.fall.EdgeProximityNeed;
import org.maiwithu.maicraft.behavior.survival.fall.StepBackTask;
import org.maiwithu.maicraft.behavior.survival.recover.LostItemsNeed;
import org.maiwithu.maicraft.behavior.survival.recover.RecoverDropsTask;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.inventory.drops.PicksUpDrops;

import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.WalkTo;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.event.TaskEventSink;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 贴边退避与回去捡东西的动手实现：退避与跑回去用走到。
 */
public final class LiveNightAndEdgeMoves {

    private LiveNightAndEdgeMoves() {}

    /** 贴边退避的动手实现。 */
    public static EdgeProximityNeed.RetreatMoves retreat(WalkTo walks) {
        return safeSpot -> new StepBackTask(safeSpot, new EdgeSteps(walks));
    }

    /**
     * 回死的地方捡东西的动手实现：跑回去用走到（按默认许可能挖能垫，路上被挡就开路），
     * 捡用共用的捡掉落物。
     */
    public static LostItemsNeed.RecoversDrops lostItems(WalkTo walks, PicksUpDrops drops) {
        return lostItems(walks, drops, () -> AttemptCollector.disabled());
    }

    /** 同上，接上当前世界的尝试收集入口：回去捡东西只旁路留档。 */
    public static LostItemsNeed.RecoversDrops lostItems(WalkTo walks, PicksUpDrops drops,
                                                        Supplier<AttemptCollector> attempts) {
        RecoverDropsTask.Moves moves = new RecoverDropsTask.Moves() {
            @Override public Action runTo(double x, double y, double z) {
                return new WalkMove(walks, new double[] {x, y, z}, TerrainPermit.NATURAL, 2.0, "跑回死的地方");
            }

            @Override public PicksUpDrops drops() {
                return drops;
            }

            @Override public double[] selfPosition(TickContext context) {
                Player self = context.player() == null ? null : context.player().player();
                return self == null ? null : new double[] {self.getX(), self.getY(), self.getZ()};
            }

            @Override public int carriedStacks(TickContext context) {
                Player self = context.player() == null ? null : context.player().player();
                if (self == null) return 0;
                int stacks = 0;
                Inventory inventory = self.getInventory();
                for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
                    if (!inventory.getItem(slot).isEmpty()) stacks++;
                }
                return stacks;
            }
        };
        return (death, expiresAtTick) -> new RecoverDropsTask(death, expiresAtTick, moves, attempts.get());
    }

    /** 读身体：本地玩家此刻在哪、哪个维度、身上（主背包、副手、盔甲）有几格东西。 */
    public static LostItemsNeed.ReadsPlayer players() {
        return new LostItemsNeed.ReadsPlayer() {
            @Override public LostItemsNeed.PlayerNow read(TickContext context) {
                Player self = context.player() == null ? null : context.player().player();
                if (self == null) return null;
                int stacks = 0;
                Inventory inventory = self.getInventory();
                for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
                    if (!inventory.getItem(slot).isEmpty()) stacks++;
                }
                return new LostItemsNeed.PlayerNow(self, self.getX(), self.getY(), self.getZ(),
                        self.level().dimension().location().toString(), context.gameTick(), stacks);
            }

            @Override public boolean died(Object identity) {
                return identity instanceof Player old && old.isDeadOrDying();
            }
        };
    }

    /** 贴边退避的走到。 */
    private record EdgeSteps(WalkTo walks) implements StepBackTask.Moves {

        @Override
        public Action walkTo(double x, double y, double z) {
            // 退离边沿要站进落点那一格：容差给 1 格的话，挨着落点的脚下这格就算走到了，人一步没挪，
            // 退步任务量出还差一格多、报退不回，几秒后又插进来，一直这样刷。
            return new WalkMove(walks, new double[] {x, y, z}, TerrainPermit.WALK_ONLY, 0.0, "走向安全处");
        }

        @Override
        public double[] selfPosition(TickContext context) {
            var self = context.player() == null ? null : context.player().player();
            return self == null ? new double[] {0, 0, 0}
                    : new double[] {self.getX(), self.getY(), self.getZ()};
        }
    }

    /** 第一刻才拿得到上下文的走到动作。 */
    private static final class WalkMove implements Action {
        private final WalkTo walks;
        private final double[] target;
        private final TerrainPermit permit;
        private final double within;
        private final String what;
        private Action walk;
        /** 被别的临时任务打断过：回来时这一段路作废，从站的地方重新算路。 */
        private boolean interrupted;

        private WalkMove(WalkTo walks, double[] target, TerrainPermit permit, double within, String what) {
            this.walks = walks;
            this.target = target;
            this.permit = permit;
            this.within = within;
            this.what = what;
        }

        @Override
        public ActionStatus tick(TickContext context) {
            // 跑回去捡东西、躲夜路上被自卫打断：走到停稳后只会报"已停下"，原先这一下被当成"没走到"记一次失败，
            // 打断三回就放弃捡东西。回来先把停下的那一段收掉，从站的地方重新上路。
            if (interrupted) {
                interrupted = false;
                if (walk != null) walk.close();
                walk = null;
            }
            if (walk == null) {
                if (walks == null) {
                    return ActionStatus.failed(Problem.of(Problem.Kind.UNSUPPORTED,
                            "走到了还没接上，" + what + "走不了；先站住不动"));
                }
                BlockPos cell = new BlockPos((int) Math.floor(target[0]), (int) Math.floor(target[1]),
                        (int) Math.floor(target[2]));
                walk = walks.start(GoalCompiler.near(cell, within), permit);
            }
            return walk.tick(context);
        }

        @Override
        public void pause() {
            if (walk != null) walk.pause();
            interrupted = true;
        }

        @Override
        public void close() {
            if (walk != null) walk.close();
        }

        // 能不能打断、先到安全处再停都按走路说：退离边沿、跑回去的路上悬在半空停不得，先落地再停。
        @Override
        public Interruptibility interruptibility() {
            return walk == null ? Interruptibility.WORKING : walk.interruptibility();
        }

        @Override
        public boolean stopSafely() {
            return walk != null && walk.stopSafely();
        }

        @Override
        public boolean stoppedSafely() {
            return walk == null || walk.stoppedSafely();
        }

        @Override
        public String describe() {
            return walk == null ? what : walk.describe();
        }
    }
}
