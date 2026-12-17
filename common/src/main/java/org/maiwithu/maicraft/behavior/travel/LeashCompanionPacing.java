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
 * 拴绳牵行的同行判断：手里拴绳牵着动物时，travel 一步该怎么走。
 * 纯判断不给结论以外的动作：每刻问它一次，出行任务照结论动手（放开或收起疾跑、停步、接着走、提前收场）。
 *
 * <p>线的取舍（从原版的每刻规则推：6 格是原版寻路跟随线、10 格是原版断绳线，随行实体的寻路速度远高于角色疾跑，
 * 拉开距离靠的是它停滞）：全部随行实体回到 3 格以内才重新放开疾跑（恢复线），离得最远的超过 4 格收起疾跑
 * （跟沿线，两道线拉开 1 格迟滞）；超过 6 格离开原版寻路跟随、只剩弹性拉拽，停步等它（停步线）；
 * 全部回到 3 格以内接着走，同一段行程不清零；停步连续满 10 秒还没全部回来按掉队提前收场；
 * 某只超过 9 格（离原版 10 格断绳线 1 格余量）不等断绳，整趟提前收场。某只不再被本人拴着
 * （断绳、死亡、骑载具、手动解绳、坐姿超距）就退出随行，剩下的还在就继续走，一个不剩回到普通赶路。
 */
public final class LeashCompanionPacing {

    /** 全部回到这条线以内才重新放开疾跑（原版寻路跟随的目标是走近到 2 格，回到 3 格内说明它重新跟上了）。 */
    public static final double SPRINT_RESUME_LINE = 3;
    /** 离得最远的超过这条线就收起疾跑，改普通步速把距离收回来（离原版 6 格寻路线留 2 格余量）。 */
    public static final double SPRINT_STOP_LINE = 4;
    /** 超过这条线离开原版寻路跟随、只剩弹性拉拽：停步站在原地等（对齐原版寻路跟随线）。 */
    public static final double WAIT_LINE = 6;
    /** 全部回到这条线以内才算等到了，接着走（与停步线拉开 3 格迟滞，临界距离不反复启停）。 */
    public static final double WALK_RESUME_LINE = 3;
    /** 超过这条线不等原版断绳，整趟提前收场（离原版 10 格断绳线留 1 格余量，停步还能保住现场）。 */
    public static final double END_LINE = 9;
    /** 停步连续满 10 秒还没全部回到恢复线以内：按掉队提前收场（20 刻/秒）。 */
    public static final long WAIT_LIMIT_TICKS = 20L * 10;

    /** 这一刻角色脚下该怎么办。 */
    public enum Move {
        /** 接着走：sprint 说疾跑开不开。 */
        GO,
        /** 停步等随行实体。 */
        WAIT
    }

    /** 提前收场的缘由。 */
    public enum FinishKind {
        /** 停步等待连续满 10 秒还没全部回到恢复线以内：按掉队收场。 */
        WAITED_TOO_LONG,
        /** 某只随行实体超过终态线，不等原版断绳，停下保住现场。 */
        NEARLY_SNAPPED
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

    /** 提前收场的结论：缘由与当时还在停步线外的随行实体。 */
    public record Finish(FinishKind kind, List<LeashCompanion> stillOut) {}

    /**
     * 每刻一次的结论。
     *
     * @param move           这一刻走还是等
     * @param sprint         疾跑开不开（move 为 GO 时有意义）
     * @param exits          这一刻退出随行的实体（连接消失的逐个退出）
     * @param stillFollowing 还有随行实体在跟吗；一个不剩时为假，出行任务回到普通赶路
     * @param finish         提前收场的结论；没有时为空
     */
    public record Conclusion(Move move, boolean sprint, List<Exit> exits,
            boolean stillFollowing, Optional<Finish> finish) {}

    /** 手里还牵着的随行实体：编号到最近一次读数。 */
    private final Map<UUID, LeashCompanion> tracked = new LinkedHashMap<>();
    /** 疾跑的迟滞开关：随行实体近了才疾跑，与跟人共用的同一份机制。 */
    private final SprintHysteresis sprint = new SprintHysteresis();
    /** 停步等待从哪一刻起算；没在等为 -1。 */
    private long waitSince = -1;

