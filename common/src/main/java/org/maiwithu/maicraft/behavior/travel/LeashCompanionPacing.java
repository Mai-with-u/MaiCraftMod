// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.maiwithu.maicraft.behavior.navigation.SprintHysteresis;
import org.maiwithu.maicraft.behavior.permission.ReadsCreatureSituation.LeashedCreature;

/**
 * 拴绳牵行的同行判断：手里拴绳牵着动物时，travel 一步能不能迈、怎么配速。
 * 纯判断不给结论以外的动作：每刻拿随行实体现状与"下一步能不能走"的读数，直接算下一步走还是等；
 * 出行任务照结论动手（收步等它、接着走、放开或收起疾跑）。等待留在这一趟出行内部，不按秒数判掉队，
 * 不中途给模型发提醒。
 *
 * <p>判断依据是原版拴绳每刻规则：三维距离（含高度差）超过 6 格就离开寻路跟随、只剩不绕障碍的弹性拉拽，
 * 超过 10 格断绳；6 格以内随行实体能自己绕路、能跳 1 格，水里没有陆行寻路，受伤恐慌时也会跳过跟随寻路。
 * 所以走一步之前先看下一步完成后三维距离是否仍在安全线内、它还有没有可走的跟随路径：
 * 只要有一条不通过就收步/面向它等它；全部回到恢复线以内且下一步预测通过才继续走。
 * 连接消失（断绳、死亡、骑载具、手动解绳、跨维度等）的随行实体退出，剩下的还在就继续，一个不剩回到普通赶路。
 */
public final class LeashCompanionPacing {

    /** 全部回到这条线以内且下一步预测通过才恢复向前走（原版寻路的目标是走近到 2 格）。 */
    public static final double WALK_RESUME_LINE = 3;
    /** 全部随行实体在这条线以内才允许放开疾跑。 */
    public static final double SPRINT_RESUME_LINE = 3;
    /** 任一随行实体超过这条线就收起疾跑，按普通步速走。 */
    public static final double SPRINT_STOP_LINE = 4;
    /** 下一步完成后三维距离必须仍在原版 6 格跟随线以内的这条安全线，超过就不迈这一步。 */
    public static final double NEXT_STEP_SAFE_LINE = 5;

    /** 这一刻角色脚下该怎么办。 */
    public enum Move {
        /** 接着走：sprint 说疾跑开不开。 */
        GO,
        /** 收步等随行实体；原地不动在同一趟出行里，不结束任务。 */
        WAIT
    }

    /** 一只随行实体退出随行的现场分类：连接怎么没的只报读到的，不猜。 */
    public enum LeaveKind {
        /** 这只生物不在加载区里了（死亡、跨维度、走出了加载区）。 */
        GONE_FROM_AREA,
        /** 它还在眼前，但不再被本人拴着（断绳、手动解绳、坐姿超距；哪一种现场分不清）。 */
        LINK_LOST
    }

    /** 一只随行实体退出随行的一行记录。 */
    public record Exit(LeashCompanion companion, LeaveKind kind) {}

    /**
     * 每刻一次的结论。
     *
     * @param move           这一刻走还是等
     * @param sprint         疾跑开不开（move 为 GO 时有意义）
     * @param exits          这一刻退出随行的实体（连接消失的逐个退出）
     * @param stillFollowing 还有随行实体在跟吗；一个不剩时为假，出行任务回到普通赶路
     * @param gathered       全部随行实体都已回到恢复线以内且下一步能走；到达结算前据此确认已经收拢
     * @param retreat        它被挡住/在水里/恐慌导致没有可走路径：退回去接它，别继续向前拉
     */
    public record Conclusion(Move move, boolean sprint, List<Exit> exits,
            boolean stillFollowing, boolean gathered, boolean retreat) {}

    /** 手里还牵着的随行实体：编号到最近一次读数。 */
    private final Map<UUID, LeashCompanion> tracked = new LinkedHashMap<>();
    /** 疾跑的迟滞开关：随行实体近了才疾跑，与跟人共用的同一份机制。 */
    private final SprintHysteresis sprint = new SprintHysteresis();
    /** 这一刻是不是已经收步在等随行实体；等待没有时间上限，只看它下一步能不能走。 */
    private boolean waiting;
    /** 最近一次判断里已经回到恢复线内且下一步能走的随行实体：到达结算时逐只区分谁跟上了。 */
    private List<LeashCompanion> beside = List.of();

    public LeashCompanionPacing(List<LeashCompanion> companions) {
        for (LeashCompanion companion : companions) {
            tracked.put(companion.entityId(), companion);
        }
    }

