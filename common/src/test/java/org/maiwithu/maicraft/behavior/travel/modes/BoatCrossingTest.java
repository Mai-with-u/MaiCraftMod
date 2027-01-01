// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.modes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.nio.file.Path;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.Vec3;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.maiwithu.maicraft.behavior.travel.spi.OfferSink;
import org.maiwithu.maicraft.behavior.travel.spi.TravelOffer;
import org.maiwithu.maicraft.behavior.travel.spi.TravelRequest;
import org.maiwithu.maicraft.behavior.travel.modes.WaterCrossing;
import org.maiwithu.maicraft.behavior.travel.DimensionFakes;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;

/**
 * 划原版船的只读判断（离线）：隔水勘测、放船站位、靠岸点、划船转向、"非它不可"。
 * 世界用一张方块表替身摆出来，纯函数只读它。
 */
class BoatCrossingTest {

    private final Map<Long, BlockState> cells = new HashMap<>();

    /** 收报价与拒绝的替身。 */
    private static final class Answers implements OfferSink {
        final List<TravelOffer> offers = new ArrayList<>();
        final List<String> declines = new ArrayList<>();

        @Override public void offer(TravelOffer offer) { offers.add(offer); }

        @Override public void decline(Problem.Kind kind, String reason) { declines.add(reason); }
    }

    private Function<BlockPos, Optional<BlockState>> world() {
        return pos -> Optional.ofNullable(cells.get(pos.asLong()));
    }

    /** 铺一柱：给方块就放，没给就是空气。 */
    private void put(int x, int y, int z, BlockState state) {
        cells.put(new BlockPos(x, y, z).asLong(), state);
    }

    /** 铺一条东西向的地：x 在 [waterFrom, waterTo] 之间是水（顶上给 waterOrIce），其余是石头，地表都在 groundY。 */
    private void lake(int waterFrom, int waterTo, int groundY, BlockState waterOrIce) {
        for (int x = waterFrom - 6; x <= waterTo + 6; x++) {
            put(x, groundY, 0, waterFrom <= x && x <= waterTo ? waterOrIce : Blocks.STONE.defaultBlockState());
        }
    }

