// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.approach;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

import java.util.HashMap;
import java.util.Map;
import org.maiwithu.maicraft.game.interaction.DigToolRule;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.WalkRun;
import org.maiwithu.maicraft.behavior.navigation.WalkTo;
import org.maiwithu.maicraft.behavior.navigation.baritone.ClearanceWhitelist;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.behavior.permission.OthersThingsNotice;
import org.maiwithu.maicraft.behavior.permission.PermissionCheck;
import org.maiwithu.maicraft.game.interaction.BlockDigger;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 站位补救的生产实现：候选站位全不过时，挑一个站得稳、够得着、只是视线被一两格挡住的位置，
 * 走过去把挡在视线上的那一两格（树叶、草、天然的土石）挖开，再让靠近重新核对；
 * 或者挑一个埋在土里、只差脚格与头格两块的位置，挖进去站（目标格比地面低时坑边同层的站位都是这样）。
 * 要挖的格受保护、超出这次任务的许可、比深板岩还硬，或要挖三格以上，就不救。
 * 原先这里没有接上：砍树时上面的原木被一片树叶挡住，所有站位都按"看不见"拒掉，那几格永远砍不下来。
 */
final class LiveStandOpener implements StandOpener {

    /** 一个站位最多挖开几格遮挡：再多就不是"差一点"了。 */
    private static final int MAX_OCCLUDERS = 2;
    /** 比这还硬的不挖（深板岩是 3）：黑曜石、矿石块这类不为开视线去挖。 */
    private static final float MAX_HARDNESS = 3.0f;
    /** 站到位后这么多刻都打不着要挖的那一格，就放弃这次补救。 */
    private static final int NO_SHOT_LIMIT_TICKS = 40;

    private final Supplier<PlayerContext> context;
    private final PermissionCheck permission;
    private final Permissions permissions;
    private final ReachRules reach;
    private final WalkTo walks;
    private final TerrainPermit permit;
    private final ProtectedCells guarded;

    /** 挖遮挡之前拿哪件工具：和挖格同一份挑工具。 */
    private final DigToolRule tools;
    private final OthersThingsNotice othersNotice;

    LiveStandOpener(Supplier<PlayerContext> context, PermissionCheck permission, Permissions permissions,
                    ReachRules reach, WalkTo walks, TerrainPermit permit, ProtectedCells guarded, DigToolRule tools) {
        this(context, permission, permissions, reach, walks, permit, guarded, tools, OthersThingsNotice.NONE);
    }

    LiveStandOpener(Supplier<PlayerContext> context, PermissionCheck permission, Permissions permissions,
                    ReachRules reach, WalkTo walks, TerrainPermit permit, ProtectedCells guarded, DigToolRule tools,
                    OthersThingsNotice othersNotice) {
        this.tools = Objects.requireNonNull(tools, "tools");
        this.context = Objects.requireNonNull(context, "context");
        this.permission = Objects.requireNonNull(permission, "permission");
        this.permissions = Objects.requireNonNull(permissions, "permissions");
        this.reach = Objects.requireNonNull(reach, "reach");
        this.walks = Objects.requireNonNull(walks, "walks");
        this.permit = Objects.requireNonNull(permit, "permit");
        this.guarded = Objects.requireNonNull(guarded, "guarded");
        this.othersNotice = othersNotice == null ? OthersThingsNotice.NONE : othersNotice;
    }

    @Override
    public Optional<Action> rescue(RejectedSpot blocked, ApproachTarget target) {
        PlayerContext current = context.get();
        if (current == null || current.player() == null) return Optional.empty();
        if ("头顶没空间".equals(blocked.failedItem())) return digIn(current, blocked.feet(), target);
        if (!"看不见".equals(blocked.failedItem())) return Optional.empty();
        Level level = current.gameLevel();
        BlockPos feet = blocked.feet();
        Vec3 eye = new Vec3(feet.getX() + 0.5, feet.getY() + reach.eyeHeight(), feet.getZ() + 0.5);
        List<BlockPos> best = null;
        for (Vec3 point : aimPoints(target)) {
            List<BlockPos> cells = occluders(level, current.player(), eye, point, target);
            if (cells == null || cells.isEmpty()) continue;
            if (best == null || cells.size() < best.size()) best = cells;
        }
        if (best == null || best.size() > MAX_OCCLUDERS) return Optional.empty();
        return Optional.of(new ClearSight(feet, best, "挡住视线的"));
    }

