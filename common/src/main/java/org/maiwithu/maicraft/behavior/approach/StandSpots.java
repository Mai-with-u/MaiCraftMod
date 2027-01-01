// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.approach;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.behavior.navigation.util.SpotScan;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.ToDoubleFunction;

/**
 * 站位判断：围着目标找能落脚的格子，按能到、够得着、看得见、站得稳四项筛，再按走过去的代价排好序。
 * 只站正面那一侧的目标（写告示牌）先按正背筛，背面那一侧的候选不进排序。
 * 要骑上去的载具目标声明允许湿脚：脚格泡水、头还在水面外的湿位照常参选，排在干站位之后，
 * 其余目标的泡水位置照旧一票拒。
 * 纯函数：所有世界事实都从只读视图问，所有距离数值都从够得着规则拿，这里只做计算，不动角色。
 *
 * <p>候选不过四项时不丢掉事实：每个被拒的位置带着败在哪一项记进结果，
 * 换站位用它交代试过什么，站位补救从"只差一点"的被拒位置里挑补救对象。
 */
public final class StandSpots {

    /** 脚下落差超过这么多格就不站：再深就是往下跳，不是走过去。类别：玩家常识。 */
    static final double MAX_DROP = 3.0;

    /**
     * 原地一跳最多上一格：候选脚位比角色此刻的脚底高出一格以上，就不是抬脚能到的。
     * 这样的候选多半在塔顶、屋顶这类结构顶面上——脚下实心、头顶开阔，四项检查全是合格的，
     * 真要走过去却常常没有梯级。类别：玩家常识（跳跃高度）。
     */
    static final int MAX_STEP_UP = 1;

    /** 围着目标扫候选站位的水平半径（格）：盖住交互距离属性被装备撑大后的范围。 */
    private static final int SCAN_RADIUS = 5;

    /**
     * 交给内核盒扫的竖直半径：候选带比目标低五格（眼睛比脚高一格半，低于目标五格的脚位
     * 仍可能够到天花板上的矿）、高三格（站在高处往下够坑里的东西），带不对称——
     * 把扫描中心比目标沉一格，上下各看四格恰好盖住整条带。
     * 类别：游戏事实（眼高与方块触及距离）。
     */
    private static final int SCAN_VERTICAL_REACH = 4;

    /** 床距离的高度差上限：服务端对床横向卡三格、高度只允许差两格。类别：游戏事实。 */
    private static final int BED_VERTICAL_LIMIT = 2;

    /**
     * 挑床边的候选站位时横向要留的余量（格）：走到站位只保证站进那一格，人常停在进格子那一侧的边上，
     * 离床最远能比格子中心多出半格；原版按人的精确位置量床距，离床三格的那一圈停在外沿就"床太远了"。
     * 所以候选只挑横向两格以内的格子，走到哪一边都够得着。类别：游戏事实（原版床距按精确位置量）。
     */
    private static final double BED_CELL_SLACK = 0.5;

    /**
     * 挑方块与实体的候选站位时预留的停步内缩余量（格）：走到站位只保证身体进到那一格里，
     * 脚步常停在进格子那一侧的边沿，离目标能比格子中心远出小半格；先内缩 0.4 格挑站位，
     * 只有周围一个带余量的站位都没有时才退回零余量兜底。类别：玩家常识（停步位置偏差）。
     */
    static final double STOP_SLACK = 0.4;

    /** 原版 Q 丢出的东西从眼睛下方这么多格出手。类别：游戏事实。 */
    private static final double TOSS_RELEASE_DROP = 0.3;

    /**
     * 往一格里扔东西时，出手点至少比接住东西的地方高这么多格：再低东西飞平了，撞上那一格的侧面。
     * 高出三格以上，竖直方向的随机偏差在下落途中放大，落点散出那一格。类别：游戏事实（丢出物的抛物线）。
     */
    private static final double TOSS_MIN_RISE = 0.2;
    private static final double TOSS_MAX_RISE = 3.0;

