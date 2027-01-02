// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.create;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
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
import org.maiwithu.maicraft.game.interaction.PendingInteraction;
import org.maiwithu.maicraft.game.interaction.ScriptedInteractionSender;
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
 * 的失败不是走不到，不回退。岔口挂索另有一组：准星被挂点环旁的链段抢先命中时，选中的属于
 * 这条网络就按下使用键、挂上哪点不挑、选中别的网络照实拒绝，骑乘从实际挂乘的那台起算贪心；
 * 选不中的等待期对这条网络的各台续期 Create 的选中缓存（Create 自己的刷新会被懒惰刻优化
 * 压掉），续出来就按，续不出来耐心尽头照实收场。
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

    /** 走位用例里两台传动轮所在的网络台位集合；走位阶段不读准星选中，够建出一段就行。 */
    private static final Set<BlockPos> WALK_NETWORK_NODES = Set.of(FIRST.conveyor(), SECOND.conveyor());
    /** 岔口网络替身：中间那台挂两条段（一头到 (40,66,0)，一头到 (0,68,10)），(40,66,0) 又连 (46,66,-6)。 */
    private static final Set<BlockPos> JUNCTION_NODES = Set.of(new BlockPos(0, 68, 0), new BlockPos(40, 66, 0),
            new BlockPos(46, 66, -6), new BlockPos(0, 68, 10));
    /** 岔口的中间那台：预选的挂环在这里，准星射线常被它身上的链段抢先命中。 */
    private static final BlockPos JUNCTION = new BlockPos(0, 68, 0);
    /** 岔口旁边那条段的相对连接（指向 (40,66,0) 那头）：选中它是岔口挂环挂不上的现场。 */
    private static final BlockPos SIDE_LINK = new BlockPos(40, -2, 0);

    /** 走路层报的走不到：与实机现场同一句话形（走近把试过的站位交代完按到不了收场）。 */
    private static final Problem NO_ROUTE = Problem.of(Problem.Kind.UNREACHABLE,
            "没有能靠近目标的站位，试过 1 个位置：这条路走不通：没有能走到目标的路线");

    /**
     * 岔口挂索的替身现场：可编排的选中与挂乘、记提交现场的交互口（不真的按键，那会碰客户端单例）、
     * 记转向目标的输入与替身角色，一段按"三刻走到位、第四刻对准按下"备好。
     */
    private static final class JunctionScene {
        final World world = worldWithGround();
        final ScriptedRiding riding = new ScriptedRiding();
        final ScriptedInteractionSender sender = new ScriptedInteractionSender();
        final RecordingInput input = new RecordingInput();
        final Viewer viewer;
        final ChainRide ride;

        JunctionScene(BlockPos destination) {
            // 按键动作会碰客户端单例：替身只记提交现场，不真的执行按键。
            sender.runControlSubmissions = false;
            viewer = new Viewer(world);
            Map<BlockPos, Set<BlockPos>> links = new LinkedHashMap<>();
            links.put(JUNCTION, Set.of(SIDE_LINK, new BlockPos(0, 0, 10)));
            links.put(new BlockPos(40, 66, 0), Set.of(new BlockPos(-40, 2, 0), new BlockPos(6, 0, -6)));
            ride = new ChainRide(compat(riding, new ScriptedConnections(links)),
                    services(context(world, sender, input, viewer), new WalkScript().enqueue(Fixed.arriving())),
                    Permissions.DEFAULT, front -> true, JUNCTION_NODES, List.of(FIRST), destination);
        }
    }

    @Test
    void 第一档走到站位走不到_回退次近挂点重走() {
        World world = worldWithGround();
        WalkScript walks = new WalkScript()
                .enqueue(Fixed.failing(NO_ROUTE))
                .enqueue(Fixed.arriving());
        ChainRide ride = new ChainRide(offlineCompat(), services(world, walks), Permissions.DEFAULT,
                context -> true, WALK_NETWORK_NODES, List.of(FIRST, SECOND), DESTINATION);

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
                context -> true, WALK_NETWORK_NODES, List.of(FIRST, SECOND), DESTINATION);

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
                context -> true, WALK_NETWORK_NODES, List.of(FIRST, SECOND), DESTINATION);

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
                context -> true, WALK_NETWORK_NODES, List.of(FIRST, SECOND), DESTINATION);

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
                context -> true, WALK_NETWORK_NODES, List.of(FIRST, SECOND), DESTINATION);

        ride.tick(TickContext.of(1, null));
        ride.requestSafeStop();
        ActionStatus last = ride.tick(TickContext.of(2, null));
        assertTrue(last instanceof ActionStatus.Failed && ((ActionStatus.Failed) last).problem().equals(NO_ROUTE),
                "收尾中走不到不再回退重走，照原问题如实收场");
        assertEquals(1, walks.targets.size(), "收尾中不换挂点");
    }

    @Test
    void 网络台位与挂点候选编进线索_起步原样还原() {
        // 环挂点（没有连接）与连线段挂点（带相对连接）各编一档，网络台位与挂点用「!」分段；还原后一一相等。
        ChainHangSpots.HangPoint segment = new ChainHangSpots.HangPoint(new BlockPos(-10, 66, 0),
                new BlockPos(10, 0, 0), new Vec3(-5.0, 66.375, 0.0));
        Set<BlockPos> nodes = Set.of(new BlockPos(0, 68, 0), new BlockPos(40, 66, 0));
        ChainRideMode.Hint hint = ChainRideMode.decodeHint(ChainRideMode.encodeHint(nodes, List.of(FIRST, segment)));
        assertEquals(nodes, hint.networkNodes());
        assertEquals(List.of(FIRST, segment), hint.hangs());
    }

    @Test
    void 岔口挂环_准星被环旁链段抢先命中_选中的段属于这条网络就按下使用键() {
        JunctionScene scene = new JunctionScene(DESTINATION);
        // 岔口现场：预选挂点是中间那台的环，准星射线被它身上的链段抢先命中（选中的段与环不是同一点）。
        scene.riding.selected = Optional.of(new CreateChainRiding.Hang(JUNCTION, SIDE_LINK));
        scene.viewer.aimAt(FIRST.aim());

        // 走近替身先报一步推进、下一刻做完、再一刻收拢：三刻走到位进对准挂索，第四刻对准按下。
        assertTrue(scene.ride.tick(TickContext.of(1, null)) instanceof ActionStatus.Running);
        scene.ride.tick(TickContext.of(2, null));
        scene.ride.tick(TickContext.of(3, null));
        assertTrue(scene.ride.describe().contains("对准锁链"), "走到站位进对准挂索");
        scene.ride.tick(TickContext.of(4, null));
        assertEquals(1, scene.sender.submissions.size(), "选中的段属于这条网络，预检通过按下使用键");
        assertEquals(PendingInteraction.Kind.MOD_PROTOCOL, scene.sender.submissions.getFirst().kind());
        assertEquals("对着锁链按一下使用键", scene.sender.controlOperations.getFirst());

        // 挂上的不是预选的环而是环旁那条段：报出挂乘状态就算挂上，挂上哪一点由骑乘接着走。
        scene.riding.riding = Optional.of(new CreateChainRiding.Hang(JUNCTION, SIDE_LINK));
        assertTrue(scene.ride.ridingMatches(), "实际挂上的点不必等于预选挂点，挂在段上也是挂上");
        scene.sender.nextStatus = PendingInteraction.Status.CONFIRMED_APPLIED;
        scene.ride.tick(TickContext.of(5, null));
        assertTrue(scene.ride.describe().contains("挂在锁链上滑行"), "确认挂上进骑乘");
    }

    @Test
    void 选中属于别的网络_不按_照实说对不准() {
        JunctionScene scene = new JunctionScene(DESTINATION);
        // 附近另一张网的传动轮（不在这条网络的台位集合里）：选中的是这条线之外的段，不按。
        scene.riding.selected = Optional.of(new CreateChainRiding.Hang(new BlockPos(200, 70, 200), null));
        scene.viewer.aimAt(FIRST.aim());

        scene.ride.tick(TickContext.of(1, null));
        scene.ride.tick(TickContext.of(2, null));
        scene.ride.tick(TickContext.of(3, null));
        // 第四刻进对准挂索开始等选中，对准的耐心等到头照实收场。
        ActionStatus last = scene.ride.tick(TickContext.of(4, null));
        for (int now = 5; now <= 4 + ChainRide.AIM_PATIENCE_TICKS; now++) {
            last = scene.ride.tick(TickContext.of(now, null));
        }
        assertTrue(last instanceof ActionStatus.Failed, "对准的耐心等到头照实收场");
        Problem problem = ((ActionStatus.Failed) last).problem();
        assertEquals(Problem.Kind.UNREACHABLE, problem.kind());
        assertTrue(problem.message().contains("准星对不准这条锁链"), "拒绝话术不变：" + problem.message());
        assertTrue(scene.sender.submissions.isEmpty(), "选中的不属于这条网络，一次都不按");
    }

    @Test
    void 等待期选不中_对网络各台续期选中缓存_进对准先续一次满一个间隔再续() {
        JunctionScene scene = new JunctionScene(DESTINATION);
        // 缓存过期空转的现场：续期后也没有选中回来（不编排 selectedAfterRefresh）。
        scene.viewer.aimAt(FIRST.aim());
        scene.ride.tick(TickContext.of(1, null));
        scene.ride.tick(TickContext.of(2, null));
        scene.ride.tick(TickContext.of(3, null));
        assertTrue(scene.ride.describe().contains("对准锁链"), "走到站位进对准挂索");

        // 进对准的第一个选不中的刻先续一次，续的是整张网络的台位清单。
        scene.ride.tick(TickContext.of(4, null));
        assertEquals(1, scene.riding.refreshed.size(), "进对准选不中先续一次缓存");
        assertEquals(JUNCTION_NODES, Set.copyOf(scene.riding.refreshed.getFirst()), "续的是这条网络的各台");

        // 间隔之内的刻不重复续。
        for (int now = 5; now <= 13; now++) {
            scene.ride.tick(TickContext.of(now, null));
        }
        assertEquals(1, scene.riding.refreshed.size(), "间隔之内不重复续");

        // 满一个间隔再续一次。
        scene.ride.tick(TickContext.of(14, null));
        assertEquals(2, scene.riding.refreshed.size(), "满一个间隔再续一次");
    }

    @Test
    void 等待期续期选中缓存后选得到_同刻按下使用键挂上() {
        JunctionScene scene = new JunctionScene(DESTINATION);
        // 缓存过期空转的现场：进对准时准星什么都选不到；续期后 Create 选中的是岔口身上那条段。
        scene.riding.selectedAfterRefresh = Optional.of(new CreateChainRiding.Hang(JUNCTION, SIDE_LINK));
        scene.viewer.aimAt(FIRST.aim());

        scene.ride.tick(TickContext.of(1, null));
        scene.ride.tick(TickContext.of(2, null));
        scene.ride.tick(TickContext.of(3, null));
        // 第四刻进对准，选不中先续期，续完选中回来同刻就按。
        scene.ride.tick(TickContext.of(4, null));
        assertEquals(1, scene.riding.refreshed.size(), "选不中先续期一次");
        assertEquals(1, scene.sender.submissions.size(), "续期后选中属于这条网络，预检通过按下使用键");
        assertEquals(PendingInteraction.Kind.MOD_PROTOCOL, scene.sender.submissions.getFirst().kind());
        assertEquals("对着锁链按一下使用键", scene.sender.controlOperations.getFirst());

        // 挂上后确认进骑乘，岔口现场照旧走通。
        scene.riding.riding = Optional.of(new CreateChainRiding.Hang(JUNCTION, SIDE_LINK));
        scene.sender.nextStatus = PendingInteraction.Status.CONFIRMED_APPLIED;
        scene.ride.tick(TickContext.of(5, null));
        assertTrue(scene.ride.describe().contains("挂在锁链上滑行"), "确认挂上进骑乘");
    }

    @Test
    void 等待期续期后仍选不到_耐心尽头照实收场() {
        JunctionScene scene = new JunctionScene(DESTINATION);
        scene.viewer.aimAt(FIRST.aim());
        scene.ride.tick(TickContext.of(1, null));
        scene.ride.tick(TickContext.of(2, null));
        scene.ride.tick(TickContext.of(3, null));
        // 进对准开始等，等待期里一直在续期，但选中一直没回来：是站位看不见或够不着，照实收场。
        ActionStatus last = scene.ride.tick(TickContext.of(4, null));
        for (int now = 5; now <= 4 + ChainRide.AIM_PATIENCE_TICKS; now++) {
            last = scene.ride.tick(TickContext.of(now, null));
        }
        assertTrue(last instanceof ActionStatus.Failed, "续期也续不出选中，耐心尽头照实收场");
        Problem problem = ((ActionStatus.Failed) last).problem();
        assertEquals(Problem.Kind.UNREACHABLE, problem.kind());
        assertTrue(problem.message().contains("准星对不准这条锁链"), "拒绝话术不变：" + problem.message());
        assertTrue(scene.sender.submissions.isEmpty(), "一直没选中，一次都不按");
        assertTrue(scene.riding.refreshed.size() >= 3, "等待期里一直在续期：" + scene.riding.refreshed.size());
    }

    @Test
    void 骑乘贪心从实际挂乘的那台起算_朝向正确的那条连接() {
        // 目的地在岔口另一头那台 (46,66,-6) 的下方：从实际滑到的 (40,66,0) 起算该朝 (6,0,-6) 那条转头；
        // 若按预选挂环的那台 (0,68,0) 起算，会朝 (40,-2,0) 那条转头（z 分量近乎 0），这里的断言就挂了。
        JunctionScene scene = new JunctionScene(new BlockPos(46, 62, -6));
        scene.riding.selected = Optional.of(new CreateChainRiding.Hang(JUNCTION, SIDE_LINK));
        scene.viewer.aimAt(FIRST.aim());
        scene.ride.tick(TickContext.of(1, null));
        scene.ride.tick(TickContext.of(2, null));
        scene.ride.tick(TickContext.of(3, null));
        scene.ride.tick(TickContext.of(4, null));
        scene.sender.nextStatus = PendingInteraction.Status.CONFIRMED_APPLIED;
        scene.ride.tick(TickContext.of(5, null));

        // 实际滑到了岔口另一头那台 (40,66,0)：骑乘从这一台起算贪心，不是预选挂环的 (0,68,0)。
        scene.riding.riding = Optional.of(new CreateChainRiding.Hang(new BlockPos(40, 66, 0), null));
        scene.ride.tick(TickContext.of(6, null));
        assertEquals(2, scene.input.looks.size(), "对准一转、骑乘选定连接再一转");
        Vec3 direction = scene.input.looks.getLast().subtract(scene.viewer.getEyePosition());
        assertTrue(direction.x > 1.5, "朝 (46,66,-6) 那条连接的水平方向转头：" + direction);
        assertTrue(direction.z < -1.5, "朝向带出连接的 z 分量（从预选挂环起算会近乎为 0）：" + direction);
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

    /** 记下每次转头目标点的输入替身：其余指令收下不落键，骑乘朝向核对看这份记录。 */
    private static final class RecordingInput implements PlayerInput {
        final List<Vec3> looks = new ArrayList<>();

        @Override public boolean automationOwnsControls() { return true; }
        @Override public void applyMovement(PlayerInput.Movement movement, long requestTick) {}
        @Override public void requestLook(float yaw, float pitch, long requestTick) {}
        @Override public void clearLook() {}
        @Override public void releaseAll() {}
        @Override public void lookAt(Player player, Vec3 point) { looks.add(point); }
        @Override public void halt(Player player) {}
    }

    /** 站位扫描用的角色与输入替身：指令收下不落键，交互提交口空着（走到站位这一步用不到）。 */
    private static PlayerContext context(Level level) {
        return context(level, null, new RecordingInput(), new Viewer(level));
    }

    /** 挂索按键用的替身上下文：交互提交与输入照测试现场给，角色也照给（要对准得摆它的视线）。 */
    private static PlayerContext context(Level level, InteractionSender sender, PlayerInput input, Player viewer) {
        return new PlayerContext() {
            @Override public Level gameLevel() { return level; }
            @Override public Player player() { return viewer; }
            @Override public PlayerInput input() { return input; }
            @Override public InteractionSender interactionSender() { return sender; }
            @Override public MenuActions menuActions() { return null; }
            @Override public boolean isCurrent() { return true; }
            @Override public boolean canInteractThisTick() { return false; }
            @Override public boolean tryClaimInteraction() { return false; }
        };
    }

    /** 一份只接走近替身的玩家行为服务：本刻角色指向替身上下文，走到站位这一步只经 approach 建走近动作。 */
    private static PlayerServices services(Level level, WalkScript walks) {
        return services(context(level), walks);
    }

    /** 同一份玩家行为服务，上下文由调用方给（挂索按键用例要带交互提交与记录转向的输入）。 */
    private static PlayerServices services(PlayerContext context, WalkScript walks) {
        Protection nobodyOwns = new Protection((dimension, x, y, z) -> Optional.empty(), List::of,
                name -> Optional.empty(), "self");
        GearChanges noGear = new GearChanges() {
            @Override public Optional<Action> wear(String itemId, GearSlotName slot) { return Optional.empty(); }
            @Override public Optional<Action> takeOff(GearSlotName slot) { return Optional.empty(); }
        };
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
        return compat(new CreateChainRiding() {
            @Override public boolean readable() { return true; }
            @Override public Optional<Hang> riding() { return Optional.empty(); }
            @Override public Optional<Hang> selected() { return Optional.empty(); }
            @Override public boolean holdsRideable(Player player) { return false; }
        }, stub(CreateChainConveyors.class));
    }

    /** 联动替身组装：挂乘与选中、连接表照测试现场给的回答，其余接口照旧是空答的替身。 */
    private static CreateCompat compat(CreateChainRiding riding, CreateChainConveyors chains) {
        return new CreateCompat(stub(CreateKinetics.class), stub(CreateBelts.class), chains,
                riding,
                stub(CreateStations.class), stub(CreateTools.class), stub(CreateValues.class),
                stub(CreateSchematics.class), stub(CreateFilters.class), stub(CreateLogistics.class),
                stub(CreateContraptions.class), stub(CreateElevators.class), stub(CreateRailways.class),
                stub(CreateClipboards.class));
    }

    /** 可编排的挂乘与选中替身：准星选中哪段、此刻挂没挂在哪段，测试现场随时改；续期调用按次记下
     *  台位清单，并可编排续期后选中的那一段（缓存过期、续期后才选得到的现场）。 */
    private static final class ScriptedRiding implements CreateChainRiding {
        Optional<Hang> selected = Optional.empty();
        Optional<Hang> riding = Optional.empty();
        /** 续期调用把选中改成的那一段：默认不改编排，给值就是"续完缓存选得到了"。 */
        Optional<Hang> selectedAfterRefresh = Optional.empty();
        /** 每次续期收到的台位清单，按收到顺序记。 */
        final List<List<BlockPos>> refreshed = new ArrayList<>();

        @Override public boolean readable() { return true; }
        @Override public Optional<Hang> riding() { return riding; }
        @Override public Optional<Hang> selected() { return selected; }
        @Override public boolean holdsRideable(Player player) { return true; }

        @Override public void refreshSelectionCache(List<BlockPos> conveyors) {
            refreshed.add(conveyors);
            selectedAfterRefresh.ifPresent(hang -> selected = Optional.of(hang));
        }
    }

    /** 连接表替身：哪台连着哪几台按摆的答（相对位），几何与配额这些没接的按没读到回答。 */
    private static final class ScriptedConnections implements CreateChainConveyors {
        private final Map<BlockPos, Set<BlockPos>> links;

        ScriptedConnections(Map<BlockPos, Set<BlockPos>> links) { this.links = links; }

        @Override public Optional<Set<BlockPos>> connections(Level level, BlockPos at) {
            return Optional.ofNullable(links.get(at));
        }

        @Override public int chainCost(BlockPos delta) { return 1; }
        @Override public int maxLength() { return 32; }
        @Override public int maxConnections() { return 4; }

        @Override public Optional<CreateChainConveyors.ConnectionGeometry> connectionGeometry(Level level,
                BlockPos at, BlockPos relative) {
            return Optional.empty();
        }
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

        // 把替身角色的视线摆到瞄准点方向（照 Minecraft 的 yaw/pitch 定义换算角度），对准判断按真几何过。
        void aimAt(Vec3 point) {
            Vec3 direction = point.subtract(getEyePosition()).normalize();
            setRot((float) Math.toDegrees(Math.atan2(-direction.x, direction.z)),
                    (float) -Math.toDegrees(Math.asin(direction.y)));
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
