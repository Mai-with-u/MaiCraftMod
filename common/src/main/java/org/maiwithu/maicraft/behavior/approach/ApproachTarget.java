// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.approach;

import java.util.function.BiPredicate;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * 交互目标：要靠近并对它做事的那一个方块、实体或床。
 * 方块与床用一个格子定位；实体用它的包围盒，因为实体会占不止一格、还会移动。
 *
 * @param kind     交互种类，决定够得着按哪套规则判
 * @param block    方块与床的定位格；实体为 null
 * @param bounds   够得着与看得见按这个包围盒判；方块与床是整格，实体是它此刻的包围盒
 * @param frontYaw 正面的水平朝向角（原版的旋转角，南为 0、往西转）：只站正面那一侧的目标才带，
 *                 其余为 null。告示牌从哪一面点就编辑哪一面，写告示牌只挑正面那一侧的站位，
 *                 站到背面会把字写到背面去。
 * @param face         放方块时要点的那一面朝哪边：看不看得见按方块外形上朝这边的任一处表面判，
 *                     够不够得着仍按 bounds（格子边界上那一面的薄框）估；其余为 null
 * @param removesBlock 这次动手会把这一格拆掉（采集与挖掘）：要挖的正好是脚下那格时，
 *                     先看它下面是什么，岩浆或看不见底的洞不站在它上面，换旁边一格站着挖
 * @param wetFeetAllowed 允许湿脚（成为载具的乘客、往液体里扔料才有）：站得稳检查里的「泡在液体里」改为分级——
 *                       脚格进水但头还在水面外的湿位都可用，排序时排到干站位之后：脚下实心的浅水位
 *                       照常站，贴着水面的漂浮位不必有实地；到了之后的核对也放行踩着水漂着的到达。
 *                       头也进了水的深水位照旧拒。其余目标不声明，泡水照旧一票拒。
                       往液体里扔料的声明它，是因为水里那一格的岸边常没有干位：自然水塘的水面被地面围一圈，
                       贴着目标水格的四邻多半也是水，干位一票拒会让整片水塘都扔不进去（实机 11-25 的教训）
 * @param requiresSightOnArrival 到达站位后仍必须核对无遮挡视线与原触及距离：桶舀水倒水、水面上放船、装水瓶、
 *                               刷子与抛投物品在服务端按眼睛射线或抛物线结算，不能隔着前景遮挡直发包
 * @param seesEffect 从脚下和眼睛所在位置能否对准效果格，点方块本体时不需要另看
 */
