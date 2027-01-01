// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.approach;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import org.junit.jupiter.api.Test;
import static org.maiwithu.maicraft.behavior.approach.StandSpotsTestDoubles.REACH;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 站位判断：按能到、够得着、看得见、站得稳筛候选并排序；被拒的位置记着败在哪一项。 */
class StandSpotsTest {

    private final StubWorld world = new StubWorld();
    private final StubWalkCost walking = new StubWalkCost();
    private final StubGuarded guarded = new StubGuarded();

    private StandSpots.Ranking find(ApproachTarget target) {
        return StandSpots.find(target, REACH, world, walking, guarded);
    }

    @Test
    void 平地上围着目标找出一圈能用的站位并按代价排好序() {
        StandSpots.Ranking ranking = find(ApproachTarget.ofBlock(new BlockPos(3, 64, 0)));
        assertFalse(ranking.spots().isEmpty());
        // 排序：同一可达档里前面的代价不比后面的大，同代价的按格子位置排，保证顺序稳定；
        // 高出不止一跳的候选整档排在后面，不与同层的比代价（见塔顶候选的排序用例）。
        for (int i = 1; i < ranking.spots().size(); i++) {
            StandSpot previous = ranking.spots().get(i - 1);
            StandSpot following = ranking.spots().get(i);
            if (StandSpots.climbTier(previous.feet(), world.feet)
                    == StandSpots.climbTier(following.feet(), world.feet)) {
                assertTrue(previous.compareTo(following) <= 0);
            }
        }
        // 目标紧邻的位置应该出现：贴着方块才能对它动手。
        assertTrue(ranking.spots().stream().anyMatch(spot -> spot.feet().equals(new BlockPos(2, 64, 0))));
    }

    @Test
    void 高出不止一跳的塔顶候选排在同层候选之后() {
        // 高塔立在目标方块边上，角色在塔脚：塔身半腰的合格候选（脚下实心、头顶开阔、够得着高塔）
        // 按直线代价比几格外的同层候选便宜，但比角色高出一跳以上，要走过去常常没有梯级——
        // 可达档把它排到同层候选之后，不按代价抢在前面。
        world.feet = new BlockPos(3, 68, 0);
        ApproachTarget 高塔 = ApproachTarget.ofEntity(new AABB(3, 64, 0, 4, 80, 1));
        StandSpots.Ranking ranking = StandSpots.find(高塔, REACH, world, walking, guarded);
        BlockPos 塔身半腰 = new BlockPos(3, 70, 0);
        BlockPos 同层远格 = new BlockPos(6, 69, 0);
        assertTrue(ranking.spots().stream().anyMatch(spot -> spot.feet().equals(塔身半腰)),
                "塔身上脚位实心、头顶开阔，是合格候选");
        assertTrue(ranking.spots().stream().anyMatch(spot -> spot.feet().equals(同层远格)));
        assertEquals(1, StandSpots.climbTier(塔身半腰, world.feet), "塔身半腰比脚底高出两格，在要爬的档");
        assertEquals(0, StandSpots.climbTier(同层远格, world.feet));
        assertTrue(ranking.spots().indexOf(ranking.spots().stream()
                        .filter(spot -> spot.feet().equals(塔身半腰)).findFirst().orElseThrow())
                > ranking.spots().indexOf(ranking.spots().stream()
                        .filter(spot -> spot.feet().equals(同层远格)).findFirst().orElseThrow()),
                "要爬的候选排在同层候选之后，尽管它离脚底更近");
    }

    @Test
    void 整批砍只挑脚下不在蓝图声明范围里的高站位() {
        // 高处站位的整批止损只作用于脚下不在蓝图声明范围里的候选：盖房时脚下的墙和柱都在蓝图里，
        // 留着挨个试；同层与更低的候选无论在不在蓝图里都不砍。
        DeclaredCells 蓝图 = at -> at.getY() == 68;
        List<StandSpot> candidates = List.of(
                new StandSpot(new BlockPos(3, 69, 0), 5),   // 高一档，脚下在蓝图里：留着
                new StandSpot(new BlockPos(6, 69, 0), 6),   // 高一档，脚下也在蓝图里：留着
                new StandSpot(new BlockPos(9, 70, 0), 7),   // 高一档，脚下不在蓝图里：砍
                new StandSpot(new BlockPos(3, 64, 0), 1));  // 同层：不砍
        List<StandSpot> dropped = StandSpots.unclimbableRest(candidates, new BlockPos(0, 64, 0), 蓝图);
        assertEquals(List.of(new StandSpot(new BlockPos(9, 70, 0), 7)), dropped);
    }

    @Test
    void 崖边站位排在后面_旁边一侧是深落差的别处都站不了才站() {
        // 目标西边紧挨着的 (2, 64, 0) 是最便宜的站位，可它再往西一格是深落差：窄台、崖边上干活一脚踩空就摔，
        // 同一档里排到不挨着落差的站位后面；不剔除，别处都站不了时照样能站。
        world.deepDrops.add(new BlockPos(1, 64, 0));
        StandSpots.Ranking ranking = find(ApproachTarget.ofBlock(new BlockPos(3, 64, 0)));
        BlockPos 崖边 = new BlockPos(2, 64, 0);
        assertTrue(StandSpots.besideDeepDrop(崖边, world));
        assertFalse(StandSpots.besideDeepDrop(ranking.spots().getFirst().feet(), world), "头一个站位不挨着落差");
        assertTrue(ranking.spots().stream().anyMatch(spot -> spot.feet().equals(崖边)), "崖边的站位还在，只是排在后面");
    }

