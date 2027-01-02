// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.util;


import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import java.util.function.Function;
import java.util.Optional;

import net.minecraft.tags.FluidTags;
import net.minecraft.world.Container;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.AbstractBannerBlock;
import net.minecraft.world.level.block.AbstractSkullBlock;
import net.minecraft.world.level.block.AmethystClusterBlock;
import net.minecraft.world.level.block.AzaleaBlock;
import net.minecraft.world.level.block.BambooStalkBlock;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CarpetBlock;
import net.minecraft.world.level.block.CauldronBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.PointedDripstoneBlock;
import net.minecraft.world.level.block.ScaffoldingBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.SignBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StainedGlassBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.piston.MovingPistonBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraft.world.item.Items;
import org.maiwithu.maicraft.behavior.navigation.baritone.NavigationHazards;
import org.maiwithu.maicraft.game.world.InitTag;

/**
 * 寻路共用的方块判断：哪里可以作为站位、怎样表示半砖上的脚位、方块是否危险、挖开会不会放出液体、工具能否取得掉落物。
 * 可通行分类会把可手开的门视为能通过，不等于此刻身体碰撞盒可以直接穿过；需要精确碰撞时应看相应现场检查。
 */
public final class BlockPassability {
    /** 门面没有碰撞也可能传走角色。普通走路避让，受控穿门由进门动作自己走。 */
    public static boolean portalSurface(BlockState state) {
        return state.is(Blocks.NETHER_PORTAL) || state.is(InitTag.PORTAL_SURFACES);
    }

    private BlockPassability() {}

    private static final Direction[] HORIZONTAL = {
            Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST};

    /** 薄层的碰撞顶：地毯、一两层雪、中继器这类不高于 2/16 的，照旧按走得进去或者挡路处理，不算矮平顶。 */
    private static final double THIN_LAYER_TOP = 2.0 / 16;
    /** 一步高：人不跳就能迈上去的高度。 */
    private static final double STEP_HEIGHT = 0.6;
    /** 下半台阶的顶高。 */
    private static final double BOTTOM_SLAB_TOP = 0.5;

    /**
     * 判断角色身体能否占据此格：格内无碰撞，且不是禁止进入的液体。空气、草和花等均可通行。
     *
     * <p>水面直接纳入通行判断，不另造游泳移动。流动水会把角色推离路线，因此拒绝进入；静水只允许占据水面格，
     * 即其上方没有液体，从而让移动图沿水面通行而不会规划水下走廊。熔岩始终不可通行，因此普通前进、上升和下降路线无需专设游泳边。
     */
    public static boolean canWalkThrough(BlockGetter level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        Block block = state.getBlock();
        FluidState fluid = state.getFluidState();
        if (!fluid.isEmpty()) {
            if (!fluid.is(FluidTags.WATER)) return false;       // 熔岩等其他液体一律禁止。
            if (isFlowingWater(level, pos)) return false;        // 水流会将角色推开。
            // 只走水面：上方有液体或睡莲叶时，角色会处于水下或被覆盖，不是自由水面。
            BlockState up = level.getBlockState(pos.above());
            if (!up.getFluidState().isEmpty()) return false;
            return !up.is(Blocks.LILY_PAD);
        }
        // 明确列出角色绝不能穿过的方块。火、蜘蛛网、甜浆果丛、细雪、打开的活板门和大叶草等碰撞形状可能为空或不完整，
        // 单靠下方形状检测会误判为可通行，因此必须先用此名单拦截。
        // 下界传送门内格碰撞为空，走进去会被原版机制传去另一维度：不能当普通可走格，
        // 只有行程点名要进的那扇门由寻路的目标编译给出放行（见寻路目标编译的门格放行名单）。
        if (block instanceof BaseFireBlock
                || state.is(Blocks.COBWEB) || state.is(Blocks.END_PORTAL)
                || portalSurface(state)
                || state.is(Blocks.COCOA) || block instanceof AbstractSkullBlock
                || state.is(Blocks.BUBBLE_COLUMN) || block instanceof ShulkerBoxBlock
                || block instanceof SlabBlock || block instanceof TrapDoorBlock
                || state.is(Blocks.HONEY_BLOCK) || state.is(Blocks.END_ROD)
                || state.is(Blocks.SWEET_BERRY_BUSH) || state.is(Blocks.POINTED_DRIPSTONE)
                || block instanceof AmethystClusterBlock || block instanceof AzaleaBlock
                || state.is(Blocks.BIG_DRIPLEAF) || state.is(Blocks.POWDER_SNOW)
                || block instanceof CauldronBlock) {
            return false;
        }
        // 木门和栅栏门即使关闭也可规划通过，后续的动作会亲手打开；铁门没有红石无法打开，因此继续进入碰撞检测并视为实心障碍。
        if (isOpenableDoor(state)) {
            return true;
        }
        // 薄地毯不会阻止角色行走。
        if (block instanceof CarpetBlock) {
            return true;
        }
        // 脚手架柱格身体占得住（原版归入 climbable，柱内除最底一层的 2 像素垫层外没有碰撞）；
        // 无实体上下文读出的碰撞箱是四周一圈立柱的外形，按形状筛会把柱格全当障碍，路线永远进不了脚手架柱。
        if (state.is(Blocks.SCAFFOLDING)) {
            return true;
        }
        return hasPassableEmptyCollision(level, pos, state);
    }

