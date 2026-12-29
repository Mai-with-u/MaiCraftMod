// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import org.maiwithu.maicraft.game.interaction.InteractionSender;
import org.maiwithu.maicraft.game.menu.MenuActions;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.inventory.hands.MovesToMainhand;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.WalkReport;
import org.maiwithu.maicraft.behavior.navigation.WalkRun;
import org.maiwithu.maicraft.behavior.navigation.WalkTo;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.game.world.EndExitPortal;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.Target;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.CloseReason;
import org.maiwithu.maicraft.kernel.task.Task;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TickResult;
import org.maiwithu.maicraft.behavior.travel.modes.NetherPortalFrame;
import org.maiwithu.maicraft.behavior.travel.modes.UsesBlocks;
import org.maiwithu.maicraft.behavior.travel.planning.TravelWorldView;
import org.maiwithu.maicraft.behavior.travel.modes.PortalFinder;
import org.maiwithu.maicraft.behavior.travel.modes.DimensionWorldView;
import org.maiwithu.maicraft.behavior.travel.modes.DimensionRoute;

/** 跨维度出行的离线测试替身：摆现场、演找门与用品、摆折跃门与扔珍珠，不碰游戏对象。 */
public final class DimensionFakes {

    private DimensionFakes() {}

    /** 现场替身：维度、脚下、找门脚本、门活没活、身体沾没沾门格、方块表、身上有什么。 */
    public static final class FakeWorld implements DimensionWorldView {
        public String dimension = DimensionRoute.OVERWORLD;
        public BlockPos feet = new BlockPos(0, 64, 0);
        public String carried;
        public String held;
        public int generatingTicks;
        public boolean formed;

        @Override public boolean held(String item) {
            return item.equals(held);
        }

        @Override public boolean generating(NetherPortalFrame frame) {
            return generatingTicks-- > 0;
        }

        @Override public boolean active(NetherPortalFrame frame) {
            // 提示消失两刻后才收到实体，检验任务不会把两个包之间的空档当作失败。
            return formed && generatingTicks <= -2 || DimensionWorldView.super.active(frame);
        }
        /** 身上的物品栈：数黑曜石、挑石料用；carries 也认这里面的。 */
        public final List<BackpackStack> stacks = new ArrayList<>();
        public boolean touching;
        public boolean cooling;
        public int landingDelay;

        @Override public boolean portalCooling() {
            return cooling;
        }

        @Override public boolean landingLoaded() {
            if (landingDelay == 0) return true;
            landingDelay--;
            return false;
        }

        /** stepAsideCell 的答案；没给就给门口旁一格。 */
        public BlockPos aside = new BlockPos(3, 64, 0);
        public final Map<BlockPos, BlockState> blocks = new HashMap<>();
        public final Set<Block> alivePortals = new HashSet<>();
        public final Map<Block, Boolean> alive = new HashMap<>();
        public final Deque<PortalFinder.Round> portalRounds = new ArrayDeque<>();
        public final Deque<Scan> blockScans = new ArrayDeque<>();
        /** 身体沾没沾门格的脚本：每步可以先跑一段现场改动（比如把维度换过去），再回答这一刻沾没沾。 */
        public final Deque<Map.Entry<Boolean, Runnable>> touchScript = new ArrayDeque<>();
        /** 出口门门心（门洞那一层）与那一片加载没有；亮没亮照方块表按出口门的认法算。 */
        public BlockPos exitCenter = new BlockPos(0, 60, 0);
        public boolean exitLoaded = true;
        /** 终末之诗在不在屏幕上、被关了几次；关掉时跑一段现场改动（比如把人送回主世界）。 */
        public boolean poemShowing;
        public int poemCloses;
        public Runnable onPoemClosed;

        public void putPortal(Block block, BlockPos cell) {
            alivePortals.add(block);
            blocks.put(cell, portalState(block));
        }

        public static BlockState portalState(Block block) {
            return (block == Blocks.NETHER_PORTAL ? Blocks.NETHER_PORTAL : Blocks.END_PORTAL)
                    .defaultBlockState();
        }

        public void enqueuePortals(PortalFinder.Round... rounds) {
            for (PortalFinder.Round round : rounds) {
                portalRounds.add(round);
            }
        }

        public void enqueueScan(Scan... scans) {
            for (Scan scan : scans) {
                blockScans.add(scan);
            }
        }

        @Override public String currentDimension() {
            return dimension;
        }

        @Override public BlockPos feet() {
            return feet;
        }

        @Override public PortalFinder.Round scanPortals(Block portalBlock, int searchDistance, Set<Long> attempted) {
            return portalRounds.isEmpty() ? new PortalFinder.Round(List.of(), true) : portalRounds.remove();
        }

        @Override public boolean portalAlive(Block portalBlock, BlockPos cell) {
            if (alive.containsKey(portalBlock)) {
                return alive.get(portalBlock);
            }
            BlockState state = blocks.get(cell);
            return state != null && state.is(portalBlock);
        }