    /**
     * 往一格里扔东西时，眼睛离那一格中心的水平距离：只站正挨着它的那四格（一格远）。
     * 斜对角或再远一格，丢出物竖直方向的随机偏差会让落点散出那一格；站在它正上方也不行，锯会割脚。
     * 类别：游戏事实（丢出物的抛物线与随机偏差）。
     */
    private static final double TOSS_MIN_FLAT = 0.5;
    private static final double TOSS_MAX_FLAT = 1.1;

    /** 一次站位搜索的结果：能用的排好序，被拒的带着失败项。 */
    public record Ranking(List<StandSpot> spots, List<RejectedSpot> rejected) {
    }

    private StandSpots() {}

    /**
     * 找目标周围的候选站位。顺序按走过去的代价从小到大，没有代价信息（寻路没接上）时按远近排。
     * 没加载的格子直接跳过：既不能站，也不算"附近没有站位"的理由。
     */
    public static Ranking find(ApproachTarget target, ReachRules reach,
                               ApproachWorldView world, WalkCost walking, ProtectedCells guarded) {
        return find(target, reach, world, walking, guarded, null);
    }

    /** 同安全档内可按领域给出的历史评分重排；评分未知的候选留在档内原位置之后，不跨安全档。 */
    public static Ranking find(ApproachTarget target, ReachRules reach,
                               ApproachWorldView world, WalkCost walking, ProtectedCells guarded,
                               ToDoubleFunction<StandSpot> preference) {
        List<StandSpot> spots = new ArrayList<>();
        List<RejectedSpot> rejected = new ArrayList<>();
        BlockPos anchor = target.anchorBlock();
        BlockPos current = world.currentFeet();
        // 盒扫交给内核：中心比目标沉一格、竖直半径四格，恰好是低五格上三格的候选带；
        // 没加载的格子折进谓词里跳过，既不进候选也不进被拒表。
        List<BlockPos> candidates = SpotScan.collect(anchor.below(), SCAN_RADIUS, SCAN_VERTICAL_REACH,
                world::isLoaded);
        // 内核按先低层再水平扫，被拒表要按西到东、低到高、北到南的次序呈现——
        // 换站位补救从被拒表里按先后挑对象，次序是看得见的行为。原三层循环的先后
        // 就是格子坐标从西到东、从低到高、从北到南的次序，收齐后照这个次序排回去再逐格核对。
        candidates.sort(Comparator.<BlockPos>comparingInt(BlockPos::getX).thenComparingInt(BlockPos::getY)
                .thenComparingInt(BlockPos::getZ));
        // 先预留 0.4 格停步余量筛一遍，避开停在格子外沿就压线的边缘格；周围一个内缩站位都没有时，再退回零余量兜底。
        reviewAll(candidates, target, reach, STOP_SLACK, world, walking, guarded, current, spots, rejected);
        if (spots.isEmpty()) {
            rejected.clear();
            reviewAll(candidates, target, reach, 0.0, world, walking, guarded, current, spots, rejected);
        }
        spots.sort(null);
        // 声明允许湿脚的目标（骑上载具）：干站位排前面，浅水站位按代价排在所有干位之后——
        // 先挑干的，干的不够才湿脚。没有这个声明的目标候选里本来就不会有泡水的位置。
        if (target.wetFeetAllowed()) {
            List<StandSpot> dry = new ArrayList<>(spots.stream().filter(spot -> !world.inFluid(spot.feet())).toList());
            List<StandSpot> wet = new ArrayList<>(spots.stream().filter(spot -> world.inFluid(spot.feet())).toList());
            dry.sort(null);
            wet.sort(null);
            spots.clear();
            spots.addAll(dry);
            spots.addAll(wet);
        }
        // 可达性口径收尾：比角色此刻脚底高出一跳以上的候选排到同层与更低的之后。
        // 稳定排序，同档之内保持代价顺序；不剔除——有楼梯、能垫脚时它们照样能到，只是不先试。
        // 声明允许湿脚的目标按干、湿两组各排各的：干位整组在湿位前面的规矩不变；湿位组内优先脚踩池底的浅水位，避开深水。
        // 投掷目标在同档内再优先挑背离目标方向有 2–3 格退路的站位，防止扔完退不开把料吸回包里。
        if (target.wetFeetAllowed()) {
            int firstWet = 0;
            while (firstWet < spots.size() && !world.inFluid(spots.get(firstWet).feet())) {
                firstWet++;
            }
            orderByReachability(spots.subList(0, firstWet), current, target, world, false, preference);
            orderByReachability(spots.subList(firstWet, spots.size()), current, target, world, true, preference);
        } else {
            orderByReachability(spots, current, target, world, false, preference);
        }
        return new Ranking(spots, rejected);
    }

