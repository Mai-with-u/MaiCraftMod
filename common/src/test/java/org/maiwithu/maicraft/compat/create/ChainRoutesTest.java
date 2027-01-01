// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.create;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * 锁链滑行的几个判断：岔路挑方向最贴合目的地且那头更近的、尽头到了如实收场、
 * 挂点挑离眼睛最近的锁链段、下索台挑不扣血的、下索落点在塔底四周找能站的。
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
    void 挂点挑离眼睛最近的锁链段_段看连线中点环看台本体() {
        BlockPos left = new BlockPos(0, 66, 0);
        BlockPos right = new BlockPos(10, 66, 0);
        // 两台连线段的瞄准点几何相同，挂点判断对一样近的保留先扫到的：用 LinkedHashMap 固定
        // 从左台到右台的顺序，不让 Map.of 逐 JVM 随机的迭代序决定挂点是哪台的段。
        Map<BlockPos, Set<BlockPos>> network = new LinkedHashMap<>();
        network.put(left, Set.of(new BlockPos(10, 0, 0)));
        network.put(right, Set.of(new BlockPos(-10, 0, 0)));
        Optional<ChainHangSpots.HangPoint> hang = ChainHangSpots.nearest(new Vec3(5, 64, 2), network,
                (at, relative) -> Optional.of(new CreateChainConveyors.ConnectionGeometry(0f, 9f,
                        new Vec3(1.25, 66.375, 0), new Vec3(8.75, 66.375, 0))));
        // 站在连线中点下方：段的中点（y 抬高 0.375）比两台的环都近，挂点是这条段。
        ChainHangSpots.HangPoint point = hang.orElseThrow();
        assertEquals(left, point.conveyor());
        assertEquals(new BlockPos(10, 0, 0), point.connection());
        assertEquals(new Vec3(5.0, 66.375, 0), point.aim());
    }

    @Test
    void 离台更近时挂点就是那台的环() {
        BlockPos left = new BlockPos(0, 66, 0);
        BlockPos right = new BlockPos(10, 66, 0);
        Map<BlockPos, Set<BlockPos>> network = Map.of(left, Set.of(new BlockPos(10, 0, 0)),
                right, Set.of(new BlockPos(-10, 0, 0)));
        Optional<ChainHangSpots.HangPoint> hang = ChainHangSpots.nearest(new Vec3(-1, 64, 1), network,
                (at, relative) -> Optional.empty());
        // 站在左边那台底下：挂点是它的环，瞄准点在台底往上四分之一格。
        ChainHangSpots.HangPoint point = hang.orElseThrow();
        assertEquals(left, point.conveyor());
        assertTrue(point.connection() == null, "挂在环上没有连接");
        assertEquals(new Vec3(0.5, 66.25, 0.5), point.aim());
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
}