    @Test
    void 挑站位时每个站位的四面落差只数一次_不随排序比较次数翻倍() {
        int[] asked = {0};
        StubWorld counting = new StubWorld() {
            @Override public double dropBelow(BlockPos at) {
                asked[0]++;
                return super.dropBelow(at);
            }
        };
        StandSpots.Ranking ranking = StandSpots.find(ApproachTarget.ofBlock(new BlockPos(3, 64, 0)), REACH, counting,
                walking, guarded);
        int reviewed = ranking.spots().size() + ranking.rejected().size();
        assertTrue(ranking.spots().size() > 8, "站位要够多，排序才会比较很多次：" + ranking.spots().size());
        assertTrue(asked[0] <= reviewed + 4 * ranking.spots().size(),
                "核对每个候选数一次，排序前每个站位四面各数一次：实际数了 " + asked[0] + " 次");
    }

    @Test
    void 脚下悬空和头顶没空间的格子被拒() {
        world.noFloor.add(new BlockPos(2, 64, 0));
        world.lowCeiling.add(new BlockPos(2, 64, 1));
        StandSpots.Ranking ranking = find(ApproachTarget.ofBlock(new BlockPos(3, 64, 0)));
        assertEquals("脚下悬空", failureAt(ranking, new BlockPos(2, 64, 0)));
        assertEquals("头顶没空间", failureAt(ranking, new BlockPos(2, 64, 1)));
    }

    @Test
    void 深落差液体岩浆和受保护的格子都不站() {
        world.deepDrops.add(new BlockPos(2, 64, 0));
        world.fluids.add(new BlockPos(2, 64, 1));
        world.lavas.add(new BlockPos(2, 64, -1));
        guarded.add(new BlockPos(2, 63, 0));
        StandSpots.Ranking ranking = find(ApproachTarget.ofBlock(new BlockPos(3, 64, 0)));
        assertEquals("落差太深", failureAt(ranking, new BlockPos(2, 64, 0)));
        assertEquals("泡在液体里", failureAt(ranking, new BlockPos(2, 64, 1)));
        assertEquals("旁边有岩浆", failureAt(ranking, new BlockPos(2, 64, -1)));
        assertEquals("受保护", failureAt(ranking, new BlockPos(2, 63, 0)));
    }

    @Test
    void 超出方块交互距离的格子记为够不着() {
        // 交互距离几乎为零，目标块又不能站进去：所有候选不是够不着就是进不去。
        world.lowCeiling.add(new BlockPos(0, 64, 5));
        world.lowCeiling.add(new BlockPos(0, 63, 5));
        ReachRules 近视 = new ReachRules(0.3, 3.0, 3, 1.62);
        StandSpots.Ranking ranking = StandSpots.find(
                ApproachTarget.ofBlock(new BlockPos(0, 64, 5)), 近视, world, walking, guarded);
        assertTrue(ranking.spots().isEmpty());
        assertFalse(ranking.rejected().isEmpty());
        assertEquals("够不着", failureAt(ranking, new BlockPos(0, 64, 4)));
    }

    @Test
    void 够得着与看得见是两把尺_各自一票都不过不收() {
        // 距离尺先卡：交互距离缩到几乎为零、视线却通着（替身默认看得见），报的是"够不着"而不是"看不见"。
        ReachRules 近视 = new ReachRules(0.3, 3.0, 3, 1.62);
        StandSpots.Ranking 远但通视 = StandSpots.find(
                ApproachTarget.ofBlock(new BlockPos(3, 64, 0)), 近视, world, walking, guarded);
        assertEquals("够不着", failureAt(远但通视, new BlockPos(0, 64, 0)));
        // 射线尺再卡：距离在交互距离内、视线被墙挡住，报的是"看不见"。
        world.hidden = (eye, target) -> eye.x() < 1.5;
        StandSpots.Ranking 近但被挡 = find(ApproachTarget.ofBlock(new BlockPos(3, 64, 0)));
        assertEquals("看不见", failureAt(近但被挡, new BlockPos(0, 64, 0)));
    }

    @Test
    void 看得见机器但够不到落水格时换能倒水的站位() {
        ApproachTarget machine = ApproachTarget.ofBlock(new BlockPos(3, 64, 0));
        ApproachTarget pour = machine.requiringEffectSight((feet, eye) -> feet.getX() > 0);
        StandSpots.Ranking ranking = find(pour);
        assertEquals("看不见", failureAt(ranking, new BlockPos(0, 64, 0)));
        assertTrue(ranking.spots().stream().anyMatch(spot -> spot.feet().equals(new BlockPos(1, 64, 0))));
        assertEquals(Optional.of("看不见"), StandSpots.checkArrival(pour, REACH, world, guarded));
        assertEquals(Optional.empty(), StandSpots.checkArrival(machine, REACH, world, guarded));
    }

