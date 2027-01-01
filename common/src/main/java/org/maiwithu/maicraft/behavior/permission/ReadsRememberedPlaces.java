// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.permission;

import java.util.Map;
import java.util.Optional;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/**
 * 读记过地点的只读接口：按名字查"记过的地点在哪"，保护判断用它定位额外保护的地标。
 *
 * <p>记住地点的写入口在 {@code RemembersPlaces}，世界记忆两边都实现；这里只要读，
 * 好让保护判断用自己的替身测试。
 */
public interface ReadsRememberedPlaces {

    /** 查一个按名字记的地点；没记过返回空。 */
    Optional<WorldPosition> place(String name);

    /** 自动选择设施时查基地用途；只读地标而没登记基地时没有停用范围。 */
    default boolean inRetiredBase(WorldPosition at, String dimension) {
        return false;
    }

    /** 记过的全部地点，名字到位置：被困挖开别人的方块时，每个地点周围的都不碰。没记过的给空表。 */
    default Map<String, WorldPosition> places() {
        return Map.of();
    }
}