    /**
     * 判断方块在当前世界视图下是否确认无碰撞、允许身体穿过。
     *
     * <p>带方块实体的方块（例如模组管道、线缆、伪装墙及移动活塞）其碰撞箱常由方块实体动态计算；
     * 后台寻路或离线视图拿不到方块实体（{@code getBlockEntity(pos)} 为空）时，许多模组方块会回退返回空形状。
     * 因此除原版确认永不因方块实体产生动态实心碰撞的告示牌与旗帜外，其余带方块实体且读不到方块实体实例的格子
     * 一律保守判为不可穿过，防止寻路把管道夹层或伪装墙误当空气。
     */
    public static boolean hasPassableEmptyCollision(BlockGetter level, BlockPos pos, BlockState state) {
        if (state.hasBlockEntity() && level.getBlockEntity(pos) == null
                && !isKnownPassableBlockEntity(state.getBlock())) {
            return false;
        }
        return state.getCollisionShape(level, pos, CollisionContext.empty()).isEmpty();
    }

    /**
     * 原版确认无动态实心碰撞、即使离线缺少方块实体也可安全按碰撞箱判断的方块实体类型：告示牌与旗帜。
     * 墙挂悬挂告示牌虽属 {@link SignBlock}，但自身顶部横杆碰撞箱非空，仍会被后续碰撞箱检查如实拦下。
     */
    public static boolean isKnownPassableBlockEntity(Block block) {
        return block instanceof SignBlock || block instanceof AbstractBannerBlock;
    }

    /**
     * 判断门是否能由角色徒手打开：木门和栅栏门可以，铁门需要红石而不可开。寻路将可手动打开的门视为可通过且不破坏，
     * 到达关闭的门前后，由后续的动作右键打开。
     */
    // 这里当前按具体的原版铁门排除，其他 DoorBlock 都归入可打开类；并没有逐个读取门材质的手动开启能力。
    public static boolean isOpenableDoor(BlockState state) {
        if (state.is(Blocks.IRON_DOOR)) {
            return false;
        }
        return state.getBlock() instanceof DoorBlock
                || state.getBlock() instanceof FenceGateBlock;
    }

    /** 查询门或栅栏门当前是否打开，即方块状态的 OPEN 属性是否为 true。 */
    public static boolean isDoorOpen(BlockState state) {
        return state.hasProperty(BlockStateProperties.OPEN)
                && state.getValue(BlockStateProperties.OPEN);
    }