    @Test
    void 床按服务端距离分轴卡() {
        ApproachTarget bed = ApproachTarget.ofBed(new BlockPos(0, 60, 0));
        StandSpots.Ranking ranking = find(bed);
        // 横向差四格超出床距离档；横向差两格、高度差两格走到格子哪一边都在服务端允许的范围里。
        assertEquals("够不着", failureAt(ranking, new BlockPos(4, 60, 0)));
        assertTrue(ranking.spots().stream().anyMatch(spot -> spot.feet().equals(new BlockPos(2, 62, 0))));
        // 高度差三格超出床距离档；候选只在目标上下两格内找，直接核对站在那里行不行。
        world.feet = new BlockPos(0, 63, 0);
        assertEquals(Optional.of("够不着"), StandSpots.checkArrival(bed, REACH, world, guarded));
    }

    @Test
    void 人泡在水里不算到了床边_别的目标不沾这条() {
        // 实机夜宿：回站位带角色下水后反复沉浮。床边没有湿位的用途——
        // 载具的湿位是上船用的，躺床不沾：人还在水里就不算到位，先上岸。
        ApproachTarget bed = ApproachTarget.ofBed(new BlockPos(2, 60, 0));
        world.feet = new BlockPos(2, 60, 2);
        world.fluids.add(world.feet);
        assertEquals(Optional.of("泡在水里"), StandSpots.checkArrival(bed, REACH, world, guarded));
        // 同样的位置对普通方块目标不生效：那类目标该不该沾水由各自的现场判断，不在床边这一条里。
        ApproachTarget block = ApproachTarget.ofBlock(new BlockPos(2, 61, 0));
        assertEquals(Optional.empty(), StandSpots.checkArrival(block, REACH, world, guarded));
    }

    @Test
    void 离床三格的那一圈不当候选_走进去停在外沿就点不着床() {
        // 实机 10-15：从远处走来，站进离床三格的那一格就停在进格子那一侧的边上，离床底面中心三格多，
        // 点床被原版以"床太远了"拒绝。挑候选时这一圈不要，横向两格以内的才要。
        ApproachTarget bed = ApproachTarget.ofBed(new BlockPos(0, 60, 0));
        StandSpots.Ranking ranking = find(bed);
        assertEquals("够不着", failureAt(ranking, new BlockPos(3, 60, 0)));
        assertEquals("够不着", failureAt(ranking, new BlockPos(0, 60, -3)));
        assertTrue(ranking.spots().stream().anyMatch(spot -> spot.feet().equals(new BlockPos(2, 60, 2))));
    }

    @Test
    void 已经站着时按人的精确位置核对床距() {
        ApproachTarget bed = ApproachTarget.ofBed(new BlockPos(0, 60, 0));
        world.feet = new BlockPos(3, 60, 0);
        // 站在离床三格那一格靠床的一边：离床底面中心 2.8 格，原版让睡。
        world.position = new Vec3(3.3, 60, 0.5);
        assertEquals(Optional.empty(), StandSpots.checkArrival(bed, REACH, world, guarded));
        // 同一格靠外的一边：离床底面中心 3.4 格，原版说床太远了，这里也不能当成到了。
        world.position = new Vec3(3.9, 60, 0.5);
        assertEquals(Optional.of("够不着"), StandSpots.checkArrival(bed, REACH, world, guarded));
    }

    @Test
    void 实体按实体交互距离卡() {
        ApproachTarget entity = ApproachTarget.ofEntity(new AABB(4, 64, 0, 5, 66, 1));
        StandSpots.Ranking ranking = StandSpots.find(entity, REACH, world, walking, guarded);
        // 平地上围着实体的一圈都在三格实体距离内，找得到能用的站位，先走代价最小的。
        assertFalse(ranking.spots().isEmpty());
        assertEquals(1.0, ranking.spots().getFirst().walkCost());
        // 离实体十格的角色：实体距离够不够与角色站多远无关，但代价排序让它先走身边的候选。
        world.feet = new BlockPos(14, 64, 0);
        StandSpots.Ranking far = StandSpots.find(entity, REACH, world, walking, guarded);
        assertFalse(far.spots().isEmpty());
        assertEquals(7.0, far.spots().getFirst().walkCost());
        // 实体距离收得极紧时一个候选都留不下；把身体能探进实体的三格头顶封住，免得替身里站进实体。
        world.lowCeiling.add(new BlockPos(4, 62, 0));
        world.lowCeiling.add(new BlockPos(4, 63, 0));
        world.lowCeiling.add(new BlockPos(4, 64, 0));
        ReachRules 贴脸 = new ReachRules(4.5, 0.4, 3, 1.62);
        assertTrue(StandSpots.find(entity, 贴脸, world, walking, guarded).spots().isEmpty());
    }

    @Test
    void 射线被挡住的格子记为看不见() {
        // 半边天被墙挡住：眼睛在挡板西侧的候选都看不见。
        world.hidden = (eye, target) -> eye.x() < 1.5;
        StandSpots.Ranking ranking = find(ApproachTarget.ofBlock(new BlockPos(3, 64, 0)));
        assertEquals("看不见", failureAt(ranking, new BlockPos(0, 64, 0)));
        assertTrue(ranking.spots().stream().allMatch(spot -> spot.feet().getX() >= 1));
    }

