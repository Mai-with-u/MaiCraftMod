// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.function.BooleanSupplier;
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
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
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
import net.minecraft.world.item.alchemy.PotionBrewing;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.TickRateManager;
import net.minecraft.world.ticks.LevelTickAccess;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * 观察视线裁剪与原版三维布尔求交的等价性与性能校验：覆盖空形、整块立方、局部复合形与超格高形状。
 * 另带判据本体的在线行为锁定：射线遮挡与开窗采样、玻璃与树叶的透明判断、外形分面采样、
 * 贴地掉落物的悬浮采样——改判据前这些用例先红。
 */
class ObservationVisibilityTest {

    @Test
    void 贴地掉落物悬浮采样在敞开格向上延伸_被半砖压顶时不越过封盖() {
        AABB groundItemBox = new AABB(11.375, 63.0, 10.375, 11.625, 63.25, 10.625);
        // 敞开台阶净空无顶盖时，采样点向上延伸到 63.85，越过 y=64 台阶唇沿可见。
        List<Vec3> openSamples = ObservationVisibility.lowItemHoverSamples(groundItemBox, 63.85);
        assertTrue(!openSamples.isEmpty());
        assertTrue(openSamples.stream().anyMatch(point -> point.y > 63.8 && point.y <= 63.85));

        // 头顶紧贴 63.25 被封盖挡住时，不产生穿出封盖上方的采样点。
        List<Vec3> cappedSamples = ObservationVisibility.lowItemHoverSamples(groundItemBox, 63.26);
        assertTrue(cappedSamples.isEmpty());
    }

    private record ShapePair(String label, VoxelShape visual, VoxelShape occlusion) {}

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static BlockHitResult legacyClip(VoxelShape visual, VoxelShape occlusion,
            Vec3 start, Vec3 end, BlockPos pos) {
        if (visual.isEmpty()) return null;
        VoxelShape joined = visual == occlusion ? visual : Shapes.join(visual, occlusion, BooleanOp.AND);
        return joined.clip(start, end, pos);
    }

    private static VoxelShape machineComposite() {
        VoxelShape base = Shapes.box(0.0, 0.0, 0.0, 1.0, 0.25, 1.0);
        VoxelShape shaft = Shapes.box(0.375, 0.0, 0.375, 0.625, 1.0, 0.625);
        VoxelShape housing = Shapes.box(0.125, 0.375, 0.125, 0.875, 0.875, 0.875);
        VoxelShape nozzle = Shapes.box(0.375, 0.875, 0.0, 0.625, 1.0, 0.5);
        return Shapes.or(base, shaft, housing, nozzle);
    }

    private static VoxelShape machineOcclusion() {
        VoxelShape post = Shapes.box(0.25, 0.0, 0.25, 0.75, 1.0, 0.75);
        VoxelShape band = Shapes.box(0.0, 0.5, 0.25, 1.0, 0.75, 0.75);
        return Shapes.or(post, band);
    }