    /**
     * 判断角色能否从相邻的 {@code fromPos} 穿过 {@code doorPos} 上当前形态的门或栅栏门。栅栏门只有打开时可通行；
     * 门还要结合朝向：{@code (facingAxis == approachAxis) == open} 才能通过。打开但门板横挡路线的门仍不可通行，
     * 与接近方向平行的关闭门则可通过。若此处判为不可通行，后续的动作会右键切换门状态，以打开挡路的关闭门或关闭横挡路线的打开门。
     * 非门类方块一律视为可通过，由其他判断负责。
     */
    public static boolean isDoorwayPassable(BlockGetter level, BlockPos doorPos, BlockPos fromPos) {
        BlockState state = level.getBlockState(doorPos);
        Block block = state.getBlock();
        if (block instanceof FenceGateBlock) {
            return state.getValue(BlockStateProperties.OPEN);
        }
        if (!(block instanceof DoorBlock)) {
            return true;
        }
        if (fromPos.equals(doorPos)) {
            return false;
        }
        Direction.Axis facing = state.getValue(HorizontalDirectionalBlock.FACING).getAxis();
        boolean open = state.getValue(BlockStateProperties.OPEN);
        Direction.Axis approach;
        if (fromPos.north().equals(doorPos) || fromPos.south().equals(doorPos)) {
            approach = Direction.Axis.Z;
        } else if (fromPos.east().equals(doorPos) || fromPos.west().equals(doorPos)) {
            approach = Direction.Axis.X;
        } else {
            return true;   // 不是水平正交相邻（对角或高度不同），不切换门状态。
        }
        return (facing == approach) == open;
    }

    /** 判断此格是否为水源或流动水。 */
    public static boolean isWater(BlockGetter level, BlockPos pos) {
        return isWater(level.getBlockState(pos));
    }

    /** 判断一个方块状态是否为水（水源或流动水），给只有状态没有位置坐标的判断用。 */
    public static boolean isWater(BlockState state) {
        return state.getFluidState().is(FluidTags.WATER);
    }

    /**
     * 判断此格是否属于流动水。非水源方块一定在流动；水源若向水平相邻的非水源格供水（池塘边缘）也视为流动，
     * 因为水流会推开角色。此判断让路线只沿静水区域前进。
     */
    public static boolean isFlowingWater(BlockGetter level, BlockPos pos) {
        FluidState fluid = level.getBlockState(pos).getFluidState();
        if (!fluid.is(FluidTags.WATER)) return false;
        if (!fluid.isSource()) return true;                 // 非水源方块的含量低于 8，表示水正在流动并可能推动角色。
        for (Direction d : HORIZONTAL) {
            FluidState n = level.getBlockState(pos.relative(d)).getFluidState();
            if (n.is(FluidTags.WATER) && !n.isSource()) return true;
        }
        return false;
    }

