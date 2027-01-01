// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.modes;

import java.util.AbstractMap;
import java.util.List;
import java.util.Map;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Attempt;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.CloseReason;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.Task;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TickResult;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 跨维度段任务测试（DimensionTravelTaskTest）的离线替身与搭台：门口与末地各处坐标、逐刻推进、停不得的那段都从这里拿。 */
final class DimensionTravelTaskTestDoubles {

    static final BlockPos ENTRANCE = new BlockPos(6, 64, 8);

    /** 末地黑曜石平台：从主世界进末地门落在这里（主岛上）。 */
    static final BlockPos PLATFORM = new BlockPos(100, 49, 0);
    /** 主岛那一圈正东那扇折跃门，和门东边三格、脚低一格的落脚处。 */
    static final BlockPos EAST_GATE = new BlockPos(96, 75, 0);
    /** 外岛上的落点、它头顶那扇折跃门；过门回主岛落在主岛那一圈旁边。 */
    static final BlockPos OUTER_FEET = new BlockPos(1030, 62, 4);
    static final BlockPos OUTER_GATE = new BlockPos(1030, 75, 4);
    static final BlockPos MAIN_LANDING = new BlockPos(95, 76, 1);
    /** 外岛上的一个坐标：离 0,0 一千多格。 */
    static final BlockPos OUTER_TARGET = new BlockPos(1100, 64, 0);
    static final Permissions RARE = Permissions.DEFAULT.mergedWith(null, null, true, null, null, null);

    static TickContext tick() {
        return new TickContext() {
            @Override public long gameTick() {
                return 0;
            }

            @Override public PlayerContext player() {
                return null;
            }
        };
    }

    /** 逐刻推进到结束；跑不完按失败收场。 */
    static TaskResult run(DimensionTravelTask task) {
        task.start(tick());
        for (long i = 0; i < 5000; i++) {
            if (task.tick(tick()) instanceof TickResult.Finished finished) {
                return finished.result();
            }
        }
        throw new AssertionError("五千刻都没做完");
    }

    static Map.Entry<Boolean, Runnable> touch(Runnable effect) {
        return new AbstractMap.SimpleEntry<>(true, effect);
    }

    /** 推进到交给子任务的那段在做，再依次叫整趟先停稳、暂停、收尾，看每一下都转到了那段上。 */
    static void followsTheTrip(DimensionTravelTask task, HeldSegment held) {
        task.start(tick());
        for (int i = 0; i < 5; i++) {
            assertFalse(task.tick(tick()) instanceof TickResult.Finished, "那段一直在做，整趟不收场");
        }
        assertTrue(held.ticks > 0, "那段在做");
        assertEquals(Interruptibility.UNSAFE_TO_STOP, task.interruptibility(tick()), "那段说停不得，整趟就停不得");
        assertTrue(task.stopSafely(), "叫整趟先到安全处再停，转给那段去收尾");
        assertEquals(1, held.stops, "那段收到先停稳");
        assertFalse(task.stoppedSafely(), "那段还没停稳，整趟也没停稳");
        task.pause();
        assertEquals(1, held.pauses, "整趟暂停，那段跟着暂停");
        TaskResult closed = task.close(CloseReason.CANCELLED);
        assertEquals(1, held.closes, "整趟收尾，那段按取消收尾");
        assertTrue(closed.attempts().stream().anyMatch(attempt -> attempt.tried().equals("悬空搭桥")),
                "那段收尾交代的事实并进整趟：" + closed.attempts());
    }

    /** 一直在做、停不得的那段：记下被推进、叫停稳、暂停、收尾了几次，收尾时交代一条试过的办法。 */
    static final class HeldSegment implements Task {
        int ticks;
        int stops;
        int pauses;
        int closes;

        @Override public TickResult tick(TickContext context) {
            ticks++;
            return TickResult.RUNNING;
        }

        @Override public void pause() {
            pauses++;
        }

        // 悬在半空：先到安全处再停要先落地，这几刻里一直没停稳。
        @Override public boolean stopSafely() {
            stops++;
            return true;
        }

        @Override public boolean stoppedSafely() {
            return false;
        }

        @Override public Interruptibility interruptibility(TickContext context) {
            return Interruptibility.UNSAFE_TO_STOP;
        }

        @Override public TaskResult close(CloseReason reason) {
            closes++;
            return TaskResult.builder(TaskResult.Status.CANCELLED, "出行：被取消")
                    .attempts(List.of(new Attempt("悬空搭桥", "搭到一半被叫停"))).build();
        }

        @Override public String describe() {
            return "停不得的那段";
        }
    }
}
