// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.create;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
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
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.alchemy.PotionBrewing;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.BlockGetter;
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
import org.maiwithu.maicraft.behavior.approach.ApproachTarget;
import org.maiwithu.maicraft.behavior.approach.BringsPlayerClose;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.inventory.hands.GearChanges;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayouts;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.game.interaction.DigToolRule;
import org.maiwithu.maicraft.game.interaction.InteractionSender;
import org.maiwithu.maicraft.game.menu.MenuActions;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.GearSlotName;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.game.serverlink.ServerReads;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 挂锁链滑行的一段在走到站位这一步的回退：报价按远近排好的挂点候选，第一档被寻路判走不到
 * 时按次序回退到下一档重走，全都走不到才如实收场并带上试过的档数；走近报的程序错与收尾中
 * 的失败不是走不到，不回退。
 */
class ChainRideTest {

    @BeforeAll
    static void 引导方块注册表() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    // 两档挂点的几何（各是那台传动轮的环）：站位扫描按真几何判，第一档的站位 (1,64,0)，
    // 第二档的站位 (41,62,0)；走路成不成败与几何无关，由走近替身按脚本报。
    private static final ChainHangSpots.HangPoint FIRST =
            new ChainHangSpots.HangPoint(new BlockPos(0, 68, 0), null, new Vec3(1.25, 68.25, 0.5));
    private static final ChainHangSpots.HangPoint SECOND =
            new ChainHangSpots.HangPoint(new BlockPos(40, 66, 0), null, new Vec3(41.25, 66.25, 0.5));
    private static final BlockPos FIRST_SPOT = new BlockPos(1, 64, 0);
    private static final BlockPos SECOND_SPOT = new BlockPos(41, 62, 0);
    private static final BlockPos DESTINATION = new BlockPos(45, 62, 0);

    /** 走路层报的走不到：与实机现场同一句话形（走近把试过的站位交代完按到不了收场）。 */
    private static final Problem NO_ROUTE = Problem.of(Problem.Kind.UNREACHABLE,
            "没有能靠近目标的站位，试过 1 个位置：这条路走不通：没有能走到目标的路线");

    @Test
    void 第一档走到站位走不到_回退次近挂点重走() {
        World world = worldWithGround();
        WalkScript walks = new WalkScript()
                .enqueue(Fixed.failing(NO_ROUTE))
                .enqueue(Fixed.arriving());
        ChainRide ride = new ChainRide(offlineCompat(), services(world, walks), Permissions.DEFAULT,
                List.of(FIRST, SECOND), DESTINATION);

        assertTrue(ride.tick(TickContext.of(1, null)) instanceof ActionStatus.Running);
        assertEquals(List.of(FIRST_SPOT), walks.targets, "起步走向第一档挂点的站位");
        assertTrue(ride.tick(TickContext.of(2, null)) instanceof ActionStatus.Running,
                "第一档走不到的这一刻回退到次近挂点，整段不失败");
        assertEquals(List.of(FIRST_SPOT, SECOND_SPOT), walks.targets, "回退走向次近挂点的站位");
        assertTrue(ride.tick(TickContext.of(3, null)) instanceof ActionStatus.Running);
        assertTrue(ride.tick(TickContext.of(4, null)) instanceof ActionStatus.Running,
                "次近挂点走到位进对准挂索");
        assertTrue(ride.describe().contains("对准锁链"), "回退后挂的是次近挂点，不冒充失败");
    }