    /**
     * 判断角色能否站在此方块顶部，也就是它是否构成稳定地面。
     *
     * <p>水格只有在其正上方仍有水时才算可站立面，角色因此浮在水面并踩在水下水柱上，而不是站在最上层空气格。
     * 配合 {@link #canWalkThrough} 的水面通行限制，可将角色约束在水面高度。
     */
    public static boolean canWalkOn(BlockGetter level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        FluidState fluid = state.getFluidState();
        if (!fluid.isEmpty()) {
            if (!fluid.is(FluidTags.WATER)) return false;   // 熔岩永远不能作为地面。
            // 只有上方仍有水时才在此格站立，表示角色处于水下并向水面浮起。
            return isWater(level, pos.above());
        }
        if (state.isAir()) return false;
        // 明确允许站立的非完整碰撞方块名单；下方完整方块检测会漏掉农田、道路（高度为 15/16 格）、箱子、梯子和杜鹃等安全支撑面。
        if (state.is(Blocks.FARMLAND) || state.is(Blocks.DIRT_PATH) || state.is(Blocks.SOUL_SAND)) return true;
        if (state.is(Blocks.CHEST) || state.is(Blocks.TRAPPED_CHEST) || state.is(Blocks.ENDER_CHEST)) return true;
        if (state.is(Blocks.GLASS) || state.getBlock() instanceof StainedGlassBlock) return true;
        if (state.is(Blocks.LADDER)) return true;
        // 脚手架柱内与柱顶人都踩得住（原版把脚手架归入 climbable，柱内还按住跳逐格上升）；
        // 它的碰撞外形按来向变化，无实体上下文读出的是四周一圈立柱、顶面开口的外形，按形状判断会说站不住，
        // 这里按方块点名认作地面。
        if (state.is(Blocks.SCAFFOLDING)) return true;
        if (state.getBlock() instanceof AzaleaBlock) return true;
        if (state.getBlock() instanceof StairBlock) return true;
        if (state.getBlock() instanceof SlabBlock) {
            // 所有半砖都视为地面；若角色站在下半砖上，playerFeet() 会将脚位统一表示为其上方格。
            return true;
        }
        // 岩浆块和蜂蜜块虽然是完整方块，但会造成伤害或粘滞，因此不能作为地面。
        if (hurtsToStandOn(state) || state.is(Blocks.HONEY_BLOCK)) return false;
        // 先识别常规完整碰撞方块，再做非整高矮平顶外形判断，避免整块反复走外形体素求交。
        if (state.isCollisionShapeFullBlock(level, pos)) return true;
        // 床、石切机、阳光探测器、关着的活板门这类矮平顶：按形状认，人踩得上去，站立高度按下半台阶算。
        return !Double.isNaN(halfHighTop(level, pos, state));
    }

    /**
     * 站在这种方块上面会掉血：岩浆块不潜行时每刻烫一下。下界 Y27–36 成团生成，往下挖台阶、横挖通道时下一级脚下
     * 是它就换个方向，不站上去；寻路也不把它当地面。
     */
    public static boolean hurtsToStandOn(BlockState state) {
        return state.is(Blocks.MAGMA_BLOCK);
    }

    /**
     * 返回寻路使用的脚位：将实际位置上移 0.1251，避免角色陷入灵魂沙或农田后被读成更低一格；若所在格为半砖或楼梯，则取其上方格。
     * 这与 {@code Movement.feet} 一致，让移动图将两种非整高支撑面都表示为站在其上一格。
     */
    public static BlockPos playerFeet(BlockGetter level, double x, double y, double z) {
        BlockPos f = BlockPos.containing(x, y + 0.1251, z);
        BlockState state = level.getBlockState(f);
        Block block = state.getBlock();
        if (block instanceof SlabBlock || block instanceof StairBlock) {
            return f.above();
        }
        // 站在比薄层高的方块顶上（床、阳光探测器、关着的活板门、置物台、箱子这类）：人在这一格的碰撞外形顶上，
        // 脚位算上面那一格，和寻路把矮平顶当成站在它上面一格一致。地毯、一两层雪这类薄层照旧算这一格。
        VoxelShape shape = state.getCollisionShape(level, f);
        if (!shape.isEmpty()) {
            double top = shape.max(Direction.Axis.Y);
            if (top > THIN_LAYER_TOP && f.getY() + top <= y + 1.0e-3) return f.above();
        }
        return f;
    }

    /**
     * 矮平顶的顶高：碰撞外形顶面平、盖满整格，比这一格底高出 2/16 以上又不超过一步高（床、石切机、阳光探测器、
     * 关着贴底的活板门、三到五层雪、熄灭的营火这类，模组里同样形状的也算）。人站得上去，站立高度按下半台阶算。
     * 点着的（营火）站上去会烫，能招来监守者的幽匿尖啸体踩上去会叫，都不算。不是矮平顶给 NaN；下半台阶给 0.5。
     */
    public static double halfHighTop(BlockGetter level, BlockPos pos, BlockState state) {
        if (isBottomSlab(state)) return BOTTOM_SLAB_TOP;
        if (burnsOrSummons(state)) return Double.NaN;
        return flatTopWithinStep(level, pos, state);
    }