    @Test
    void 写告示牌时正面那一侧的候选留下背面的记为背面() {
        // 面朝南的告示牌（原版水平朝向角 0，南边是正面）：正面的候选留下，正对背面的按"背面"拒掉。
        ApproachTarget sign = ApproachTarget.onFrontSideOf(new BlockPos(3, 64, 0), 0.0);
        StandSpots.Ranking ranking = find(sign);
        assertTrue(ranking.spots().stream().anyMatch(spot -> spot.feet().equals(new BlockPos(3, 64, 1))));
        assertEquals("背面", failureAt(ranking, new BlockPos(3, 64, -1)));
        // 斜着放的告示牌按原版同一个方位角式子判：朝向角 45 时西南是正面，东北那一侧是背面。
        StandSpots.Ranking tilted = find(ApproachTarget.onFrontSideOf(new BlockPos(3, 64, 0), 45.0));
        assertTrue(tilted.spots().stream().anyMatch(spot -> spot.feet().equals(new BlockPos(4, 64, 4))));
        assertEquals("背面", failureAt(tilted, new BlockPos(1, 64, -3)));
        // 人已经站在背面时到点核对也不过：报"背面"，由靠近动作换到正面那一侧的站位。
        world.feet = new BlockPos(3, 64, -1);
        assertEquals(Optional.of("背面"), StandSpots.checkArrival(sign, REACH, world, guarded));
    }

    @Test
    void 寻路回答走不过去的格子记为到不了() {
        walking.unreachable.add(new BlockPos(2, 64, 0));
        StandSpots.Ranking ranking = find(ApproachTarget.ofBlock(new BlockPos(3, 64, 0)));
        assertEquals("到不了", failureAt(ranking, new BlockPos(2, 64, 0)));
    }

    @Test
    void 到了之后按服务端口径与手势核对() {
        ApproachTarget target = ApproachTarget.ofBlock(new BlockPos(3, 64, 0));
        assertEquals(Optional.empty(), StandSpots.checkArrival(target, REACH, world, guarded));
        // 离目标太远：够不着。
        world.feet = new BlockPos(20, 64, 0);
        assertEquals(Optional.of("够不着"), StandSpots.checkArrival(target, REACH, world, guarded));
        // 普通方块已经在挑站位阶段筛过视线：到达后被草叶、线缆细碎遮挡时不再判败换站位，交给直发包出手。
        world.feet = new BlockPos(2, 64, 0);
        world.hidden = (eye, t) -> true;
        assertEquals(Optional.empty(), StandSpots.checkArrival(target, REACH, world, guarded));
        // 桶舀倒水、装水瓶、水上放船这类在服务端按真实眼睛射线结算的目标：到达后被挡照旧报看不见。
        ApproachTarget bucketTarget = target.requiringSightOnArrival();
        assertEquals(Optional.of("看不见"), StandSpots.checkArrival(bucketTarget, REACH, world, guarded));
        // 还在跳跃中：没落地。
        world.hidden = (eye, t) -> false;
        world.grounded = false;
        assertEquals(Optional.of("还没落地"), StandSpots.checkArrival(target, REACH, world, guarded));
    }

    @Test
    void 往一格里扔只站正挨着它_出手点比盆沿高的地方() {
        // 工作盆在 (3,64,0)，盆沿在 13/16 格高：平地上站在它四邻能扔，斜对角太远、正上方会踩着它。
        StandSpots.Ranking ranking = find(ApproachTarget.forToss(new BlockPos(3, 64, 0), 13 / 16.0));
        List<BlockPos> feet = ranking.spots().stream().map(StandSpot::feet).toList();
        assertTrue(feet.containsAll(List.of(new BlockPos(2, 64, 0), new BlockPos(4, 64, 0),
                new BlockPos(3, 64, 1), new BlockPos(3, 64, -1))));
        assertTrue(feet.stream().allMatch(spot -> Math.abs(spot.getX() - 3) + Math.abs(spot.getZ()) == 1),
                "能用的站位都在正挨着它的四格（高低不论）");
        assertEquals("离得太远，扔不准", failureAt(ranking, new BlockPos(2, 64, 1)));
        assertEquals("站在它正上方", failureAt(ranking, new BlockPos(3, 65, 0)));
        assertEquals("比落点低，扔不进去", failureAt(ranking, new BlockPos(2, 63, 0)));
        assertEquals("比落点高太多，扔下去会偏", failureAt(ranking, new BlockPos(2, 67, 0)));
    }

