// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.worldmemory;

import java.util.Collection;
import java.util.Comparator;
import java.util.Optional;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/** 基地按水平范围认设施，楼层和地下室都归同一处，不改变方块归属与交互许可。 */
public record RememberedBase(String name, WorldPosition center, int radius, Status status) {
    /** “家”跟随主基地，基地自己的名字留给以后按名回访。 */
    public static final String HOME = "家";
    /** C 玩家常识：省略时按常用箱子搜索范围登记，较大的工场可自己指定范围。 */
    public static final int DEFAULT_RADIUS = 64;

    /** 主基地是默认发展地点，分基地照常使用，停用的仍能点名回访。 */
    public enum Status { MAIN, OUTPOST, RETIRED }

    public RememberedBase {
        if (name == null || name.isBlank() || HOME.equals(name) || center == null || radius < 1 || status == null) {
            throw new IllegalArgumentException("基地需要独立名字、中心、正半径和状态");
        }
    }

    RememberedBase retired() {
        return new RememberedBase(name, center, radius, Status.RETIRED);
    }

    private double distance(WorldPosition at) {
        return Math.hypot((double) center.x() - at.x(), (double) center.z() - at.z());
    }

    /** 看见的方块常省略维度，只能用当下所在维度补，不能把下界同坐标设施算到主世界。 */
    public boolean contains(WorldPosition at, String dimension) {
        String world = at.dimension() == null ? dimension : at.dimension();
        return (center.dimension() == null || center.dimension().equals(world)) && distance(at) <= radius;
    }

    /** 两片基地重叠时按最近中心归属，同距先用主基地，再用分基地。 */
    static Optional<RememberedBase> at(Collection<RememberedBase> bases, WorldPosition at, String dimension) {
        if (bases.isEmpty()) return Optional.empty();
        return bases.stream().filter(base -> base.contains(at, dimension))
                .min(Comparator.comparingDouble((RememberedBase base) -> base.distance(at))
                        .thenComparing(RememberedBase::status).thenComparing(RememberedBase::name));
    }
}