    // 只看碰撞外形：顶面平、盖满整格，高出薄层又不超过一步高；吃不吃亏另外认。
    private static double flatTopWithinStep(BlockGetter level, BlockPos pos, BlockState state) {
        VoxelShape shape;
        try {
            shape = state.getCollisionShape(level, pos);
        } catch (RuntimeException unreadable) {
            // 模组方块离开世界读不出外形：拿不准就不当能站的。
            return Double.NaN;
        }
        if (shape.isEmpty()) return Double.NaN;
        double top = shape.max(Direction.Axis.Y);
        if (top <= THIN_LAYER_TOP || top > STEP_HEIGHT) return Double.NaN;
        // 水平范围未覆盖整格（如管道、线缆、栏杆、机器部件）时，直接短路排除，免于分配薄膜与布尔求差。
        if (shape.min(Direction.Axis.X) > 0.0 || shape.max(Direction.Axis.X) < 1.0
                || shape.min(Direction.Axis.Z) > 0.0 || shape.max(Direction.Axis.Z) < 1.0) {
            return Double.NaN;
        }
        // 顶面要盖满整格：贴着顶面的薄薄一层整格都在碰撞外形里，人站在哪儿都踩得到，不是一根柱子或一圈边。
        VoxelShape topSkin = Shapes.box(0, top - 1.0e-3, 0, 1, top, 1);
        return Shapes.joinIsNotEmpty(topSkin, shape, BooleanOp.ONLY_FIRST) ? Double.NaN : top;
    }

    /** 只看方块状态的矮平顶顶高：外形不随位置变的方块（原版的都是）用它，算路缓存按状态记。 */
    public static double halfHighTop(BlockState state) {
        return halfHighTop(EmptyBlockGetter.INSTANCE, BlockPos.ZERO, state);
    }

    /** 碰着就掉血的方块：火、仙人掌、甜浆果丛。寻路不往里走，走不通时点名。 */
    public static boolean hurtsToTouch(BlockState state) {
        return state.getBlock() instanceof BaseFireBlock || state.is(Blocks.CACTUS) || state.is(Blocks.SWEET_BERRY_BUSH);
    }

    /**
     * 这格寻路因为站上去、碰着要吃亏而不踩不进时，为什么：岩浆块烫脚；点着的营火这类本来能站的矮平顶会烧伤人；
     * 能招来监守者的幽匿尖啸体；火、仙人掌、甜浆果丛碰着就掉血。别的方块（包括点着的熔炉这类本来就站不上去的）给空。
     * 走不通时点名目的地旁边这些格，游戏 Agent 才知道可以先灭火、绕开或换目的地。
     */
    public static Optional<String> whyNotStoodOn(BlockGetter level, BlockPos pos, BlockState state) {
        if (hurtsToStandOn(state)) return Optional.of("站上去烫脚");
        if (hurtsToTouch(state)) return Optional.of("碰着就掉血");
        if (!burnsOrSummons(state) || Double.isNaN(flatTopWithinStep(level, pos, state))) return Optional.empty();
        boolean lit = state.hasProperty(BlockStateProperties.LIT) && state.getValue(BlockStateProperties.LIT);
        return Optional.of(lit ? "点着了，站上去会烧伤" : "站上去会招来监守者");
    }

    // 站上去要吃亏的状态，按方块状态的属性认：点着的（营火这类）会烫人，能招来监守者的幽匿尖啸体。
    private static boolean burnsOrSummons(BlockState state) {
        return state.hasProperty(BlockStateProperties.LIT) && state.getValue(BlockStateProperties.LIT)
                || state.hasProperty(BlockStateProperties.CAN_SUMMON) && state.getValue(BlockStateProperties.CAN_SUMMON);
    }