    /**
     * 挖进埋着的站位：脚格、头格里挡着的只是一两块能挖的天然方块，站进去够得着、除了这两块再没有别的挡着视线时，
     * 走过去挖开站进去（走到带着这次的地形许可，路上该挖的由走路自己挖；到了还没挖开的从上往下挖）。
     * 目标格比地面低时坑边同层的站位都埋在土里，不挖进去就没有能放坑底那一格的站位。
     * 被拒为"头顶没空间"时够不够得着、看不看得见都还没问过，这里补问：挖开了也够不着、看不见的位置不挖。
     */
    private Optional<Action> digIn(PlayerContext current, BlockPos feet, ApproachTarget target) {
        Level level = current.gameLevel();
        if (level == null || StandSpots.reachFailureAt(feet, target, reach) != null) return Optional.empty();
        List<BlockPos> cells = BuriedSpots.cellsToDig(feet,
                cell -> level.isLoaded(cell) && !level.getBlockState(cell).getCollisionShape(level, cell).isEmpty(),
                cell -> level.isLoaded(cell) && breakable(level, cell, level.getBlockState(cell)));
        if (cells.isEmpty()) return Optional.empty();
        Vec3 eye = new Vec3(feet.getX() + 0.5, feet.getY() + reach.eyeHeight(), feet.getZ() + 0.5);
        for (Vec3 point : aimPoints(target)) {
            List<BlockPos> blocking = occluders(level, current.player(), eye, point, target);
            if (blocking != null && cells.containsAll(blocking)) return Optional.of(new ClearSight(feet, cells, "站位里埋着的"));
        }
        return Optional.empty();
    }

    // 往哪几点看：方块试中心与六个面内侧，实体试包围盒中心。
    private static List<Vec3> aimPoints(ApproachTarget target) {
        List<Vec3> points = new ArrayList<>();
        AABB box = target.bounds();
        points.add(box.getCenter());
        if (target.kind() == InteractionKind.ENTITY) return points;
        for (Direction face : Direction.values()) {
            points.add(box.getCenter().add(face.getStepX() * (box.getXsize() / 2 - .01),
                    face.getStepY() * (box.getYsize() / 2 - .01), face.getStepZ() * (box.getZsize() / 2 - .01)));
        }
        return points;
    }

    // 沿视线逐格看：挡在眼睛与目标之间、选取外形被视线穿过的格子都是遮挡；有一格挖不得就整条视线作废（null）。
    private List<BlockPos> occluders(Level level, Entity viewer, Vec3 eye, Vec3 point, ApproachTarget target) {
        List<BlockPos> cells = new ArrayList<>();
        BlockPos eyeCell = BlockPos.containing(eye);
        Boolean usable = BlockGetter.traverseBlocks(eye, point, level, (world, cell) -> {
            if (cell.equals(eyeCell) || target.block() != null && cell.equals(target.block())) return null;
            if (!world.isLoaded(cell)) return Boolean.FALSE;
            BlockState state = world.getBlockState(cell);
            var shape = state.getShape(world, cell, CollisionContext.of(viewer));
            if (shape.isEmpty() || shape.clip(eye, point, cell) == null) return null;
            if (!breakable(world, cell, state)) return Boolean.FALSE;
            cells.add(cell.immutable());
            return cells.size() > MAX_OCCLUDERS ? Boolean.FALSE : null;
        }, world -> Boolean.TRUE);
        return Boolean.TRUE.equals(usable) ? cells : null;
    }

    /** 查过的树干（键是树干顶）：同一棵树不重复数叶子。 */
    private final Map<BlockPos, Boolean> trunks = new HashMap<>();

    // 挖得：不在不许踩的格里、硬度在石头一类以内、许可检查点放行（受保护的、玩家的、超出档位的都拒）。
    private boolean breakable(Level level, BlockPos cell, BlockState state) {
        if (guarded.contains(cell)) return false;
        // 只挖地形一类（与寻路挖路、施工清场同一份白名单：树叶、草、天然土石）：机器、箱子、溜槽这些搭出来的东西
        // 挡着视线也不挖。原先许可开到 natural 时自己搭的机器零件也算能挖，靠近大齿轮机械手时把旁边的机械手、
        // 溜槽、补料箱当遮挡挖掉了。
        // 原木要长在天然树上才算：木屋的原木墙、屋顶挡着也不挖。
        if (state.hasBlockEntity() || !ClearanceWhitelist.allowsAt(state, cell, level, level::isLoaded, trunks)) return false;
        float hardness = state.getDestroySpeed(level, cell);
        if (hardness < 0 || hardness > MAX_HARDNESS) return false;
        var position = new WorldPosition(cell.getX(), cell.getY(), cell.getZ(), level.dimension().location().toString());
        String type = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        return permission.blockAllowed(permissions, PermissionCheck.WorldAction.DIG_BLOCK, position, type).isEmpty();
    }