    @Test
    void 骑载具时浅水站位可用且排在干站位之后() {
        // 船浮在水边：靠船一侧的一格泡着浅水（脚格进水、头一格在水面上、脚下有实地）。
        world.fluids.add(new BlockPos(4, 64, 3));
        world.fluids.add(new BlockPos(4, 64, 4));
        ApproachTarget boat = ApproachTarget.ofVehicle(new AABB(4, 64, 0, 5, 66, 1));
        StandSpots.Ranking ranking = find(boat);
        // 浅水位入选，和干位一起按代价排序；所有干位都排在所有湿位之前——先挑干的，干的不够才湿脚。
        assertFalse(ranking.spots().stream().noneMatch(spot -> world.fluids.contains(spot.feet())));
        int firstWet = -1;
        int lastDry = -1;
        for (int i = 0; i < ranking.spots().size(); i++) {
            if (world.fluids.contains(ranking.spots().get(i).feet())) {
                if (firstWet < 0) firstWet = i;
            } else {
                lastDry = i;
            }
        }
        assertTrue(firstWet < 0 || lastDry < 0 || lastDry < firstWet, "干位要排在湿位前面");
    }

    @Test
    void 岸边没有干位时踩进浅水也登得上去() {
        // 船周围整片浅水（水面在脚格、头一格在水面上、水底实地）：没有干位也挑得出登船站位，不用等船漂过来。
        for (int dx = -5; dx <= 5; dx++) {
            for (int dz = -5; dz <= 5; dz++) {
                for (int y = 60; y <= 68; y++) {
                    BlockPos cell = new BlockPos(4 + dx, y, dz);
                    // 水面那一格是浅水；其余高度的格子按头顶封住处理，替身里不另摆水的形状。
                    if (y == 64) world.fluids.add(cell);
                    else world.lowCeiling.add(cell);
                }
            }
        }
        ApproachTarget boat = ApproachTarget.ofVehicle(new AABB(4, 64, 0, 5, 66, 1));
        StandSpots.Ranking ranking = find(boat);
        assertFalse(ranking.spots().isEmpty(), "全是浅水也该有能站的位置");
        assertTrue(ranking.spots().stream().allMatch(spot -> world.fluids.contains(spot.feet())));
    }

    @Test
    void 载具点击位的漂浮位不因落脚粗筛被毙() {
        // 贴水面的漂浮位脚下没有实地、头顶也未必有两格空：这些是干位落脚的粗筛项，
        // 载具点击位在脚格泡水时只认流体读数，不再被它们整片提前毙掉（实机贴船 2 格 use 候选全拒的教训）。
        for (int dx = -1; dx <= 1; dx++) {
            world.fluids.add(new BlockPos(3 + dx, 64, 0));
            world.noFloor.add(new BlockPos(3 + dx, 64, 0));
            world.deepDrops.add(new BlockPos(3 + dx, 64, 0));
            world.lowCeiling.add(new BlockPos(3 + dx, 64, 0));
        }
        world.lowCeiling.add(new BlockPos(1, 64, 0));
        StandSpots.Ranking ranking = find(ApproachTarget.ofVehicle(new AABB(4, 64, 0, 5, 66, 1)));
        assertFalse(ranking.spots().stream().noneMatch(spot -> world.fluids.contains(spot.feet())),
                "头顶封住、脚下悬空的漂浮位照样能当载具点击位");
        // 干位粗筛不外溢：干地上头顶封住的格子照旧拒。
        assertEquals("头顶没空间", failureAt(ranking, new BlockPos(1, 64, 0)));
    }

    @Test
    void 头也会没进水的位置骑载具照样拒() {
        // 深水：脚格和头一格都泡在水里，湿脚的放行救不了它。
        world.fluids.add(new BlockPos(2, 64, 0));
        world.fluids.add(new BlockPos(2, 65, 0));
        ApproachTarget boat = ApproachTarget.ofVehicle(new AABB(4, 64, 0, 5, 66, 1));
        StandSpots.Ranking ranking = find(boat);
        assertEquals("泡在液体里", failureAt(ranking, new BlockPos(2, 64, 0)));
    }

    @Test
    void 船漂进深水时贴水面的漂浮位也登得上去() {
        // 湖心没有一寸干地：水面格脚格进水、头一格在水面上，脚下没有实地、下面深不见底。
        // 骑上去本来就离开水面，踩着水凑到船边点一下就走，这样的位置该放行。
        for (int dx = -5; dx <= 5; dx++) {
            for (int dz = -5; dz <= 5; dz++) {
                for (int y = 59; y <= 67; y++) {
                    BlockPos cell = new BlockPos(4 + dx, y, dz);
                    if (y == 64) {
                        // 水面那一格：脚下悬空、落差深不见底，头一格露在水面上。
                        world.fluids.add(cell);
                        world.noFloor.add(cell);
                        world.deepDrops.add(cell);
                    } else if (y < 64) {
                        // 水面以下：脚格和头一格都泡在水里。
                        world.fluids.add(cell);
                    } else {
                        // 水面上方的空气：没有实地可站。
                        world.noFloor.add(cell);
                    }
                }
            }
        }
        ApproachTarget boat = ApproachTarget.ofVehicle(new AABB(4, 64, 0, 5, 66, 1));
        StandSpots.Ranking ranking = find(boat);
        assertFalse(ranking.spots().isEmpty(), "湖心全水也该挑得出登船的位置");
        // 能用的全是贴水面的漂浮位；头会没进水的深水位照旧被拒。
        assertTrue(ranking.spots().stream().allMatch(spot -> world.fluids.contains(spot.feet())));
        assertEquals("泡在液体里", failureAt(ranking, new BlockPos(2, 63, 0)));
        assertEquals("脚下悬空", failureAt(ranking, new BlockPos(2, 65, 0)));
    }

