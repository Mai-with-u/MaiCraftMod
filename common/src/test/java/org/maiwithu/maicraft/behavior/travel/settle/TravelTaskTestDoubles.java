// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.settle;

import java.util.Optional;
import java.util.function.Predicate;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.behavior.acquire.mining.DigsStairsDown;
import org.maiwithu.maicraft.behavior.acquire.mining.DigsStairsUp;
import org.maiwithu.maicraft.behavior.travel.TravelFakes.FakeWorld;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TaskRecords;
import org.maiwithu.maicraft.kernel.task.TickContext;

/** 出行任务测试（TravelTaskTest）的离线替身与搭台：家的坐标、往上挖楼梯与往下挖台阶的替身都从这里拿。 */
final class TravelTaskTestDoubles {

    static final BlockPos HOME = new BlockPos(12, 64, -2);

    /** 往上挖楼梯替身：爬到摆好的落脚点（或按给的问题挖不下去），记下被叫了几次。 */
    static final class Stairs implements DigsStairsUp {
        int calls;
        /** 这一段爬升爬到的落脚点；爬升的停点判断在这一点上算，真就算爬完了。 */
        BlockPos climbedTo = new BlockPos(0, 105, 0);
        /** 摆了就是楼梯挖不下去，如实报这个失败。 */
        Problem stops;
        private final FakeWorld world;

        Stairs(FakeWorld world) {
            this.world = world;
        }

        @Override public Action digUp(Predicate<BlockPos> outside, Permissions permissions, TaskRecords records) {
            calls++;
            return new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    if (stops != null) return ActionStatus.failed(stops);
                    // 楼梯挖掉的方块经记账口进变化，替身摆一格石头的账。
                    records.change(new Change(Change.Kind.BLOCK_BROKEN, "minecraft:stone", 61, "往上挖楼梯挖掉的"));
                    world.spot = WorldPosition.here(climbedTo.getX(), climbedTo.getY(), climbedTo.getZ());
                    return outside.test(climbedTo) ? ActionStatus.done() : ActionStatus.running();
                }

                @Override public String describe() {
                    return "往上挖楼梯";
                }
            };
        }
    }

    /** 往下挖台阶替身：挖到摆好的落脚点（或按给的问题挖不下去），记下被叫了几次。 */
    static final class StairsDownSegment implements DigsStairsDown {
        int calls;
        /** 这一段下掘挖到的落脚点；下掘的停点判断在这一点上算，真就算挖够了。 */
        BlockPos dugTo = new BlockPos(12, 58, -2);
        /** 摆了就是台阶挖不下去，如实报这个失败。 */
        Problem stops;
        private final FakeWorld world;

        StairsDownSegment(FakeWorld world) {
            this.world = world;
        }

        @Override public Action digDown(Predicate<String> yields, int wantedCells, Permissions permissions) {
            throw new AssertionError("出行的下掘段不该用按格数停的挖法");
        }

        @Override public Optional<Action> digDown(Predicate<BlockPos> reached, int plannedCells,
                Permissions permissions, TaskRecords records) {
            calls++;
            return Optional.of(new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    if (stops != null) return ActionStatus.failed(stops);
                    // 台阶挖掉的方块经记账口进变化，替身摆一条石头的账。
                    records.change(new Change(Change.Kind.BLOCK_BROKEN, "minecraft:stone", 66, "往下挖台阶挖掉的"));
                    world.spot = WorldPosition.here(dugTo.getX(), dugTo.getY(), dugTo.getZ());
                    return reached.test(dugTo) ? ActionStatus.done() : ActionStatus.running();
                }

                @Override public String describe() {
                    return "往下挖台阶";
                }
            });
        }
    }
}
