// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.world;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Predicate;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * 方块看得见结论表：分刻复核的"这一格此刻视线有没有被挡住"结论，按格子一份。
 *
 * <p>扫描出的命中格在档期内沿用表内结论，到期或没算过的当刻现算并记进表——所以表外
 * 第一次问一个格子得到的也是当刻的真实结论，之后才走缓存。眼位明显挪动（超过 0.2 格）
 * 或换世界立即整表清空重算，静止时按格子错峰每 10 刻复核一次。表由感知每刻驱动
 * （{@link #beginTick} 开清扫，设施与告示牌两路查询共用一张表）；表外别处的扫描也直接
 * 用 {@link #visible} 读，第一次问就现算。拍照取景这类当刻必须准的场景用 {@link #evaluate}
 * 系列当刻现算，不读表也不写表；单个的点没有表（点无限多），点的求值也只有当刻现算一条路。
 */
public final class BlockVisibilityTable {

    /** 静止时一格结论复用多少刻，到错峰刻再复核一次。 */
    static final int REFRESH_TICKS = 10;
    /** 眼位挪动超过 0.2 格（平方 0.04）即整表清空：设施与告示牌要跟着新眼位重算。 */
    static final double EYE_MOVE_LIMIT_SQ = 0.04;

    private final Map<BlockPos, CachedBlock> entries = new HashMap<>();
    private Level lastLevel;
    private long lastTick = Long.MIN_VALUE;
    private double lastEyeX;
    private double lastEyeY;
    private double lastEyeZ;
    private boolean hasEye;
    private long sweepSeq;

    /**
     * 开新一刻的清扫：换世界、刻号倒退或眼位明显挪动时整表清空，上一刻整刻没再问到的格子撤下。
     * 同一刻的第二个查询（告示牌与设施两路）沿用已开的清扫，不把前一路的标记当过期。
     *
     * @param level 可为 null（离线测试）：null 时不做换世界判断
     */
    public void beginTick(Level level, long gameTick, Vec3 eye) {
        boolean moved = !hasEye || eye == null
                || squareDistance(lastEyeX, lastEyeY, lastEyeZ, eye.x, eye.y, eye.z) > EYE_MOVE_LIMIT_SQ;
        if (lastLevel == level && gameTick == lastTick && !moved) return;
        if (lastLevel != level || gameTick < lastTick || moved) {
            entries.clear();
            lastLevel = level;
        }
        // 上一刻整刻没再问到的格子撤下：箱子拆了、牌子没了，结论不再留着占地方。
        entries.values().removeIf(entry -> entry.sweepSeq < sweepSeq);
        sweepSeq++;
        lastTick = gameTick;
        if (eye != null) {
            lastEyeX = eye.x;
            lastEyeY = eye.y;
            lastEyeZ = eye.z;
            hasEye = true;
        }
    }

    /**
     * 读一格的看得见结论：档期内沿用表内结论，没算过或到期的当刻现算并记进表——第一次问
     * 一格得到的也是当刻的真实结论。必须在 {@link #beginTick} 之后调。
     */
    public boolean visible(Player player, BlockPos cell) {
        return visible(cell, pos -> ObservationVisibility.blockFrom(player, player.getEyePosition(), pos));
    }

    /** 同上，求值判断由调用方给：感知的驱动传真实遮挡判断，测试传计数替身。 */
    boolean visible(BlockPos cell, Predicate<BlockPos> check) {
        if (cell == null) return false;
        CachedBlock cached = entries.get(cell);
        if (cached != null && lastTick < cached.nextRefreshTick) {
            cached.sweepSeq = sweepSeq;
            return cached.visible;
        }
        boolean result = check.test(cell);
        long phase = Math.floorMod(cell.hashCode(), REFRESH_TICKS);
        long nextTick = lastTick + REFRESH_TICKS - Math.floorMod(lastTick - phase, REFRESH_TICKS);
        entries.put(cell.immutable(), new CachedBlock(result, nextTick, sweepSeq));
        return result;
    }

    /** 立即求值：当刻从角色眼睛现算这一格看不看得见，不读表也不写表。 */
    public static boolean evaluate(Player player, BlockPos cell) {
        return ObservationVisibility.block(player, cell);
    }

    /**
     * 立即求值：当刻从指定起点（眼睛或第三人称镜头）现算这一格看不看得见，不读表也不写表。
     * 拍照取景按镜头标编号这类当刻必须准的场景用。
     */
    public static boolean evaluateFrom(Player player, Vec3 origin, BlockPos cell) {
        return ObservationVisibility.blockFrom(player, origin, cell);
    }

    /** 立即求值：当刻从角色眼睛现算一个点有没有被挡住，不读表也不写表。 */
    public static boolean evaluatePoint(Player player, Vec3 point) {
        return ObservationVisibility.point(player, point);
    }

    /** 立即求值：当刻从指定起点（眼睛或第三人称镜头）现算一个点有没有被挡住，不读表也不写表。 */
    public static boolean evaluatePointFrom(Player player, Vec3 origin, Vec3 point) {
        return ObservationVisibility.pointFrom(player, origin, point);
    }

    int cachedCount() {
        return entries.size();
    }

    private static double squareDistance(double x1, double y1, double z1, double x2, double y2, double z2) {
        double dx = x1 - x2;
        double dy = y1 - y2;
        double dz = z1 - z2;
        return dx * dx + dy * dy + dz * dz;
    }

    /** 一格方块的看得见结论：结论、下次复核的错峰刻与本刻的清扫标记。 */
    private static final class CachedBlock {
        final boolean visible;
        final long nextRefreshTick;
        long sweepSeq;

        CachedBlock(boolean visible, long nextRefreshTick, long sweepSeq) {
            this.visible = visible;
            this.nextRefreshTick = nextRefreshTick;
            this.sweepSeq = sweepSeq;
        }
    }
}
