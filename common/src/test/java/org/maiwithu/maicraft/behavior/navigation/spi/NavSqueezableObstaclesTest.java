// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.spi;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.function.BooleanSupplier;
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
import net.minecraft.world.damagesource.DamageScaling;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Sheep;
import net.minecraft.world.entity.animal.goat.Goat;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.entity.vehicle.Minecart;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 可挤过障碍（被动动物）分类测试：羊这类动物可挤过，僵尸、玩家、船、矿车不按可挤过处理。 */
class NavSqueezableObstaclesTest {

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
            // 离线世界没有任何加载区块：方块查询全按空气处理，只看实体。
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

    /** 离线步行角色替身：不接真实世界，只提供身份与占位实现。 */
    private static final class OfflineWalker extends Player {
        OfflineWalker(Level level) {
            super(level, BlockPos.ZERO, 0.0F, new GameProfile(UUID.randomUUID(), "walker"));
        }

        @Override public void readAdditionalSaveData(CompoundTag tag) {}
        @Override public void addAdditionalSaveData(CompoundTag tag) {}
        @Override public boolean isCreative() { return false; }
        @Override public boolean isSpectator() { return false; }
    }

    /** 让一只动物停在指定格中心：置位并冻结上一刻坐标，使其满足"静止"判据。 */
    private static Sheep parkedSheep(Level level, double x, double y, double z) {
        Sheep sheep = new Sheep(EntityType.SHEEP, level);
        sheep.setPos(x, y, z);
        sheep.xo = x;
        sheep.yo = y;
        sheep.zo = z;
        return sheep;
    }

    @Test
    void 羊这类被动动物算可挤过而僵尸玩家船矿车不算() {
        OfflineLevel level = new OfflineLevel(new ArrayList<>());
        OfflineWalker viewer = new OfflineWalker(level);
        Sheep sheep = parkedSheep(level, 2.5, 64.0, 0.5);
        Goat goat = new Goat(EntityType.GOAT, level);
        goat.setPos(4.5, 64.0, 0.5);
        Zombie zombie = new Zombie(EntityType.ZOMBIE, level);
        zombie.setPos(6.5, 64.0, 0.5);
        Boat boat = new Boat(EntityType.BOAT, level);
        boat.setPos(8.5, 64.0, 0.5);
        Minecart minecart = new Minecart(EntityType.MINECART, level);
        minecart.setPos(10.5, 64.0, 0.5);

        assertTrue(zombie instanceof Monster, "僵尸属于敌对生物类别，替身没认错对象");
        assertTrue(NavSqueezableObstacles.isSqueezable(sheep, viewer), "羊是可挤过的障碍");
        assertTrue(NavSqueezableObstacles.isSqueezable(goat, viewer), "山羊这类原版动物同样是可挤过的障碍");
        assertFalse(NavSqueezableObstacles.isSqueezable(zombie, viewer), "敌对生物不按可挤过处理");
        assertFalse(NavSqueezableObstacles.isSqueezable(boat, viewer), "船维持硬碰撞障碍处理");
        assertFalse(NavSqueezableObstacles.isSqueezable(minecart, viewer), "矿车不按可挤过处理");
        assertFalse(NavSqueezableObstacles.isSqueezable(viewer, viewer), "角色自身不算障碍");
        assertFalse(NavSqueezableObstacles.isSqueezable(null, viewer));

        // 角色与船维持各自现状：硬碰撞来源只认船这类，动物豁免后不再进实心名单。
        assertTrue(NavSolidEntityObstacles.isSolidObstacle(boat, viewer));
        assertFalse(NavSolidEntityObstacles.isSolidObstacle(sheep, viewer), "羊不再算实心障碍");
    }

