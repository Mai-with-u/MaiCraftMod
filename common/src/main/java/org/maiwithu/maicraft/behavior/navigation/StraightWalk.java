// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation;

import java.util.Objects;
import java.util.function.Supplier;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 直线走几步：看着一点、朝它按键挪过去，走到离它水平不到容差就停住。寻路看不见的地面（电梯轿厢、移动装置、船的甲板）上
 * 走进走出用它：路很短、一眼看得到，像玩家那样直着走过去，不经过寻路。走不到（被挡住、半天没挪近）就停住如实报告。
 */
public final class StraightWalk implements Action {

    /** 这么多刻没挪近一点就当被挡住。 */
    private static final int STALL_TICKS = 30;
    private static final double MIN_GAIN = 0.05;

    private final Supplier<PlayerContext> context;
    private final Vec3 target;
    private final double tolerance;
    private final int maxTicks;
    private final String what;
    /** 目标比脚下高半格以上时跳一下（走上一格高的甲板边）。 */
    private final boolean climb;
    private int ticks;
    private int stalled;
    private double best = Double.MAX_VALUE;

    /**
     * @param target    要走到的点（世界坐标，只比水平）
     * @param tolerance 水平离它多近算到（格）
     * @param maxTicks  最多走多少刻
     * @param what      给面板与问题的一句话，例如"走进轿厢"
     */
    public StraightWalk(Supplier<PlayerContext> context, Vec3 target, double tolerance, int maxTicks, String what) {
        this(context, target, tolerance, maxTicks, what, false);
    }

    /**
     * @param climb 目标比脚下高半格以上、又离得近时跳一下：从地面走上一格高的甲板边用
     */
    public StraightWalk(Supplier<PlayerContext> context, Vec3 target, double tolerance, int maxTicks, String what,
            boolean climb) {
        this.climb = climb;
        this.context = Objects.requireNonNull(context, "context");
        this.target = Objects.requireNonNull(target, "target");
        this.tolerance = tolerance;
        this.maxTicks = maxTicks;
        this.what = Objects.requireNonNull(what, "what");
    }

    // 每刻：到了就停住；没到就看向那一点（眼睛平视）按住前进；半天没挪近或超时就停住报告。
    @Override public ActionStatus tick(TickContext tick) {
        PlayerContext current = context.get();
        LocalPlayer player = current == null ? null : current.localPlayer();
        if (player == null || current.input() == null) {
            return ActionStatus.failed(Problem.of(Problem.Kind.INTERNAL_ERROR, "角色不在，" + what + "走不了"));
        }
        PlayerInput input = current.input();
        double distance = horizontal(player.position());
        if (distance <= tolerance) {
            input.halt(player);
            return ActionStatus.done();
        }
        if (++ticks > maxTicks || stalled > STALL_TICKS) {
            input.halt(player);
            return ActionStatus.failed(Problem.of(Problem.Kind.UNREACHABLE, what + "没走到：还差 "
                    + String.format("%.1f", distance) + " 格，" + (ticks > maxTicks ? "走了 " + maxTicks + " 刻" : "前面被挡住")));
        }
        boolean gained = distance < best - MIN_GAIN;
        if (gained) {
            best = distance;
            stalled = 0;
        } else {
            stalled++;
        }
        input.lookAt(player, new Vec3(target.x, player.getEyeY(), target.z));
        double dx = target.x - player.getX();
        double dz = target.z - player.getZ();
        // 前面那一步是岩浆、火：停下不迈，挪不近按被挡住报告。
        if (GroundSteering.hazardAhead(player.level(), player.position(), dx, dz, state -> false)) {
            input.halt(player);
            return ActionStatus.running();
        }
        boolean jump = shouldJump(climb, target.y, player.getY(), distance, player.onGround(), stalled);
        // 朝着目标按键，不管镜头转没转过去：原先镜头朝哪就往前走，走过了目标点、镜头转身那几秒会一直走远。
        // 按键用本刻的客户端刻号，不用世界时间（两者不同，传错了输入层判过期抛错）。
        input.applySteering(yaw -> GroundSteering.keys(dx, dz, yaw, jump), player.getYRot(), current.clientTick());
        return gained ? ActionStatus.progressed() : ActionStatus.running();
    }

    /**
     * 直线迈上高处（如从地面登上一格高甲板边）时本刻是否应起跳：
     * 目标比脚下高半格以上且在合理起跳距离（2.2 格内，兼顾斜停船边或 1.8 格处被边缘挡住）或已顶住 2 刻时起跳。
     */
    static boolean shouldJump(boolean climb, double targetY, double playerY, double distance,
                              boolean onGround, int stalled) {
        return climb && onGround && targetY - playerY > 0.55 && (distance < 2.2 || stalled >= 2);
    }

    private double horizontal(Vec3 at) {
        double dx = target.x - at.x;
        double dz = target.z - at.z;
        return Math.sqrt(dx * dx + dz * dz);
    }

    @Override public void pause() {
        release();
    }

    @Override public void close() {
        release();
    }

    private void release() {
        PlayerContext current = context.get();
        if (current != null && current.input() != null && current.localPlayer() != null) {
            current.input().halt(current.localPlayer());
        }
    }

    @Override public Interruptibility interruptibility() {
        return Interruptibility.WORKING;
    }

    @Override public String describe() {
        return what;
    }
}
