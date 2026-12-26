// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.stream.Stream;

import com.mojang.authlib.GameProfile;
import com.mojang.serialization.Lifecycle;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.valueproviders.UniformInt;
import net.minecraft.world.TickRateManager;
import net.minecraft.world.damagesource.DamageScaling;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Sheep;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.alchemy.PotionBrewing;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.BlockGetter;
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
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.ticks.LevelTickAccess;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.navigation.spi.NavSolidEntityObstacles;
import org.maiwithu.maicraft.behavior.navigation.spi.MovingStructure;
import org.maiwithu.maicraft.behavior.navigation.spi.ObstacleSource;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 寻路快照障碍网格测试：角色乘坐的载具链不进网格，其他硬碰撞实体照常进网格。 */
class NavSnapshotCollectorTest {

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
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

    /** 只会报实体、没有方块地面的离线世界替身：方块查询一律返回空气，实体列表由测试手动给。 */
    private static final class OfflineLevel extends Level {
        private final List<Entity> entities;

        OfflineLevel(List<Entity> entities) {
            super(null, Level.OVERWORLD,
                    new DamageTypeRegistries(),
                    Holder.direct(new DimensionType(OptionalLong.empty(), true, false, false, true, 1.0,
                            true, false, 0, 256, 256, BlockTags.INFINIBURN_OVERWORLD,
                            BuiltinDimensionTypes.OVERWORLD_EFFECTS, 0.0F,
                            new DimensionType.MonsterSettings(false, false, UniformInt.of(0, 0), 0))),
                    () -> null, false, false, 0L, 0);
            this.entities = entities;
        }

        @Override
        public List<Entity> getEntities(Entity source, AABB box, Predicate<? super Entity> predicate) {
            // 与原版一致：排除查询发起者自己，再按范围与谓词筛。
            List<Entity> found = new ArrayList<>();
            for (Entity entity : entities) {
                if (entity == source) continue;
                if (!entity.getBoundingBox().intersects(box)) continue;
                if (predicate.test(entity)) found.add(entity);
            }
            return found;
        }