    @Test
    void 骑载具踩着水漂在船边算到了() {
        // 到了之后的核对：人在贴水面的湿位漂着、还没落地，头露在水面上，够得着船就算到。
        world.grounded = false;
        world.feet = new BlockPos(2, 64, 0);
        world.fluids.add(world.feet);
        ApproachTarget boat = ApproachTarget.ofVehicle(new AABB(4, 64, 0, 5, 66, 1));
        assertEquals(Optional.empty(), StandSpots.checkArrival(boat, REACH, world, guarded));
        // 没有湿脚许可的目标（放箱这类）漂在水里照旧不算到：口子不外溢。
        assertEquals(Optional.of("还没落地"),
                StandSpots.checkArrival(ApproachTarget.ofBlock(new BlockPos(3, 64, 0)), REACH, world, guarded));
    }

    @Test
    void 没声明湿脚的目标浅水位照旧不站() {
        // 放箱、靠墙、施工这些目标没有湿脚的许可：脚格进水一票拒，口子不外溢。
        world.fluids.add(new BlockPos(2, 64, 1));
        StandSpots.Ranking ranking = find(ApproachTarget.ofBlock(new BlockPos(3, 64, 0)));
        assertEquals("泡在液体里", failureAt(ranking, new BlockPos(2, 64, 1)));
    }

    @Test
    void 往水里扔料时贴水面的湿位也能当站位_干位仍排在前() {
        // 实机 11-25 的教训：自然水塘贴着目标水格的四邻多半也是水，只挑干位会整片水塘连一个站位都挑不出。
        // 目标水格在 (3,64,0)，西邻 (2,64,0) 泡着浅水（头一格露在水面上）：往液体里扔的目标放它参选。
        world.fluids.add(new BlockPos(2, 64, 0));
        ApproachTarget water = ApproachTarget.forTossIntoFluid(new BlockPos(3, 64, 0), 0.9);
        StandSpots.Ranking ranking = find(water);
        assertTrue(ranking.spots().stream().anyMatch(spot -> spot.feet().equals(new BlockPos(2, 64, 0))),
                "头露在水面外的浅水位能当选位");
        // 岸边的干位与湿位都在，干位整组排在湿位前面：先挑干的，干的不够才湿脚。
        int firstWet = -1;
        int lastDry = -1;
        for (int i = 0; i < ranking.spots().size(); i++) {
            if (world.fluids.contains(ranking.spots().get(i).feet())) {
                if (firstWet < 0) firstWet = i;
            } else {
                lastDry = i;
            }
        }
        assertTrue(lastDry < 0 || firstWet < 0 || lastDry < firstWet, "干位要排在湿位前面");
        // 口子不外溢：往机器里扔料的目标（不声明进液体）泡水位照旧一票拒。
        assertEquals("泡在液体里", failureAt(find(ApproachTarget.forToss(new BlockPos(3, 64, 0), 13 / 16.0)),
                new BlockPos(2, 64, 0)));
    }

    @Test
    void 往水里扔料时头也会没进水的位置照旧拒_踩着水漂着算到了() {
        // 深水：脚格和头一格都泡在水里，湿脚的放行救不了它（生存安全）。
        world.fluids.add(new BlockPos(2, 64, 0));
        world.fluids.add(new BlockPos(2, 65, 0));
        StandSpots.Ranking ranking = find(ApproachTarget.forTossIntoFluid(new BlockPos(3, 64, 0), 0.9));
        assertEquals("泡在液体里", failureAt(ranking, new BlockPos(2, 64, 0)));
        // 到了之后的核对：人踩在贴水面的湿位漂着、还没落地，头露在水面上，扔得准就算到。
        world.fluids.remove(new BlockPos(2, 65, 0));
        world.feet = new BlockPos(2, 64, 0);
        world.grounded = false;
        assertEquals(Optional.empty(),
                StandSpots.checkArrival(ApproachTarget.forTossIntoFluid(new BlockPos(3, 64, 0), 0.9),
                        REACH, world, guarded));
        // 不声明进液体的抛投目标，漂在水里照旧不算到：口子不外溢。
        assertEquals(Optional.of("还没落地"),
                StandSpots.checkArrival(ApproachTarget.forToss(new BlockPos(3, 64, 0), 0.9), REACH, world, guarded));
    }