    /**
     * 把候选按可达档排好（稳定，档内保持代价顺序）：要爬的整档挪到与角色同层或更低的之后；
     * 同一档里旁边一侧是深落差的（崖边、窄台）挪到后面，尽量不站在边沿上干活，别处都站不了才站；
     * 湿位组内优先浅水（脚踩实地）避开深水漂浮；投掷目标优先背离目标方向有 2–3 格可走退路的站位。
     */
    private static void orderByReachability(List<StandSpot> spots, BlockPos currentFeet, ApproachTarget target,
                                            ApproachWorldView world, boolean wetGroup,
                                            ToDoubleFunction<StandSpot> preference) {
        // 崖边、浅水与投掷退路在排序前各算一次记下：比较时不再每比一对就重复查四面。
        Map<BlockPos, Integer> edge = new HashMap<>();
        Map<BlockPos, Integer> deepWater = wetGroup ? new HashMap<>() : null;
        Map<BlockPos, Integer> retreat = target.kind() == InteractionKind.TOSS ? new HashMap<>() : null;
        for (StandSpot spot : spots) {
            BlockPos feet = spot.feet();
            edge.computeIfAbsent(feet, at -> besideDeepDrop(at, world) ? 1 : 0);
            if (deepWater != null) {
                deepWater.computeIfAbsent(feet, at -> deepWaterTier(at, world));
            }
            if (retreat != null) {
                retreat.computeIfAbsent(feet, at -> tossRetreatTier(at, target.anchorBlock(), world));
            }
        }
        Comparator<StandSpot> order = Comparator.comparingInt(spot -> climbTier(spot.feet(), currentFeet));
        if (deepWater != null) {
            order = Comparator.<StandSpot>comparingInt(spot -> deepWater.get(spot.feet())).thenComparing(order);
        }
        order = order.thenComparingInt(spot -> edge.get(spot.feet()));
        if (retreat != null) {
            order = order.thenComparingInt(spot -> retreat.get(spot.feet()));
        }
        if (preference != null) {
            boolean comparable = true;
            for (StandSpot spot : spots) {
                if (Double.isNaN(preference.applyAsDouble(spot))) {
                    comparable = false;
                    break;
                }
            }
            if (comparable) order = order.thenComparingDouble(preference);
        }
        spots.sort(order);
    }

    /** 湿位深浅档：脚下非液体且有实心底是 0 档浅水，脚下仍是水或悬空漂浮是 1 档深水（需要频繁换气）。 */
    static int deepWaterTier(BlockPos feet, ApproachWorldView world) {
        return !world.inFluid(feet.below()) && world.solidFloor(feet) ? 0 : 1;
    }

    /**
     * 投掷站位退路档：0 档为背离目标方向连续有至少 2 格可走退路（3 格最佳），
     * 1 档为正后方受阻但左右侧向有至少 2 格可走退路，2 档为四周退路不足 2 格。
     */
    static int tossRetreatTier(BlockPos feet, BlockPos targetCell, ApproachWorldView world) {
        Direction away = horizontalAway(feet, targetCell);
        if (away == null) return 2;
        if (retreatWalkableSteps(feet, away, world) >= 2) return 0;
        if (retreatWalkableSteps(feet, away.getClockWise(), world) >= 2
                || retreatWalkableSteps(feet, away.getCounterClockWise(), world) >= 2) {
            return 1;
        }
        return 2;
    }

    private static Direction horizontalAway(BlockPos feet, BlockPos targetCell) {
        int dx = feet.getX() - targetCell.getX();
        int dz = feet.getZ() - targetCell.getZ();
        if (dx == 0 && dz == 0) return null;
        if (Math.abs(dx) >= Math.abs(dz)) return dx > 0 ? Direction.EAST : Direction.WEST;
        return dz > 0 ? Direction.SOUTH : Direction.NORTH;
    }

