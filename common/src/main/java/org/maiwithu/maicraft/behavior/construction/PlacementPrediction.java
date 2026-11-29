// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.construction;

import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import net.minecraft.client.player.Input;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.BlockHitResult;
import org.maiwithu.maicraft.game.world.PlacementItems;

/**
 * 放置预测：用原版自己的放置规则算"从这里点这一面，这一下会放成什么"，以及两格方块的另一半在哪、
 * 多次放置（雪层、蜡烛、双层半砖）这一下算不算进度。只算不动手：不转头、不发点击；出手后以真实现场为准。
 */
public final class PlacementPrediction {

    /** 先试下面当支撑（最像人砌墙），再四周，最后上面。 */
    public static final Direction[] SUPPORT_ORDER = {Direction.DOWN, Direction.NORTH, Direction.SOUTH,
            Direction.WEST, Direction.EAST, Direction.UP};

    /** 放下主格会一起生成的另一半：门的上半、床头。 */
    public record GeneratedCell(BlockPos pos, BlockState expected) {
        public GeneratedCell {
            pos = pos.immutable();
        }
    }

    /** 一个放法：点哪一格的哪一面、潜不潜行，原版预测会放成什么。 */
    public record Placement(BlockPos clicked, Direction face, BlockState predicted, boolean sneak) {
        public Placement {
            clicked = clicked.immutable();
        }

        /** 不潜行的放法。 */
        public Placement(BlockPos clicked, Direction face, BlockState predicted) {
            this(clicked, face, predicted, false);
        }
    }

    private PlacementPrediction() {}

    /** 门的上半、床头不用单独放：真正要放的是门的下半、床脚。 */
    public static BlockPos primaryOf(PlannedCell cell) {
        BlockState desired = cell.state();
        if (desired.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                && desired.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER) {
            return cell.pos().below();
        }
        if (desired.hasProperty(BlockStateProperties.BED_PART) && desired.getValue(BlockStateProperties.BED_PART) == BedPart.HEAD
                && desired.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            return cell.pos().relative(desired.getValue(BlockStateProperties.HORIZONTAL_FACING).getOpposite());
        }
        return cell.pos();
    }