    @Test
    void 挑方块站位预留停步余量_无内缩站位时零余量兜底_到达复查对齐服务端余量() {
        ApproachTarget 目标块 = ApproachTarget.ofBlock(new BlockPos(5, 65, 0));
        // 平地上近处有大把站位：(0, 64, 0) 离方块边线正好 4.5 格，停在格子西沿就会超属性距离，预留 0.4 格内缩时不选它。
        StandSpots.Ranking ranking = StandSpots.find(目标块, REACH, world, walking, guarded);
        assertEquals("够不着", failureAt(ranking, new BlockPos(0, 64, 0)));
        assertTrue(ranking.spots().stream().anyMatch(spot -> spot.feet().equals(new BlockPos(1, 64, 0))),
                "内缩 0.4 格以内的站位照常入选");

        // 近处所有内缩站位都被封住（只剩 (0, 64, 0) 与更西侧能站）：退回零余量兜底，恰好 4.5 格的候选放行，再远仍拒。
        StubWorld 窄岸 = new StubWorld() {
            @Override public boolean solidFloor(BlockPos feet) {
                return feet.getX() <= 0 && feet.getY() == 64 && feet.getZ() == 0;
            }
        };
        StandSpots.Ranking fallback = StandSpots.find(目标块, REACH, 窄岸, walking, guarded);
        assertEquals(List.of(new StandSpot(new BlockPos(0, 64, 0), 0.0)), fallback.spots());

        // 到达复查对齐服务端放行口径：旧服务端（+1.0 格，严格小于 5.5）放行 4.5 格、拒 5.5 格；
        // 新服务端（+2.0 格，严格小于 6.5）放行停偏到 5.5 格的位置，满 6.5 格仍拒；要求真实视线的目标不加服务端余量。
        ReachRules 新服规则 = new ReachRules(4.5, 3.0, 3, 1.62, 2.0);
        world.feet = new BlockPos(0, 64, 0);
        assertEquals(Optional.empty(), StandSpots.checkArrival(目标块, REACH, world, guarded));
        world.feet = new BlockPos(-1, 64, 0);
        assertEquals(Optional.of("够不着"), StandSpots.checkArrival(目标块, REACH, world, guarded));
        assertEquals(Optional.empty(), StandSpots.checkArrival(目标块, 新服规则, world, guarded));
        assertEquals(Optional.of("够不着"),
                StandSpots.checkArrival(目标块.requiringSightOnArrival(), 新服规则, world, guarded));
        world.feet = new BlockPos(-2, 64, 0);
        assertEquals(Optional.of("够不着"), StandSpots.checkArrival(目标块, 新服规则, world, guarded));
    }

    @Test
    void 实体站位预留停步余量且零余量兜底守住精确边界() {
        ApproachTarget 压线 = ApproachTarget.ofEntity(new AABB(3.5, 64, 0, 4.5, 66, 1));
        // 近处有站位时，离实体包围盒正好 3.0 格的 (0, 64, 0) 因 0.4 格停步余量不选。
        assertEquals("够不着", failureAt(StandSpots.find(压线, REACH, world, walking, guarded),
                new BlockPos(0, 64, 0)));

        // 近处都被封死、只剩 (0, 64, 0) 可站时：零余量兜底放行恰好 3.0 格，挪远一丝（3.0001）照旧拒。
        StubWorld 孤台 = new StubWorld() {
            @Override public boolean solidFloor(BlockPos feet) {
                return feet.equals(new BlockPos(0, 64, 0));
            }
        };
        assertEquals(1, StandSpots.find(压线, REACH, 孤台, walking, guarded).spots().size());
        ApproachTarget 过线 = ApproachTarget.ofEntity(new AABB(3.5001, 64, 0, 4.5001, 66, 1));
        assertEquals("够不着", failureAt(StandSpots.find(过线, REACH, 孤台, walking, guarded),
                new BlockPos(0, 64, 0)));
    }

    @Test
    void 没加载的格子不进候选也不进被拒表() {
        // 既不能当站位、也不算"附近没有站位"的理由：静默跳过，不造一条假败因。
        world.unloaded.add(new BlockPos(2, 64, 0));
        StandSpots.Ranking ranking = find(ApproachTarget.ofBlock(new BlockPos(3, 64, 0)));
        assertTrue(ranking.spots().stream().noneMatch(spot -> spot.feet().equals(new BlockPos(2, 64, 0))));
        assertTrue(ranking.rejected().stream().noneMatch(spot -> spot.feet().equals(new BlockPos(2, 64, 0))));
    }

    @Test
    void 一格同时坏几项只记最先败的那一项() {
        // 脚下悬空、头顶没空间、落差深、泡水、旁边岩浆全占：顺序里最先的"脚下悬空"一条定案，不堆一串败因。
        BlockPos 坏格 = new BlockPos(2, 64, 0);
        world.noFloor.add(坏格);
        world.lowCeiling.add(坏格);
        world.deepDrops.add(坏格);
        world.fluids.add(坏格);
        world.lavas.add(坏格);
        StandSpots.Ranking ranking = find(ApproachTarget.ofBlock(new BlockPos(3, 64, 0)));
        assertEquals("脚下悬空", failureAt(ranking, 坏格));
    }

    @Test
    void 到达核对先报站的这格要挪开() {
        // 站着的这格本身要放东西或受保护：排在够不着、看不见之前，先挪开再谈别的。
        world.feet = new BlockPos(2, 64, 0);
        guarded.add(world.feet);
        assertEquals(Optional.of("站的这格要放东西或受保护，得挪开"),
                StandSpots.checkArrival(ApproachTarget.ofBlock(new BlockPos(3, 64, 0)), REACH, world, guarded));
        // 站的格受保护又够不着：还是先报挪开。
        world.feet = new BlockPos(20, 64, 0);
        guarded.add(world.feet);
        assertEquals(Optional.of("站的这格要放东西或受保护，得挪开"),
                StandSpots.checkArrival(ApproachTarget.ofBlock(new BlockPos(3, 64, 0)), REACH, world, guarded));
    }

