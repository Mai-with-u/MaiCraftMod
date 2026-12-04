// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.explore;

/**
 * 半径判断：身体离探索原点多远时该收工、该继续还是该截停。
 *
 * <p>判断带是探索半径的外缘：身体向外走、进入 max_distance−容差（容差 = min(8, 半径/8)）
 * 及更远，就算到达半径，成功收尾并取消在途段；越过 max_distance+8 的硬边界截停失败，
 * 如实写明越界。判断带以内继续走，航点也不把它带出去。
 */
public record ExploreRadius(double maxDistance) {

    /** 越过硬边界就算越界：半径外加 8 格缓冲，防一步跨出去就误报。 */
    private static final double HARD_BOUND_BUFFER = 8;

    public ExploreRadius {
        if (maxDistance <= 0) {
            throw new IllegalArgumentException("探索半径必须为正：" + maxDistance);
        }
    }

    /** 判断带的内缘：身体走到这里（从里向外）就算到达半径；容差 = min(8, 半径/8)。 */
    public double completionBand() {
        return maxDistance - Math.min(8, maxDistance / 8);
    }

    /** 航点候选不越过判断带：说好跑多大范围就跑多大范围，不为多看两眼一头冲出去。 */
    public double waypointBound() {
        return completionBand();
    }

    /**
     * 最远走到过判断带附近（差不到 min(16, 半径/4) 格）：这个方向再往外已经没有新落点时，就算说好的范围跑到头了，
     * 收工，不换出发点、转方位去别的方向跑。实机 10-14 "往西探一百格"走到八十多格，西边没有新落点了，
     * 换出发点又转了一圈方位，最后停在北边九十格。
     */
    public boolean nearlyReached(double farthest) {
        return farthest >= completionBand() - Math.min(16, maxDistance / 4);
    }

    /** 身体离探索原点 given 距离时的判断。 */
    public Finding judge(double distanceFromOrigin) {
        if (distanceFromOrigin > maxDistance + HARD_BOUND_BUFFER) {
            return Finding.LEFT_BOUND;
        }
        if (distanceFromOrigin >= completionBand()) {
            return Finding.REACHED;
        }
        return Finding.WITHIN;
    }

    /** 判断的结论。 */
    public enum Finding {
        /** 到达半径：成功收尾并取消在途段。 */
        REACHED,
        /** 还在判断带以内，继续。 */
        WITHIN,
        /** 越过硬边界：截停失败，如实写明越界。 */
        LEFT_BOUND
    }
}