    @Test
    void 各种组合形状裁剪结果与原版三维布尔求交完全一致() {
        VoxelShape slab = Shapes.box(0.0, 0.0, 0.0, 1.0, 0.5, 1.0);
        VoxelShape post = Shapes.box(0.375, 0.0, 0.375, 0.625, 1.0, 0.625);
        VoxelShape tallFence = Shapes.box(0.375, 0.0, 0.375, 0.625, 1.5, 0.625);
        VoxelShape machineVis = machineComposite();
        VoxelShape machineOcc = machineOcclusion();

        List<ShapePair> pairs = List.of(
                new ShapePair("空视觉", Shapes.empty(), Shapes.block()),
                new ShapePair("空遮挡", Shapes.block(), Shapes.empty()),
                new ShapePair("整块与整块", Shapes.block(), Shapes.block()),
                new ShapePair("整块与复合", Shapes.block(), machineOcc),
                new ShapePair("复合与整块", machineVis, Shapes.block()),
                new ShapePair("相同半砖", slab, slab),
                new ShapePair("柱与半砖局部相交", post, slab),
                new ShapePair("复合机器双非整块", machineVis, machineOcc),
                new ShapePair("超格高栅栏与整块", tallFence, Shapes.block()),
                new ShapePair("超格高栅栏与复合", tallFence, machineOcc));

        BlockPos pos = new BlockPos(10, 64, -5);
        List<Vec3[]> rays = List.of(
                new Vec3[]{new Vec3(7.5, 64.5, -4.5), new Vec3(13.5, 64.5, -4.5)},
                new Vec3[]{new Vec3(8.0, 64.2, -3.0), new Vec3(12.5, 64.2, -6.5)},
                new Vec3[]{new Vec3(9.0, 64.85, -4.5), new Vec3(12.0, 64.85, -4.5)},
                new Vec3[]{new Vec3(10.5, 66.2, -4.5), new Vec3(10.5, 63.0, -4.5)},
                new Vec3[]{new Vec3(9.5, 65.25, -4.5), new Vec3(11.5, 65.25, -4.5)},
                new Vec3[]{new Vec3(9.1, 64.1, -4.1), new Vec3(11.1, 64.9, -4.1)});

        for (ShapePair pair : pairs) {
            for (Vec3[] ray : rays) {
                BlockHitResult expected = legacyClip(pair.visual(), pair.occlusion(), ray[0], ray[1], pos);
                BlockHitResult actual = ObservationVisibility.clipBlockShapes(
                        pair.visual(), pair.occlusion(), ray[0], ray[1], pos);
                String ctx = pair.label() + " start=" + ray[0] + " end=" + ray[1];
                if (expected == null) {
                    assertNull(actual, ctx + " 期望未命中");
                } else {
                    assertNotNull(actual, ctx + " 期望命中");
                    assertEquals(expected.getBlockPos(), actual.getBlockPos(), ctx);
                    assertEquals(expected.getDirection(), actual.getDirection(), ctx);
                    assertEquals(0.0, expected.getLocation().distanceTo(actual.getLocation()), 1.0e-9, ctx);
                }
            }
        }
    }

    @Test
    void 复合机器方块未命中与常规裁剪耗时低于每次布尔求交() {
        VoxelShape machineVis = machineComposite();
        VoxelShape machineOcc = machineOcclusion();
        BlockPos pos = new BlockPos(10, 64, -5);
        Vec3 missStart = new Vec3(8.0, 64.92, -4.05);
        Vec3 missEnd = new Vec3(13.0, 64.92, -4.05);
        Vec3 unitMissStart = new Vec3(8.0, 64.95, -4.5);
        Vec3 unitMissEnd = new Vec3(13.0, 64.95, -4.5);

        int warmup = 1_500;
        for (int i = 0; i < warmup; i++) {
            legacyClip(machineVis, machineOcc, missStart, missEnd, pos);
            ObservationVisibility.clipBlockShapes(machineVis, machineOcc, missStart, missEnd, pos);
            legacyClip(Shapes.block(), machineOcc, unitMissStart, unitMissEnd, pos);
            ObservationVisibility.clipBlockShapes(Shapes.block(), machineOcc, unitMissStart, unitMissEnd, pos);
        }

        int iterations = 6_000;
        long legacyStart = System.nanoTime();
        for (int i = 0; i < iterations; i++) {
            legacyClip(machineVis, machineOcc, missStart, missEnd, pos);
            legacyClip(Shapes.block(), machineOcc, unitMissStart, unitMissEnd, pos);
        }
        long legacyNanos = System.nanoTime() - legacyStart;

        long fastStart = System.nanoTime();
        for (int i = 0; i < iterations; i++) {
            ObservationVisibility.clipBlockShapes(machineVis, machineOcc, missStart, missEnd, pos);
            ObservationVisibility.clipBlockShapes(Shapes.block(), machineOcc, unitMissStart, unitMissEnd, pos);
        }
        long fastNanos = System.nanoTime() - fastStart;

        assertTrue(fastNanos < legacyNanos,
                () -> "优化裁剪应明显快于每次 Shapes.join：fastNs=" + fastNanos + ", legacyNs=" + legacyNanos);
    }

    // ---------- 判据本体的在线行为锁定 ----------

    /** 摆得下方块的离线世界替身：方块由测试逐格给，没给的按空气算。 */
    private static final class SightedLevel extends Level {
        private final Map<BlockPos, Block> blocks = new HashMap<>();
        private final boolean loaded;

