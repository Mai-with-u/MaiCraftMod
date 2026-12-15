// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.world;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * 实体看得见结论表：分刻重算的"这只实体此刻视线有没有被挡住"结论，按实体号一份。
 *
 * <p>视线检查一次最多 16 条射线，服务器掉落物堆积时一进服就有几千只实体同时涌进来，
 * 单刻全量重算能把渲染线程按死（实机量到过单刻 2.6 秒）。所以重算每刻一小批：到期、
 * 挪出位移阈或眼睛瞬移触发的实体排进候选，按威胁与远近挑预算内的重算，没轮到的沿用
 * 上一次的结论，下一刻仍是候选。眼睛瞬移（传送、上下载具）把全部检查提前错峰补上，
 * 且只提前不推后；走路每刻挪 0.2 格的小幅挪动不触发，边走边把整张表打一遍等于把预算作废。
 *
 * <p>表由感知每刻驱动：{@link #beginTick} 开清扫（换世界或刻号倒退整表作废，上一刻整刻
 * 没再见到的条目撤下），{@link #seen} 登记这一刻见到的实体并给出表内结论，{@link #refreshDue}
 * 按预算重算这一刻排上的候选，同一刻只重算一批。表外只读结论用 {@link #visible}，没算过的
 * 报不可见——墙后的东西不能报成看见。拍照取景、出手前核对这类当刻必须准的场景用
 * {@link #evaluate} 与 {@link #evaluateFrom} 当刻现算，不读表也不写表。
 */
public final class EntityVisibilityTable {

    /** 每刻最多重算几只实体的可见性：射线开销按这个数摊到后面几刻，不再单刻全量。
     * F 游戏事实，来源：上批实机事故（进服一刻涌入几千实体时单刻全量重算量到 2.6 秒），数值待实机复测可调。 */
    static final int VISIBILITY_REFRESH_BUDGET = 24;
    private static final double NEAR_RANGE_SQ = 16.0 * 16.0;
    private static final double MID_RANGE_SQ = 48.0 * 48.0;
    private static final int NEAR_REFRESH_TICKS = 4;
    private static final int MID_REFRESH_TICKS = 10;
    private static final int FAR_REFRESH_TICKS = 20;
    /** 眼睛瞬移（传送、上下载具）超过这个格数（平方）时，全部缓存检查提前错峰补上；走路的小幅挪动不算。 */
    private static final double EYE_JUMP_LIMIT_SQ = 2.0 * 2.0;
    private static final int EYE_JUMP_STAGGER_TICKS = 10;
    private static final double ENTITY_MOVE_LIMIT_SQ = 0.01;
    private static final double FAR_ENTITY_MOVE_LIMIT_SQ = 0.25;

    private final Map<Integer, CachedVisibility> entries = new HashMap<>();
    /** 这一刻排进重算队列的候选；refreshDue 取走预算内的几只后清空。 */
    private final List<Candidate> due = new ArrayList<>();
    private Level lastLevel;
    private long lastTick = Long.MIN_VALUE;
    /** 上一次按预算重算发生在这的刻：同一刻第二个驱动者再来时不重算，预算才守得住。 */
    private long lastRefreshTick = Long.MIN_VALUE;
    private Vec3 lastEye;
    private long sweepSeq;

    /**
     * 开新一刻的清扫：换世界或刻号倒退时整表作废；上一刻整刻没再见到的条目撤下；
     * 眼睛瞬移把全部到期检查提前错峰补上。同一刻重复调用沿用已开的清扫，不另起一遍。
     *
     * @param level 可为 null（离线测试）：null 时不做换世界与刻号判断
     */
    public void beginTick(Level level, long gameTick, Vec3 eye) {
        if (lastLevel == level && gameTick == lastTick) return;
        if (lastLevel != level || gameTick < lastTick) {
            entries.clear();
            lastLevel = level;
            lastEye = null;
            lastRefreshTick = Long.MIN_VALUE;
        }
        // 上一刻整刻没再见到的条目撤下：实体走了、死了或出了渲染范围，结论不再留着占地方。
        entries.values().removeIf(entry -> entry.sweepSeq < sweepSeq);
        sweepSeq++;
        due.clear();
        // 眼睛瞬移（传送、上下载具）不是走过去的：全部缓存检查提前到之后几刻错峰补上。
        // 只提前不推后，驾船疾飞这种连刻瞬移时档期也追得上，不会永远排在后面。
        if (lastEye != null && eye != null
                && squareDistance(lastEye.x, lastEye.y, lastEye.z, eye.x, eye.y, eye.z) > EYE_JUMP_LIMIT_SQ) {
            entries.forEach((entityId, entry) ->
                    entry.nextRefreshTick = jumpedNextTick(entry.nextRefreshTick, gameTick, entityId));
        }
        lastTick = gameTick;
        lastEye = eye;
    }

    /**
     * 登记这一刻见到这只实体并给出表内结论：沿用上一次的结论，到期或挪出位移阈的排进
     * 本刻重算候选，新结论下一刻生效。必须在 {@link #beginTick} 之后调。
     */
    public boolean seen(Entity entity, double distSq, boolean hostile) {
        CachedVisibility cached = entries.get(entity.getId());
        if (cached != null) {
            cached.sweepSeq = sweepSeq;
        }
        double entityMoveLimitSq = distSq > MID_RANGE_SQ ? FAR_ENTITY_MOVE_LIMIT_SQ : ENTITY_MOVE_LIMIT_SQ;
        if (dueForRefresh(cached, lastTick, entity.getX(), entity.getY(), entity.getZ(), entityMoveLimitSq)) {
            due.add(new Candidate(entity, hostile, distSq,
                    refreshPriority(distSq, hostile, entity instanceof Player)));
        }
        return cached != null && cached.visible;
    }

    /**
     * 按预算重算这一刻排上的候选：玩家与敌对最优先，其余按近、中、远三档；没轮到的下刻仍是候选。
     * 同一刻只重算一批：这一刻已经重算过（感知跑过）时直接返回，预算才不会被第二个驱动者翻倍。
     */
    public void refreshDue(Player player, Vec3 eye) {
        if (due.isEmpty() || lastRefreshTick == lastTick) return;
        lastRefreshTick = lastTick;
        for (Candidate candidate : pickForRefresh(due, VISIBILITY_REFRESH_BUDGET)) {
            Entity entity = candidate.entity();
            boolean visible = ObservationVisibility.entityFrom(player, eye, entity);
            int interval = refreshIntervalTicks(candidate.distSq(), candidate.hostile(), entity instanceof Player);
            entries.put(entity.getId(), new CachedVisibility(visible,
                    entity.getX(), entity.getY(), entity.getZ(),
                    nextRefreshTick(lastTick, entity.getId(), interval), sweepSeq));
        }
        due.clear();
    }

    /**
     * 只读表内结论：没算过的报不可见。不推进任何状态——表的每刻推进由感知驱动，
     * 别处的扫描与逐刻核对只从这里拿已经算好的结论。
     */
    public boolean visible(Entity entity) {
        CachedVisibility cached = entity == null ? null : entries.get(entity.getId());
        return cached != null && cached.visible;
    }

    /** 立即求值：当刻从角色眼睛现算这只实体看不看得见，不读表也不写表。 */
    public static boolean evaluate(Player player, Entity entity) {
        return ObservationVisibility.entity(player, entity);
    }

    /**
     * 立即求值：当刻从指定起点（眼睛或第三人称镜头）现算这只实体看不看得见，不读表也不写表。
     * 拍照取景按镜头标编号、出手前最后核对这类当刻必须准的场景用。
     */
    public static boolean evaluateFrom(Player player, Vec3 origin, Entity entity) {
        return ObservationVisibility.entityFrom(player, origin, entity);
    }

    /** 重算间隔的远近分档：玩家与敌对要新鲜结论按近档算，其余按距离近、中、远三档。感知的观察静态面重建与表共用这一套档期。 */
    public static int refreshIntervalTicks(double distSq, boolean hostile, boolean isPlayer) {
        if (distSq <= NEAR_RANGE_SQ || hostile || isPlayer) return NEAR_REFRESH_TICKS;
        if (distSq <= MID_RANGE_SQ) return MID_REFRESH_TICKS;
        return FAR_REFRESH_TICKS;
    }

    /** 下次到期重算的刻：按实体号散开在间隔内的不同刻上，同一刻不挤一堆。 */
    static long nextRefreshTick(long gameTick, int entityId, int intervalTicks) {
        int step = Math.max(1, intervalTicks);
        long phase = Math.floorMod(entityId, step);
        return gameTick + step - Math.floorMod(gameTick - phase, step);
    }

    /** 瞬移提前的到期时刻：按实体号散开在之后 1..10 刻里，且只把原档期往前挪、绝不往后推。 */
    static long jumpedNextTick(long currentNext, long gameTick, int entityId) {
        long staggered = gameTick + 1 + Math.floorMod(entityId, EYE_JUMP_STAGGER_TICKS);
        return staggered < currentNext ? staggered : currentNext;
    }

    /** 这只实体这一刻要不要重算可见性：还没查过、档期到了、或挪出了当档的位移阈都算要；眼睛小幅挪动不算。 */
    static boolean dueForRefresh(CachedVisibility cached, long gameTick,
            double entX, double entY, double entZ, double entityMoveLimitSq) {
        if (cached == null || gameTick >= cached.nextRefreshTick) return true;
        return squareDistance(cached.entX, cached.entY, cached.entZ, entX, entY, entZ) > entityMoveLimitSq;
    }

    /** 候选的优先级：玩家与敌对最优先（挨打与战斗要新鲜结论），其余按近、中、远三档。 */
    static int refreshPriority(double distSq, boolean hostile, boolean isPlayer) {
        if (hostile || isPlayer) return 0;
        if (distSq <= NEAR_RANGE_SQ) return 1;
        if (distSq <= MID_RANGE_SQ) return 2;
        return 3;
    }

    /** 挑这一刻重算的候选：按威胁与远近排序后取预算内的前几只，没轮到的下刻仍是候选。 */
    static List<Candidate> pickForRefresh(List<Candidate> due, int budget) {
        if (due.size() <= budget) return due;
        List<Candidate> sorted = new ArrayList<>(due);
        sorted.sort(Comparator.naturalOrder());
        return sorted.subList(0, budget);
    }

    int cachedCount() {
        return entries.size();
    }

    int dueCount() {
        return due.size();
    }

    /** 等着重算的候选。 */
    record Candidate(Entity entity, boolean hostile, double distSq, int priority) implements Comparable<Candidate> {
        @Override
        public int compareTo(Candidate other) {
            int byPriority = Integer.compare(priority, other.priority);
            return byPriority != 0 ? byPriority : Double.compare(distSq, other.distSq);
        }
    }

    /** 一只实体的看得见结论：结论、算它时的位置（挪窝检测）、下次到期重算的刻与本刻的清扫标记。 */
    static final class CachedVisibility {
        final boolean visible;
        final double entX;
        final double entY;
        final double entZ;
        /** 下次到期重算的刻；瞬移提前触发只把这个时刻往前挪，不往后推。 */
        long nextRefreshTick;
        long sweepSeq;

        CachedVisibility(boolean visible, double entX, double entY, double entZ,
                long nextRefreshTick, long sweepSeq) {
            this.visible = visible;
            this.entX = entX;
            this.entY = entY;
            this.entZ = entZ;
            this.nextRefreshTick = nextRefreshTick;
            this.sweepSeq = sweepSeq;
        }
    }

    private static double squareDistance(double x1, double y1, double z1, double x2, double y2, double z2) {
        double dx = x1 - x2;
        double dy = y1 - y2;
        double dz = z1 - z2;
        return dx * dx + dy * dy + dz * dz;
    }
}