    /** 判断半砖是否占据所在方块格的下半部。 */
    public static boolean isBottomSlab(BlockState state) {
        return state.getBlock() instanceof SlabBlock
                && state.getValue(SlabBlock.TYPE) == SlabType.BOTTOM;
    }

    public static boolean isBottomSlab(BlockGetter level, BlockPos pos) {
        return isBottomSlab(level.getBlockState(pos));
    }

    /**
     * 判断脚位格是否可站立：下方有坚实地面，且上方留有两个方块格的空间。
     */
    public static boolean isStandable(BlockGetter level, BlockPos feet) {
        return canWalkOn(level, feet.below())
                && canWalkThrough(level, feet)
                && canWalkThrough(level, feet.above());
    }

    /**
     * 判断是否为真正干燥的站立格。与 {@link #isStandable} 不同，此判断排除普通寻路使用的水面网格：脚部和头部必须无液体且可通行，支撑面也必须稳定。
     * 海岸接近点、建筑勘查点、钓鱼站位等明确要求陆地位置的语义目标应使用此谓词，不能把可游泳水域当作陆地。
     */
    public static boolean isDryStandable(BlockGetter level, BlockPos feet) {
        BlockPos head = feet.above();
        BlockPos support = feet.below();
        return level.getFluidState(feet).isEmpty()
                && level.getFluidState(head).isEmpty()
                && canWalkThrough(level, feet)
                && canWalkThrough(level, head)
                && canWalkOn(level, support);
    }

    /**
     * 判断是否为干燥可站的脚位，按方块读取函数工作：手头只有逐格读取（快照、扫描窗口）而拿不到整个世界时用它。
     * 语义与 {@link #isDryStandable(BlockGetter, BlockPos)} 一致：脚部和头部无液体且可通行，支撑面是稳定的干地。
     * 读取不到的格（没加载、在窗口外）按不能站处理：不凭空给出能站的结论。
     */
    public static boolean standable(Function<BlockPos, BlockState> read, BlockPos feet) {
        // 三个关键格都读到才往下判；任何一个缺（null）就当不能站，与勘测"读不到的柱按实地算"的口径分开。
        if (read.apply(feet) == null || read.apply(feet.above()) == null || read.apply(feet.below()) == null) {
            return false;
        }
        return isDryStandable(asBlockGetter(read), feet);
    }

    /** 把逐格读取包成世界视图：除方块状态外的查询（方块实体、高度范围）都不掺进判断，没读到的格按空处理。 */
    private static BlockGetter asBlockGetter(Function<BlockPos, BlockState> read) {
        return new BlockGetter() {
            @Override public BlockState getBlockState(BlockPos pos) {
                BlockState state = read.apply(pos);
                return state == null ? Blocks.VOID_AIR.defaultBlockState() : state;
            }

            @Override public FluidState getFluidState(BlockPos pos) {
                return getBlockState(pos).getFluidState();
            }

            @Override public BlockEntity getBlockEntity(BlockPos pos) {
                return null;
            }

            @Override public int getHeight() {
                return 0;
            }

            @Override public int getMinBuildHeight() {
                return 0;
            }
        };
    }

    /**
     * 判断此方块是否为角色绝不能站入或贴近破坏的危险物。熔岩和火焰属于硬性危险；当前只纳入明确会造成伤害的情形。
     */
    public static boolean isHazard(BlockGetter level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        FluidState fluid = state.getFluidState();
        if (!fluid.isEmpty()) {
            // 熔岩属于危险液体；水在上方通行判断中已被排除，但本身不是伤害危险。
            return fluid.getType().getBucket() == Items.LAVA_BUCKET;
        }
        // 非液体危险方块名单，角色绝不能寻路进入；岩浆块也会因接触造成伤害。吃过亏记下的方块（模组荆棘这类）同样算。
        return NavigationHazards.learned(state)
                || state.is(Blocks.MAGMA_BLOCK)
                || state.is(Blocks.CACTUS)
                || state.is(Blocks.SWEET_BERRY_BUSH)
                || state.getBlock() instanceof BaseFireBlock
                || state.is(Blocks.END_PORTAL)
                || state.is(Blocks.COBWEB)
                || state.is(Blocks.BUBBLE_COLUMN);
    }

