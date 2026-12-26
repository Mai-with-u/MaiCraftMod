// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.stream.Stream;

import com.mojang.serialization.Lifecycle;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.TickRateManager;
import net.minecraft.world.damagesource.DamageScaling;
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
import net.minecraft.tags.BlockTags;
import net.minecraft.util.valueproviders.UniformInt;

/**
 * 引擎测试共用的离线世界替身：只会报实体、没有方块地面，方块查询一律返回空气，
 * 实体列表由测试手动给。为生物替身提供构造所需的完整 Level 实例（活体实体构造要读世界）。
 */
final class NavOfflineLevelDouble extends Level {

    /** 建一个空世界：实体清单由测试随后往 {@link #entities} 里添。 */
    static NavOfflineLevelDouble empty() {
        return new NavOfflineLevelDouble(new ArrayList<>());
    }

    /** 这些实体装进世界；与 {@link #entities} 是同一份清单，可继续增删。 */
    final List<Entity> entities;

    private NavOfflineLevelDouble(List<Entity> entities) {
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
            @Override public BlockGetter getLevel() { return NavOfflineLevelDouble.this; }
        };
    }

    @Override public BlockState getBlockState(BlockPos pos) { return Blocks.VOID_AIR.defaultBlockState(); }
    @Override public FluidState getFluidState(BlockPos pos) { return Fluids.EMPTY.defaultFluidState(); }

    @Override public boolean isLoaded(BlockPos pos) { return false; }

    @Override public void sendBlockUpdated(BlockPos pos, BlockState oldState, BlockState newState, int flags) {}

    @Override public void playSeededSound(Player source, double x, double y, double z,
                                          Holder<SoundEvent> sound,
                                          SoundSource category,
                                          float volume, float pitch, long seed) {}

    @Override public void playSeededSound(Player source, Entity emitter,
                                          Holder<SoundEvent> sound,
                                          SoundSource category,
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

    /**
     * 只登记伤害类型注册表的注册访问替身：Level 构造要建 DamageSources，会逐个取伤害类型；
     * 离线测试没有原版数据包注册表，任何要的伤害类型都当场给一个占位引用。
     */
    private static final class DamageTypeRegistries implements RegistryAccess {
        /** 伤害类型注册表替身：不查表，按要的键直接给占位伤害类型。 */
        private final Registry<DamageType> damageTypes =
                new MappedRegistry<>(Registries.DAMAGE_TYPE, Lifecycle.stable()) {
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
}