        SightedLevel(boolean loaded) {
            super(null, Level.OVERWORLD,
                    new DamageTypeRegistries(),
                    Holder.direct(new DimensionType(OptionalLong.empty(), true, false, false, true, 1.0,
                            true, false, 0, 256, 256, BlockTags.INFINIBURN_OVERWORLD,
                            BuiltinDimensionTypes.OVERWORLD_EFFECTS, 0.0F,
                            new DimensionType.MonsterSettings(false, false, UniformInt.of(0, 0), 0))),
                    () -> null, false, false, 0L, 0);
            this.loaded = loaded;
        }

        /** 在这一格摆一种方块。 */
        void put(int x, int y, int z, Block block) {
            blocks.put(new BlockPos(x, y, z), block);
        }

        @Override public BlockState getBlockState(BlockPos pos) {
            Block block = blocks.get(pos.immutable());
            return block == null ? Blocks.AIR.defaultBlockState() : block.defaultBlockState();
        }

        @Override public FluidState getFluidState(BlockPos pos) { return Fluids.EMPTY.defaultFluidState(); }

        @Override public boolean isLoaded(BlockPos pos) { return loaded; }

        @Override public ChunkSource getChunkSource() {
            return new ChunkSource() {
                @Override public ChunkAccess getChunk(int x, int z, ChunkStatus status, boolean require) { return null; }
                @Override public void tick(BooleanSupplier hasTimeLeft, boolean tickChunks) {}
                @Override public String gatherStats() { return "offline"; }
                @Override public int getLoadedChunksCount() { return 0; }
                @Override public LevelLightEngine getLightEngine() { return null; }
                @Override public BlockGetter getLevel() { return SightedLevel.this; }
            };
        }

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

    /** 离线观察者替身：站在给定的世界与位置上，眼睛高度按原版玩家算。 */
    private static final class Seer extends Player {
        Seer(Level level, double x, double y, double z) {
            super(level, BlockPos.ZERO, 0.0F, new GameProfile(UUID.randomUUID(), "seer"));
            setPos(x, y, z);
        }

        @Override public void readAdditionalSaveData(CompoundTag tag) {}
        @Override public void addAdditionalSaveData(CompoundTag tag) {}
        @Override public boolean isCreative() { return false; }
        @Override public boolean isSpectator() { return false; }
    }