    @Test
    void 自己拴绳牵着的动物不算可等可顶的障碍() {
        OfflineLevel level = new OfflineLevel(new ArrayList<>());
        OfflineWalker viewer = new OfflineWalker(level);
        Sheep companion = parkedSheep(level, 2.5, 64.0, 0.5);
        companion.setLeashedTo(viewer, false);
        Sheep stranger = parkedSheep(level, 4.5, 64.0, 0.5);

        assertTrue(NavSqueezableObstacles.isOwnLeashedCompanion(companion, viewer));
        assertFalse(NavSqueezableObstacles.isOwnLeashedCompanion(stranger, viewer));
        // 自家牵行的动物不参与"先等后顶开"，配速归拴绳牵行控速。
        assertFalse(NavSqueezableObstacles.waitsOnCell(companion, viewer, BlockPos.containing(2.5, 64.0, 0.5)),
                "自家拴绳随行动物不该触发停步等待");
        assertTrue(NavSqueezableObstacles.waitsOnCell(stranger, viewer, BlockPos.containing(4.5, 64.0, 0.5)),
                "旁人的羊静止占着要去的格时先等它走开");
    }

    @Test
    void 会走动的动物不触发停步等待() {
        OfflineLevel level = new OfflineLevel(new ArrayList<>());
        OfflineWalker viewer = new OfflineWalker(level);
        Sheep walking = new Sheep(EntityType.SHEEP, level);
        walking.setPos(6.5, 64.0, 0.5);
        walking.xo = 6.0;
        walking.yo = 64.0;
        walking.zo = 0.5;
        assertFalse(NavSqueezableObstacles.waitsOnCell(walking, viewer, BlockPos.containing(6, 64, 0)),
                "正在走动的羊马上就会离开，不停步等它");
    }

    @Test
    void 数得出一格上站着几只动物() {
        OfflineLevel level = new OfflineLevel(new ArrayList<>());
        OfflineWalker viewer = new OfflineWalker(level);
        level.entities.add(parkedSheep(level, 2.5, 64.0, 0.5));
        level.entities.add(parkedSheep(level, 2.4, 64.0, 0.6));
        level.entities.add(parkedSheep(level, 2.6, 64.0, 0.4));
        level.entities.add(parkedSheep(level, 9.5, 64.0, 0.5));
        level.entities.add(new ItemEntity(EntityType.ITEM, level));

        assertEquals(3, NavSqueezableObstacles.countBlocking(level, viewer, new BlockPos(2, 64, 0)),
                "同一格挤着的三只羊都数进去");
        assertEquals(1, NavSqueezableObstacles.countBlocking(level, viewer, new BlockPos(9, 64, 0)));
        assertEquals(0, NavSqueezableObstacles.countBlocking(level, viewer, new BlockPos(5, 64, 0)),
                "空格与掉落物都不算挡路动物");
    }

    @Test
    void 失败说明的只数是各挡路格上动物的并集() {
        OfflineLevel level = new OfflineLevel(new ArrayList<>());
        OfflineWalker viewer = new OfflineWalker(level);
        // 一只羊跨在 (2,64,0) 与 (3,64,0) 两格中间，另一只站在 (4,64,0)：并集 2 只，跨格的不重复计。
        level.entities.add(parkedSheep(level, 3.0, 64.0, 0.5));
        level.entities.add(parkedSheep(level, 4.5, 64.0, 0.5));
        String message = NavSqueezableObstacles.blockedMessage(
                List.of(new BlockPos(2, 64, 0), new BlockPos(3, 64, 0), new BlockPos(4, 64, 0)),
                viewer, level, "维持原话");
        assertTrue(message.contains("约 2 只"), "跨格的羊只数一次：" + message);

        // 空清单与格上无动物都维持原文。
        assertEquals("维持原话", NavSqueezableObstacles.blockedMessage(List.of(), viewer, level, "维持原话"));
        assertEquals("维持原话", NavSqueezableObstacles.blockedMessage(
                List.of(new BlockPos(6, 64, 0)), viewer, level, "维持原话"));
    }
}