    /** 走到那个站位，从近到远把要挖开的格子挖开：挡住视线的，或站位里埋着的（走到时多半已被走路挖开）。 */
    private final class ClearSight implements Action {
        private final BlockPos feet;
        private final List<BlockPos> cells;
        /** 挖的是什么样的格子：说明里用。 */
        private final String what;
        private int index;
        /** 手上去补救站位的这一趟；被打断时收掉，回来重新上路去同一格。 */
        private WalkRun walk;
        private boolean arrived;
        private int noShotTicks;
        private BlockDigger digger;
        private PlayerContext last;
        private BlockPos watchedCell;
        private OthersThingsNotice.BlockOwner watchedOwner;
        /** 绕路走到补救站位时上一次看到进展时的脚格，用于向 ProgressTracker 上报真实移动进展。 */
        private BlockPos lastWalkFeet;

        ClearSight(BlockPos feet, List<BlockPos> cells, String what) {
            this.feet = feet;
            this.cells = cells;
            this.what = what;
        }

        @Override
        public ActionStatus tick(TickContext tick) {
            PlayerContext player = tick.player();
            last = player;
            if (!arrived) {
                BlockPos currentFeet = feetOf(player);
                if (walk == null) {
                    walk = walks.start(GoalCompiler.standOn(feet), permit);
                    lastWalkFeet = currentFeet;
                }
                ActionStatus walking = walk.tick(tick);
                if (!(walking instanceof ActionStatus.Done)) {
                    // 正常十几秒绕路走到站位期间，角色脚格真实推进时向任务进度追踪器报告进展，避免误判卡死。
                    if (walking instanceof ActionStatus.Running running && !running.progressed()
                            && currentFeet != null && !currentFeet.equals(lastWalkFeet)) {
                        lastWalkFeet = currentFeet;
                        return ActionStatus.progressed();
                    }
                    return walking;
                }
                arrived = true;
                lastWalkFeet = null;
                return ActionStatus.progressed();
            }
            while (index < cells.size() && cleared(player, cells.get(index))) index++;
            if (index >= cells.size()) return ActionStatus.done();
            if (digger == null) {
                digger = new BlockDigger(player.player(), player.interactionSender(), player.menuActions(),
                        player.input(), tools);
            }
            BlockPos targetCell = cells.get(index);
            snapshotOwner(player, targetCell);
            return switch (digger.digTargetStep(player, targetCell)) {
                case BROKE_TARGET, BROKE_OCCLUDER -> {
                    noShotTicks = 0;
                    if (watchedOwner != null) {
                        othersNotice.blockBroken(watchedOwner, tick.gameTick());
                        watchedOwner = null;
                    }
                    watchedCell = null;
                    yield ActionStatus.progressed();
                }
                case NO_SHOT, NO_ROOM, MISSING_TOOL -> ++noShotTicks > NO_SHOT_LIMIT_TICKS
                        ? ActionStatus.failed(Problem.of(Problem.Kind.STUCK,
                        "站到 " + feet.toShortString() + " 后打不着要挖开的 " + targetCell.toShortString()))
                        : ActionStatus.running();
                case REFUSED -> ActionStatus.failed(Problem.of(Problem.Kind.REFUSED_BY_GAME,
                        "挖开 " + targetCell.toShortString() + " 失败："
                                + (digger.refusalWhy() != null ? digger.refusalWhy() : "方块仍在原位")));
                case PROGRESSING -> ActionStatus.running();
            };
        }

        private static BlockPos feetOf(PlayerContext player) {
            return player == null || player.player() == null ? null : player.player().blockPosition();
        }

        private void snapshotOwner(PlayerContext player, BlockPos cell) {
            if (player == null || player.gameLevel() == null || cell.equals(watchedCell) || cleared(player, cell)) return;
            watchedCell = cell;
            String blockId = BuiltInRegistries.BLOCK.getKey(player.gameLevel().getBlockState(cell).getBlock()).toString();
            WorldPosition at = new WorldPosition(cell.getX(), cell.getY(), cell.getZ(),
                    player.gameLevel().dimension().location().toString());
            watchedOwner = othersNotice.snapshotBlock(at, blockId).orElse(null);
        }

        private boolean cleared(PlayerContext player, BlockPos cell) {
            return player.gameLevel().getBlockState(cell).getShape(player.gameLevel(), cell).isEmpty();
        }

        @Override
        public void pause() {
            // 打断时收掉这趟补救的走到：恢复推进时从原地重新上路去同一格，不续一条过时的路线。
            if (walk != null) {
                walk.close();
                walk = null;
            }
            lastWalkFeet = null;
            if (digger != null && last != null) digger.cancel(last);
        }

        @Override
        public void close() {
            if (walk != null) {
                walk.close();
                walk = null;
            }
            if (digger != null) digger.cancel(last);
        }

        @Override
        public Interruptibility interruptibility() {
            return Interruptibility.WORKING;
        }

        @Override
        public String describe() {
            return arrived && index < cells.size() ? "挖开" + what + " " + cells.get(index).toShortString()
                    : "走到 " + feet.toShortString() + " 去挖开" + what + "一两格";
        }
    }
}