    public LeashCompanionPacing(List<LeashCompanion> companions) {
        for (LeashCompanion companion : companions) {
            tracked.put(companion.entityId(), companion);
        }
    }

    /** 手里还牵着的随行实体。 */
    public List<LeashCompanion> tracked() {
        return List.copyOf(tracked.values());
    }

    /** 还在等吗：出行任务据此决定要不要把走到运行续上。 */
    public boolean waiting() {
        return waitSince >= 0;
    }

    /**
     * 每刻问一次：这一刻走还是等、疾跑开不开、谁退出了随行、要不要提前收场。
     *
     * @param now       这一刻的游戏刻
     * @param sightings 手里每一只随行实体的现状（编号到读数；读数为空表示它不在加载区了）
     */
    public Conclusion evaluate(long now, Map<UUID, Optional<LeashedCreature>> sightings) {
        List<Exit> exits = new ArrayList<>();
        // 先逐只核对连接：不在加载区了、或还在眼前但没被本人拴着，都退出随行；剩下的还在就继续走。
        for (Map.Entry<UUID, Optional<LeashedCreature>> entry : sightings.entrySet()) {
            LeashCompanion known = tracked.get(entry.getKey());
            if (known == null) continue;
            if (entry.getValue().isEmpty()) {
                exits.add(new Exit(known, LeaveKind.GONE_FROM_AREA));
                tracked.remove(entry.getKey());
            } else if (entry.getValue().get().link() == null) {
                exits.add(new Exit(known, LeaveKind.LINK_LOST));
                tracked.remove(entry.getKey());
            } else {
                tracked.put(entry.getKey(), LeashCompanion.of(entry.getValue().get()));
            }
        }
        if (tracked.isEmpty()) {
            // 一个不剩：回到普通赶路，等待计时一并作废。
            waitSince = -1;
            return new Conclusion(Move.GO, false, exits, false, Optional.empty());
        }
        Optional<LeashCompanion> farthest = LeashCompanion.farthest(tracked());
        double gap = farthest.map(LeashCompanion::distance).orElse(0.0);
        // 离原版断绳线只剩 1 格余量：不等绳被拉断，停下保住"绳没断、牲口就在眼前"的现场。
        // 收场账只列还在线外的：趴在脚边的那只没掉队，报成掉队会让人去找一只就在身边的猪。
        if (gap > END_LINE) {
            waitSince = -1;
            return new Conclusion(Move.WAIT, false, exits, true,
                    Optional.of(new Finish(FinishKind.NEARLY_SNAPPED, beyond(END_LINE))));
        }
        if (waitSince >= 0) {
            // 等待中：全部回到恢复线以内才接着走；满 10 秒还没等到按掉队收场，只报还在线外的。
            if (gap <= WALK_RESUME_LINE) {
                waitSince = -1;
                return go(exits, gap);
            }
            if (now - waitSince >= WAIT_LIMIT_TICKS) {
                waitSince = -1;
                return new Conclusion(Move.WAIT, false, exits, true,
                        Optional.of(new Finish(FinishKind.WAITED_TOO_LONG, beyond(WALK_RESUME_LINE))));
            }
            return new Conclusion(Move.WAIT, false, exits, true, Optional.empty());
        }
        // 走着：任一只超过停步线就停步等；都没超就按最远那只控速。
        if (gap > WAIT_LINE) {
            waitSince = now;
            return new Conclusion(Move.WAIT, false, exits, true, Optional.empty());
        }
        return go(exits, gap);
    }

    /** 接着走的一刻：疾跑开关走迟滞判断——全部回到恢复线以内才重新放开，最远那只超过跟沿线就收起。 */
    private Conclusion go(List<Exit> exits, double gap) {
        boolean allowed = sprint.update(gap, SPRINT_RESUME_LINE, SPRINT_STOP_LINE, false);
        return new Conclusion(Move.GO, allowed, exits, true, Optional.empty());
    }

    /** 还在这条线外的随行实体：收场账只报它们，在线内的跟着走得好好的。 */
    private List<LeashCompanion> beyond(double line) {
        List<LeashCompanion> out = new ArrayList<>();
        for (LeashCompanion companion : tracked.values()) {
            if (companion.distance() > line) {
                out.add(companion);
            }
        }
        return List.copyOf(out);
    }
}