    // 沿指定水平方向检查能否连续走出最多 3 格退路（支持同层或上下 1 格台阶），避开墙体、深落差、岩浆与深水。
    private static int retreatWalkableSteps(BlockPos start, Direction dir, ApproachWorldView world) {
        BlockPos cursor = start;
        int steps = 0;
        for (int i = 0; i < 3; i++) {
            BlockPos next = nextRetreatCell(cursor, dir, world);
            if (next == null) break;
            cursor = next;
            steps++;
        }
        return steps;
    }

    private static BlockPos nextRetreatCell(BlockPos from, Direction dir, ApproachWorldView world) {
        BlockPos flat = from.relative(dir);
        if (retreatStandable(flat, world)) return flat;
        BlockPos up = flat.above();
        // 迈上一格台阶前须确认起跳格头顶有足够净空（避免顶头跳不上去）。
        if (world.isLoaded(from.above()) && world.headroom(from.above()) && retreatStandable(up, world)) return up;
        BlockPos down = flat.below();
        if (world.isLoaded(flat) && world.headroom(flat) && retreatStandable(down, world)) return down;
        return null;
    }

    private static boolean retreatStandable(BlockPos feet, ApproachWorldView world) {
        return world.isLoaded(feet) && world.solidFloor(feet) && world.headroom(feet)
                && world.dropBelow(feet) <= MAX_DROP && !world.inFluid(feet) && !world.lavaBeside(feet);
    }

    /** 旁边一侧空着、往下三格以上没有落脚面就算深落差：站在那儿干活，一脚踩空就摔得掉血。 */
    static final double DEEP_DROP = 3.0;

    // 站位四面里有没有一面是深落差：那一格空着（脚和头都没有碰撞），往下三格以上才有落脚面。没加载的不算。
    static boolean besideDeepDrop(BlockPos feet, ApproachWorldView world) {
        for (Direction side : Direction.Plane.HORIZONTAL) {
            BlockPos next = feet.relative(side);
            if (world.isLoaded(next) && world.headroom(next) && world.dropBelow(next) >= DEEP_DROP) return true;
        }
        return false;
    }

    /**
     * 候选的可达档：与角色同层、更低或只高一跳是 0 档，再往上要爬的是 1 档；角色位置未知时都在 0 档。
     * 档用于排序（要爬的整档排到同层与更低的之后），也用于高处站位的整批止损（{@link #unclimbableRest}）：
     * 脚下不在这次蓝图声明范围里的高档站位走不通一个就整批砍；档本身不否决候选，走不走得到最终由真的走路结算。
     */
    static int climbTier(BlockPos feet, BlockPos currentFeet) {
        return currentFeet != null && feet.getY() - currentFeet.getY() > MAX_STEP_UP ? 1 : 0;
    }

    /**
     * 该整批砍的其余候选：比角色脚底高出一跳以上、且脚下那一格不在这次蓝图声明范围里的站位。
     * 盖房时高处站位的脚下就是刚砌的墙、柱、地板，都在蓝图里——第一个没走通不代表其余也爬不上去，
     * 留着挨个试，试到候选用尽照常进补救；塔顶、屋顶这类脚下与这次要砌的东西无关的封闭顶面照旧砍
     * （夜宿回站位在一座塔顶的站位间反复走近，整夜占着身体）。纯函数：只看候选与声明范围，不读世界。
     */
    static List<StandSpot> unclimbableRest(Collection<StandSpot> candidates, BlockPos currentFeet,
                                           DeclaredCells declared) {
        List<StandSpot> dropped = new ArrayList<>();
        for (StandSpot spot : candidates) {
            if (climbTier(spot.feet(), currentFeet) > 0 && !declared.contains(spot.feet().below())) {
                dropped.add(spot);
            }
        }
        return dropped;
    }

