// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.spi;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** 普通传送门的一面。入口和出口取门底中点，法线指向进门前这一侧，出门方向指向离开出口的一侧。 */
public record PortalFace(UUID id, AABB bounds, Vec3 entrance, Vec3 normal, String dimension,
                         Vec3 exit, Vec3 outward, double scale, boolean walkable) {
    /** 只取当前世界里会传走这个角色的实体门面，不保留实体引用。 */
    @FunctionalInterface
    public interface Sight {
        List<PortalFace> read(Player player, AABB area);

        /** 联动停用时不能把读不到当成现场的门全被拆了。 */
        default boolean available() { return true; }
    }

    /** 轴对齐的门只有一层薄片。斜门沿投影最宽的一轴切片，不能把整个斜对角围成的房间都挡住。 */
    public List<AABB> obstacles() {
        double x = Math.abs(normal.x), y = Math.abs(normal.y), z = Math.abs(normal.z);
        if (Math.max(x, Math.max(y, z)) > .999999) return List.of(bounds);
        List<AABB> pieces = new ArrayList<>();
        slice(bounds, pieces);
        return pieces;
    }

    // 平面到盒中心的距离超过盒子在法线上的半径时，整个盒子都在门的一边。
    private void slice(AABB box, List<AABB> pieces) {
        Vec3 span = new Vec3(box.getXsize(), box.getYsize(), box.getZsize());
        double x = Math.abs(span.x * normal.x), y = Math.abs(span.y * normal.y), z = Math.abs(span.z * normal.z);
        double distance = Math.abs(box.getCenter().subtract(bounds.getCenter()).dot(normal));
        if (distance > (x + y + z) / 2 + .001) return;
        if (Math.max(x, Math.max(y, z)) <= .35 || pieces.size() >= 512) {
            pieces.add(box);
            return;
        }
        Vec3 half = x >= y && x >= z ? new Vec3(span.x / 2, 0, 0)
                : y >= z ? new Vec3(0, span.y / 2, 0) : new Vec3(0, 0, span.z / 2);
        Vec3 low = new Vec3(box.minX, box.minY, box.minZ);
        Vec3 high = low.add(span);
        slice(new AABB(low, high.subtract(half)), pieces);
        slice(new AABB(low.add(half), high), pieces);
    }
}