    /** 放下这一格会顺带生成的另一半（门上半、床头），保护检查与确认都要连它一起看。 */
    public static List<GeneratedCell> generatedBy(BlockPos pos, BlockState desired) {
        if (desired.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                && desired.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER) {
            return List.of(new GeneratedCell(pos.above(), desired.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER)));
        }
        if (desired.hasProperty(BlockStateProperties.BED_PART) && desired.getValue(BlockStateProperties.BED_PART) == BedPart.FOOT
                && desired.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            Direction facing = desired.getValue(BlockStateProperties.HORIZONTAL_FACING);
            return List.of(new GeneratedCell(pos.relative(facing), desired.setValue(BlockStateProperties.BED_PART, BedPart.HEAD)));
        }
        return List.of();
    }

    /**
     * 这一格放好了没有：按蓝图核对的口径，再要求数量类属性（层、根、个）到位。
     * 门、活板门、栅栏门只差开关时也算放好了：开关是放好之后再按一下的事，不是放置的事。
     */
    public static boolean complete(PlannedCell cell, BlockState live) {
        CellState state = BlueprintCheck.stateOf(cell, live);
        if (state == CellState.WRONG_STATE && onlyOpenDiffers(cell, live)) return true;
        if (state != CellState.MATCHES) return false;
        for (var property : List.of(BlockStateProperties.LAYERS, BlockStateProperties.CANDLES,
                BlockStateProperties.PICKLES, BlockStateProperties.EGGS)) {
            if (cell.state().hasProperty(property) && !live.getValue(property).equals(cell.state().getValue(property))) return false;
        }
        if (cell.state().hasProperty(BlockStateProperties.SLAB_TYPE) && cell.state().getValue(BlockStateProperties.SLAB_TYPE) == SlabType.DOUBLE
                && live.getValue(BlockStateProperties.SLAB_TYPE) != SlabType.DOUBLE) {
            return false;
        }
        return true;
    }

    // 门类方块点名的属性里只有 open 对不上：其余点名属性都一致。
    private static boolean onlyOpenDiffers(PlannedCell cell, BlockState live) {
        var block = cell.state().getBlock();
        if (!(block instanceof DoorBlock || block instanceof TrapDoorBlock || block instanceof FenceGateBlock)) return false;
        if (!live.is(block) || !cell.required().contains("open")) return false;
        for (String name : cell.required()) {
            if (name.equals("open")) continue;
            var property = block.getStateDefinition().getProperty(name);
            if (property != null && !live.getValue(property).equals(cell.state().getValue(property))) return false;
        }
        return true;
    }

    /**
     * 这一下算不算向目标靠近：状态要变；放好了就算；双层半砖先放下第一片算；
     * 雪层、蜡烛这类数量属性不倒退、不超目标且至少有一项增加才算。
     */
    public static boolean isProgress(PlannedCell cell, BlockState before, BlockState after) {
        if (after.equals(before)) return false;
        if (complete(cell, after)) return true;
        BlockState desired = cell.state();
        if (after.getBlock() != desired.getBlock()) return false;
        if (desired.getBlock() instanceof SlabBlock && desired.getValue(BlockStateProperties.SLAB_TYPE) == SlabType.DOUBLE) {
            return !before.is(after.getBlock());
        }
        boolean advanced = false;
        for (var property : desired.getProperties()) {
            if (!(property instanceof IntegerProperty counted) || !after.hasProperty(counted)) continue;
            int want = desired.getValue(counted);
            int now = after.getValue(counted);
            int was = before.hasProperty(counted) ? before.getValue(counted)
                    : counted.getPossibleValues().stream().min(Integer::compareTo).orElse(0) - 1;
            if (now > want || now < was) return false;
            advanced |= now > was;
        }
        return advanced;
    }

    /** 这一格最多要点几下：双层半砖两下，其余按材料件数，至少一下。 */
    public static int maximumUses(PlannedCell cell) {
        BlockState desired = cell.state();
        if (desired.getBlock() instanceof SlabBlock && desired.getValue(BlockStateProperties.SLAB_TYPE) == SlabType.DOUBLE) return 2;
        return Math.max(1, cell.materialCount());
    }

    /**
     * 用原版的放置上下文试算：视角与潜行换成候选的值，落点仍由原版决定——物品会放到别的格时不强解释成目标格。
     * 放成什么问物品自己（火把对着实墙放成墙式、漏斗放在传送带上变成带漏斗），和真的右键走同一条路；
     * 那一格被占着、物品说放不下时预测为空。算不出来返回 null。
     */
    public static Placement predict(Player player, ItemStack stack, BlockHitResult hit, float yaw, float pitch,
                                    boolean sneak, BlockPos target) {
        if (!(stack.getItem() instanceof BlockItem blockItem)) return null;
        Direction[] nearest = LookDirections.ordered(yaw, pitch);
        // 机械动力的方向机器在试算时直接读角色的 isShiftKeyDown()：
        // 客户端玩家覆写的 isShiftKeyDown() 读的是 input.shiftKeyDown，只改实体潜行标志会被前序潜行续按污染，
        // 仅客户端玩家需要同步保存、覆写并恢复 input.shiftKeyDown，服务端玩家只覆写实体潜行标志即可。
        Input clientInput = player instanceof LocalPlayer local ? local.input : null;
        return withSneakOverride(clientInput, player::isShiftKeyDown, player::setShiftKeyDown, sneak, () -> {
            try {
                BlockPlaceContext context = new BlockPlaceContext(new UseOnContext(player.level(), player, InteractionHand.MAIN_HAND, stack, hit) {}) {
                    @Override public boolean isSecondaryUseActive() {
                        return sneak;
                    }

                    @Override public Direction getHorizontalDirection() {
                        return Direction.fromYRot(yaw);
                    }

                    @Override public float getRotation() {
                        return yaw;
                    }

                    @Override public Direction getNearestLookingDirection() {
                        return nearest[0];
                    }

                    @Override public Direction getNearestLookingVerticalDirection() {
                        return LookDirections.vertical(pitch);
                    }

                    @Override public Direction[] getNearestLookingDirections() {
                        return LookDirections.forPlacement(nearest, getClickedFace(), replacingClickedOnBlock());
                    }
                };
                // 点同类半砖可能补成被点格的双层砖而不是放到邻格：落点也要和这次的目标格对上。
                BlockPos destination = context.getClickedPos();
                if (!destination.equals(target) || !context.canPlace()) return new Placement(hit.getBlockPos(), hit.getDirection(), null, sneak);
                // 原版右键放方块的顺序：物品先改放置上下文（脚手架往外续），再由物品自己定放成什么。
                BlockPlaceContext placing = blockItem.updatePlacementContext(context);
                if (placing == null || !placing.getClickedPos().equals(target)) return new Placement(hit.getBlockPos(), hit.getDirection(), null, sneak);
                BlockState placed = PlacementItems.placementState(blockItem, placing);
                return new Placement(hit.getBlockPos(), hit.getDirection(), placed, sneak);
            } catch (RuntimeException unavailable) {
                return null;
            }
        });
    }

    /**
     * 在试算作用域内同步隔离潜行输入与实体潜行标志，退出或抛异常时一律按原值恢复，不污染后续真实操作。
     */
    static <T> T withSneakOverride(Input input, BooleanSupplier readFlag, Consumer<Boolean> writeFlag,
                                   boolean sneak, Supplier<T> action) {
        boolean hasInput = input != null;
        boolean wasInputShift = hasInput && input.shiftKeyDown;
        // 必须在覆写 input.shiftKeyDown 前直接读实体潜行标志，避免改完输入后读到被覆盖的新值。
        boolean wasFlag = readFlag.getAsBoolean();
        if (hasInput) input.shiftKeyDown = sneak;
        if (wasFlag != sneak) writeFlag.accept(sneak);
        try {
            return action.get();
        } finally {
            if (hasInput) input.shiftKeyDown = wasInputShift;
            if (wasFlag != sneak) writeFlag.accept(wasFlag);
        }
    }
}