    /**
     * 到了站位之后的核对：角色站在挑好的站位上，按服务端实际放行口径核对够不够得着、落没落地。
     * 普通方块与实体交互在挑站位时已经筛过视线，到达后交给直发包提交，不再因细碎前景遮挡判败换站位；
     * 桶舀水倒水、水面上放船、装水瓶、刷子与抛投目标在服务端按真实射线或抛物线结算，照旧核对原触及距离与视线。
     */
    public static Optional<String> checkArrival(ApproachTarget target, ReachRules reach,
                                                ApproachWorldView world, ProtectedCells guarded) {
        return checkArrival(target, reach, world, guarded, false);
    }

    /**
     * 到了站位之后的核对；{@code mayStandOnTarget} 为真时允许站在要挖的那格上（就地挖的兜底用，
     * 那时下面是实地或摔不坏才放行）。其余判断与公开重载一致。
     */
    static Optional<String> checkArrival(ApproachTarget target, ReachRules reach,
                                         ApproachWorldView world, ProtectedCells guarded,
                                         boolean mayStandOnTarget) {
        boolean strictSight = target.requiresSightOnArrival();
        double padding = strictSight ? 0.0 : reach.serverPadding();
        return verifyStanding(target, reach, world, guarded, mayStandOnTarget, padding, strictSight);
    }

    /**
     * 还没动步时的原地核对：角色站在出发点没挑过站位，按无额外余量的属性距离和畅通视线严进——
     * 原地本来就看得见、够得着才一步不走，隔着墙或离得远就去挑看得见的站位，免得隔墙伸手穿帮。
     */
    static Optional<String> checkStandingHere(ApproachTarget target, ReachRules reach,
                                              ApproachWorldView world, ProtectedCells guarded) {
        return verifyStanding(target, reach, world, guarded, false, 0.0, true);
    }

    /**
     * 站位补救挖完遮挡后的核对：补救本来就是去挖通挡在视线上的方块，视线得真通了才算救成，
     * 免得没挖穿墙就在墙外硬点；距离按到达口径放行。
     */
    static Optional<String> checkAfterRescue(ApproachTarget target, ReachRules reach,
                                             ApproachWorldView world, ProtectedCells guarded) {
        double padding = target.requiresSightOnArrival() ? 0.0 : reach.serverPadding();
        return verifyStanding(target, reach, world, guarded, false, padding, true);
    }

    private static Optional<String> verifyStanding(ApproachTarget target, ReachRules reach,
                                                   ApproachWorldView world, ProtectedCells guarded,
                                                   boolean mayStandOnTarget, double serverPadding,
                                                   boolean requireSight) {
        BlockPos feet = world.currentFeet();
        // 骑载具踩着水凑到船边算到了：人在贴水面的湿位漂着、头还在水面外时不要求落地，
        // 落地这一项只有站在干地上的目标才核对（与挑站位共用的同一条判据，见 floatingForVehicle）。
        if (!world.onGround() && !floatingForVehicle(target, world, feet)) return Optional.of("还没落地");
        // 床边没有湿位的用途：人还泡在水里就不算到了床边，先上岸再点——挑站位时水里的格子
        // 本来就当不了床边的站位（载具的湿位是上船用的，水下挖矿是就地动手的特例，躺床不沾）。
        if (target.kind() == InteractionKind.BED && world.inFluid(feet)) return Optional.of("泡在水里");
        // 站的这格不能站（要往这里放东西、或受保护）：先挪开。实机让它就地放工作台，人站在要放的那格里，
        // 原版放不下去，原地试了八千多次。
        if (guarded.contains(feet)) return Optional.of("站的这格要放东西或受保护，得挪开");
        // 写告示牌这类只站正面的目标，人已经站在背面时先报背面：在这里点下去编辑的是背面那一面。
        String behind = sideFailure(feet, target);
        if (behind != null) return Optional.of(behind);
        // 已经站在这里：床距按人此刻的精确位置量，不留余量；方块与实体按本次核对允许的服务端余量判。
        String reachFailure = reachFailure(target, reach, world.currentPosition(), 0.0, serverPadding,
                serverPadding > 0.0, world.currentEye());
        if (reachFailure != null) return Optional.of(reachFailure);
        if (requireSight && !target.visibleFrom(world, feet, world.currentEye())) return Optional.of("看不见");
        // 要挖的那格正好踩在脚下：先看一眼下面，岩浆或看不见底的洞不在这里动手，换旁边一格。
        if (target.removesBlock() && !mayStandOnTarget) {
            String under = standingOnTargetFailure(feet, target, world);
            if (under != null) return Optional.of(under);
        }
        return Optional.empty();
    }