    @Test
    void 湿位旁边有岩浆照样拒() {
        // 湿位岔路只放了落脚粗筛，岩浆这条活命线还在：贴水的载具点击位旁边有岩浆不站。
        world.fluids.add(new BlockPos(2, 64, 0));
        world.lavas.add(new BlockPos(2, 64, 0));
        StandSpots.Ranking ranking = find(ApproachTarget.ofVehicle(new AABB(4, 64, 0, 5, 66, 1)));
        assertEquals("旁边有岩浆", failureAt(ranking, new BlockPos(2, 64, 0)));
    }

    @Test
    void 要挖的那格下面落差恰好三格能就地挖_再深就看不见底() {
        BlockPos 目标格 = new BlockPos(3, 64, 0);
        StubWorld 三格坑 = new StubWorld() {
            @Override public double dropBelow(BlockPos at) { return 3.0; }
        };
        assertNull(StandSpots.underfootFailure(目标格, 三格坑), "落差 3 格摔不坏，可以原地挖");
        StubWorld 深坑 = new StubWorld() {
            @Override public double dropBelow(BlockPos at) { return 3.5; }
        };
        assertEquals("要挖的那格下面看不见底", StandSpots.underfootFailure(目标格, 深坑));
        // 正下方是岩浆：无论落差多少都不在它上面挖。
        StubWorld 岩浆底 = new StubWorld();
        岩浆底.lavaUnderneath.add(目标格.below());
        assertEquals("要挖的那格下面是岩浆", StandSpots.underfootFailure(目标格, 岩浆底));
    }

    @Test
    void 投水站位优先背离水格有两三格退路的方向_避开背后贴墙位() {
        // 水格在 (5, 64, 0)，角色脚在 (3, 65, 0)：西侧岸位 (4, 65, 0) 离角色最近，但西侧四周全是完整竖墙无退路，
        // 东侧岸位 (6, 65, 0) 稍远但向东有 3 格开阔退路——投掷站位应优先选有退路的东侧。
        BlockPos 水格 = new BlockPos(5, 64, 0);
        world.feet = new BlockPos(3, 65, 0);
        world.fluids.add(水格);
        // 用贯穿上下层的竖墙把西侧站位 (4, 65, 0) 的正后方与南北侧全部封死，并封住南北岸候选以便直接对比东西两侧。
        for (int y = 63; y <= 67; y++) {
            world.lowCeiling.add(new BlockPos(3, y, 0));
            world.lowCeiling.add(new BlockPos(4, y, 1));
            world.lowCeiling.add(new BlockPos(4, y, -1));
            world.lowCeiling.add(new BlockPos(5, y, 1));
            world.lowCeiling.add(new BlockPos(5, y, -1));
            if (y != 65) {
                world.lowCeiling.add(new BlockPos(4, y, 0));
                world.lowCeiling.add(new BlockPos(6, y, 0));
            }
        }
        StandSpots.Ranking ranking = find(ApproachTarget.forTossIntoFluid(水格, 0.9));
        assertFalse(ranking.spots().isEmpty());
        assertEquals(new BlockPos(6, 65, 0), ranking.spots().getFirst().feet(),
                "背离水格方向有 2–3 格退路的东侧站位应排在贴墙无退路的西侧之前：" + ranking.spots());
    }

    @Test
    void 整片水域无干岸只能踩湿位时_浅水脚踩实地优先于深水漂浮() {
        // 水格在 (5, 64, 0)，角色在西侧；所有岸边干位都没有实地，只剩西侧深水漂浮位 (4, 64, 0) 与东侧 1 格浅水位 (6, 64, 0)。
        BlockPos 水格 = new BlockPos(5, 64, 0);
        BlockPos 西侧深水 = new BlockPos(4, 64, 0);
        BlockPos 东侧浅水 = new BlockPos(6, 64, 0);
        StubWorld 水塘世界 = new StubWorld() {
            @Override public boolean solidFloor(BlockPos feet) {
                return feet.equals(东侧浅水);
            }

            @Override public boolean inFluid(BlockPos feet) {
                return feet.equals(水格) || feet.equals(西侧深水) || feet.equals(西侧深水.below())
                        || feet.equals(东侧浅水);
            }
        };
        水塘世界.feet = new BlockPos(3, 64, 0);
        StandSpots.Ranking ranking = StandSpots.find(ApproachTarget.forTossIntoFluid(水格, 0.9),
                REACH, 水塘世界, walking, guarded);
        assertEquals(2, ranking.spots().size(), "应筛出西侧深水与东侧浅水两个湿位：" + ranking.spots());
        assertEquals(东侧浅水, ranking.spots().getFirst().feet(),
                "即便西侧深水更近，也应优先站脚踩池底的 1 格浅水，避开需频繁换气的深水漂浮位");
    }

    private String failureAt(StandSpots.Ranking ranking, BlockPos feet) {
        List<RejectedSpot> matches = ranking.rejected().stream()
                .filter(spot -> spot.feet().equals(feet)).toList();
        assertEquals(1, matches.size(), "位置 " + feet + " 应该恰好在被拒表里出现一次");
        return matches.getFirst().failedItem();
    }
}