    /**
     * 判断角色不应步行或冲刺进入的格子：任意液体（包括 {@link #isHazard} 未视为伤害危险的水）及同一危险方块集合。
     * 用于继续走向前方格子的安全检查，例如边走边挖抑制器和安全下降模式；水流也会推开角色，因此同样要拦截。
     */
    public static boolean avoidWalkingInto(BlockGetter level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (!state.getFluidState().isEmpty()) return true;
        return NavigationHazards.learned(state)
                || state.is(Blocks.MAGMA_BLOCK)
                || state.is(Blocks.CACTUS)
                || state.is(Blocks.SWEET_BERRY_BUSH)
                || state.getBlock() instanceof BaseFireBlock
                || state.is(Blocks.END_PORTAL)
                || state.is(Blocks.COBWEB)
                || state.is(Blocks.BUBBLE_COLUMN);
    }

    /**
     * 判断能否瞄准此方块的 {@code face} 并以它为支撑面放置。该面必须坚固，遵循原版判断方块是否获得支撑的规则。
     * 完整方块、玻璃、上半砖顶部、楼梯实心背面和灵魂沙顶部均可支撑；下半砖的顶面位于方块格内部，边界射线无法命中，因此不接受。
     * 判断针对共享的具体面而非整个方块，所以半高平台可从上方提供支撑，即使其侧面不够坚固。
     *
     * <p>少数具有特殊行为的方块无论表面多坚固都拒绝作为放置目标：竹子和滴水石会折断，活塞移动时会改变位置，脚手架会移动，
     * 潜影盒会在点击时开盖，紫水晶簇会碎裂。工作台、箱子和漏斗等界面方块无需在此排除，因为放置总会潜行，潜行点击会贴方块放置而不会打开界面。
     */
    public static boolean canPlaceAgainst(BlockGetter level, BlockPos pos, Direction face) {
        BlockState state = level.getBlockState(pos);
        Block b = state.getBlock();
        if (b instanceof BambooStalkBlock || b instanceof MovingPistonBlock
                || b instanceof ScaffoldingBlock || b instanceof ShulkerBoxBlock
                || b instanceof PointedDripstoneBlock || b instanceof AmethystClusterBlock) {
            return false;
        }
        return state.isFaceSturdy(level, pos, face);
    }

    /**
     * 返回破坏 {@code pos} 后会流入该格的相邻方向：仅可能是 {@link Direction#UP} 或水平方向，绝不会是 {@code DOWN}。
     * 原版液体会沿水平四向及向下扩散，因此上方或侧面的液源会填入刚腾空的格子，下方液体不会向上流入。
     * 熔岩危险性高于水，若两者都可能流入则优先返回熔岩方向；不会引发流动时返回 {@code null}。
     *
     * <p>这是判断“破坏方块会释放液体”的唯一依据；A* 破坏成本通过 {@link #breakWouldCreateFlow} 使用它，
     * 确保“可安全穿过”和“可安全主动挖掘”采用一致规则。
     */
    // 检查上方和四周会不会放出流体，优先返回岩浆方向；不检查下方，因为下方流体不会因挖上面一格而向上灌。
    public static Direction fluidReleasedByBreaking(BlockGetter level, BlockPos pos) {
        Direction water = null;
        for (Direction dir : Direction.values()) {
            if (dir == Direction.DOWN) continue;
            FluidState fluid = level.getBlockState(pos.relative(dir)).getFluidState();
            if (fluid.isEmpty()) continue;
            if (fluid.is(FluidTags.LAVA)) return dir;   // 同时发现水和熔岩时优先报告熔岩方向，避免挖掘后引入更高风险。
            if (water == null) water = dir;
        }
        return water;
    }