    /**
     * 人正好踩在要挖的那格上时的下看判断：下面是岩浆或看不见底的洞，就不站在这里挖（返回败项）；
     * 下面是实地、或掉下去摔不坏，原地挖。非站在目标上时返回 null。
     */
    static String standingOnTargetFailure(BlockPos feet, ApproachTarget target, ApproachWorldView world) {
        if (!target.removesBlock() || !feet.below().equals(target.block())) return null;
        return underfootFailure(target.block(), world);
    }

    /**
     * 要挖的那格下面是什么的结论：岩浆掉进去就是死，看不见底的洞摔不死也爬不上来，
     * 这两种都不在它上面挖；实地或落差不超过 {@link #MAX_DROP} 的坑摔不坏，原地挖。
     */
    static String underfootFailure(BlockPos targetCell, ApproachWorldView world) {
        if (world.lavaUnder(targetCell)) return "要挖的那格下面是岩浆";
        if (world.dropBelow(targetCell) > MAX_DROP) return "要挖的那格下面看不见底";
        return null;
    }

    private static void reviewAll(List<BlockPos> candidates, ApproachTarget target, ReachRules reach,
                                  double stopSlack, ApproachWorldView world, WalkCost walking,
                                  ProtectedCells guarded, BlockPos current,
                                  List<StandSpot> spots, List<RejectedSpot> rejected) {
        for (BlockPos feet : candidates) {
            review(feet, target, reach, stopSlack, world, walking, guarded, current, spots, rejected);
        }
    }

    /** 一个候选位置过一遍四项检查；过得去就带着代价进候选表，过不去就带着失败项进被拒表。 */
    private static void review(BlockPos feet, ApproachTarget target, ReachRules reach, double stopSlack,
                               ApproachWorldView world, WalkCost walking, ProtectedCells guarded,
                               BlockPos current, List<StandSpot> spots, List<RejectedSpot> rejected) {
        String steady = steadyFailure(feet, target, world, guarded);
        if (steady != null) {
            rejected.add(new RejectedSpot(feet, steady));
            return;
        }
        // 候选正好踩在要挖的那格上：先看一眼下面，岩浆或看不见底的洞不当站位，免得挖穿脚下掉进去。
        String underfoot = standingOnTargetFailure(feet, target, world);
        if (underfoot != null) {
            rejected.add(new RejectedSpot(feet, underfoot));
            return;
        }
        // 只站正面的目标（写告示牌）先按正背筛：背面那一侧的位置连距离与视线都不用看。
        String behind = sideFailure(feet, target);
        if (behind != null) {
            rejected.add(new RejectedSpot(feet, behind));
            return;
        }
        Vec3 eye = new Vec3(feet.getX() + 0.5, feet.getY() + reach.eyeHeight(), feet.getZ() + 0.5);
        // 还没走过去：按格子中心估，方块与实体扣掉停步内缩余量，床距留出"停在格子哪一边都够得着"的余量。
        // 够得着（距离尺）与看得见（射线尺）是两把各自的尺：距离尺只量眼睛到目标边缘的直线距离，
        // 射线尺量沿视线真的能点中目标的可点面；一个站位要两把尺都过才收，只过距离尺的站位
        // 可见的那一面可能在够不着的地方，出手时会报"被挡住"。
        String tooFar = reachFailure(target, reach, Vec3.atBottomCenterOf(feet), BED_CELL_SLACK, -stopSlack,
                false, eye);
        if (tooFar != null) {
            rejected.add(new RejectedSpot(feet, tooFar));
            return;
        }
        if (!target.visibleFrom(world, feet, eye)) {
            rejected.add(new RejectedSpot(feet, "看不见"));
            return;
        }
        OptionalDouble cost = walking.from(current, feet);
        // 寻路没接上或走不过去都记成"到不了"；有代价的按代价排，没有的按远近排到末尾。
        if (cost.isEmpty()) {
            rejected.add(new RejectedSpot(feet, "到不了"));
            return;
        }
        spots.add(new StandSpot(feet, cost.getAsDouble()));
    }