        @Override
        public ChunkSource getChunkSource() {
            // 离线世界没有任何加载区块：快照方块全按空气编码，只看实体障碍。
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

    /** 离线乘船角色替身：不用真实骑乘事件，直接声明自己坐在哪只实体上。 */
    private static final class OfflineRider extends Player {
        private final Entity mount;

        OfflineRider(Level level, Entity mount) {
            super(level, BlockPos.ZERO, 0.0F, new GameProfile(UUID.randomUUID(), "rider"));
            this.mount = mount;
        }

        @Override public void readAdditionalSaveData(CompoundTag tag) {}
        @Override public void addAdditionalSaveData(CompoundTag tag) {}
        @Override public boolean isCreative() { return false; }
        @Override public boolean isSpectator() { return false; }

        @Override public Entity getVehicle() {
            return mount;
        }
    }

    /** 按快照栅格化同一条下取整规则，遍历实体碰撞盒覆盖到的整格，交给检查。 */
    private static List<BlockPos> gridCellsOf(AABB box) {
        List<BlockPos> cells = new ArrayList<>();
        int x1 = (int) Math.floor(box.minX);
        int x2 = (int) Math.floor(box.maxX - 1.0e-4);
        int y1 = (int) Math.floor(box.minY);
        int y2 = (int) Math.floor(box.maxY - 1.0e-4);
        int z1 = (int) Math.floor(box.minZ);
        int z2 = (int) Math.floor(box.maxZ - 1.0e-4);
        for (int y = y1; y <= y2; y++) {
            for (int z = z1; z <= z2; z++) {
                for (int x = x1; x <= x2; x++) {
                    cells.add(new BlockPos(x, y, z));
                }
            }
        }
        return cells;
    }

    @Test
    void riddenBoatHullDoesNotEnterObstacleGridWhileParkedBoatDoes() {
        // 角色坐在船上：障碍来源刻意排除所乘船身；若快照另起一条直扫把船身栅格化回来，这条断言就会失败。
        OfflineLevel level = new OfflineLevel(new ArrayList<>());
        Boat riddenBoat = new Boat(EntityType.BOAT, level);
        riddenBoat.setPos(0.5, 64.0, 0.5);
        OfflineRider rider = new OfflineRider(level, riddenBoat);
        Boat parkedBoat = new Boat(EntityType.BOAT, level);
        parkedBoat.setPos(3.5, 64.0, 0.5); // 摆得离乘坐的船远两格，两只船的栅格格不重叠
        level.entities.add(riddenBoat);
        level.entities.add(rider);
        level.entities.add(parkedBoat);

        NavSnapshotCollector.CaptureRequest request = new NavSnapshotCollector.CaptureRequest(
                level, new BlockPos(0, 64, 0), 4, 4, 4,
                null, null, null, null,
                List.of(NavSolidEntityObstacles.INSTANCE),
                Set.of(),
                rider, null, null, null);
        LongSet blocked = NavSnapshotCollector.collectDynamicObstacles(request, -4, 60, -4, 4, 68, 4);

        for (BlockPos cell : gridCellsOf(riddenBoat.getBoundingBox())) {
            assertFalse(blocked.contains(BlockPos.asLong(cell.getX(), cell.getY(), cell.getZ())),
                    "乘坐中的船身格 " + cell + " 不该被当成障碍");
        }
        for (BlockPos cell : gridCellsOf(parkedBoat.getBoundingBox())) {
            assertTrue(blocked.contains(BlockPos.asLong(cell.getX(), cell.getY(), cell.getZ())),
                    "停靠的船身格 " + cell + " 应该进障碍网格");
        }
    }
    @Test
    void structureIdsInRidingSetDoNotEnterObstacleGrid() {
        // 正乘的电梯（MovingStructure 带编号）：快照栅格化按障碍服务的乘坐集合排除，轿厢不把脚下当墙；
        // 与 baritone 管线的 blocked(structure, riding) 同一份排除规则，登记乘坐前后网格差出轿厢本身。
        OfflineLevel level = new OfflineLevel(new ArrayList<>());
        OfflineRider rider = new OfflineRider(level, null);
        AABB cabin = new AABB(2, 64, 2, 4, 66, 4);
        MovingStructure elevator = new MovingStructure("elev1", List.of(cabin), cabin, true,
                new MovingStructure.Motion.Still(), null, false);
        ObstacleSource elevatorOnly = (lvl, viewer, region, sink) -> sink.add(elevator);

        NavSnapshotCollector.CaptureRequest riding = new NavSnapshotCollector.CaptureRequest(
                level, new BlockPos(0, 64, 0), 4, 4, 4,
                null, null, null, null,
                List.of(elevatorOnly), Set.of("elev1"),
                rider, null, null, null);
        LongSet blocked = NavSnapshotCollector.collectDynamicObstacles(riding, -4, 60, -4, 4, 68, 4);
        for (BlockPos cell : gridCellsOf(cabin)) {
            assertFalse(blocked.contains(BlockPos.asLong(cell.getX(), cell.getY(), cell.getZ())),
                    "正乘坐的轿厢格 " + cell + " 不该被当成障碍");
        }

        NavSnapshotCollector.CaptureRequest notRiding = new NavSnapshotCollector.CaptureRequest(
                level, new BlockPos(0, 64, 0), 4, 4, 4,
                null, null, null, null,
                List.of(elevatorOnly), Set.of(),
                rider, null, null, null);
        LongSet stillBlocked = NavSnapshotCollector.collectDynamicObstacles(notRiding, -4, 60, -4, 4, 68, 4);
        assertTrue(gridCellsOf(cabin).stream().anyMatch(cell ->
                        stillBlocked.contains(BlockPos.asLong(cell.getX(), cell.getY(), cell.getZ()))),
                "没登记乘坐时轿厢照常算障碍");
    }

    @Test
    void passiveAnimalCellsGoToSqueezableSetWhileObstacleGridStaysClear() {
        // 羊这类被动动物挡不住身体：不可入网格里不能有它的格（可挤过的障碍不算墙），
        // 另收进可挤过集合供算路加绕行偏好。
        OfflineLevel level = new OfflineLevel(new ArrayList<>());
        OfflineRider viewer = new OfflineRider(level, null);
        Sheep sheep = new Sheep(EntityType.SHEEP, level);
        sheep.setPos(3.5, 64.0, 0.5);
        level.entities.add(viewer);
        level.entities.add(sheep);

        NavSnapshotCollector.CaptureRequest request = new NavSnapshotCollector.CaptureRequest(
                level, new BlockPos(0, 64, 0), 4, 4, 4,
                null, null, null, null,
                List.of(NavSolidEntityObstacles.INSTANCE),
                Set.of(),
                viewer, null, null, null);
        LongSet blocked = NavSnapshotCollector.collectDynamicObstacles(request, -4, 60, -4, 4, 68, 4);
        LongSet squeezable = NavSnapshotCollector.collectSqueezableCells(request, -4, 60, -4, 4, 68, 4);

        for (BlockPos cell : gridCellsOf(sheep.getBoundingBox())) {
            assertFalse(blocked.contains(BlockPos.asLong(cell.getX(), cell.getY(), cell.getZ())),
                    "羊占据的格 " + cell + " 不能糊成不可入格");
            assertTrue(squeezable.contains(BlockPos.asLong(cell.getX(), cell.getY(), cell.getZ())),
                    "羊占据的格 " + cell + " 应进可挤过集合供算路绕行偏好");
        }
        // 敌对生物两份集合都不进：它归战斗域，不归寻路障碍。
        Zombie zombie = new Zombie(EntityType.ZOMBIE, level);
        zombie.setPos(1.5, 64.0, 2.5);
        level.entities.add(zombie);
        LongSet afterZombie = NavSnapshotCollector.collectSqueezableCells(request, -4, 60, -4, 4, 68, 4);
        for (BlockPos cell : gridCellsOf(zombie.getBoundingBox())) {
            assertFalse(afterZombie.contains(BlockPos.asLong(cell.getX(), cell.getY(), cell.getZ())),
                    "僵尸不属于可挤过的障碍");
        }
    }

    @Test
    void sparseFluidFallingAndPointOverlayKeepExactCellSemantics() {
        // 3x3x3 网格（x=0..2, y=0..2, z=0..2）：中心 (1,1,1) 放流体，(2,2,2) 放重力方块，其余填可挖实心格，
        // 另将 (0,0,0) 留为 UNLOADED 验证稀疏点叠加不会误标未加载区块。
        int size = 3;
        int[] cells = new int[size * size * size];
        int breakableSolid = NavCell.pack(NavCell.SOLID, NavCell.FULL_TOP_SIXTEENTHS,
                NavCell.FLAG_CAN_WALK_ON | NavCell.FLAG_BREAKABLE, 1);
        int unbreakableSolid = NavCell.pack(NavCell.SOLID, NavCell.FULL_TOP_SIXTEENTHS, NavCell.FLAG_CAN_WALK_ON, 15);
        Arrays.fill(cells, breakableSolid);
        cells[0] = NavCell.UNLOADED; // (0,0,0) 未加载
        cells[(1 * size + 1) * size + 0] = unbreakableSolid; // (0,1,1) 不可破坏

        LongArrayList fluids = new LongArrayList();
        fluids.add(BlockPos.asLong(1, 1, 1));
        LongArrayList fallings = new LongArrayList();
        fallings.add(BlockPos.asLong(2, 2, 2));
        NavSnapshotCollector.propagateInternalFluidAndFalling(fluids, fallings, 0, 0, 0, size, size, size, cells);

        // 流体正下方与可破坏水平邻格应标 FLAG_BREAK_FLUID；正上方与不可破坏邻格不标。
        assertTrue(NavCell.hasFlag(cells[(0 * size + 1) * size + 1], NavCell.FLAG_BREAK_FLUID), "流体正下方可挖格应标释液");
        assertTrue(NavCell.hasFlag(cells[(1 * size + 1) * size + 2], NavCell.FLAG_BREAK_FLUID), "流体东侧可挖格应标释液");
        assertTrue(NavCell.hasFlag(cells[(1 * size + 0) * size + 1], NavCell.FLAG_BREAK_FLUID), "流体北侧可挖格应标释液");
        assertTrue(NavCell.hasFlag(cells[(1 * size + 2) * size + 1], NavCell.FLAG_BREAK_FLUID), "流体南侧可挖格应标释液");
        assertFalse(NavCell.hasFlag(cells[(2 * size + 1) * size + 1], NavCell.FLAG_BREAK_FLUID), "流体正上方不应标释液");
        assertFalse(NavCell.hasFlag(cells[(1 * size + 1) * size + 0], NavCell.FLAG_BREAK_FLUID), "不可破坏格不应标释液");

        // 重力方块正下方应标 FLAG_BREAK_FALLING，水平邻格不标。
        assertTrue(NavCell.hasFlag(cells[(1 * size + 2) * size + 2], NavCell.FLAG_BREAK_FALLING), "落沙正下方应标塌落");
        assertFalse(NavCell.hasFlag(cells[(2 * size + 2) * size + 1], NavCell.FLAG_BREAK_FALLING), "落沙侧面不应标塌落");

        // 稀疏点叠加只标已加载且在界内的点，未加载格与越界点静默跳过。
        LongOpenHashSet points = new LongOpenHashSet();
        points.add(BlockPos.asLong(0, 0, 0)); // 未加载
        points.add(BlockPos.asLong(1, 2, 1)); // 已加载
        points.add(BlockPos.asLong(9, 9, 9)); // 越界
        NavSnapshotCollector.applySparsePointFlags(cells, 0, 0, 0, size, size, size, points, NavCell.FLAG_DYNAMIC_OBSTACLE);
        assertFalse(NavCell.hasFlag(cells[0], NavCell.FLAG_DYNAMIC_OBSTACLE), "未加载格不得叠加动态障碍");
        assertTrue(NavCell.hasFlag(cells[(2 * size + 1) * size + 1], NavCell.FLAG_DYNAMIC_OBSTACLE), "已加载格应叠加动态障碍");
    }
}