    @Test
    void 全部挂点都走不到_如实收场话术带试过的档数() {
        World world = worldWithGround();
        WalkScript walks = new WalkScript()
                .enqueue(Fixed.failing(NO_ROUTE))
                .enqueue(Fixed.failing(NO_ROUTE));
        ChainRide ride = new ChainRide(offlineCompat(), services(world, walks), Permissions.DEFAULT,
                List.of(FIRST, SECOND), DESTINATION);

        ride.tick(TickContext.of(1, null));
        ride.tick(TickContext.of(2, null));
        ActionStatus last = ride.tick(TickContext.of(3, null));
        assertTrue(last instanceof ActionStatus.Failed, "两档都走不到才收场");
        Problem problem = ((ActionStatus.Failed) last).problem();
        assertEquals(Problem.Kind.UNREACHABLE, problem.kind());
        assertTrue(problem.message().contains("试过 2 处"),
                "收场话术带上试过的档数：" + problem.message());
        assertTrue(problem.message().contains("没有能走到目标的路线"),
                "最后一档走不到的原因照实带出");
        assertEquals(2, walks.targets.size(), "两档各走近过一次，不重复试同一档");
    }

    @Test
    void 第一档能走到_不回退照旧挂上() {
        World world = worldWithGround();
        WalkScript walks = new WalkScript().enqueue(Fixed.arriving());
        ChainRide ride = new ChainRide(offlineCompat(), services(world, walks), Permissions.DEFAULT,
                List.of(FIRST, SECOND), DESTINATION);

        ride.tick(TickContext.of(1, null));
        ride.tick(TickContext.of(2, null));
        ride.tick(TickContext.of(3, null));
        assertTrue(ride.describe().contains("对准锁链"), "第一档走到位照旧进对准挂索");
        assertEquals(List.of(FIRST_SPOT), walks.targets, "次近挂点没被动用");
    }

    @Test
    void 走近报程序错_不是走不到_照原样收场不回退() {
        Problem crash = Problem.of(Problem.Kind.INTERNAL_ERROR, "寻路程序出错");
        World world = worldWithGround();
        WalkScript walks = new WalkScript().enqueue(Fixed.failing(crash));
        ChainRide ride = new ChainRide(offlineCompat(), services(world, walks), Permissions.DEFAULT,
                List.of(FIRST, SECOND), DESTINATION);

        ride.tick(TickContext.of(1, null));
        ActionStatus last = ride.tick(TickContext.of(2, null));
        assertTrue(last instanceof ActionStatus.Failed && ((ActionStatus.Failed) last).problem() == crash,
                "程序错换哪个挂点都一样会错，按原问题收场");
        assertEquals(1, walks.targets.size(), "程序错不回退下一档");
    }

    @Test
    void 收尾中走不到_照旧按原问题收场不回退() {
        World world = worldWithGround();
        WalkScript walks = new WalkScript().enqueue(Fixed.failing(NO_ROUTE));
        ChainRide ride = new ChainRide(offlineCompat(), services(world, walks), Permissions.DEFAULT,
                List.of(FIRST, SECOND), DESTINATION);

        ride.tick(TickContext.of(1, null));
        ride.requestSafeStop();
        ActionStatus last = ride.tick(TickContext.of(2, null));
        assertTrue(last instanceof ActionStatus.Failed && ((ActionStatus.Failed) last).problem().equals(NO_ROUTE),
                "收尾中走不到不再回退重走，照原问题如实收场");
        assertEquals(1, walks.targets.size(), "收尾中不换挂点");
    }

    @Test
    void 挂点候选编进线索_起步原样还原() {
        // 环挂点（没有连接）与连线段挂点（带相对连接）各编一档，分号排开；还原后按同一次序逐档相等。
        ChainHangSpots.HangPoint segment = new ChainHangSpots.HangPoint(new BlockPos(-10, 66, 0),
                new BlockPos(10, 0, 0), new Vec3(-5.0, 66.375, 0.0));
        String hint = ChainRideMode.encodeHint(List.of(FIRST, segment));
        assertEquals(List.of(FIRST, segment), ChainRideMode.decodeHint(hint));
    }

    /** 两档挂点各一块干草地的替身世界：站位的干、够得着、看得见按真几何判。 */
    private static World worldWithGround() {
        World world = new World();
        world.put(1, 63, 0, Blocks.GRASS_BLOCK.defaultBlockState());
        world.put(41, 61, 0, Blocks.GRASS_BLOCK.defaultBlockState());
        return world;
    }

