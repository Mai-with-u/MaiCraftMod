// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.survival.beds;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/**
 * 选床：给一批候选床，按"能睡"过滤、按路径代价排序的纯函数。公开睡觉与夜间自动休息共用这一份。
 *
 * <p>候选床的检查结论（占用、保护、怪物）由读取接口现场判，这里只做筛选与排序：
 * 床区里睡只在床区半径内选，试过不行的床不再试，剩下的按离角色近的优先。
 */
public final class BedChooser {

    /** 床区半径：给了目标对象时只在这片范围里选床，太远的床不算"这片"的。玩家常识。 */
    public static final int BED_AREA_RADIUS_BLOCKS = 16;

    /**
     * 夜里自己去睡最远走多远（格，直线）：天黑了路上刷怪，走一百多格去睡上一晚野外那张床，半路被僵尸打掉大半血，
     * 睡完还要再走回来。更远的床夜里不去：身上带着床就就地放下睡，没有就交给夜晚这项生存需求按处境分流（安全处或打得过接着干，露天又打不过去备一张床）。
     * 类别：玩家常识。
     */
    public static final double NIGHT_WALK_LIMIT_BLOCKS = 32;

    private BedChooser() {}

    /**
     * 从候选里选出一张能用的床：排除试过不行的、被占用的、受保护的、旁边有怪的；
     * 限定床区时只留床区半径内的，最后按离角色近的排序。
     */
    public static Optional<BedCandidate> choose(List<BedCandidate> candidates, Set<BlockPos> excluded,
            WorldPosition bedArea) {
        return choose(candidates, excluded, bedArea, Double.MAX_VALUE);
    }

    /** 同上，再只留离角色不超过 {@code maxDistance} 格的床：夜里自己去睡只走近处的床。 */
    public static Optional<BedCandidate> choose(List<BedCandidate> candidates, Set<BlockPos> excluded,
            WorldPosition bedArea, double maxDistance) {
        List<BedCandidate> usable = usable(candidates, excluded, bedArea).stream()
                .filter(bed -> bed.distance() <= maxDistance)
                .toList();
        return usable.isEmpty() ? Optional.empty() : Optional.of(usable.getFirst());
    }

    /**
     * 能用的床排好：核对过的在前、没核对过的记忆床整批在后，各自再按近到远排。
     * 没核对过的床（所在区块没加载，占用、怪物、床还在不在都没读过）只是指路的话，
     * 不能因为它离得近就抢在扫到并核对过的床前面——实机三夜都是身边有床、
     * 角色却睡到几十格外一张谁也没看过的记忆床上。
     * 一张核对过的都没有时（人离家很远、附近没床），没核对的记忆床照样召回：回家睡靠它。
     */
    public static List<BedCandidate> usable(List<BedCandidate> candidates, Set<BlockPos> excluded,
            WorldPosition bedArea) {
        return candidates.stream()
                .filter(bed -> !excluded.contains(bed.cell()))
                .filter(bed -> !bed.occupied() && !bed.protectedLand() && !bed.hostileNear())
                .filter(bed -> bedArea == null
                        || withinArea(bed.cell(), bedArea, BED_AREA_RADIUS_BLOCKS))
                .sorted(Comparator.comparingInt((BedCandidate bed) -> bed.unverified() ? 1 : 0)
                        .thenComparingDouble(BedCandidate::distance))
                .collect(Collectors.toList());
    }