    @BeforeAll
    static void 引导方块注册表() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        // 离线没有数据包，水与岩浆的标签要手动绑上，流体读数才认得出是水。
        BuiltInRegistries.FLUID.bindTags(Map.of(
                FluidTags.WATER, List.of(BuiltInRegistries.FLUID.wrapAsHolder(Fluids.WATER),
                        BuiltInRegistries.FLUID.wrapAsHolder(Fluids.FLOWING_WATER)),
                FluidTags.LAVA, List.of(BuiltInRegistries.FLUID.wrapAsHolder(Fluids.LAVA),
                        BuiltInRegistries.FLUID.wrapAsHolder(Fluids.FLOWING_LAVA))));
    }

    @Test
    void 隔着一片湖算出两岸和水宽() {
        lake(10, 30, 64, Blocks.WATER.defaultBlockState());
        WaterCrossing.Survey survey = WaterCrossing.between(world(), new BlockPos(0, 65, 0), new BlockPos(45, 65, 0));
        assertEquals(WaterCrossing.Answer.ACROSS_WATER, survey.answer());
        assertEquals(21, survey.span().waterWidth());
        // 岸柱记的是连线上那一点（脚下高度），放船站位与靠岸点都拿它当找的圆心。
        assertEquals(new BlockPos(9, 65, 0), survey.span().nearShore());
        assertEquals(new BlockPos(31, 65, 0), survey.span().farShore());
    }

    @Test
    void 一整片实地不算隔水() {
        lake(50, 60, 64, Blocks.WATER.defaultBlockState());
        assertEquals(WaterCrossing.Answer.NO_WATER,
                WaterCrossing.between(world(), new BlockPos(0, 65, 0), new BlockPos(45, 65, 0)).answer());
    }

    @Test
    void 出发脚下的那片水也算隔的水段() {
        // 人站在水里下达：脚下往前这片水正是隔着的水，出发侧的岸记出发点这一柱，
        // 与站在岸边下达同一个答法——水里不再被勘测判成"没隔水"。
        lake(-10, 30, 64, Blocks.WATER.defaultBlockState());
        WaterCrossing.Survey survey = WaterCrossing.between(world(), new BlockPos(0, 65, 0), new BlockPos(45, 65, 0));
        assertEquals(WaterCrossing.Answer.ACROSS_WATER, survey.answer());
        // 水宽数的是出发点前方的水柱（出发点脚下那一柱沿线不重复取点）。
        assertEquals(30, survey.span().waterWidth());
        assertEquals(new BlockPos(0, 65, 0), survey.span().nearShore());
        assertEquals(new BlockPos(31, 65, 0), survey.span().farShore());
    }

    @Test
    void 脚下只剩窄窄一线水不算隔水() {
        // 站在水域东缘、实地就在两格外：这点水踩得过去，不值得放船，照旧答"没隔着连片的活水"。
        lake(10, 30, 64, Blocks.WATER.defaultBlockState());
        assertEquals(WaterCrossing.Answer.NO_WATER,
                WaterCrossing.between(world(), new BlockPos(29, 65, 0), new BlockPos(45, 65, 0)).answer());
    }

    @Test
    void 水面冻住了不报价() {
        lake(10, 30, 64, Blocks.ICE.defaultBlockState());
        assertEquals(WaterCrossing.Answer.FROZEN,
                WaterCrossing.between(world(), new BlockPos(0, 65, 0), new BlockPos(45, 65, 0)).answer());
    }

    @Test
    void 目的地在水中央划过去也上不了岸() {
        lake(10, 44, 64, Blocks.WATER.defaultBlockState());
        assertEquals(WaterCrossing.Answer.WATER_AT_END,
                WaterCrossing.between(world(), new BlockPos(0, 65, 0), new BlockPos(40, 65, 0)).answer());
    }

    @Test
    void 窄溪沟不算隔水() {
        // 五格宽的小沟：踩水或一步就过，不值得放船。
        lake(10, 14, 64, Blocks.WATER.defaultBlockState());
        assertEquals(WaterCrossing.Answer.NO_WATER,
                WaterCrossing.between(world(), new BlockPos(0, 65, 0), new BlockPos(45, 65, 0)).answer());
    }

    @Test
    void 耗时按水上每秒八格加零头估() {
        lake(10, 30, 64, Blocks.WATER.defaultBlockState());
        WaterCrossing.Survey survey = WaterCrossing.between(world(), new BlockPos(0, 65, 0), new BlockPos(45, 65, 0));
        long ticks = WaterCrossing.estimateTicks(new BlockPos(0, 65, 0), survey.span(), new BlockPos(45, 65, 0));
        // 21 格水约 53 划刻，加放船上下船的零头与两头走路，怎么也比干划久。
        assertTrue(ticks > 20 * 6 + 20, "估时太短：" + ticks);
    }

    @Test
    void 岸边挑得出放船的站位() {
        lake(10, 30, 64, Blocks.WATER.defaultBlockState());
        List<BoatLaunchSpots.Spot> spots = BoatLaunchSpots.around(world(), new BlockPos(9, 64, 0),
                new BlockPos(0, 65, 0), new BlockPos(45, 65, 0), 3);
        assertFalse(spots.isEmpty());
        // 站位在岸上、水面前一格是那片湖。
        assertTrue(spots.stream().anyMatch(spot -> spot.water().equals(new BlockPos(10, 64, 0))),
                "要有正对湖面的站位：" + spots);
    }

    @Test
    void 水面比脚下低太多不放船() {
        // 岸是一堵高两格的坎，水面低在下面：够不着水面不放。
        for (int x = 0; x <= 8; x++) {
            put(x, 64, 0, Blocks.STONE.defaultBlockState());
            put(x, 65, 0, Blocks.STONE.defaultBlockState());
        }
        for (int x = 9; x <= 30; x++) put(x, 62, 0, Blocks.WATER.defaultBlockState());
        for (int x = 31; x <= 40; x++) put(x, 64, 0, Blocks.STONE.defaultBlockState());
        assertTrue(BoatLaunchSpots.around(world(), new BlockPos(8, 65, 0), new BlockPos(0, 66, 0),
                new BlockPos(40, 65, 0), 3).isEmpty());
    }

    @Test
    void 对岸挑紧挨水面的靠岸点() {
        lake(10, 30, 64, Blocks.WATER.defaultBlockState());
        List<BlockPos> landings = BoatLandings.around(world(), new BlockPos(31, 64, 0), new BlockPos(45, 65, 0));
        assertFalse(landings.isEmpty());
        // 靠岸点都在实地、紧挨水面，按离目的地近先排。
        for (BlockPos landing : landings) {
            assertTrue(BoatLandings.touchesWater(world(), landing), "要挨着水：" + landing);
        }
        // 目的地在东边（x=45）：排在最前的是最靠东的那个靠岸点。
        assertEquals(landings.stream().mapToInt(BlockPos::getX).max().orElseThrow(),
                landings.getFirst().getX(), "离目的地近的排前面");
    }

    @Test
    void 对准了直划差得多就转() {
        // 船头朝南（yaw 0），目标在东边（+x，目标 yaw -90）：要向左转（平移 +1），同时继续划。
        BoatSteering.Decision turning = BoatSteering.decide(-90, false, new BoatSteering.Pace(0, 0));
        assertEquals(1.0F, turning.forward());
        assertEquals(1.0F, turning.strafe());
        assertFalse(turning.switchLanding());
        BoatSteering.Decision straight = BoatSteering.decide(5, false, new BoatSteering.Pace(0, 0));
        assertEquals(0.0F, straight.strafe());
    }

    @Test
    void 顶到东西先倒退() {
        BoatSteering.Decision reversing = BoatSteering.decide(0, true, new BoatSteering.Pace(0, 0));
        assertEquals(-1.0F, reversing.forward());
        assertFalse(reversing.switchLanding());
        // 还在倒退的刻数里继续倒退。
        assertEquals(-1.0F, BoatSteering.decide(0, false, new BoatSteering.Pace(0, 5)).forward());
    }

    @Test
    void 连着三个观察窗没前进就换靠岸点() {
        assertFalse(BoatSteering.decide(0, false, new BoatSteering.Pace(2, 0)).switchLanding());
        assertTrue(BoatSteering.decide(0, false, new BoatSteering.Pace(3, 0)).switchLanding());
    }

    @Test
    void 朝向差算得对() {
        // 船头朝南（0），目标在正西（-x，目标 yaw 90）：差 90 度，向右转。
        assertEquals(90.0F, BoatSteering.yawError(0, new Vec3(0, 64, 0), new Vec3(-5, 64, 0)));
        // 目标几乎在正北（-z）：目标朝向约 -180 度，取负的近路转过去。
        assertEquals(-178.57F, BoatSteering.yawError(0, new Vec3(0, 64, 0), new Vec3(0.5, 64, -20)), 0.01);
    }

    @Test
    void 前方有岸睡莲冰都算顶到了() {
        BlockState water = Blocks.WATER.defaultBlockState();
        for (int x = 0; x <= 30; x++) {
            put(x, 63, 0, Blocks.STONE.defaultBlockState());
            put(x, 64, 0, water);
        }
        Vec3 boat = new Vec3(10.5, 64.0, 0.5);
        float facingEast = -90.0F;
        assertFalse(BoatSteering.blockedAhead(world(), boat, facingEast), "一汪清水不挡");
        put(12, 64, 0, Blocks.STONE.defaultBlockState());
        assertTrue(BoatSteering.blockedAhead(world(), boat, facingEast), "撞岸");
        put(12, 64, 0, water);
        put(12, 65, 0, Blocks.LILY_PAD.defaultBlockState());
        assertTrue(BoatSteering.blockedAhead(world(), boat, facingEast), "睡莲");
        put(12, 65, 0, Blocks.AIR.defaultBlockState());
        put(12, 64, 0, Blocks.ICE.defaultBlockState());
        assertTrue(BoatSteering.blockedAhead(world(), boat, facingEast), "冰");
    }

    @Test
    void 水里的草和海带不算挡路() {
        BlockState water = Blocks.WATER.defaultBlockState();
        for (int x = 0; x <= 30; x++) {
            put(x, 63, 0, Blocks.STONE.defaultBlockState());
            put(x, 64, 0, water);
        }
        Vec3 boat = new Vec3(10.5, 64.0, 0.5);
        float facingEast = -90.0F;
        put(12, 65, 0, Blocks.SEAGRASS.defaultBlockState());
        assertFalse(BoatSteering.blockedAhead(world(), boat, facingEast), "海草船穿得过去");
        put(12, 64, 0, Blocks.KELP.defaultBlockState());
        put(12, 65, 0, Blocks.KELP_PLANT.defaultBlockState());
        assertFalse(BoatSteering.blockedAhead(world(), boat, facingEast), "海带柱也穿得过去");
        put(12, 64, 0, water);
        put(12, 65, 0, Blocks.AIR.defaultBlockState());
    }

    @Test
    void 顶着睡莲的水面不放船() {
        lake(10, 30, 64, Blocks.WATER.defaultBlockState());
        put(10, 65, 0, Blocks.LILY_PAD.defaultBlockState());
        // 朝目的地那边最近的水面被睡莲占了：站位要么换到别的水面，要么没有能用的。
        List<BoatLaunchSpots.Spot> spots = BoatLaunchSpots.around(world(), new BlockPos(9, 65, 0),
                new BlockPos(0, 65, 0), new BlockPos(45, 65, 0), 3);
        assertTrue(spots.stream().noneMatch(spot -> spot.water().equals(new BlockPos(10, 64, 0))),
                "睡莲顶格的水面不能放船：" + spots);
    }

    @Test
    void 船旁的站位按干地挑_岸那一侧能站_湖心没有() {
        lake(10, 30, 64, Blocks.WATER.defaultBlockState());
        // 船紧贴西岸停在 (10,64,0)：西边 x=9 是石头地，站到船旁落在岸上那柱的脚位。
        List<BlockPos> stances = BoatCrossing.moorSideStances(world(), new BlockPos(10, 64, 0));
        assertTrue(stances.contains(new BlockPos(9, 65, 0)), "岸侧那一柱要给出脚位：" + stances);
        // 湖心 (20,64,0) 的八邻全是水：没有能站的干地，站位清单为空。
        assertTrue(BoatCrossing.moorSideStances(world(), new BlockPos(20, 64, 0)).isEmpty(),
                "湖心周围挑不出干地站位");
    }

    @Test
    void 人坐在原版船上时在主世界非它不可() {
        assertTrue(BoatCrossing.claimsFor("minecraft:overworld", true));
        assertFalse(BoatCrossing.claimsFor("minecraft:overworld", false), "没坐船还有的选");
        assertFalse(BoatCrossing.claimsFor("minecraft:the_nether", true), "下界没有能划的水");
    }

    @Test
    void 人泡在水里下达也给乘船报价(@TempDir Path temp) {
        // 水里下达 via=boat：脚下往前这片水就是隔的水，按勘测给报价，
        // 不再用「走路会泅渡不用放船」提前把乘船方案堵死；身上带着船物品时报价照常成立。
        DimensionFakes.FakeWorld lake = new DimensionFakes.FakeWorld();
        for (int x = -6; x <= 45; x++) {
            lake.blocks.put(new BlockPos(x, 64, 0),
                    x < 0 || x > 30 ? Blocks.STONE.defaultBlockState() : Blocks.WATER.defaultBlockState());
        }
        lake.stacks.add(new BackpackStack("minecraft:oak_boat", 1, 1, false, false, false, false));
        WorldMemory memory = new WorldMemory(new DocumentStore(temp.resolve("state.sqlite")), "water-test");
        DimensionTravelServices services = new DimensionTravelServices(lake, () -> null, null, null, null, null,
                null, memory, null, null, null, null);
        Answers answers = new Answers();
        new BoatCrossing(services).offer(new TravelRequest(new BlockPos(0, 65, 0), new BlockPos(45, 65, 0),
                "minecraft:overworld", 2, Permissions.DEFAULT, Map.of(), "boat"), answers);

        assertEquals(1, answers.offers.size(), "水里下达要给出报价：" + answers.declines);
        assertEquals(0, answers.declines.size());
    }

    @Test
    void 认得出身上的船物品() {
        assertTrue(BoatCrossing.isBoatItem("minecraft:oak_boat"));
        assertTrue(BoatCrossing.isBoatItem("minecraft:chest_boat"));
        assertTrue(BoatCrossing.isBoatItem("minecraft:bamboo_raft"));
        assertFalse(BoatCrossing.isBoatItem("minecraft:stone"));
        assertFalse(BoatCrossing.isBoatItem("minecraft:boat_hook"));
    }

    @Test
    void 靠岸点近在眼前时岸不算障碍_远处照样算() {
        BlockState water = Blocks.WATER.defaultBlockState();
        for (int x = 0; x <= 30; x++) {
            put(x, 63, 0, Blocks.STONE.defaultBlockState());
            put(x, 64, 0, water);
        }
        // 船头前方三格就是岸。
        put(13, 64, 0, Blocks.STONE.defaultBlockState());
        Vec3 boat = new Vec3(10.5, 64.0, 0.5);
        float facingEast = -90.0F;
        assertTrue(BoatSteering.obstacleAhead(world(), boat, facingEast, 9.5), "离靠岸点还远时岸照样算障碍");
        assertFalse(BoatSteering.obstacleAhead(world(), boat, facingEast, 3.0), "冲滩距离以内故意往岸上蹭，不再倒退避让");
    }

    @Test
    void 真近靠岸点才算前进_来回蹭动攔不出() {
        assertTrue(BoatSteering.approachingLanding(9.0, -1), "刚换靠岸点的第一窗先立账");
        assertTrue(BoatSteering.approachingLanding(8.0, 9.0), "真近了一格以上算前进");
        assertFalse(BoatSteering.approachingLanding(8.5, 8.0), "倒退再划回来的来回蹭动不算前进");
        assertFalse(BoatSteering.approachingLanding(7.8, 8.0), "近了不到四分之三格不算前进");
        assertTrue(BoatSteering.approachingLanding(7.2, 8.0), "真近了四分之三格以上算前进");
    }

    @Test
    void 船物品还在身上_换手给空就是已在主手_不拦路() {
        // 换手动作给空而身上还有这件船物品：它已在主手，照常去放。
        assertTrue(BoatCrossingSegment.missingBoatReason("minecraft:oak_boat", true, "minecraft:cobblestone").isEmpty());
    }

    @Test
    void 船物品已不在身上_如实早停并说明现场() {
        // 报价认了身上的船，开跑那一刻（或走到岸边的路上）背包里已经没有它：拦下这一段，
        // 话说清船不在哪、手上拿着什么，不对着别的物品空等一个不会来的确认。
        Optional<String> reason = BoatCrossingSegment.missingBoatReason("minecraft:oak_boat", false, "minecraft:cobblestone");
        assertTrue(reason.isPresent());
        String message = reason.get();
        assertTrue(message.contains("minecraft:oak_boat"), "说明缺的是哪条船物品：" + message);
        assertTrue(message.contains("手上拿着的是 minecraft:cobblestone"), "说明手上现在是什么：" + message);
        assertTrue(message.contains("放不了船"), "说明这一段做不成：" + message);
    }

    @Test
    void 放船准星落点离岸够远_船体不压回岸方块() {
        // 站在 (10,63,20)，对着东边 (11,62,20) 那格水放船：落点在水格里离岸边那条线 x=11 往东超过船体半宽，
        // 船体西缘落在水里；左右居中、高度在水面（满格活水 8/9）。
        BlockPos feet = new BlockPos(10, 63, 20);
        BlockPos water = new BlockPos(11, 62, 20);
        Vec3 aim = BoatLaunchSpots.launchAim(feet, water, BoatLaunchSpots.SOURCE_WATER_SURFACE);
        assertTrue(aim.x - 11 > 0.6875, "落点离岸边那条线要超过船体半宽：" + aim);
        assertTrue(aim.x < 12, "落点还在这格水里：" + aim);
        assertEquals(20.5, aim.z, 1e-9);
        assertEquals(62 + 8.0 / 9, aim.y, 1e-9);
        // 其余三个方向同理：西边的水往西深入、北边的水往北深入、南边的水往南深入。
        Vec3 west = BoatLaunchSpots.launchAim(feet, new BlockPos(9, 62, 20), 8.0 / 9);
        assertTrue(10 - west.x > 0.6875 && west.x > 9, "西边：" + west);
        assertEquals(20.5, west.z, 1e-9);
        Vec3 north = BoatLaunchSpots.launchAim(feet, new BlockPos(10, 62, 19), 8.0 / 9);
        assertTrue(20 - north.z > 0.6875 && north.z > 19, "北边：" + north);
        assertEquals(10.5, north.x, 1e-9);
        Vec3 south = BoatLaunchSpots.launchAim(feet, new BlockPos(10, 62, 21), 8.0 / 9);
        assertTrue(south.z - 21 > 0.6875 && south.z < 22, "南边：" + south);
        assertEquals(10.5, south.x, 1e-9);
    }

    @Test
    void 站位与水格不相邻时准星对水格正中心() {
        // 勘测挑不出站位、按报价的起点凑的打算：站位与水格是同一格或隔着格子，没有"岸边那条线"可言，对正中心。
        Vec3 same = BoatLaunchSpots.launchAim(new BlockPos(10, 62, 20), new BlockPos(10, 62, 20), 8.0 / 9);
        assertEquals(new Vec3(10.5, 62 + 8.0 / 9, 20.5), same);
        Vec3 diagonal = BoatLaunchSpots.launchAim(new BlockPos(10, 63, 20), new BlockPos(11, 62, 21), 8.0 / 9);
        assertEquals(new Vec3(11.5, 62 + 8.0 / 9, 21.5), diagonal);
    }

    @Test
    void 准星落点偏向岸边就不出手_到位了才出手() {
        // 转头还没转到位时射线先落在水格靠岸的那一侧：差得远不出手；落点与打算的那一点差在容差内才出手。
        Vec3 aim = BoatLaunchSpots.launchAim(new BlockPos(10, 63, 20), new BlockPos(11, 62, 20), 8.0 / 9);
        assertFalse(BoatLaunchSpots.aimedWell(new Vec3(11.3, aim.y, 20.5), aim), "落点离岸只有三分之一格，船体会压回岸");
        assertTrue(BoatLaunchSpots.aimedWell(new Vec3(aim.x - 0.1, aim.y, 20.55), aim), "差在容差内就出手");
        assertTrue(BoatLaunchSpots.aimedWell(aim, aim));
    }

    @Test
    void 找最近岸边跳过未加载区块_命中真实靠岸点() {
        // 复现第 63 场：船在 (-200, 62, 161)，东侧 x >= -160 是未加载区块（read 返回 empty），
        // 西侧 x = -225 是已加载的真海岸；不能把东侧未加载边界 -160 误认成岸。
        for (int x = -224; x <= -161; x++) {
            for (int z = 120; z <= 180; z++) {
                put(x, 62, z, Blocks.WATER.defaultBlockState());
            }
        }
        put(-225, 62, 161, Blocks.GRASS_BLOCK.defaultBlockState());
        Optional<BlockPos> shore = BoatCrossing.nearestShore(world(),
                new BlockPos(-200, 62, 161), new BlockPos(-150, 65, 120));
        assertTrue(shore.isPresent());
        assertEquals(new BlockPos(-225, 63, 161), shore.get(), "跳过未加载区块，命中西侧真实海岸脚位");
    }

    @Test
    void 岸边长着高草甘蔗与树冠或岸坎高两格也能挑出靠岸点() {
        // 湖水在 x=10..20, y=62；对岸在 x=21，地面比水面高两格（y=64），上面还长着高草（y=65..66）和树叶（y=69）。
        for (int x = 10; x <= 20; x++) {
            put(x, 62, 0, Blocks.WATER.defaultBlockState());
        }
        put(21, 64, 0, Blocks.GRASS_BLOCK.defaultBlockState());
        put(21, 65, 0, Blocks.TALL_GRASS.defaultBlockState());
        put(21, 66, 0, Blocks.TALL_GRASS.defaultBlockState());
        put(21, 69, 0, Blocks.OAK_LEAVES.defaultBlockState());
        // 再放一处只斜角紧挨水面的礁石岸块 (21, 62, 1)。
        put(21, 62, 1, Blocks.STONE.defaultBlockState());

        List<BlockPos> landings = BoatLandings.around(world(), new BlockPos(21, 64, 0), new BlockPos(30, 65, 0));
        assertTrue(landings.contains(new BlockPos(21, 65, 0)), "穿过树叶和高草认出 y=65 的岸坎脚位：" + landings);
        assertTrue(landings.contains(new BlockPos(21, 63, 1)), "斜角邻水的岸块也能作为靠岸点：" + landings);
    }

    @Test
    void 大海中央四周未见陆地时挑出已加载前缘水面航点() {
        for (int x = 0; x <= 40; x++) {
            put(x, 62, 0, Blocks.WATER.defaultBlockState());
        }
        // x > 40 未加载：从 (0, 62, 0) 朝 (200, 64, 0) 划，应挑出已加载海面远端的活水航点。
        Optional<BlockPos> waypoint = WaterCrossing.loadedWaterWaypoint(world(),
                new BlockPos(0, 62, 0), new BlockPos(200, 64, 0), 64);
        assertTrue(waypoint.isPresent());
        assertEquals(new BlockPos(40, 62, 0), waypoint.get());
    }
}