    /**
     * 站得稳检查：普通落脚位按脚下实心、头顶两格空、落差不大、不在液体里、旁边没岩浆、不踩受保护的格子筛。
     * 声明允许湿脚的目标（骑上载具）另走一条湿位岔路：脚格泡水的候选只问一条活命底线——
     * 头那一格还在水面外。脚下没有实地、头顶没有两格空、落差多深，都不再是这里的否决项：
     * 骑上去本来就离开水面，人踩着水凑到船边点一下就走，能不能点到船由后面的够得着、
     * 看得见决定，到了之后还有核对兜底。这些粗筛项曾把贴水面的漂浮位提前整片毙掉
     * （实机贴船 2 格 use 仍报候选全拒，被拒理由里只剩"泡在液体里"，轮不到载具判据），
     * 所以湿位岔路只认流体读数这一条事实——两轮实机的被拒计数证明它读得准。
     * 头也会没进水的深水位照旧按"泡在液体里"拒（生存安全）。
     * 头那一格进没进水问的还是 {@link ApproachWorldView#inFluid} 这一条事实，只是换个格子问，不添新的世界读数。
     */
    private static String steadyFailure(BlockPos feet, ApproachTarget target, ApproachWorldView world,
                                        ProtectedCells guarded) {
        if (guarded.contains(feet)) return "受保护";
        // 载具点击位的湿位岔路：脚格进水就按漂浮位裁，不再走干位的落脚粗筛。
        if (target.wetFeetAllowed() && world.inFluid(feet)) {
            if (world.inFluid(feet.above())) return "泡在液体里";
            return world.lavaBeside(feet) ? "旁边有岩浆" : null;
        }
        if (!world.solidFloor(feet)) return "脚下悬空";
        if (!world.headroom(feet)) return "头顶没空间";
        if (world.dropBelow(feet) > MAX_DROP) return "落差太深";
        // 走到这里脚格必然不在液体里：声明湿脚的目标已在岔路里裁过，其余目标泡水照旧一票拒。
        if (world.inFluid(feet)) return "泡在液体里";
        if (world.lavaBeside(feet)) return "旁边有岩浆";
        return null;
    }

    /**
     * 载具的贴水面湿位：脚格泡在水里、头那一格还在水面外。挑站位与到了之后的核对共用这一条判据，
     * 骑上载具本来就要求角色到达"能点中船"的位置而不是能落脚的位置，踩着水凑到船边算到了。
     */
    private static boolean floatingForVehicle(ApproachTarget target, ApproachWorldView world, BlockPos feet) {
        return target.wetFeetAllowed() && feet != null && world.inFluid(feet) && !world.inFluid(feet.above());
    }

    /**
     * 只站正面那一侧的目标（写告示牌）：站位不在正面那一侧时拒为"背面"，没有这个约束的目标都算正面。
     * 判断和原版决定"这次编辑正面还是背面"用同一个式子：站位中心相对告示牌中心的水平方位角，
     * 与正面朝向角相差不超过直角算正面，站到另一半平面点下去会落在告示牌背面。
     */
    private static String sideFailure(BlockPos feet, ApproachTarget target) {
        if (target.frontYaw() == null) return null;
        double offsetX = feet.getX() + 0.5 - (target.block().getX() + 0.5);
        double offsetZ = feet.getZ() + 0.5 - (target.block().getZ() + 0.5);
        float angleFromSign = (float) (Mth.atan2(offsetZ, offsetX) * 180.0F / Math.PI) - 90.0F;
        return Mth.degreesDifferenceAbs(target.frontYaw().floatValue(), angleFromSign) > 90.0F ? "背面" : null;
    }

