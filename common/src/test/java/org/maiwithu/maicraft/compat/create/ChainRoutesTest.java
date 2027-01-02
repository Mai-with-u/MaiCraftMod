// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.create;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Stream;

import com.mojang.authlib.GameProfile;
import com.mojang.serialization.Lifecycle;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.valueproviders.UniformInt;
import net.minecraft.world.TickRateManager;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.alchemy.PotionBrewing;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.entity.LevelEntityGetter;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.ticks.LevelTickAccess;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * 锁链滑行的几个判断：岔路挑方向最贴合目的地且那头更近的、尽头到了如实收场、
 * 挂点候选按距离排且逐个挑找得到站位的、下索台挑不扣血的、下索落点在塔底四周找能站的。
 */
class ChainRoutesTest {

    @BeforeAll
    static void 引导方块注册表() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** 替身世界：没摆的格子都是空气。 */
    private static final class World implements BlockGetter {
        final Map<BlockPos, BlockState> blocks = new HashMap<>();

        void put(int x, int y, int z, BlockState state) {
            blocks.put(new BlockPos(x, y, z), state);
        }

        @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }
        @Override public BlockState getBlockState(BlockPos pos) {
            return blocks.getOrDefault(pos, Blocks.AIR.defaultBlockState());
        }
        @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
        @Override public int getHeight() { return 384; }
        @Override public int getMinBuildHeight() { return -64; }
    }

    private static Function<BlockPos, Set<BlockPos>> links(Map<BlockPos, Set<BlockPos>> network) {
        return at -> network.get(at);
    }

    @Test
    void 岔路挑方向最贴合又更近的那条() {
        BlockPos here = new BlockPos(0, 64, 0);
        BlockPos destination = new BlockPos(100, 64, 40);
        Optional<BlockPos> chosen = ChainRoutes.nextBranch(here,
                Set.of(new BlockPos(10, 0, 0), new BlockPos(0, 0, 10), new BlockPos(-10, 0, 0)), destination, Set.of());
        // 朝东与朝南的都更近，朝东方向贴合得多；朝西的那头更远，不挑。
        assertEquals(new BlockPos(10, 0, 0), chosen.orElseThrow());
    }

    @Test
    void 那头不比这台近的连接不挑() {
        BlockPos here = new BlockPos(90, 64, 0);
        Optional<BlockPos> chosen = ChainRoutes.nextBranch(here, Set.of(new BlockPos(10, 0, 0)),
                new BlockPos(95, 64, 0), Set.of());
        // 目的地就在这台旁边，再往东走一格反而更远：没有可挑的，这里就是下索台。
        assertTrue(chosen.isEmpty());
    }

    @Test
    void 走过的连接不回头() {
        BlockPos here = new BlockPos(0, 64, 0);
        Optional<BlockPos> chosen = ChainRoutes.nextBranch(here, Set.of(new BlockPos(10, 0, 0)),
                new BlockPos(100, 64, 40), Set.of(new ChainRoutes.Hop(here, new BlockPos(10, 0, 0))));
        assertTrue(chosen.isEmpty(), "唯一更近的那条已经走过：尽头，就地下索");
    }

    @Test
    void 贪心走到尽头答出下索台() {
        // 一条一字线：0 → 10 → 20 → 30，目的地在 30 以远；走到 30 那头都更远，尽头在 30。
        BlockPos destination = new BlockPos(100, 64, 40);
        Map<BlockPos, Set<BlockPos>> network = Map.of(
                new BlockPos(0, 64, 0), Set.of(new BlockPos(10, 0, 0)),
                new BlockPos(10, 64, 0), Set.of(new BlockPos(-10, 0, 0), new BlockPos(10, 0, 0)),
                new BlockPos(20, 64, 0), Set.of(new BlockPos(-10, 0, 0), new BlockPos(10, 0, 0)),
                new BlockPos(30, 64, 0), Set.of(new BlockPos(-10, 0, 0)));
        ChainRoutes.Route route = ChainRoutes.walk(new BlockPos(0, 64, 0), links(network), destination);
        assertEquals(3, route.hops().size());
        assertEquals(new BlockPos(30, 64, 0), route.endpoint());
    }

    @Test
    void 从连线段出发按近的那头接着走() {
        Map<BlockPos, Set<BlockPos>> network = Map.of(
                new BlockPos(0, 64, 0), Set.of(new BlockPos(10, 0, 0)),
                new BlockPos(10, 64, 0), Set.of(new BlockPos(-10, 0, 0)));
        // 挂在 0 与 10 之间的段上，10 那头离目的地近，走法从 10 接着贪心。
        ChainRoutes.Route route = ChainRoutes.walkFromSegment(new BlockPos(0, 64, 0), new BlockPos(10, 64, 0),
                links(network), new BlockPos(100, 64, 40));
        assertEquals(new BlockPos(10, 64, 0), route.endpoint());
        assertTrue(route.hops().isEmpty(), "从段上挂上去的，更近的那头就是下索台，没有下一步");
    }

    @Test
    void 挂点候选按近到远排_段看连线中点环看台本体() {
        BlockPos left = new BlockPos(0, 66, 0);
        BlockPos right = new BlockPos(10, 66, 0);
        // 两台连线段的瞄准点几何相同，候选次序对一样近的保留先枚举的：用 LinkedHashMap 固定
        // 从左台到右台的顺序，不让 Map.of 逐 JVM 随机的迭代序决定段是哪台的。
        Map<BlockPos, Set<BlockPos>> network = new LinkedHashMap<>();
        network.put(left, Set.of(new BlockPos(10, 0, 0)));
        network.put(right, Set.of(new BlockPos(-10, 0, 0)));
        List<ChainHangSpots.HangPoint> candidates = ChainHangSpots.byDistance(new Vec3(5, 64, 2), network,
                (at, relative) -> Optional.of(new CreateChainConveyors.ConnectionGeometry(0f, 9f,
                        new Vec3(1.25, 66.375, 0), new Vec3(8.75, 66.375, 0))));
        // 站在连线中点下方：段的中点（y 抬高 0.375）比两台的环都近，排最前的是这条段。
        ChainHangSpots.HangPoint point = candidates.get(0);
        assertEquals(left, point.conveyor());
        assertEquals(new BlockPos(10, 0, 0), point.connection());
        assertEquals(new Vec3(5.0, 66.375, 0), point.aim());
    }

    @Test
    void 离台更近时排最前的挂点就是那台的环() {
        BlockPos left = new BlockPos(0, 66, 0);
        BlockPos right = new BlockPos(10, 66, 0);
        Map<BlockPos, Set<BlockPos>> network = Map.of(left, Set.of(new BlockPos(10, 0, 0)),
                right, Set.of(new BlockPos(-10, 0, 0)));
        List<ChainHangSpots.HangPoint> candidates = ChainHangSpots.byDistance(new Vec3(-1, 64, 0.5), network,
                (at, relative) -> Optional.empty());
        // 站在左边那台底下：排最前的是它的环，瞄准点朝眼睛这一侧偏出方块柱、落在台底的选中薄板上。
        ChainHangSpots.HangPoint point = candidates.get(0);
        assertEquals(left, point.conveyor());
        assertTrue(point.connection() == null, "挂在环上没有连接");
        assertEquals(new Vec3(-0.25, 66.25, 0.5), point.aim());
    }

    @Test
    void 站位够不够得着按眼睛到挂点的距离判() {
        Vec3 aim = new Vec3(0.5, 66.25, 0.5);
        double reach = 5.5;
        // 站在台底下（脚 64，眼 65.62）：离挂点 0.63 格，够得着；矮到脚下两层（眼 60.62）：差 5.63 格，够不着。
        assertTrue(ChainHangSpots.withinReach(new Vec3(0.5, 65.62, 0.5), aim, reach));
        assertFalse(ChainHangSpots.withinReach(new Vec3(0.5, 60.62, 0.5), aim, reach));
    }

    @Test
    void 河面的段最近但线下全是水_回退选岸上能站的环() {
        // 实机现场的样子：两台传动轮立在河岸高处，连线段横在水面上，段的中点离岸边最近，
        // 可段周围水平 3 格全是水，没有能站的格子；次近的环立在岸边，环旁就有干草地。
        // 挂点不认死最近的，回退选中次近的环。
        World world = new World();
        for (int x = 2; x <= 8; x++) {
            for (int z = -3; z <= 3; z++) {
                world.put(x, 63, z, Blocks.WATER.defaultBlockState());
                world.put(x, 64, z, Blocks.WATER.defaultBlockState());
            }
        }
        world.put(1, 63, 0, Blocks.GRASS_BLOCK.defaultBlockState());
        BlockPos left = new BlockPos(0, 68, 0);
        BlockPos right = new BlockPos(10, 68, 0);
        Map<BlockPos, Set<BlockPos>> network = new LinkedHashMap<>();
        network.put(left, Set.of(new BlockPos(10, 0, 0)));
        network.put(right, Set.of(new BlockPos(-10, 0, 0)));
        List<ChainHangSpots.HangPoint> standable = ChainHangSpots.standableByDistance(new Vec3(5, 65.62, -4),
                network, (at, relative) -> Optional.of(new CreateChainConveyors.ConnectionGeometry(0f, 9f,
                        new Vec3(1.25, 68.375, 0), new Vec3(8.75, 68.375, 0))),
                world, viewer(), 5.5);
        // 两个候选段排最前但线下是水，排最前的能挂点落到次近的左台的环：站位在环的东边，瞄准点
        // 朝站位这一侧偏出方块柱，落在薄板伸出的边上。
        ChainHangSpots.HangPoint point = standable.getFirst();
        assertEquals(left, point.conveyor());
        assertTrue(point.connection() == null, "挂在环上没有连接");
        assertEquals(new Vec3(1.25, 68.25, 0.5), point.aim());
    }

    @Test
    void 所有挂点线下都找不到站位_如实答挑不出() {
        // 两台的环与连线段全悬在湖面上：各自周围水平 3 格铺满两层水，没有一个挂点找得到站位，如实给空。
        World world = new World();
        for (int x = -3; x <= 13; x++) {
            for (int z = -3; z <= 3; z++) {
                world.put(x, 66, z, Blocks.WATER.defaultBlockState());
                world.put(x, 67, z, Blocks.WATER.defaultBlockState());
            }
        }
        Map<BlockPos, Set<BlockPos>> network = new LinkedHashMap<>();
        network.put(new BlockPos(0, 66, 0), Set.of(new BlockPos(10, 0, 0)));
        network.put(new BlockPos(10, 66, 0), Set.of(new BlockPos(-10, 0, 0)));
        assertTrue(ChainHangSpots.standableByDistance(new Vec3(5, 65.62, -4), network,
                (at, relative) -> Optional.empty(), world, viewer(), 5.5).isEmpty());
    }

    @Test
    void 同一条连线段两头都能站_只出一档候选() {
        // 同一条连线段从两头各记一个候选，认作同一段只留先出现的那个：两台的环与这条段都站得了，
        // 候选整份是一档段加两档环，共三档——没有这条去重，走到走不到时会浪费一回试同一段。
        World world = new World();
        for (int x = -3; x <= 13; x++) {
            for (int z = -3; z <= 3; z++) world.put(x, 63, z, Blocks.GRASS_BLOCK.defaultBlockState());
        }
        Map<BlockPos, Set<BlockPos>> network = new LinkedHashMap<>();
        network.put(new BlockPos(0, 68, 0), Set.of(new BlockPos(10, 0, 0)));
        network.put(new BlockPos(10, 68, 0), Set.of(new BlockPos(-10, 0, 0)));
        List<ChainHangSpots.HangPoint> standable = ChainHangSpots.standableByDistance(new Vec3(5, 65.62, -4),
                network, (at, relative) -> Optional.of(new CreateChainConveyors.ConnectionGeometry(0f, 9f,
                        new Vec3(1.25, 68.375, 0), new Vec3(8.75, 68.375, 0))),
                world, viewer(), 5.5);
        assertEquals(3, standable.size(), "一档连线段加两台的环，段的另一头不重复出档");
        assertTrue(standable.get(0).connection() != null, "离人最近的连线段排最前");
        assertTrue(standable.stream().filter(point -> point.connection() == null).count() == 2,
                "两台的环各一档");
    }

    @Test
    void 只有环且环旁能站_照旧选中环() {
        // 单台的网只有周身的环可挂，环下方旁侧有干草地：挑选照旧选中它，不因逐个试站位的改法而丢。
        World world = new World();
        world.put(1, 63, 0, Blocks.GRASS_BLOCK.defaultBlockState());
        Map<BlockPos, Set<BlockPos>> network = Map.of(new BlockPos(0, 68, 0), Set.of());
        List<ChainHangSpots.HangPoint> standable = ChainHangSpots.standableByDistance(new Vec3(0, 65.62, 1),
                network, (at, relative) -> Optional.empty(), world, viewer(), 5.5);
        ChainHangSpots.HangPoint point = standable.getFirst();
        assertEquals(new BlockPos(0, 68, 0), point.conveyor());
        assertTrue(point.connection() == null, "挂在环上没有连接");
        assertEquals(new Vec3(1.25, 68.25, 0.5), point.aim());
    }

    @Test
    void 环瞄准点偏出方块柱落在薄板上_实机死角几何() {
        // 实机复现的死角：传动轮在塔顶，角色站在塔底柱旁抬头——瞄准点曾落在方块柱内、与 Create 的
        // 选中薄板和方块柱命中几乎共点，"锁链交点严格更近"不成立，永远选不中。现在瞄准点从底中心
        // 朝站位这一侧水平偏出去，落在薄板伸出方块柱的边上。
        BlockPos conveyor = new BlockPos(0, 68, 0);
        Vec3 aim = ChainHangSpots.ringAim(conveyor, new Vec3(1.5, 65.62, 0.5));
        assertEquals(new Vec3(1.25, 68.25, 0.5), aim);
        Vec3 center = Vec3.atBottomCenterOf(conveyor);
        double horizontalOffset = aim.subtract(center).multiply(1, 0, 1).length();
        assertTrue(horizontalOffset > 0.55, "水平偏移量要出方块柱（0.5）且留在薄板半宽（1.0）内，实际 " + horizontalOffset);
        assertEquals(68.25, aim.y, 1.0e-9, "高度留在 Create 选中薄板（方块下半）里");
    }

    @Test
    void 对角站位的环瞄准点也出方块柱() {
        // 站位在对角方向时，偏移量按两个坐标分量各摊 0.75 的 0.707 倍：偏 0.7 的话分量只有 0.495，
        // 瞄准点仍在方块柱内，这个角会漏——偏出量取 0.75 就把对角也堵上。
        BlockPos conveyor = new BlockPos(0, 68, 0);
        Vec3 aim = ChainHangSpots.ringAim(conveyor, new Vec3(1.5, 65.62, 1.5));
        Vec3 center = Vec3.atBottomCenterOf(conveyor);
        assertEquals(0.75 * Math.sqrt(0.5), aim.x - center.x, 1.0e-9);
        assertEquals(0.75 * Math.sqrt(0.5), aim.z - center.z, 1.0e-9);
        assertTrue(Math.abs(aim.x - center.x) > 0.5 && Math.abs(aim.z - center.z) > 0.5,
                "对角方向的偏移落点也要在方块柱外");
    }

    @Test
    void 塔底正旁站位挂得上环_瞄准点与视线都不进方块柱() {
        // 实机复现几何：传动轮立在塔顶（碰撞体是整格方块，用石头替，柱列延伸一格），角色站在塔底
        // 柱旁一格的草地上抬头挂索。站位搜索看得见的瞄准点已经偏到柱外薄板上，从站位眼睛到瞄准点
        // 的视线全程走在方块柱外，不会被传动轮方块挡住。
        World world = new World();
        world.put(0, 68, 0, Blocks.STONE.defaultBlockState());
        world.put(0, 69, 0, Blocks.STONE.defaultBlockState());
        world.put(1, 63, 0, Blocks.GRASS_BLOCK.defaultBlockState());
        Map<BlockPos, Set<BlockPos>> network = Map.of(new BlockPos(0, 68, 0), Set.of());
        List<ChainHangSpots.HangPoint> standable = ChainHangSpots.standableByDistance(new Vec3(1.5, 65.62, 0.5),
                network, (at, relative) -> Optional.empty(), world, viewer(), 5.5);
        ChainHangSpots.HangPoint point = standable.getFirst();
        assertEquals(new BlockPos(0, 68, 0), point.conveyor());
        assertTrue(point.connection() == null, "挂在环上没有连接");
        assertEquals(new Vec3(1.25, 68.25, 0.5), point.aim());
    }

    @Test
    void 视线路径被方块挡住_站位如实不挑() {
        // 瞄准点偏到柱外之后，视线核对是真核对：站位在塔底正北一格、瞄准点朝北偏出，两者之间立着
        // 一段墙挡住视线；墙顶与柱顶的高度上也找不出第二个够得着又看得见瞄准点的站位，挂点如实答挑不出。
        World world = new World();
        // 传动轮本体与塔柱延伸（碰撞体整格，用石头替）。
        for (int y = 68; y <= 71; y++) world.put(0, y, 0, Blocks.STONE.defaultBlockState());
        // 塔底正北一格的站位地面，正上方立着挡住视线的墙。
        world.put(0, 63, -1, Blocks.GRASS_BLOCK.defaultBlockState());
        for (int y = 66; y <= 69; y++) world.put(0, y, -1, Blocks.STONE.defaultBlockState());
        Map<BlockPos, Set<BlockPos>> network = Map.of(new BlockPos(0, 68, 0), Set.of());
        assertTrue(ChainHangSpots.standableByDistance(new Vec3(0.5, 65.62, -0.5), network,
                (at, relative) -> Optional.empty(), world, viewer(), 5.5).isEmpty());
    }

    @Test
    void 报价定下的环瞄准点_走到阶段找得回同一站位() {
        // 报价按选中站位算瞄准点编进线索，start 还原后拿着同一个瞄准点找站位：角色没挪就找回同一格，
        // 对准与按键用的还是报价看到的那个点。
        World world = new World();
        world.put(0, 68, 0, Blocks.STONE.defaultBlockState());
        world.put(0, 69, 0, Blocks.STONE.defaultBlockState());
        world.put(1, 63, 0, Blocks.GRASS_BLOCK.defaultBlockState());
        Map<BlockPos, Set<BlockPos>> network = Map.of(new BlockPos(0, 68, 0), Set.of());
        List<ChainHangSpots.HangPoint> standable = ChainHangSpots.standableByDistance(new Vec3(1.5, 65.62, 0.5),
                network, (at, relative) -> Optional.empty(), world, viewer(), 5.5);
        Vec3 aim = standable.getFirst().aim();
        assertEquals(Optional.of(new BlockPos(1, 64, 0)),
                ChainHangSpots.standSpot(world, viewer(), aim, 5.5));
    }

    @Test
    void 下索台挑不扣血的_都扣血挑扣得最少的() {
        BlockPos here = new BlockPos(0, 64, 0);
        BlockPos destination = new BlockPos(4, 64, 0);
        // 隔壁台低、不扣血，优先于离目的地更近但会扣血的下索台。
        BlockPos picked = ChainLandings.pick(destination, Map.of(
                here, 6.0,
                new BlockPos(0, 58, 0), 0.0));
        assertEquals(new BlockPos(0, 58, 0), picked);
        // 都会扣血：挑扣得最少的。
        BlockPos least = ChainLandings.pick(destination, Map.of(
                here, 6.0,
                new BlockPos(0, 60, 0), 2.0));
        assertEquals(new BlockPos(0, 60, 0), least);
        // 都不扣血：挑离目的地近的。
        BlockPos nearest = ChainLandings.pick(destination, Map.of(
                here, 0.0,
                new BlockPos(0, 58, 0), 0.0));
        assertEquals(here, nearest);
    }

    @Test
    void 细杆柱水边柱列站不了_落点答两格外草地() {
        // 实机现场的样子：传动轮立在水边细杆顶上，柱列被立柱、杆底的石英块和水占满，一格外是河，
        // 两格外是能站的草地——落点答草地，不再答"正下方找不到能站的地面"。
        World world = new World();
        world.put(0, 69, 0, Blocks.IRON_BARS.defaultBlockState());
        world.put(0, 68, 0, Blocks.QUARTZ_BLOCK.defaultBlockState());
        world.put(0, 67, 0, Blocks.WATER.defaultBlockState());
        world.put(1, 67, 0, Blocks.WATER.defaultBlockState());
        world.put(1, 68, 0, Blocks.WATER.defaultBlockState());
        for (int x = 2; x <= 3; x++) {
            for (int z = 0; z <= 1; z++) world.put(x, 67, z, Blocks.GRASS_BLOCK.defaultBlockState());
        }
        assertEquals(Optional.of(new BlockPos(2, 68, 0)),
                ChainLandings.landingAround(world, new BlockPos(0, 70, 0), 32));
    }

    @Test
    void 柱列正下方深处有地面_落点照旧找得到() {
        // 传动轮吊在竖井口，柱列是空气井道、四周是井壁：落点照旧在井底地面上，不因改成四周搜索而丢。
        World world = new World();
        for (int x = -3; x <= 3; x++) {
            for (int z = -3; z <= 3; z++) {
                for (int y = 54; y <= 69; y++) {
                    if (x != 0 || z != 0) world.put(x, y, z, Blocks.STONE.defaultBlockState());
                }
            }
        }
        world.put(0, 59, 0, Blocks.STONE.defaultBlockState());
        assertEquals(Optional.of(new BlockPos(0, 60, 0)),
                ChainLandings.landingAround(world, new BlockPos(0, 70, 0), 32));
    }

    @Test
    void 四周都没有能站的地面_如实给空() {
        // 湖中央的塔：柱列插在水里，四周 3 格、往下 32 格全是水，没有干的落点，如实答送不到。
        World world = new World();
        for (int x = -3; x <= 3; x++) {
            for (int z = -3; z <= 3; z++) {
                for (int y = 37; y <= 68; y++) world.put(x, y, z, Blocks.WATER.defaultBlockState());
            }
        }
        world.put(0, 69, 0, Blocks.IRON_BARS.defaultBlockState());
        world.put(0, 68, 0, Blocks.QUARTZ_BLOCK.defaultBlockState());
        assertTrue(ChainLandings.landingAround(world, new BlockPos(0, 70, 0), 32).isEmpty());
    }

    /** 挂索站位判断要一个把视线摆进射线上下文的人：给一个不接实体的离线角色。 */
    private static Player viewer() {
        return new Viewer(new OfflineLevel());
    }

    /**
     * 只登记伤害类型注册表的注册访问替身：Level 构造要建 DamageSources，会逐个取伤害类型；
     * 离线测试没有原版数据包注册表，任何要的伤害类型都当场给一个占位引用。
     */
    private static final class DamageTypeRegistries implements RegistryAccess {
        /** 伤害类型注册表替身：不查表，按要的键直接给占位伤害类型。 */
        private final Registry<DamageType> damageTypes = new MappedRegistry<>(Registries.DAMAGE_TYPE, Lifecycle.stable()) {
            @Override public Holder.Reference<DamageType> getHolderOrThrow(ResourceKey<DamageType> key) {
                // 只给 DamageSources 构造用：引用带键不绑值，DamageSource 只存引用不读值。
                return Holder.Reference.createStandAlone(this.holderOwner(), key);
            }
        };

        @Override
        public <T> Optional<Registry<T>> registry(ResourceKey<? extends Registry<? extends T>> key) {
            return key.location().equals(Registries.DAMAGE_TYPE.location())
                    ? Optional.of((Registry<T>) (Registry<?>) damageTypes)
                    : Optional.empty();
        }

        @Override
        public Stream<RegistryAccess.RegistryEntry<?>> registries() {
            return Stream.of();
        }
    }

    /** 没有方块、没有实体的离线世界替身：只为角色替身的构造提供完整的 Level 实例。 */
    private static final class OfflineLevel extends Level {

        OfflineLevel() {
            super(null, Level.OVERWORLD,
                    new DamageTypeRegistries(),
                    Holder.direct(new DimensionType(OptionalLong.empty(), true, false, false, true, 1.0,
                            true, false, 0, 256, 256, BlockTags.INFINIBURN_OVERWORLD,
                            BuiltinDimensionTypes.OVERWORLD_EFFECTS, 0.0F,
                            new DimensionType.MonsterSettings(false, false, UniformInt.of(0, 0), 0))),
                    () -> null, false, false, 0L, 0);
        }

        @Override public List<Entity> getEntities(Entity source, AABB box, Predicate<? super Entity> predicate) {
            return List.of();
        }

        @Override public ChunkSource getChunkSource() {
            // 离线世界没有任何加载区块：方块查询全按空气处理。
            return new ChunkSource() {
                @Override public ChunkAccess getChunk(int x, int z, ChunkStatus status, boolean require) { return null; }
                @Override public void tick(BooleanSupplier hasTimeLeft, boolean tickChunks) {}
                @Override public String gatherStats() { return "offline"; }
                @Override public int getLoadedChunksCount() { return 0; }
                @Override public LevelLightEngine getLightEngine() { return null; }
                @Override public BlockGetter getLevel() { return OfflineLevel.this; }
            };
        }

        @Override public BlockState getBlockState(BlockPos pos) { return Blocks.VOID_AIR.defaultBlockState(); }
        @Override public FluidState getFluidState(BlockPos pos) { return Fluids.EMPTY.defaultFluidState(); }

        @Override public boolean isLoaded(BlockPos pos) { return false; }

        @Override public void sendBlockUpdated(BlockPos pos, BlockState oldState, BlockState newState, int flags) {}

        @Override public void playSeededSound(Player source, double x, double y, double z,
                                              Holder<SoundEvent> sound, SoundSource category,
                                              float volume, float pitch, long seed) {}

        @Override public void playSeededSound(Player source, Entity emitter,
                                              Holder<SoundEvent> sound, SoundSource category,
                                              float volume, float pitch, long seed) {}

        @Override public String gatherChunkSourceStats() { return "offline"; }

        @Override public Entity getEntity(int id) { return null; }

        @Override protected LevelEntityGetter<Entity> getEntities() { return null; }

        @Override public TickRateManager tickRateManager() { return null; }

        @Override public MapItemSavedData getMapData(MapId mapId) { return null; }

        @Override public void setMapData(MapId mapId, MapItemSavedData data) {}

        @Override public MapId getFreeMapId() { return new MapId(0); }

        @Override public void destroyBlockProgress(int breakerId, BlockPos pos, int progress) {}

        @Override public Scoreboard getScoreboard() { return new Scoreboard(); }

        @Override public RecipeManager getRecipeManager() { return null; }

        @Override public PotionBrewing potionBrewing() { return null; }

        @Override public void gameEvent(Holder<GameEvent> gameEvent, Vec3 pos, GameEvent.Context context) {}

        @Override public void levelEvent(Player source, int type, BlockPos pos, int data) {}

        @Override public LevelTickAccess<Fluid> getFluidTicks() { return null; }

        @Override public LevelTickAccess<Block> getBlockTicks() { return null; }

        @Override public List<Player> players() { return List.of(); }

        @Override public FeatureFlagSet enabledFeatures() { return FeatureFlagSet.of(); }

        @Override public Holder<Biome> getUncachedNoiseBiome(int x, int y, int z) { return null; }

        @Override public float getShade(Direction direction, boolean shade) { return 1.0F; }
    }

    /** 离线角色替身：站位判断只把它的视线摆进射线上下文，位置与朝向都用不上。 */
    private static final class Viewer extends Player {
        Viewer(Level level) {
            super(level, BlockPos.ZERO, 0.0F, new GameProfile(UUID.randomUUID(), "viewer"));
        }

        @Override public void readAdditionalSaveData(CompoundTag tag) {}
        @Override public void addAdditionalSaveData(CompoundTag tag) {}
        @Override public boolean isCreative() { return false; }
        @Override public boolean isSpectator() { return false; }
    }
}
