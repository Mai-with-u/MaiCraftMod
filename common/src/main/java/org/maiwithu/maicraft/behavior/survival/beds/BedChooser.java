// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.survival.beds;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.ToDoubleFunction;
import java.util.stream.Collectors;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.game.world.RespawnPoint;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.behavior.experience.LongTermValue;

/**
 * 选床：给一批候选床，按"能睡"过滤、按路径代价排序的纯函数。公开睡觉与夜间自动休息共用这一份。
 *
 * <p>候选床的检查结论（占用、保护、怪物）由读取接口现场判，这里只做筛选与排序：
 * 床区里睡只在床区半径内选，试过不行的床不再试，剩下的按离角色近的优先。
 * 夜休还有一层比较：已知的床与随身床都有时，按睡醒回到站位的总耗时选更快的那条。
 */
public final class BedChooser {

    /** 床区半径：给了目标对象时只在这片范围里选床，太远的床不算"这片"的。玩家常识。 */
    public static final int BED_AREA_RADIUS_BLOCKS = 16;

    /**
     * "家"的范围（格）：床离记住的家这么近就当是家里的床——夜休醒后不收（收床会让重生点失效，
     * 家里的床留着当重生点），就地放床睡也不算重生点冲突，因为这张床留在原地、绑定不丢。玩家常识。
     */
    public static final double HOME_RADIUS_BLOCKS = 8.0;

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
        return choose(candidates, excluded, bedArea, maxDistance, null);
    }

    /** 同核对状态内可按领域历史评分重排；评分未知的床保持档内距离顺序，不跨过没核对过的整批。 */
    public static Optional<BedCandidate> choose(List<BedCandidate> candidates, Set<BlockPos> excluded,
            WorldPosition bedArea, double maxDistance, ToDoubleFunction<BedCandidate> preference) {
        List<BedCandidate> usable = usable(candidates, excluded, bedArea).stream()
                .filter(bed -> bed.distance() <= maxDistance)
                .toList();
        if (preference != null && usable.size() > 1) {
            boolean comparable = usable.stream().allMatch(bed -> !Double.isNaN(preference.applyAsDouble(bed)));
            if (comparable) {
                usable = new ArrayList<>(usable);
                usable.sort(Comparator.comparingInt((BedCandidate bed) -> bed.unverified() ? 1 : 0)
                        .thenComparingDouble(preference)
                        .thenComparingDouble(BedCandidate::distance));
            }
        }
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

    /**
     * 此刻就地放床睡会不会把已有的有效重生点改丢：放床处不在记住的家附近，
     * 而真实重生点绑在床、重生锚或命令点上（或读不到，按有风险算，保守）时会有这个风险；
     * 重生点还在世界出生点（从没绑过）就没有可丢的。保护现有有效重生点是默认偏好，
     * 这个风险不折成秒数参与选床：要冒着丢重生点放床，属于需要明确意图的做法。
     */
    public static boolean respawnAtRisk(RespawnPoint.Reading reading, WorldPosition placedAt, WorldPosition home) {
        if (atHome(placedAt, home)) {
            return false;
        }
        if (reading == null || reading.status() != RespawnPoint.Status.READ) {
            return true;
        }
        return reading.spot().source() != RespawnPoint.Source.WORLD_SPAWN;
    }

    /** 家附近放下的床醒后留在原地，不能按每晚带走来摊成本。 */
    public static boolean atHome(WorldPosition placedAt, WorldPosition home) {
        return home != null && placedAt != null && apart(placedAt, home) <= HOME_RADIUS_BLOCKS;
    }

    /** 两个位置隔多远（格，直线）；维度不同时不该比，按无穷远算。 */
    private static double apart(WorldPosition a, WorldPosition b) {
        if (a.dimension() != null && b.dimension() != null && !a.dimension().equals(b.dimension())) {
            return Double.POSITIVE_INFINITY;
        }
        double dx = a.x() - b.x();
        double dy = a.y() - b.y();
        double dz = a.z() - b.z();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /**
     * 夜休选床的结论：已知的床与随身床都有时，按「睡醒回到站位接着干」的总耗时选了哪条。
     *
     * @param knownBed          那张已知的可用床：选它就是要走去睡的；没选它是输给随身床（或因重生点冲突让位）的备选
     * @param placeCarriedInstead 为真走就地放随身床这条；为假走去已知的床（没有已知床时由调用方按身上有没有床分流）
     * @param knownBedSeconds   走去已知床再走回站位的来回耗时（秒），不含睡到天亮；没有已知床时为 null
     * @param carriedBedSeconds 就地放随身床的耗时（秒），放床按失手重放一次算了两次，再加收床一次；身上没床时为 null
     * @param note              给人看的一句比较结论：两条各多少秒、怎么选的、重生点冲突时为什么没选快的；没得比时为 null
     */
    public record RoundTripChoice(BedCandidate knownBed, boolean placeCarriedInstead,
            Double knownBedSeconds, Double carriedBedSeconds, String note) {

        /** 只有已知的床（身上没床，或调用方还没比）：照旧走去睡它。 */
        public static RoundTripChoice forKnownBed(BedCandidate bed) {
            return new RoundTripChoice(bed, false, null, null, null);
        }
    }

    /**
     * 已知的床与随身床之间按总耗时选。两条路的差别部分：已知床是来回走 2×d 格；随身床是放床加收床——
     * 放床保守按失手重放一次算两次，收床（走过去拆床捡起）算一次，各按粗估步长（5 秒），
     * 其余动作都在原地，不再走路。睡到天亮多久两边一样，不参与比较。
     * 换算沿用估算的常数：走路每秒约 4.3 格，一步动作按粗估步长（5 秒）。由此算出分界：
     * 2×5+5 秒 < 2×d÷4.3 秒 ⟺ d > 约 32.3 格——已超出夜里走床上限 32 格：没有往返经验时，
     * 32 格内走过去来回都不比「放床两次加收床」慢，照旧先走过去；这条比较保留，把两条代价
     * 写给估算的 how 与选床交代。公开睡觉仍按实际走过去躺下估。
     * 重生点冲突不折秒数：就地放床会把绑着的重生点改丢时，快也不换，只把代价写给要明确意图的人看。
     */
    public static RoundTripChoice chooseByRoundTrip(BedCandidate knownBed, boolean carriedBed, boolean respawnAtRisk) {
        if (!carriedBed) return RoundTripChoice.forKnownBed(knownBed);
        return chooseByRoundTrip(knownBed, RestCosts.direct(knownBed), respawnAtRisk);
    }

    /** 带着床再回到同一工地时，把过去真正绕过的路也算进去。 */
    public static RoundTripChoice chooseByRoundTrip(BedCandidate knownBed, RestCosts trip, boolean respawnAtRisk) {
        double knownSeconds = trip.roundTripTicks() / 20;
        double carriedSeconds = trip.carriedTicks() / 20.0;
        String basis = trip.carriedTicks() == RestCosts.CARRIED_TICKS
                ? "（按失手重放一次放床加收床算）" : "（含过去实际放收的经验）";
        String costs = "就地放随身床约 " + Math.round(carriedSeconds) + " 秒" + basis + "，"
                + "走去 " + Math.round(knownBed.distance()) + " 格外的床再走回原地约 "
                + Math.round(knownSeconds) + " 秒" + (trip.observed() ? "（含过去实际往返的经验）" : "");
        // 跨夜复用只按眼前这一晚算：手里已有床不用再备料，放收一次省下的就是今晚少走的路。
        // 没有后续仍在此干活的证据，不把将来多晚的省时提前折进今晚的决定。
        boolean savesTonight = LongTermValue.nights(0, trip.roundTripTicks(), trip.carriedTicks(),
                new double[0], 1) > 0;
        if (savesTonight) {
            if (respawnAtRisk) {
                return new RoundTripChoice(knownBed, false, knownSeconds, carriedSeconds,
                        costs + "，但野外放新床会把重生点改到这张床，收床不保证恢复原来的重生点，"
                                + "要这么做需要明确意图，先走去已知的床");
            }
            return new RoundTripChoice(knownBed, true, knownSeconds, carriedSeconds, costs + "，就地放更快");
        }
        return new RoundTripChoice(knownBed, false, knownSeconds, carriedSeconds,
                costs + "，走过去睡不慢，照旧走去已知的床");
    }
}
