// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.interaction;

import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * 瞄准判断的纯函数：镜头转到位了没有、准星射到的是不是要处理的目标。
 * 只读几何事实给结论，不发转头指令，也不提交交互。
 */
public final class AimCheck {

    /** 实际视线与目标方向的最大夹角；差得太多时射线会点到目标旁边。 */
    static final double SETTLED_ANGLE_DEGREES = 7.0;

    /** 部件框的余量：命中点算在框的表面上时，浮点误差可能让它差一丝落在框外。 */
    private static final double PART_MARGIN = 1.0e-3;

    private AimCheck() {}

    /** 实际视线已经对准目标点（夹角不超过容差）才算转到位；发出转头指令不算。 */
    public static boolean settled(Vec3 viewVector, Vec3 eye, Vec3 aimPoint) {
        Vec3 direction = aimPoint.subtract(eye);
        if (direction.lengthSqr() < 1.0e-8) {
            return true;
        }
        return viewVector.normalize().dot(direction.normalize())
                >= Math.cos(Math.toRadians(SETTLED_ANGLE_DEGREES));
    }

    /** 准星命中了指定的那格方块。 */
    public static boolean hitsBlock(HitResult hit, BlockPos target) {
        return hit instanceof BlockHitResult blockHit
                && hit.getType() == HitResult.Type.BLOCK
                && blockHit.getBlockPos().equals(target);
    }

    /** 命中点落在部件框里（留一点余量，命中点正好在框的表面上也算）。 */
    public static boolean insidePart(BlockHitResult hit, AABB part) {
        return part.inflate(PART_MARGIN).contains(hit.getLocation());
    }

    /** 准星命中了方块上的那个部件：点到的是目标格，命中点也在部件框里；同一格上的线缆、别的面板不算。 */
    public static boolean hitsPart(HitResult hit, BlockPos target, AABB part) {
        return hitsBlock(hit, target) && insidePart((BlockHitResult) hit, part);
    }

    /** 准星命中了目标格朝 face 的表面：放方块点哪一面只看命中的朝向，外形伸出格外的部分也算。 */
    public static boolean hitsFace(HitResult hit, BlockPos target, Direction face) {
        return hitsBlock(hit, target) && ((BlockHitResult) hit).getDirection() == face;
    }

    /**
     * 准星指中了这一格、而这一格里是能被整个替换掉的东西（草、雪层这类）：原版右键会把它替换掉、
     * 把手里的东西放进这一格，所以指中它哪一面都算指准了，不按点名的面筛。
     * {@code state} 是这一格此刻的样子；没加载（null）或装着不能替换的方块时不算。
     */
    public static boolean hitsReplaceableCell(HitResult hit, BlockPos target, BlockState state) {
        return hitsBlock(hit, target) && state != null && state.canBeReplaced();
    }

    /**
     * 准星命中了指定的那只实体，或命中者与它在同一条载具链上（骑在它身上的、它骑着的）：
     * 右键实体交的是点名实体的交互请求，与准星扫过谁无关，所以乘客挡在载具身前不算遮挡——
     * 船里坐着人时瞄着船，射线点中乘客仍按指着这条船处理，不要求换站位。
     * 载具链之外的实体走进射线不算命中，那种才要换站位。
     */
    public static boolean hitsEntity(HitResult hit, Entity target) {
        if (!(hit instanceof EntityHitResult entityHit)) {
            return false;
        }
        return entityHit.getEntity() == target || entityHit.getEntity().isPassengerOfSameVehicle(target);
    }

    /** 射线命中者的简短描述，给换位重试的现场说明用；实体带注册 ID，让人知道挡路的是猪还是蜜蜂；没打出射线时按没指到东西说。 */
    public static String describeHit(HitResult hit) {
        if (hit == null) return "空气";
        return switch (hit) {
            case BlockHitResult blockHit -> "方块 " + blockHit.getBlockPos().toShortString();
            case EntityHitResult entityHit -> "实体 " + BuiltInRegistries.ENTITY_TYPE.getKey(entityHit.getEntity().getType())
                    + "（编号 " + entityHit.getEntity().getId() + "）";
            default -> "空气";
        };
    }
}