        @Override public boolean touchesPortal(Block portalBlock, Set<Long> portalCells) {
            if (!touchScript.isEmpty()) {
                Map.Entry<Boolean, Runnable> step = touchScript.poll();
                if (step.getValue() != null) {
                    step.getValue().run();
                }
                return step.getKey();
            }
            return touching;
        }

        @Override public Optional<BlockPos> stepAsideCell() {
            return Optional.ofNullable(aside);
        }

        @Override public Optional<BlockState> stateAt(BlockPos cell) {
            return Optional.ofNullable(blocks.get(cell));
        }

        @Override public boolean carries(String itemId) {
            return itemId.equals(carried) || stacks.stream().anyMatch(stack -> itemId.equals(stack.itemId()));
        }

        @Override public List<BackpackStack> carriedStacks() {
            return List.copyOf(stacks);
        }

        /** 摆一扇亮着的出口门：门洞那一层离门心不到 2.5 格、不是门心的二十格都是末地传送门方块。 */
        public void lightExitPortal() {
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    if ((dx != 0 || dz != 0) && dx * dx + dz * dz < 6.25) {
                        blocks.put(exitCenter.offset(dx, 0, dz), Blocks.END_PORTAL.defaultBlockState());
                    }
                }
            }
        }

        @Override public EndExitPortal.Sighting exitPortal() {
            return new EndExitPortal.Sighting(exitCenter, exitLoaded,
                    exitLoaded && EndExitPortal.lit(this::stateAt, exitCenter));
        }

        @Override public boolean endPoemShowing() {
            return poemShowing;
        }

        @Override public void closeEndPoem() {
            poemCloses++;
            if (onPoemClosed != null) {
                onPoemClosed.run();
            }
        }

        @Override public Scan scanBlocks(Block target, int searchDistance, int want) {
            return blockScans.isEmpty() ? new Scan(List.of(), true) : blockScans.remove();
        }
    }

    /** 角色上下文替身：只供输入入口；直走进门的判断都走现场替身。 */
    public static final class FakeContext implements PlayerContext {
        public final FakeInput input = new FakeInput();

        @Override public LocalPlayer localPlayer() {
            return null;
        }

        @Override public ClientLevel level() {
            return null;
        }

        @Override public ClientPacketListener connection() {
            throw new UnsupportedOperationException();
        }

        @Override public PlayerInput input() {
            return input;
        }

        @Override public InteractionSender interactionSender() {
            throw new UnsupportedOperationException();
        }

        @Override public MenuActions menuActions() {
            throw new UnsupportedOperationException();
        }

        @Override public long clientTick() {
            return 0;
        }

        @Override public boolean isCurrent() {
            return true;
        }

        @Override public boolean canInteractThisTick() {
            return false;
        }

        @Override public boolean tryClaimInteraction() {
            return false;
        }
    }

    /** 输入替身：记下看向哪里、按没按前进、停没停。 */
    public static final class FakeInput implements PlayerInput {
        public int halts;
        public int forwardTicks;
        public Vec3Like lookedAt;

        record Vec3Like(double x, double y, double z) {}

        @Override public void applyMovement(Movement movement, long requestTick) {
            if (movement.forward() > 0) {
                forwardTicks++;
            }
        }

        @Override public void requestLook(float yaw, float pitch, long requestTick) {}

        @Override public void clearLook() {}

        @Override public void releaseAll() {}

        @Override public void lookAt(Player player, Vec3 point) {
            lookedAt = new Vec3Like(point.x, point.y, point.z);
        }

        @Override public void halt(Player player) {
            halts++;
        }

        @Override public boolean automationOwnsControls() {
            return true;
        }
    }

    /** 走到替身：复用出行的脚本走到，另记下收到的导航目标。 */
    public static final class FakeWalks implements WalkTo {
        public final List<GoalCompiler.Compiled> started = new ArrayList<>();
        public final Deque<TravelFakes.ScriptedWalk> walks = new ArrayDeque<>();
        private TravelFakes.ScriptedWalk current;

        public void enqueue(TravelFakes.ScriptedWalk walk) {
            walks.add(walk);
        }

        @Override public WalkRun start(GoalCompiler.Compiled target, TerrainPermit permit) {
            started.add(target);
            // 脚本用完了就用一段"两刻走到"顶上：走近、离门、最后一段步行都是走得成的。
            current = walks.isEmpty() ? arrived() : walks.remove();
            return current;
        }

        private TravelFakes.ScriptedWalk arrived() {
            return new TravelFakes.ScriptedWalk(
                    WalkReport.onTheWay(new BlockPos(1, 64, 1), false),
                    WalkReport.arrived(new BlockPos(1, 64, 1), false));
        }
    }

    /** 拿东西替身：按脚本给动作或失败。 */
    public static final class FakeObtain implements ItemNeeds {
        public final List<ItemRequest> asked = new ArrayList<>();
        /** 依次回答每次请求：null 表示成功（一刻完成），否则按这个问题失败。 */
        public final Deque<Problem> answers = new ArrayDeque<>();

        @Override public Action actionFor(ItemRequest request, Permissions permissions) {
            asked.add(request);
            Problem problem = answers.isEmpty() ? null : answers.remove();
            return problem == null ? immediate(() -> { }) : failing(problem);
        }

        public static Action immediate(Runnable effect) {
            return new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    effect.run();
                    return ActionStatus.done();
                }

                @Override public String describe() {
                    return "替身动作";
                }
            };
        }

        public static Action failing(Problem problem) {
            return new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    return ActionStatus.failed(problem);
                }

                @Override public String describe() {
                    return "替身失败";
                }
            };
        }
    }

    /** 换手替身：换到主手给一刻完成的动作。 */
    public static final class FakeToMainhand implements MovesToMainhand {
        public final List<String> moved = new ArrayList<>();

        @Override public Optional<Action> moveToMainhand(String itemId) {
            moved.add(itemId);
            return Optional.of(FakeObtain.immediate(() -> { }));
        }
    }

    /** 用一格方块替身：给一刻完成的动作，记下点过哪些格。 */
    public static final class FakeUses implements UsesBlocks {
        public final List<BlockPos> clicked = new ArrayList<>();
        /** 点完后要不要让世界变成"门活了"：由测试在点击效果里改现场。 */
        public final Deque<Runnable> effects = new ArrayDeque<>();

        @Override public Action useBlock(BlockPos target, InteractionConfirmation confirmation) {
            clicked.add(target);
            Runnable effect = effects.isEmpty() ? () -> { } : effects.remove();
            return FakeObtain.immediate(effect);
        }
    }

    /** 演一段"到门口"的走到。 */
    public static TravelFakes.ScriptedWalk arrivedWalk() {
        return new TravelFakes.ScriptedWalk(
                WalkReport.onTheWay(new BlockPos(1, 64, 1), false),
                WalkReport.arrived(new BlockPos(1, 64, 1), false));
    }

    /** 演一段走不通的走到。 */
    public static TravelFakes.ScriptedWalk failedWalk(String why) {
        return new TravelFakes.ScriptedWalk(
                WalkReport.failed(Problem.of(Problem.Kind.UNREACHABLE, why, null), new BlockPos(0, 64, 0), false));
    }

    /** 摆一扇原版样子的折跃门：四周一片空气，门上下一格十字形基岩、再上下一格一块基岩。 */
    public static void gateAt(FakeWorld world, BlockPos gate) {
        for (int dx = -6; dx <= 6; dx++) {
            for (int dy = -4; dy <= 4; dy++) {
                for (int dz = -6; dz <= 6; dz++) {
                    world.blocks.putIfAbsent(gate.offset(dx, dy, dz), Blocks.AIR.defaultBlockState());
                }
            }
        }
        world.blocks.put(gate, Blocks.END_GATEWAY.defaultBlockState());
        for (int dy : new int[] {-1, 1}) {
            for (BlockPos arm : List.of(gate, gate.east(), gate.west(), gate.north(), gate.south())) {
                world.blocks.put(arm.offset(0, dy, 0), Blocks.BEDROCK.defaultBlockState());
            }
        }
        world.blocks.put(gate.above(2), Blocks.BEDROCK.defaultBlockState());
        world.blocks.put(gate.below(2), Blocks.BEDROCK.defaultBlockState());
    }

    /** 一次扔：要么瞄不上（带问题），要么扔出去，扔出去之后现场怎么变由测试摆。 */
    public record Throw(Problem refused, Runnable effect) {}

    /** 朝一格扔东西的替身：按剧本一次一次扔，记下对着哪一格。 */
    public static final class Throws implements UsesBlocks {
        public final List<BlockPos> aimedAt = new ArrayList<>();
        public final Deque<Throw> plan = new ArrayDeque<>();

        @Override public Action useBlock(BlockPos target, InteractionConfirmation confirmation) {
            throw new AssertionError("过折跃门不右键方块");
        }

        @Override public Action useHeldItemToward(BlockPos target, InteractionConfirmation confirmation) {
            aimedAt.add(target);
            Throw next = plan.isEmpty() ? new Throw(null, () -> {}) : plan.remove();
            return next.refused() != null ? FakeObtain.failing(next.refused()) : FakeObtain.immediate(next.effect());
        }
    }

    /** 行程读角色此刻在哪：照现场替身的脚下与维度。 */
    public static TravelWorldView spots(FakeWorld world) {
        return new TravelWorldView() {
            @Override public WorldPosition currentSpot() {
                return new WorldPosition(world.feet.getX(), world.feet.getY(), world.feet.getZ(), world.dimension);
            }

            @Override public Target.Toward currentFacing() {
                return Target.Toward.NORTH;
            }
        };
    }

    /** 走路段替身：一刻就到。 */
    public static final class ArrivingWalk implements Task {
        @Override public TickResult tick(TickContext context) {
            return TickResult.finished(TaskResult.done("出行：到了"));
        }

        @Override public void pause() {}

        @Override public TaskResult close(CloseReason reason) {
            return TaskResult.done("出行：到了");
        }

        @Override public String describe() {
            return "走路替身";
        }
    }
}