    /** 手里还牵着的随行实体。 */
    public List<LeashCompanion> tracked() {
        return List.copyOf(tracked.values());
    }

    /** 正在收步等随行实体吗：出行任务据此决定要不要把走到运行续上、写阶段说明。 */
    public boolean waiting() {
        return waiting;
    }

    /** 最近一次判断时已经在身边、能继续跟上的随行实体。 */
    public List<LeashCompanion> beside() {
        return beside;
    }

    /**
     * 每刻问一次：这一刻接着走还是收步等它、疾跑开不开、谁退出了随行。
     *
     * @param sightings  手里每一只随行实体的现状（编号到读数；读数为空表示它不在加载区了）
     * @param reachable  按角色下一步位置试算，每只是否还有可走的跟随路径；没有就按被挡住处理
     * @param nextX      角色下一步完成后的脚位 X
     * @param nextY      角色下一步完成后的脚位 Y
     * @param nextZ      角色下一步完成后的脚位 Z
     */
    public Conclusion evaluate(Map<UUID, Optional<LeashedCreature>> sightings,
            Map<UUID, Boolean> reachable, double nextX, double nextY, double nextZ) {
        List<Exit> exits = new ArrayList<>();
        // 先逐只核对连接：不在加载区了、或还在眼前但不再由本人拴着，都退出随行；剩下的还在就继续走。
        for (UUID entityId : List.copyOf(tracked.keySet())) {
            LeashCompanion known = tracked.get(entityId);
            Optional<LeashedCreature> reading = sightings.get(entityId);
            if (reading == null || reading.isEmpty()) {
                exits.add(new Exit(known, LeaveKind.GONE_FROM_AREA));
                tracked.remove(entityId);
            } else if (reading.get().link() == null || !reading.get().holderIsSelf()) {
                exits.add(new Exit(known, LeaveKind.LINK_LOST));
                tracked.remove(entityId);
            } else {
                tracked.put(entityId, LeashCompanion.of(reading.get()));
            }
        }
        if (tracked.isEmpty()) {
            // 一个不剩：回到普通赶路，等待状态一并作废。
            waiting = false;
            beside = List.of();
            return new Conclusion(Move.GO, false, exits, false, true, false);
        }
        boolean allNextStepOk = true;
        boolean allGathered = true;
        boolean retreat = false;
        double farthest = 0;
        List<LeashCompanion> besideNow = new ArrayList<>();
        for (LeashCompanion companion : tracked.values()) {
            boolean canFollow = Boolean.TRUE.equals(reachable.get(companion.entityId()))
                    && !companion.inWater() && !companion.panicking();
            double predicted = distance3d(companion.x(), companion.y(), companion.z(), nextX, nextY, nextZ);
            boolean nextStepOk = canFollow && predicted <= NEXT_STEP_SAFE_LINE;
            boolean gathered = canFollow && companion.distance() <= WALK_RESUME_LINE;
            if (!canFollow) {
                retreat = true;
            }
            if (!nextStepOk) {
                allNextStepOk = false;
            }
            if (!gathered) {
                allGathered = false;
            } else {
                besideNow.add(companion);
            }
            farthest = Math.max(farthest, companion.distance());
        }
        beside = List.copyOf(besideNow);
        if (waiting) {
            // 收步中：全部回到恢复线以内且下一步预测通过才接着走；不看等了多久。
            if (allGathered && allNextStepOk) {
                waiting = false;
                return go(exits, farthest, true);
            }
            return new Conclusion(Move.WAIT, false, exits, true, allGathered, retreat);
        }
        if (!allNextStepOk) {
            // 下一步会把它甩出跟随区、或它此刻被挡住/没有可走的路：收步，留在同一趟出行里等它。
            waiting = true;
            return new Conclusion(Move.WAIT, false, exits, true, allGathered, retreat);
        }
        return go(exits, farthest, allGathered);
    }

    /** 接着走的一刻：疾跑开关走迟滞判断——全部回到恢复线以内才重新放开，最远那只超过跟沿线就收起。 */
    private Conclusion go(List<Exit> exits, double farthest, boolean gathered) {
        boolean allowed = sprint.update(farthest, SPRINT_RESUME_LINE, SPRINT_STOP_LINE, false);
        return new Conclusion(Move.GO, allowed, exits, true, gathered, false);
    }

    private static double distance3d(double x1, double y1, double z1, double x2, double y2, double z2) {
        double dx = x1 - x2;
        double dy = y1 - y2;
        double dz = z1 - z2;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}