    /** 记下每次走近要去的目标格，按排好的脚本交出走近动作替身；动过几次看目标格清单就知道。 */
    private static final class WalkScript implements BringsPlayerClose {
        final List<BlockPos> targets = new ArrayList<>();
        private final Deque<Action> queue = new ArrayDeque<>();

        WalkScript enqueue(Action action) {
            queue.add(action);
            return this;
        }

        @Override public Action toward(ApproachTarget target, Permissions permissions) {
            targets.add(target.anchorBlock());
            return queue.removeFirst();
        }
    }

    /** 按脚本推进的走近动作替身：脚本走完重复最后一条，收场由段自己调 close。 */
    private static final class Fixed implements Action {
        private final List<ActionStatus> script;
        private int index;

        private Fixed(ActionStatus... statuses) { this.script = List.of(statuses); }

        /** 一路走到位：先报一步推进，下一刻做完。 */
        static Fixed arriving() { return new Fixed(ActionStatus.progressed(), ActionStatus.done()); }

        /** 上路就失败：带着给定的问题。 */
        static Fixed failing(Problem problem) { return new Fixed(ActionStatus.failed(problem)); }

        @Override public ActionStatus tick(TickContext context) {
            return script.get(Math.min(index++, script.size() - 1));
        }

        @Override public String describe() { return "按脚本推进的走近"; }
    }

    /** 站位扫描用的角色与输入替身：指令收下不落键，交互提交口空着（走到站位这一步用不到）。 */
    private static PlayerContext context(Level level) {
        Player player = new Viewer(level);
        return new PlayerContext() {
            @Override public Level gameLevel() { return level; }
            @Override public Player player() { return player; }
            @Override public PlayerInput input() {
                return new PlayerInput() {
                    @Override public boolean automationOwnsControls() { return true; }
                    @Override public void applyMovement(PlayerInput.Movement movement, long requestTick) {}
                    @Override public void requestLook(float yaw, float pitch, long requestTick) {}
                    @Override public void clearLook() {}
                    @Override public void releaseAll() {}
                    @Override public void lookAt(Player player, Vec3 point) {}
                    @Override public void halt(Player player) {}
                };
            }
            @Override public InteractionSender interactionSender() { return null; }
            @Override public MenuActions menuActions() { return null; }
            @Override public boolean isCurrent() { return true; }
            @Override public boolean canInteractThisTick() { return false; }
            @Override public boolean tryClaimInteraction() { return false; }
        };
    }

    /** 一份只接走近替身的玩家行为服务：本刻角色指向替身上下文，走到站位这一步只经 approach 建走近动作。 */
    private static PlayerServices services(Level level, WalkScript walks) {
        Protection nobodyOwns = new Protection((dimension, x, y, z) -> Optional.empty(), List::of,
                name -> Optional.empty(), "self");
        GearChanges noGear = new GearChanges() {
            @Override public Optional<Action> wear(String itemId, GearSlotName slot) { return Optional.empty(); }
            @Override public Optional<Action> takeOff(GearSlotName slot) { return Optional.empty(); }
        };
        PlayerContext context = context(level);
        return new PlayerServices(() -> context, walks, new Interactions(null),
                itemId -> Optional.empty(),
                noGear, inner -> inner,
                (request, permissions) -> null, nobodyOwns, itemId -> Set.of(),
                MenuLayouts.VANILLA, new BlockScanService(), ServerReads.NONE,
                new BackpackView() {
                    @Override public List<BackpackStack> stacks() { return List.of(); }
                    @Override public int usedSlots() { return 0; }
                    @Override public int totalSlots() { return 36; }
                },
                DigToolRule.HELD);
    }