    /**
     * {@link #fluidReleasedByBreaking} 的布尔形式，供 A* 破坏成本使用：破坏 {@code pos} 是否会让相邻液体流入并淹没路线或灌入熔岩？
     */
    public static boolean breakWouldCreateFlow(BlockGetter level, BlockPos pos) {
        return fluidReleasedByBreaking(level, pos) != null;
    }

    /**
     * 判断方块是否能够被破坏。基岩和硬度小于零的方块不可破坏；空气没有可破坏目标，因此返回 false。
     */
    public static boolean isBreakable(BlockGetter level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) return false;
        if (!state.getFluidState().isEmpty()) return false;
        float hardness = state.getDestroySpeed(asBlockGetterLevel(level), pos);
        return hardness >= 0.0f;
    }

    /**
     * {@code getDestroySpeed} 接受 {@code BlockGetter}；此方法仅透传参数并保留适配边界，以便未来按加载器或版本转换参数类型。
     */
    private static BlockGetter asBlockGetterLevel(BlockGetter level) {
        return level;
    }

    /**
     * 判断 {@code inv} 中的工具能否采集 {@code state} 的掉落物，即破坏方块后能否获得物品，而不只是将其摧毁。
     * 方块无需工具即可掉落，或任一背包槽位持有正确工具时才返回 true。对 {@code requiresCorrectToolForDrops} 方块使用错误工具会空手破坏且无掉落，
     * 因此成本模型会拒绝该目标，break/mine 工具也会阻止操作。此处与 {@code switchToBestTool} 共用全背包扫描；后者可把背包里的工具换到手上，
     * 所以判断、成本和实际执行都检查完整背包，而不只检查快捷栏。
     */
    // 看主背包是否有能正常取得掉落物的可用工具；这里只核对实物，切到主手由后续的动作完成。
    public static boolean canHarvest(Container inv, BlockState state) {
        if (!state.requiresCorrectToolForDrops()) {
            return true;
        }
        // 与实际切主手的工具选择器保持一致：副手和盔甲格的镐不能替主手保证掉落，耗尽的工具也不能担保采收。
        for (int i = 0; i < Math.min(36, inv.getContainerSize()); i++) {
            var tool = inv.getItem(i);
            if ((!tool.isDamageableItem() || tool.getDamageValue() < tool.getMaxDamage())
                    && tool.isCorrectToolForDrops(state)) {
                return true;
            }
        }
        return false;
    }

    /** 便捷判断：可安全用作脚手架支撑的完整实心方块。 */
    public static boolean isReplaceableForPlacement(BlockGetter level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.isAir() || state.canBeReplaced();
    }

    /**
     * 命中 do_not_break 方块标签的方块:硬禁挖的唯一真源,任何开关
     * 也不解除。默认成员是设施类(床/门/活板门/栅栏门,见
     * ModBlockTagData);工作台/熔炉/箱子/陷阱箱等常规功能方块不在
     * 硬禁内,它们走软清单（可破坏但尽量绕开）
     * (挖掘成本 ×10,无路可走仍会破坏)。数据包可往此标签追加任何要
     * 硬禁挖的方块;带方块实体的方块(漏斗/潜影盒/刷怪笼/信标等)默认
     * 与泥土一样可破坏、无惩罚,除非数据包把它们加进此标签。
     */
    public static boolean shouldAvoidBreaking(BlockGetter level, BlockPos pos) {
        // 标签成员测试只读不可变 BlockState holder,off-thread 搜索可安全调用。
        BlockState state = level.getBlockState(pos);
        return state.is(InitTag.DO_NOT_BREAK);
    }

    /**
     * 破坏 {@code pos} 是否会使正上方的 {@link FallingBlock}（沙子、砂砾、铁砧或混凝土粉末）落到角色身上？若会则拒绝破坏，避免被埋住或窒息。
     */
    public static boolean breakReleasesFallingBlock(BlockGetter level, BlockPos pos) {
        return level.getBlockState(pos.above()).getBlock() instanceof FallingBlock;
    }
}