    /**
     * 够得着检查：按交互种类取距离规则，返回失败项，够得着返回 null。
     *
     * @param standing   脚底的位置：已经站着就是精确位置，候选站位取格子底面中心
     * @param bedSlack   床距横向要留的余量：候选站位留出停在格子边上的半格，已经站着不留
     * @param rangeDelta 方块与实体距离的增减量：候选站位传负的停步内缩，到达复查传正的服务端放行余量
     * @param strictLess 是否按原版服务端 {@code distanceToSqr < maxRange^2} 的严格小于判边界
     */
    private static String reachFailure(ApproachTarget target, ReachRules reach, Vec3 standing, double bedSlack,
                                       double rangeDelta, boolean strictLess, Vec3 eye) {
        return switch (target.kind()) {
            // 方块与实体：从眼睛到目标边缘的直线距离与当次上限比；带服务端余量时对齐原版严格小于判断。
            case BLOCK -> outOfReach(target.bounds(), eye, Math.max(0.0, reach.blockRange() + rangeDelta), strictLess)
                    ? "够不着" : null;
            case ENTITY -> outOfReach(target.bounds(), eye, Math.max(0.0, reach.entityRange() + rangeDelta), strictLess)
                    ? "够不着" : null;
            // 床：服务端按床底面中心分轴卡距离，横向不超过床距离档，高度差不超过两格。
            case BED -> bedOutOfRange(standing, target.block(), reach.bedDistance() - bedSlack) ? "够不着" : null;
            // 往一格里扔：不看交互距离，看出手点比接住东西的地方高多少、离那一格多近。
            case TOSS -> tossFailure(target, eye);
        };
    }

    /**
     * 够得着的距离尺：眼睛到目标包围盒最近点的直线距离与上限比。
     * 与"看得见"的射线尺是两把各自的尺（射线尺在 {@code LiveApproachWorld.visibleFrom}，
     * 沿视线真的点中目标才过）；这里的距离尺回答"服务端的距离判断放不放行"。
     */
    private static boolean outOfReach(AABB bounds, Vec3 eye, double limit, boolean strictLess) {
        double distance = eye.distanceTo(nearestPoint(bounds, eye));
        return strictLess ? distance >= limit : distance > limit;
    }

    /** 往一格里扔东西的站位：出手点比接住东西的高度高一截又不太高，人站在那一格正旁边、不在它正上方。 */
    private static String tossFailure(ApproachTarget target, Vec3 eye) {
        double rise = eye.y - TOSS_RELEASE_DROP - target.bounds().minY;
        if (rise < TOSS_MIN_RISE) return "比落点低，扔不进去";
        if (rise > TOSS_MAX_RISE) return "比落点高太多，扔下去会偏";
        double flat = Math.hypot(eye.x - target.center().x, eye.z - target.center().z);
        if (flat < TOSS_MIN_FLAT) return "站在它正上方";
        if (flat > TOSS_MAX_FLAT) return "离得太远，扔不准";
        return null;
    }

    /**
     * 站在候选格上够不够得着：和挑站位时的判法一样，按格子中心估、床距留出停在格子边上的余量；
     * 站位补救挖进埋着的位置之前先问一句，够不着的位置挖开了也白挖。够得着返回 null。
     */
    static String reachFailureAt(BlockPos feet, ApproachTarget target, ReachRules reach) {
        Vec3 eye = new Vec3(feet.getX() + 0.5, feet.getY() + reach.eyeHeight(), feet.getZ() + 0.5);
        return reachFailure(target, reach, Vec3.atBottomCenterOf(feet), BED_CELL_SLACK, 0.0, false, eye);
    }

    /** 包围盒上离给定点最近的点：把点的三个坐标各自夹进盒子的范围。 */
    private static Vec3 nearestPoint(AABB box, Vec3 point) {
        return new Vec3(
                Math.clamp(point.x, box.minX, box.maxX),
                Math.clamp(point.y, box.minY, box.maxY),
                Math.clamp(point.z, box.minZ, box.maxZ));
    }

    // 原版量床距：人脚底的位置和床那一格的底面中心比，东西、南北各不超过横向上限，高度差不超过两格。
    private static boolean bedOutOfRange(Vec3 standing, BlockPos bed, double horizontalLimit) {
        Vec3 bottom = Vec3.atBottomCenterOf(bed);
        return Math.abs(standing.x - bottom.x) > horizontalLimit
                || Math.abs(standing.z - bottom.z) > horizontalLimit
                || Math.abs(standing.y - bottom.y) > BED_VERTICAL_LIMIT;
    }
}
