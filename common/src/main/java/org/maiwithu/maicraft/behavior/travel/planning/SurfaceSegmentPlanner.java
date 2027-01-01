// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.planning;

import java.util.OptionalInt;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.behavior.navigation.calc.NavGoal;
import org.maiwithu.maicraft.behavior.navigation.calc.StandingDry;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/**
 * 长途出行的地表分段：把几百格外的目的地截成沿地表的一小段一小段，每段朝目的地方向走一程，
 * 落在那一列的地表上。寻路对着几百格外的一柱列算，山地里常钻进洞里绕圈子（实机一千格往北，
 * 在地下绕了几分钟才走了两百多格）；真人赶远路是在地面上朝那个方向跑，看见坎就绕。
 * 离目的地近了、读不到那一列的地表、或接连几段都走不通时给不出小段，调用方按目的地直接走。
 */
public final class SurfaceSegmentPlanner {

    /** 远了才分段：离目的地这么远（格）以上。 */
    private static final double SPLIT_FROM = 96;
    /** 每段往目的地方向走这么远（格），落在那一列的地表上。 */
    private static final double SEGMENT_SPAN = 48;
    /** 到了那一段落点附近这么近（格）就算走完这段。 */
    private static final double SEGMENT_RADIUS = 4;
    /** 地表小段接连走不通这么多次就不再分段。 */
    static final int GIVE_UP_AFTER = 3;

    private SurfaceSegmentPlanner() {
    }

    /**
     * 从当前位置朝目的地截出下一小段的目标。
     *
     * @param world        读地表高度与角色位置
     * @param destination  这次出行的目的地
     * @param here         角色此刻所在的位置；为 null 时给不出
     * @param failuresSoFar 这一段之前接连走不通的小段数
     * @return 小段目标（落点要站干地）；近了、读不到地表或接连走不通时为 null
     */
    public static NavGoal nextSegment(TravelWorldView world, TravelDestination destination, WorldPosition here,
            int failuresSoFar) {
        if (world == null || here == null || failuresSoFar >= GIVE_UP_AFTER) return null;
        BlockPos aim = destination.aimFrom(new BlockPos(here.x(), here.y(), here.z()));
        double dx = aim.getX() - here.x();
        double dz = aim.getZ() - here.z();
        double distance = Math.hypot(dx, dz);
        if (distance < SPLIT_FROM) return null;
        int x = here.x() + (int) Math.round(dx / distance * SEGMENT_SPAN);
        int z = here.z() + (int) Math.round(dz / distance * SEGMENT_SPAN);
        OptionalInt y = world.surfaceFeet(x, z);
        // 地表小段的落点同样要站在干地上：水里漂到不算走完这段，不然一段落进水里，
        // 下一段从水里出发，与乘船腿的干地出发点互相矛盾。
        return y.isEmpty() ? null
                : new StandingDry(NavGoal.near(new BlockPos(x, y.getAsInt(), z), SEGMENT_RADIUS));
    }
}