public record ApproachTarget(InteractionKind kind, BlockPos block, AABB bounds, Double frontYaw, Direction face,
        boolean removesBlock, boolean wetFeetAllowed, boolean requiresSightOnArrival,
        BiPredicate<BlockPos, Vec3> seesEffect) {

    /** 直接操作目标时只看目标本身。 */
    public ApproachTarget(InteractionKind kind, BlockPos block, AABB bounds, Double frontYaw, Direction face,
            boolean removesBlock, boolean wetFeetAllowed, boolean requiresSightOnArrival) {
        this(kind, block, bounds, frontYaw, face, removesBlock, wetFeetAllowed, requiresSightOnArrival, null);
    }

    /** 倒水时实际落水格可能在点名面外，挑站位时就按桶的射线判断。 */
    public ApproachTarget requiringEffectSight(BiPredicate<BlockPos, Vec3> visible) {
        return new ApproachTarget(kind, block, bounds, frontYaw, face, removesBlock, wetFeetAllowed, true, visible);
    }

    boolean visibleFrom(ApproachWorldView world, BlockPos feet, Vec3 eye) {
        return world.visibleFrom(eye, this) && (seesEffect == null || seesEffect.test(feet, eye));
    }

    /** 兼容不显式声明到达视线约束的构造：只有抛投目标默认要求到达后视线畅通。 */
    public ApproachTarget(InteractionKind kind, BlockPos block, AABB bounds, Double frontYaw, Direction face,
            boolean removesBlock, boolean wetFeetAllowed) {
        this(kind, block, bounds, frontYaw, face, removesBlock, wetFeetAllowed, kind == InteractionKind.TOSS);
    }

    /** 对一个方块做事，例如箱子、工作台；床不用这个，见 {@link #ofBed}。 */
    public static ApproachTarget ofBlock(BlockPos at) {
        return new ApproachTarget(InteractionKind.BLOCK, at, new AABB(at), null, null, false, false, false);
    }

    /**
     * 对一格要挖掉的方块做事（采集、挖掘）：站位不挑它正上方那一格——挖穿了人就掉下去；
     * 下面是实地或摔不坏时原地挖不算错，下面是岩浆或看不见底的洞就换旁边一格。
     */
    public static ApproachTarget ofBlockToDig(BlockPos at) {
        return new ApproachTarget(InteractionKind.BLOCK, at, new AABB(at), null, null, true, false, false);
    }

    /**
     * 对方块上的一个部件做事（例如挂在线缆上的终端面板）：够不够得着、看不看得见都按部件框判，
     * 和瞄准用同一个框，免得站在看得见线缆、看不见面板的地方。
     *
     * @param part 部件框，世界坐标，必须和这一格重叠
     */
    public static ApproachTarget ofBlockPart(BlockPos at, AABB part) {
        if (!new AABB(at).intersects(part)) {
            throw new IllegalArgumentException("部件框不在 " + at.toShortString() + " 这一格里");
        }
        return new ApproachTarget(InteractionKind.BLOCK, at, part, null, null, false, false, false);
    }

    /**
     * 点一格方块朝 {@code face} 的那一面（放方块就是这样点的）：看不看得见按方块外形上朝这边的任一处表面判，
     * 不按格子边界——链条输送机的轮缘伸出格外、轴只有细细一根，格子边界上那一面不是被挡住就是空气。
     * 够不够得着按格子边界上那一面的薄框估。
     */
    public static ApproachTarget ofBlockFace(BlockPos at, Direction face) {
        return new ApproachTarget(InteractionKind.BLOCK, at, PlacementSpots.faceBox(at, face), null, face, false,
                false, false);
    }

    /**
     * 对一个只站正面那一侧的方块做事（写告示牌）：站位候选只挑正面那一侧，
     * 背面那一侧的按"背面"拒掉。正面的水平朝向角按原版告示牌自己的旋转角给出。
     */
    public static ApproachTarget onFrontSideOf(BlockPos at, double frontYaw) {
        return new ApproachTarget(InteractionKind.BLOCK, at, new AABB(at), frontYaw, null, false, false, false);
    }

    /** 对一张床做事：给床头或床尾任意一半的格子，距离与视线都按床底面判。 */
    public static ApproachTarget ofBed(BlockPos half) {
        return new ApproachTarget(InteractionKind.BED, half, new AABB(half), null, null, false, false, false);
    }

    /**
     * 往一格里扔东西（把料扔进工作盆、扔到石磨顶上）：站位只挑那一格旁边、出手点比接住东西的高度高的地方。
     * 包围盒是那一格从接住东西的高度到格顶的一段，看不看得见按格顶正上方那一点判：扔的东西从上面落进去。
     *
     * @param catchHeight 东西落到离这一格底面多高就被接住（格）：工作盆的盆沿、锯面、石磨外圈台面的高度
     */
    public static ApproachTarget forToss(BlockPos cell, double catchHeight) {
        return tossTarget(cell, catchHeight, false);
    }

    /**
     * 往一格液体里扔东西（往水里扔料等它变）：站位除了岸边干位，也挑贴着水面的湿位——
     * 脚格泡水、头还在水面外的位置照常参选，排在干位之后。自然水塘贴着目标水格的四邻多半也是水，
     * 不放湿位的话整片水塘常常连一个能站的格子都挑不出来。
     *
     * @param catchHeight 东西落到离这一格底面多高就被接住（格）：液面的高度
     */
    public static ApproachTarget forTossIntoFluid(BlockPos cell, double catchHeight) {
        return tossTarget(cell, catchHeight, true);
    }

    private static ApproachTarget tossTarget(BlockPos cell, double catchHeight, boolean intoFluid) {
        if (!(catchHeight >= 0.0 && catchHeight <= 1.0)) {
            throw new IllegalArgumentException("接住东西的高度要在这一格里：" + catchHeight);
        }
        AABB landing = new AABB(cell.getX(), cell.getY() + catchHeight, cell.getZ(),
                cell.getX() + 1, cell.getY() + Math.max(1.0, catchHeight + 0.05), cell.getZ() + 1);
        return new ApproachTarget(InteractionKind.TOSS, cell, landing, null, null, false, intoFluid, true);
    }

    /** 标记这次方块目标在到达站位后仍要守住真实视线与原触及距离（桶舀水倒水、装水瓶、水上放船）。 */
    public ApproachTarget requiringSightOnArrival() {
        return requiringEffectSight(seesEffect);
    }

    /** 对一个实体做事；包围盒由调用方在取目标的同一刻读出来。 */
    public static ApproachTarget ofEntity(AABB box) {
        return vehicleTarget(box, false);
    }

    /**
     * 对一辆要骑上去的载具做事（成为它的乘客）：站得稳检查允许湿脚——船浮在水上时，够得着船沿的
     * 站位多半免不了沾水，「别泡在水里」把水边的船整体挡死。浅水位（脚进水、头还在水面上、脚下实心）
     * 排在干站位之后照常参与排序；头会没进水的深水位照旧拒。
     */
    public static ApproachTarget ofVehicle(AABB box) {
        return vehicleTarget(box, true);
    }

    private static ApproachTarget vehicleTarget(AABB box, boolean wetFeetAllowed) {
        BlockPos center = BlockPos.containing(box.getCenter());
        return new ApproachTarget(InteractionKind.ENTITY, center, box, null, null, false, wetFeetAllowed, false);
    }

    public ApproachTarget {
        if (kind == null) throw new IllegalArgumentException("交互目标必须有种类");
        if (kind != InteractionKind.ENTITY && block == null) {
            throw new IllegalArgumentException("方块与床的交互目标必须有格子");
        }
        if (kind == InteractionKind.ENTITY && bounds == null) {
            throw new IllegalArgumentException("实体的交互目标必须有包围盒");
        }
        if (frontYaw != null && kind != InteractionKind.BLOCK) {
            throw new IllegalArgumentException("只有方块目标能带正面那一侧的约束");
        }
        if (face != null && kind != InteractionKind.BLOCK) {
            throw new IllegalArgumentException("只有方块目标能指定点哪一面");
        }
        if (removesBlock && kind != InteractionKind.BLOCK) {
            throw new IllegalArgumentException("只有方块目标能带会被拆掉的约束");
        }
        if (wetFeetAllowed && kind != InteractionKind.ENTITY && kind != InteractionKind.TOSS) {
            throw new IllegalArgumentException("只有载具目标与往液体里扔的目标能带允许湿脚");
        }
    }

    /** 目标所占的代表格：方块与床是它自己的格子，实体取包围盒中心所在格，候选站位围着它找。 */
    public BlockPos anchorBlock() {
        return block;
    }

    /** 目标的中心点：实体取包围盒中心，方块与床取格子中心。 */
    public Vec3 center() {
        return bounds == null ? block.getCenter() : bounds.getCenter();
    }
}