    /** 只登记伤害类型注册表的注册访问替身：Level 构造要建 DamageSources，逐个取伤害类型时给占位引用。 */
    private static final class DamageTypeRegistries implements RegistryAccess {
        private final Registry<DamageType> damageTypes = new MappedRegistry<>(Registries.DAMAGE_TYPE, Lifecycle.stable()) {
            @Override public Holder.Reference<DamageType> getHolderOrThrow(ResourceKey<DamageType> key) {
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

    /** 在 x=4 立一面 y=64..66、z=-1..1 的墙，face 给墙用的方块；开窗时 (4,65,0) 明确放回空气。 */
    private static void wallAt(SightedLevel level, Block block, boolean withWindow) {
        for (int y = 64; y <= 66; y++) {
            for (int z = -1; z <= 1; z++) {
                level.put(4, y, z, withWindow && y == 65 && z == 0 ? Blocks.AIR : block);
            }
        }
    }

    @Test
    void 隔整堵石墙的格子与实体看不见_开了窗就看得见() {
        SightedLevel level = new SightedLevel(true);
        wallAt(level, Blocks.STONE, false);
        Seer seer = new Seer(level, 0.5, 64.0, 0.5);
        BlockPos target = new BlockPos(8, 65, 0);
        assertFalse(ObservationVisibility.block(seer, target), "整堵墙挡住目标格的全部采样射线");
        assertFalse(ObservationVisibility.point(seer, new Vec3(8.5, 65.5, 0.5)), "整堵墙挡住目标点");

        wallAt(level, Blocks.STONE, true);
        assertTrue(ObservationVisibility.block(seer, target), "墙开了窗，穿窗的采样射线到得了目标格");
        assertTrue(ObservationVisibility.point(seer, new Vec3(8.5, 65.5, 0.5)), "穿窗的射线到得了目标点");
    }

    @Test
    void 玻璃与树叶不挡观察_石墙挡() {
        SightedLevel level = new SightedLevel(true);
        wallAt(level, Blocks.GLASS, false);
        Seer seer = new Seer(level, 0.5, 64.0, 0.5);
        assertTrue(ObservationVisibility.block(seer, new BlockPos(8, 65, 0)), "玻璃透光不挡观察");

        wallAt(level, Blocks.OAK_LEAVES, false);
        assertTrue(ObservationVisibility.block(seer, new BlockPos(8, 65, 0)), "树叶透光不挡观察");

        wallAt(level, Blocks.STONE, false);
        assertFalse(ObservationVisibility.block(seer, new BlockPos(8, 65, 0)));
    }

    @Test
    void 墙后的实体被挡_开窗或隔玻璃看得见() {
        SightedLevel level = new SightedLevel(true);
        wallAt(level, Blocks.STONE, false);
        Seer seer = new Seer(level, 0.5, 64.0, 0.5);
        Entity behind = new Seer(level, 8.5, 64.0, 0.5);
        assertFalse(ObservationVisibility.entity(seer, behind), "墙后的实体看不见");

        wallAt(level, Blocks.STONE, true);
        assertTrue(ObservationVisibility.entity(seer, behind), "开窗后身体边缘的采样射线到得了墙后的实体");

        wallAt(level, Blocks.GLASS, false);
        assertTrue(ObservationVisibility.entity(seer, behind), "玻璃墙后的实体看得见");
    }

    @Test
    void 半砖与墙块目标按实际外形分面采样() {
        SightedLevel level = new SightedLevel(true);
        // 目标格摆下半砖：外形只有盒子下半，采样点落在半砖实际外形上；看得见就是判据没把复合外形当空气或整格。
        level.put(8, 65, 0, Blocks.OAK_SLAB);
        Seer seer = new Seer(level, 0.5, 64.0, 0.5);
        assertTrue(ObservationVisibility.block(seer, new BlockPos(8, 65, 0)), "半砖的实际外形对着观察者，看得见");

        // 石墙块的外形是中心柱加数段裙边等多个盒子，分面采样要逐段试到命中为止。
        level.put(8, 65, 0, Blocks.COBBLESTONE_WALL);
        assertTrue(ObservationVisibility.block(seer, new BlockPos(8, 65, 0)), "复合外形的目标按分段外形采样后看得见");
    }

    @Test
    void 贴地掉落物隔一格台阶唇沿靠悬浮采样看见_隔两格高的墙仍然被挡() {
        SightedLevel level = new SightedLevel(true);
        // 站着的观察者（眼高 1.62）看台阶另一侧脚边的掉落物：一格台阶（顶在 y=65）挡住直视线
        // 与身体边缘的全部采样射线，但掉落物所在格上方的悬浮采样区（最高 64.85）的射线从台阶沿上方越过。
        level.put(1, 64, 0, Blocks.STONE);
        Seer seer = new Seer(level, 0.5, 64.0, 0.5);
        ItemEntity drop = new ItemEntity(EntityType.ITEM, level);
        drop.setItem(new ItemStack(Items.COBBLESTONE, 1));
        drop.setPos(2.5, 64.0, 0.5);
        assertTrue(ObservationVisibility.entity(seer, drop), "直视被台阶唇沿挡住，悬浮采样越过台阶沿看得见脚边掉落物");

        // 台阶加高一格变成两格高的墙：悬浮采样也被挡，不能隔墙透视。
        level.put(1, 65, 0, Blocks.STONE);
        assertFalse(ObservationVisibility.entity(seer, drop), "两格高的墙连悬浮采样也挡住");
    }

    @Test
    void 世界没加载的格子与点按看不见算() {
        SightedLevel level = new SightedLevel(false);
        Seer seer = new Seer(level, 0.5, 64.0, 0.5);
        assertFalse(ObservationVisibility.block(seer, new BlockPos(8, 65, 0)));
        assertFalse(ObservationVisibility.point(seer, new Vec3(8.5, 65.5, 0.5)));
    }
}