    /** 离线不接 Create 的联动替身：走到站位这一步不读任何 Create 状态，够建出一段就行。 */
    private static CreateCompat offlineCompat() {
        return new CreateCompat(stub(CreateKinetics.class), stub(CreateBelts.class), stub(CreateChainConveyors.class),
                new CreateChainRiding() {
                    @Override public boolean readable() { return true; }
                    @Override public Optional<Hang> riding() { return Optional.empty(); }
                    @Override public Optional<Hang> selected() { return Optional.empty(); }
                    @Override public boolean holdsRideable(Player player) { return false; }
                },
                stub(CreateStations.class), stub(CreateTools.class), stub(CreateValues.class),
                stub(CreateSchematics.class), stub(CreateFilters.class), stub(CreateLogistics.class),
                stub(CreateContraptions.class), stub(CreateElevators.class), stub(CreateRailways.class),
                stub(CreateClipboards.class));
    }

    /** 各接口一个什么都不答的动态替身：方法一律返回 null，只为够 CreateCompat 的构造。 */
    private static <T> T stub(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),
                new Class<?>[] { type }, (proxy, method, args) -> null));
    }

    /** 替身世界：摆过的格子按摆的算，没摆的都是虚空空气；游戏刻数走自己的计数。 */
    private static final class World extends Level {
        final Map<BlockPos, BlockState> blocks = new HashMap<>();
        private long ticks;

        World() {
            super(null, Level.OVERWORLD,
                    new DamageTypeRegistries(),
                    Holder.direct(new DimensionType(OptionalLong.empty(), true, false, false, true, 1.0,
                            true, false, 0, 256, 256, BlockTags.INFINIBURN_OVERWORLD,
                            BuiltinDimensionTypes.OVERWORLD_EFFECTS, 0.0F,
                            new DimensionType.MonsterSettings(false, false, UniformInt.of(0, 0), 0))),
                    () -> null, false, false, 0L, 0);
        }

        void put(int x, int y, int z, BlockState state) {
            blocks.put(new BlockPos(x, y, z), state);
        }

        @Override public long getGameTime() { return ++ticks; }

        @Override public BlockState getBlockState(BlockPos pos) {
            return blocks.getOrDefault(pos.immutable(), Blocks.VOID_AIR.defaultBlockState());
        }

        @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }

        @Override public int getHeight() { return 384; }
        @Override public int getMinBuildHeight() { return -64; }

        @Override public List<Entity> getEntities(Entity source, AABB box,
                Predicate<? super Entity> predicate) { return List.of(); }

        @Override public ChunkSource getChunkSource() {
            // 离线世界没有任何加载区块：方块查询全按替身世界的格子表处理。
            return new ChunkSource() {
                @Override public ChunkAccess getChunk(int x, int z, ChunkStatus status, boolean require) { return null; }
                @Override public void tick(BooleanSupplier hasTimeLeft, boolean tickChunks) {}
                @Override public String gatherStats() { return "offline"; }
                @Override public int getLoadedChunksCount() { return 0; }
                @Override public LevelLightEngine getLightEngine() { return null; }
                @Override public BlockGetter getLevel() { return World.this; }
            };
        }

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

    /** 离线角色替身：站位判断把它的视线摆进射线，走近距离按原版默认交互距离算。 */
    private static final class Viewer extends Player {
        Viewer(Level level) {
            super(level, BlockPos.ZERO, 0.0F, new GameProfile(UUID.randomUUID(), "walker"));
        }

        @Override public double getAttributeValue(Holder<Attribute> attribute) {
            // 离线替身不搭属性注册：走位距离按原版默认交互距离 4.5 格，够不够得着的几何照真判。
            return attribute.is(Attributes.BLOCK_INTERACTION_RANGE) ? 4.5 : super.getAttributeValue(attribute);
        }

        @Override public void readAdditionalSaveData(CompoundTag tag) {}
        @Override public void addAdditionalSaveData(CompoundTag tag) {}
        @Override public boolean isCreative() { return false; }
        @Override public boolean isSpectator() { return false; }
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
}