    /**
     * 一次筛选的分类：扫到的床各有几张开不出去、还剩几张能用。
     * 每张床只归一个主因，按"试过 → 被占用 → 床边有怪 → 受保护 → 被挡 → 床没了 → 太远 → 出了床区"的先后归类，
     * 各类相加等于扫到的总数。
     * 试过的床带着躺下时被拒的原因（见 {@link BedRefusal}）的，按原因各归各的，不算"试过"。
     */
    public record Screening(int scanned, int tried, int occupied, int hostileNear, int protectedLand,
            int blocked, int gone, int tooFar, int outOfArea, int usable) {

        /** 给人看的一句话：附近有没有床、开不出去的开不在哪，找床失败的说明带上它才分得清"没床"和"有床睡不上"。 */
        public String describe() {
            if (scanned == 0) {
                return "附近扫过了，没有看到床块";
            }
            StringBuilder why = new StringBuilder("扫到 ").append(scanned).append(" 张床");
            if (usable > 0) {
                why.append("，其中 ").append(usable).append(" 张能睡");
            } else {
                why.append("，都睡不上");
            }
            List<String> reasons = new ArrayList<>();
            if (tried > 0) reasons.add(tried + " 张试过睡不上");
            if (occupied > 0) reasons.add(occupied + " 张被占用");
            if (hostileNear > 0) reasons.add(hostileNear + " 张床边有怪");
            if (protectedLand > 0) reasons.add(protectedLand + " 张在受保护的地标里");
            if (blocked > 0) reasons.add(blocked + " 张被挡住或太远点不上");
            if (gone > 0) reasons.add(gone + " 张已经不在了");
            if (tooFar > 0) reasons.add(tooFar + " 张超出这次肯走的距离");
            if (outOfArea > 0) reasons.add(outOfArea + " 张在指定床区之外");
            for (String reason : reasons) {
                why.append("：").append(reason);
            }
            return why.toString();
        }
    }

    /**
     * 只筛不选：把同一批候选按选床的规矩分类数一遍。
     * 找床失败时拿它说清"范围内确实没有床"还是"有床但都开不出去、开不在哪"，下游不会把两种情况混成一句"没有床"。
     */
    public static Screening screen(List<BedCandidate> candidates, Set<BlockPos> excluded,
            WorldPosition bedArea, double maxDistance) {
        return screen(candidates, excluded, Map.of(), bedArea, maxDistance);
    }

    /**
     * 同上，试过的床带上被排除的原因：扫描时没看出来的拒绝（怪走近了、床被占了、床被挡了、床没了）
     * 发生在点床或走近那一刻，只有这里把原因接进分类，找床失败的话术才分得清
     * "床边有怪、被占用、被挡、不在了"和"试过但说不上为什么"。
     */
    public static Screening screen(List<BedCandidate> candidates, Set<BlockPos> excluded,
            Map<BlockPos, BedRefusal> refusedWhy, WorldPosition bedArea, double maxDistance) {
        int tried = 0;
        int occupied = 0;
        int hostileNear = 0;
        int protectedLand = 0;
        int blocked = 0;
        int gone = 0;
        int tooFar = 0;
        int outOfArea = 0;
        int usable = 0;
        for (BedCandidate bed : candidates) {
            if (excluded.contains(bed.cell())) {
                // 试过的床按排除时的原因归类：原版认出的占用、有怪、被挡、床没了各归各的，没记下原因的才算"试过"。
                BedRefusal why = refusedWhy.get(bed.cell());
                if (why == BedRefusal.OCCUPIED) {
                    occupied++;
                } else if (why == BedRefusal.MONSTERS_NEARBY) {
                    hostileNear++;
                } else if (why == BedRefusal.BLOCKED) {
                    blocked++;
                } else if (why == BedRefusal.GONE) {
                    gone++;
                } else {
                    tried++;
                }
            } else if (bed.occupied()) {
                occupied++;
            } else if (bed.hostileNear()) {
                hostileNear++;
            } else if (bed.protectedLand()) {
                protectedLand++;
            } else if (bed.distance() > maxDistance) {
                tooFar++;
            } else if (bedArea != null && !withinArea(bed.cell(), bedArea, BED_AREA_RADIUS_BLOCKS)) {
                outOfArea++;
            } else {
                usable++;
            }
        }
        return new Screening(candidates.size(), tried, occupied, hostileNear, protectedLand,
                blocked, gone, tooFar, outOfArea, usable);
    }

    /** 一张床在不在床区半径内：按水平距离算，高度差是玩家常识里"这一片"的一部分，也计入。 */
    private static boolean withinArea(BlockPos cell, WorldPosition area, double radius) {
        double dx = cell.getX() - area.x();
        double dy = cell.getY() - area.y();
        double dz = cell.getZ() - area.z();
        return Math.sqrt(dx * dx + dy * dy + dz * dz) <= radius;
    }
}
