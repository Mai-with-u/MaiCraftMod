// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.perception;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import net.minecraft.world.item.alchemy.PotionBrewing;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.lighting.LevelLightEngine;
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
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.TickRateManager;
import net.minecraft.world.ticks.LevelTickAccess;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.game.world.BlockVisibilityTable;
import org.maiwithu.maicraft.game.world.EntityVisibilityTable;

/**
 * 模组的东西看不看得见的判断走两张看得见结论表：方块格同一刻问几遍只做一遍世界读取，
 * 下一刻档期内沿用；实体读感知已经算好的结论、没算过的报不可见，反复问不做新的世界读取；
 * 点没有表，当刻现算。
 */
class TableVisibilityTest {

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static final BlockPos TARGET = new BlockPos(8, 65, 0);

    /** 摆得下方块并数世界读取的离线世界替身：方块由测试逐格给，没给的按空气算。 */
    private static final class CountingLevel extends Level {
        private final Map<BlockPos, Block> blocks = new HashMap<>();
        /** 世界被读了多少次方块：第二次读的次数差就是同一格有没有重算射线。 */
        int blockReads;

        CountingLevel() {
            super(null, Level.OVERWORLD, new DamageTypeRegistries(),
                    Holder.direct(new DimensionType(OptionalLong.empty(), true, false, false, true, 1.0,
                            true, false, 0, 256, 256, BlockTags.INFINIBURN_OVERWORLD,
                            BuiltinDimensionTypes.OVERWORLD_EFFECTS, 0.0F,
                            new DimensionType.MonsterSettings(false, false, UniformInt.of(0, 0), 0))),
                    () -> null, false, false, 0L, 0);
        }

        void put(int x, int y, int z, Block block) {
            blocks.put(new BlockPos(x, y, z), block);
        }

        @Override public BlockState getBlockState(BlockPos pos) {
            blockReads++;
            Block block = blocks.get(pos.immutable());
            return block == null ? Blocks.AIR.defaultBlockState() : block.defaultBlockState();
        }

        @Override public FluidState getFluidState(BlockPos pos) { return Fluids.EMPTY.defaultFluidState(); }

        @Override public boolean isLoaded(BlockPos pos) { return true; }

        @Override public ChunkSource getChunkSource() {
            return new ChunkSource() {
                @Override public ChunkAccess getChunk(int x, int z, ChunkStatus status, boolean require) { return null; }
                @Override public void tick(BooleanSupplier hasTimeLeft, boolean tickChunks) {}
                @Override public String gatherStats() { return "offline"; }
                @Override public int getLoadedChunksCount() { return 0; }
                @Override public LevelLightEngine getLightEngine() { return null; }
                @Override public BlockGetter getLevel() { return CountingLevel.this; }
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

    /** 离线观察者替身：站在给定的世界与位置上。 */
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

    /** 在 x=4 立一面 y=64..66、z=-1..1 的墙，(4,65,0) 开窗：模组问窗后的东西时射线穿窗到得了。 */
    private static CountingLevel wallWithWindow() {
        CountingLevel level = new CountingLevel();
        for (int y = 64; y <= 66; y++) {
            for (int z = -1; z <= 1; z++) {
                level.put(4, y, z, y == 65 && z == 0 ? Blocks.AIR : Blocks.STONE);
            }
        }
        return level;
    }

    @Test
    void 同刻反复问同一格只做一遍世界读取_下一刻档期内沿用() {
        CountingLevel level = wallWithWindow();
        Seer seer = new Seer(level, 0.5, 64.0, 0.5);
        BlockVisibilityTable blocks = new BlockVisibilityTable();
        TableVisibility visibility = new TableVisibility(new EntityVisibilityTable(), blocks);

        blocks.beginTick(level, 100L, seer.getEyePosition());
        assertTrue(visibility.block(seer, TARGET), "穿窗的射线到得了窗后的格子");
        int readsAfterFirstQuery = level.blockReads;
        assertTrue(readsAfterFirstQuery > 0, "第一次问要现算，读了世界");

        // 联动各路同刻反复问同一格（车站、楼层触点、棋盘都常挤在同一格附近）：全部走表，不再做任何世界读取。
        for (int i = 0; i < 5; i++) {
            assertTrue(visibility.block(seer, TARGET));
        }
        assertEquals(readsAfterFirstQuery, level.blockReads, "同一刻再问同一格不重复射线");

        // 下一刻眼位没动、还在档期内：结论沿用，也不做新的世界读取。
        blocks.beginTick(level, 101L, seer.getEyePosition());
        assertTrue(visibility.block(seer, TARGET));
        assertEquals(readsAfterFirstQuery, level.blockReads, "档期内沿用表内结论");

        // 整堵墙挡住时同样只算一遍，结论是看不见。
        CountingLevel solid = new CountingLevel();
        for (int y = 64; y <= 66; y++) {
            for (int z = -1; z <= 1; z++) {
                solid.put(4, y, z, Blocks.STONE);
            }
        }
        Seer solidSeer = new Seer(solid, 0.5, 64.0, 0.5);
        BlockVisibilityTable solidBlocks = new BlockVisibilityTable();
        TableVisibility solidVisibility = new TableVisibility(new EntityVisibilityTable(), solidBlocks);
        solidBlocks.beginTick(solid, 100L, solidSeer.getEyePosition());
        assertFalse(solidVisibility.block(solidSeer, TARGET), "整堵墙挡住目标格");
        int solidReads = solid.blockReads;
        assertFalse(solidVisibility.block(solidSeer, TARGET));
        assertEquals(solidReads, solid.blockReads, "看不见的结论同样进表，不重复射线");
    }

    @Test
    void 实体读感知算好的结论_没算过的报不可见_反复问不做新的世界读取() {
        CountingLevel level = wallWithWindow();
        Seer seer = new Seer(level, 0.5, 64.0, 0.5);
        EntityVisibilityTable entities = new EntityVisibilityTable();
        TableVisibility visibility = new TableVisibility(entities, new BlockVisibilityTable());

        ItemEntity drop = new ItemEntity(EntityType.ITEM, level);
        drop.setItem(new ItemStack(Items.COBBLESTONE, 1));
        drop.setPos(8.5, 64.0, 0.5);

        // 感知每刻的推进顺序：开清扫、登记见到的、按预算重算——模组后问，读到的就是这一刻算好的结论。
        entities.beginTick(level, 100L, seer.getEyePosition());
        double distSq = seer.getEyePosition().distanceToSqr(drop.position());
        assertFalse(entities.seen(drop, distSq, false), "新实体这一刻先排进重算，返回上一刻的结论（还没有，报不可见）");
        entities.refreshDue(seer, seer.getEyePosition());
        assertTrue(visibility.entity(drop), "重算后窗后的掉落物看得见");
        int readsAfterRefresh = level.blockReads;
        assertTrue(readsAfterRefresh > 0);

        // 模组各路反复问同一只实体：纯读表，不做任何新的世界读取。
        for (int i = 0; i < 5; i++) {
            assertTrue(visibility.entity(drop));
        }
        assertEquals(readsAfterRefresh, level.blockReads, "读表内结论不重复射线");

        // 没进过表（没被感知登记过）的实体报不可见，也不做世界读取。
        ItemEntity stranger = new ItemEntity(EntityType.ITEM, level);
        stranger.setItem(new ItemStack(Items.DIAMOND, 1));
        stranger.setPos(2.5, 64.0, 0.5);
        assertFalse(visibility.entity(stranger), "表里没算过的实体报不可见，不能报成看见");
        assertEquals(readsAfterRefresh, level.blockReads);
    }

    @Test
    void 点没有表_当刻现算() {
        CountingLevel level = wallWithWindow();
        Seer seer = new Seer(level, 0.5, 64.0, 0.5);
        TableVisibility visibility = new TableVisibility(new EntityVisibilityTable(), new BlockVisibilityTable());

        Vec3 behindWindow = new Vec3(8.5, 65.5, 0.0);
        assertTrue(visibility.point(seer, behindWindow), "穿窗的射线到得了窗后的点");
        int reads = level.blockReads;
        assertTrue(visibility.point(seer, behindWindow));
        assertTrue(level.blockReads >= reads, "点没有表，每次当刻现算，不做缓存承诺");
    }
}
