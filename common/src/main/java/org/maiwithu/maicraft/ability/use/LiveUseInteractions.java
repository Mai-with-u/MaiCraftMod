// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.use;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

import net.minecraft.world.level.Level;
import net.minecraft.world.entity.player.Player;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.AbstractCauldronBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

import org.maiwithu.maicraft.behavior.acquire.mining.NaturalBlocks;
import org.maiwithu.maicraft.behavior.interaction.AimAndInteract;
import org.maiwithu.maicraft.behavior.interaction.BlockRightClickBehavior;
import org.maiwithu.maicraft.behavior.interaction.FirstPersonScene;
import org.maiwithu.maicraft.behavior.interaction.SelfIgnitingBlocks;
import org.maiwithu.maicraft.behavior.interaction.GestureConfirmations;
import org.maiwithu.maicraft.behavior.interaction.HoldsSneak;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.interaction.ItemUseAim;
import org.maiwithu.maicraft.behavior.interaction.SneakingUse;
import org.maiwithu.maicraft.behavior.interaction.SustainedUse;
import org.maiwithu.maicraft.behavior.interaction.spi.SubWorldBlockAccess;
import org.maiwithu.maicraft.behavior.inventory.spi.NetworkStorage;
import org.maiwithu.maicraft.game.interaction.EntityUseConfirmation;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.result.Problem;

/**
 * 组装这一下交互的生产实现：出手前冻结现场，按手上实际拿着的东西归手势，按手势挑点哪一格、怎样算生效。
 *
 * <p>对实体用：按右键生物的那一份确认（手上变了、点开了界面、骑了上去、它坐下或被驯服、它被收起……）。写告示牌：编辑界面打开才算点上了。
 * 桶和船按自己的射线或使用行为作用（舀只认源格、对普通方块倒在被点面外面、放船由船自己找落点），
 * 所以它们走"朝那一格使用手里的物品"；但非潜行持流体桶点工作盆、炼药锅等能直接接收流体的方块时，改为直接右键目标方块本体而非往外侧邻格泼水；
 * 其余都是右键要点的那一格。方块有没有自己的右键行为、能不能直接点着，按方块的种类与它给不给界面判断，不按名字猜。
 */
final class LiveUseInteractions implements UseApi.BuildsInteraction {

    /** 对格按住刷的按住上限。F 游戏事实：一次连续按住约 100 刻就能刷完（十下、每十刻一下），
     * 上限是"反复被打断还刷不完"的卡住兜底，不是计时猜刷没刷完——做成以方块状态变化为准。 */
    private static final int BRUSH_HOLD_LIMIT_TICKS = 600;

    private final Interactions interactions;
    private final HoldsSneak sneak;
    private final Supplier<PlayerContext> context;
    private final Supplier<Optional<NetworkStorage>> networkStorage;
    private final List<SubWorldBlockAccess> subWorldBlocks;

    LiveUseInteractions(Interactions interactions, Supplier<PlayerContext> context) {
        this(interactions, null, context, Optional::empty, List.of());
    }

    LiveUseInteractions(Interactions interactions, HoldsSneak sneak, Supplier<PlayerContext> context) {
        this(interactions, sneak, context, Optional::empty, List.of());
    }

    LiveUseInteractions(Interactions interactions, HoldsSneak sneak, Supplier<PlayerContext> context,
            Supplier<Optional<NetworkStorage>> networkStorage) {
        this(interactions, sneak, context, networkStorage, List.of());
    }

    LiveUseInteractions(Interactions interactions, HoldsSneak sneak, Supplier<PlayerContext> context,
            Supplier<Optional<NetworkStorage>> networkStorage, List<SubWorldBlockAccess> subWorldBlocks) {
        this.interactions = Objects.requireNonNull(interactions, "interactions");
        this.sneak = sneak;
        this.context = Objects.requireNonNull(context, "context");
        this.networkStorage = Objects.requireNonNull(networkStorage, "networkStorage");
        this.subWorldBlocks = List.copyOf(Objects.requireNonNull(subWorldBlocks, "subWorldBlocks"));
    }

    @Override public UseApi.Built build(ResolvedTarget target, boolean writesSign) {
        return build(target, writesSign, false);
    }

    @Override public UseApi.Built build(ResolvedTarget target, boolean writesSign, boolean sneakUse) {
        PlayerContext current = context.get();
        if (current == null || current.player() == null || current.gameLevel() == null) {
            return new UseApi.Built.CannotAim(Problem.of(Problem.Kind.WRONG_TIME, "这一刻掌握不到角色，出不了手", null));
        }
        Player player = current.player();
        ItemStack handBefore = player.getMainHandItem().copy();
        UseApi.ReadsWorld.Held held = handBefore.isEmpty() ? null : new UseApi.ReadsWorld.Held(
                BuiltInRegistries.ITEM.getKey(handBefore.getItem()).toString(), handBefore.getCount());
        ItemUseAim.Gesture gesture = ItemUseAim.gestureOf(held == null ? null : held.itemId());
        int menuBefore = player.containerMenu.containerId;
        if (target == null) {
            // 只对手上的东西用（喝药水、吹山羊角）：按住到物品自己用完，手上的东西变了就算生效。
            // 刷子没有对着空气的使用方式，不给目标没法刷。
            if (gesture == ItemUseAim.Gesture.BRUSH) {
                return new UseApi.Built.CannotAim(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE,
                        "刷子要对着方块刷（可疑的沙子、沙砾），不给目标没法刷", null));
            }
            // 拿鞍对空处右键放下抱着的女仆：手上没变，身上的乘客变了也算。
            SustainedUse use = interactions.useHeldItem(InteractionHand.MAIN_HAND,
                    EntityUseConfirmation.ofHeldItem(player, InteractionHand.MAIN_HAND), 0);
            return new UseApi.Built.Ready(use, use::result, gesture, held, menuBefore, null);
        }
        if (target.isEntity()) {
            return onEntity(current.gameLevel(), player, target, held, gesture, menuBefore);
        }
        if (target.isSubWorld()) {
            return onSubWorldBlock(player, target, sneakUse, handBefore, held, gesture, menuBefore);
        }
        return onBlock(current.gameLevel(), player, target, writesSign, sneakUse, handBefore, held, gesture, menuBefore);
    }

    // 对实体用：按编号找回当刻的它；算不算生效问全仓那一份右键生物的确认（手上变了、点开了界面、骑上去了、
    // 它坐下了、被驯服了、被收起来了……）。
    private UseApi.Built onEntity(Level level, Player player, ResolvedTarget target,
            UseApi.ReadsWorld.Held held, ItemUseAim.Gesture gesture, int menuBefore) {
        Entity entity = level.getEntity(target.entityId());
        if (entity == null || entity.isRemoved()) {
            return new UseApi.Built.CannotAim(Problem.of(Problem.Kind.TARGET_GONE,
                    target.describe() + " 已经不在了，还没出手", "重新 observe"));
        }
        AimAndInteract use = interactions.useEntity(entity,
                EntityUseConfirmation.of(player, entity, InteractionHand.MAIN_HAND));
        return new UseApi.Built.Ready(use, use::result, gesture, held, menuBefore, null);
    }

    // 对方块用：写字只认编辑界面打开；其余按手势定点哪一格、效果落在哪一格、怎样算生效。
    private UseApi.Built onBlock(Level level, Player player, ResolvedTarget target, boolean writesSign,
            boolean sneakUse, ItemStack handBefore, UseApi.ReadsWorld.Held held, ItemUseAim.Gesture gesture,
            int menuBefore) {
        BlockPos cell = target.cell();
        // 客户端世界的 hasChunkAt 永远答“加载着”，没加载的格读出来是空气、地表落在世界最底层；按区块真加载没加载判。
        if (!level.isLoaded(cell)) {
            return new UseApi.Built.CannotAim(Problem.of(Problem.Kind.UNREACHABLE, "目标那一格没加载", null));
        }
        BlockState state = level.getBlockState(cell);
        if (writesSign) {
            AimAndInteract use = interactions.useBlock(cell, InteractionConfirmation.signEditorScreenOpened());
            return new UseApi.Built.Ready(use, use::result, gesture, held, menuBefore, null);
        }
        // 刷子：右键一下只是开始，之后一直按住直到那一格变回普通方块（原版把可疑方块整格换掉）。
        // 做成以方块状态变化为准，不靠计时猜；刷出的东西由任务的捡起阶段收回背包。
        if (gesture == ItemUseAim.Gesture.BRUSH) {
            SustainedUse brush = interactions.useBlockSustained(cell,
                    InteractionConfirmation.blockChangedNotAir(cell, state), BRUSH_HOLD_LIMIT_TICKS);
            return new UseApi.Built.Ready(brush, brush::result, gesture, held, menuBefore, null);
        }
        ItemUseAim.CellNature nature = natureOf(state);
        // 非潜行持流体桶点工作盆、炼药锅等方块时直接走方块右键接收流体；显式潜行时保留原版绕过方块右键的语义。
        boolean acceptsFluid = gesture == ItemUseAim.Gesture.POUR && held != null
                && acceptsFluidDirectly(state, held.itemId(), sneakUse);
        ItemUseAim.Around around = aroundOf(level, player, cell, state, acceptsFluid);
        Optional<ItemUseAim.Aim> planned = ItemUseAim.aim(gesture, cell, nature, around, target.face());
        if (planned.isEmpty()) {
            // 锄、锹被上面一下就能打掉的野生草木挡着：交给任务先过许可、打掉它，再回来出手。
            Optional<BlockPos> clear = ItemUseAim.clearFirst(gesture, cell, nature, around);
            if (clear.isPresent()) return new UseApi.Built.ClearAbove(clear.get(), around.above().blockId());
            return new UseApi.Built.CannotAim(whyNoAim(gesture, target, nature, around));
        }
        ItemUseAim.Aim aim = planned.get();
        Integer vehicleBefore = player.getVehicle() == null ? null : player.getVehicle().getId();
        var confirmation = gestureConfirmation(level, aim, state, cell, handBefore, menuBefore, vehicleBefore);
        // 舀源格、对普通方块/空气倒水以及放船走「朝效果格使用手里的物品」；
        // 对工作盆、炼药锅等能直接通过方块右键接收流体的方块倒水时，必须走方块右键本身，严禁往外侧邻格泼水。
        boolean useToward = usesHeldItemToward(gesture, around);
        // 非快速连点的普通方块右键（含往工作盆/炼药锅直倒流体、向充能器放料或放方块）：等服务端方块操作确认号回来再采信主手/方块变化，
        // 防止客户端本地预测在高延迟下抢跑在服务端拒收回滚之前被误判生效。
        if (!useToward && !target.quick()
                && aim.confirmation() == ItemUseAim.Confirmation.TARGET_OR_HAND_CHANGES) {
            confirmation = InteractionConfirmation.requiringBlockAcknowledgement(confirmation);
        }
        // 空手且不潜行点向装有 ME 终端面板的线缆格时，直接对准终端面板碰撞箱右键，避免命中线缆芯打不开界面。
        if (held == null && !sneakUse && aim.clickCell().equals(cell)) {
            Optional<AABB> panel = networkStorage.get()
                    .flatMap(storage -> storage.terminalPanelAt(cell, target.face()));
            if (panel.isPresent()) {
                AimAndInteract use = interactions.useBlockPart(cell, panel.get(), confirmation);
                return new UseApi.Built.Ready(use, use::result, gesture, null, menuBefore, aim.effectCell());
            }
        }
        // 瞄准阶段已算出明确点击面（例如实心目标按朝向角色算出的面，或空气旁支撑格朝向目标的面）时必须把该面传下去，
        // 保证实际点击的面与 effectCell 预测格一致；否则在点击目标格本身时沿用调用方指定的面。
        Direction clickFace = resolvedClickFace(aim, cell, target.face());
        if (!useToward && ItemUseAim.sneaksPastOffhandShield(
                gesture, player.getOffhandItem().is(Items.SHIELD))) {
            // 主手持斧且副手持盾时，原版非潜行右键会被当成举盾直接跳过：改发潜行右键让原版执行去皮、刮铜或除蜡。
            SneakingUse use = clickFace != null
                    ? interactions.useBlockFaceSneaking(aim.clickCell(), clickFace, sneak, confirmation)
                    : target.quick() ? interactions.useBlockQuicklySneaking(aim.clickCell(), sneak, confirmation)
                    : interactions.useBlockSneaking(aim.clickCell(), sneak, confirmation);
            return new UseApi.Built.Ready(use, use::result, gesture, held, menuBefore, aim.effectCell());
        }
        AimAndInteract use = useToward
                ? interactions.useHeldItemToward(aim.effectCell(), InteractionHand.MAIN_HAND, confirmation)
                : clickFace != null ? interactions.useBlockFace(aim.clickCell(), clickFace, confirmation)
                : target.quick() ? interactions.useBlockQuickly(aim.clickCell(), confirmation)
                : interactions.useBlock(aim.clickCell(), confirmation);
        return new UseApi.Built.Ready(use, use::result, gesture, held, menuBefore, aim.effectCell());
    }

    // 对挂载在物理结构子世界上的方块用：从子世界地块读真实方块状态，经子世界第一人称现场（世界转头、局部发包）
    // 复用同一套 AimAndInteract 与确认流水线，透明支持坐垫骑乘、开关门、按钮与控制件右键。
    private UseApi.Built onSubWorldBlock(Player player, ResolvedTarget target, boolean sneakUse,
            ItemStack handBefore, UseApi.ReadsWorld.Held held, ItemUseAim.Gesture gesture, int menuBefore) {
        SubWorldBlockAccess owner = null;
        SubWorldBlockAccess.SubWorldBlock block = null;
        Function<PlayerContext, FirstPersonScene> scene = null;
        for (SubWorldBlockAccess access : subWorldBlocks) {
            Optional<SubWorldBlockAccess.SubWorldBlock> found = access.blockAtLocal(target.structureId(),
                    target.localCell());
            if (found.isEmpty()) continue;
            Optional<Function<PlayerContext, FirstPersonScene>> foundScene = access.scene(target.structureId());
            if (foundScene.isEmpty()) continue;
            owner = access;
            block = found.get();
            scene = foundScene.get();
            break;
        }
        if (owner == null || block == null || scene == null) {
            return new UseApi.Built.CannotAim(Problem.of(Problem.Kind.TARGET_GONE,
                    target.describe() + " 所在的物理结构已不在或方块已消失", "重新 observe"));
        }
        BlockPos local = block.localCell();
        BlockState stateBefore = block.state();
        ItemUseAim.CellNature nature = natureOf(stateBefore);
        boolean acceptsFluid = gesture == ItemUseAim.Gesture.POUR && held != null
                && acceptsFluidDirectly(stateBefore, held.itemId(), sneakUse);
        ItemUseAim.Around around = new ItemUseAim.Around(player.blockPosition(), Set.of(), Set.of(),
                ItemUseAim.AboveCell.OPEN, SelfIgnitingBlocks.ignitesItself(stateBefore),
                SelfIgnitingBlocks.alreadyLit(stateBefore), acceptsFluid);
        Optional<ItemUseAim.Aim> planned = ItemUseAim.aim(gesture, local, nature, around, target.face());
        if (planned.isEmpty()) {
            return new UseApi.Built.CannotAim(whyNoAim(gesture, target, nature, around));
        }
        ItemUseAim.Aim aim = planned.get();
        Integer vehicleBefore = player.getVehicle() == null ? null : player.getVehicle().getId();
        SubWorldBlockAccess reader = owner;
        String structureId = target.structureId();
        var confirmation = GestureConfirmations.forSubWorldGesture(aim.confirmation(), aim.effectCell(),
                InteractionHand.MAIN_HAND, handBefore, stateBefore, menuBefore, vehicleBefore,
                ctx -> reader.blockAtLocal(structureId, aim.effectCell())
                        .map(SubWorldBlockAccess.SubWorldBlock::state).orElse(null));
        Direction clickFace = resolvedClickFace(aim, local, target.face());
        if (ItemUseAim.sneaksPastOffhandShield(gesture, player.getOffhandItem().is(Items.SHIELD))) {
            SneakingUse use = clickFace != null
                    ? interactions.useBlockFaceSneaking(local, clickFace, sneak, confirmation, scene)
                    : target.quick() ? interactions.useBlockQuicklySneaking(local, sneak, confirmation, scene)
                    : interactions.useBlockSneaking(local, sneak, confirmation, scene);
            return new UseApi.Built.Ready(use, use::result, gesture, held, menuBefore, target.cell());
        }
        AimAndInteract use = clickFace != null
                ? interactions.useBlockFace(local, clickFace, confirmation, scene)
                : target.quick() ? interactions.useBlockQuickly(local, confirmation, scene)
                : interactions.useBlock(local, confirmation, scene);
        return new UseApi.Built.Ready(use, use::result, gesture, held, menuBefore, target.cell());
    }

    /**
     * 决定本次交互走「朝效果格使用手持物品」还是「直接右键目标方块」：
     * 空桶舀源格、放船以及对普通实心方块/空气格倒流体走前者；持流体桶对工作盆、炼药锅等可直倒流体方块必须走后者。
     */
    static boolean usesHeldItemToward(ItemUseAim.Gesture gesture, ItemUseAim.Around around) {
        if (gesture == ItemUseAim.Gesture.OWN_USE || gesture == ItemUseAim.Gesture.SCOOP) return true;
        return gesture == ItemUseAim.Gesture.POUR && !around.acceptsFluidDirectly();
    }

    /**
     * 判断目标方块此刻能否通过方块右键直接接收手持流体桶（不把流体泼进外侧邻格）：
     * 涵盖原版炼药锅家族（AbstractCauldronBlock）与可接流体的机械动力工作盆；显式潜行时返回 false 以保留原版绕过方块行为的语义。
     */
    static boolean acceptsFluidDirectly(BlockState state, String heldItemId, boolean sneakUse) {
        return !sneakUse && acceptsFluidDirectly(state, heldItemId);
    }

    /** 同上，默认非潜行。 */
    static boolean acceptsFluidDirectly(BlockState state, String heldItemId) {
        if (state == null || heldItemId == null || heldItemId.isBlank()) return false;
        if (state.getBlock() instanceof AbstractCauldronBlock) return true;
        String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        return UseDecider.BASIN_BLOCK.equals(blockId) && LiveUseWorld.isBasinInteractItem(heldItemId);
    }

    // 按手势结论组合确认条件；右键效果只落在方块实体里的方块（手摇曲柄的旋转、置物台空手取物直接进背包）
    // 补一条方块实体同步变化证据，过期不再断言没生效——曲柄连转的第二下连方块实体都未必重新同步，
    // 没有可见变化不等于没生效，过期按「没能确认」交回。
    private static InteractionConfirmation gestureConfirmation(Level level, ItemUseAim.Aim aim, BlockState state,
            BlockPos cell, ItemStack handBefore, int menuBefore, Integer vehicleBefore) {
        InteractionConfirmation extraEvidence = null;
        boolean allowExpiryAsNotApplied = true;
        if (UseDecider.isBlockEntityEffectBlock(blockIdOf(state)) && level.getBlockEntity(cell) != null) {
            extraEvidence = InteractionConfirmation.blockEntitySyncChanged(cell,
                    level.getBlockEntity(cell).saveWithFullMetadata(level.registryAccess()));
            allowExpiryAsNotApplied = false;
        }
        return GestureConfirmations.forGesture(aim.confirmation(), aim.effectCell(),
                InteractionHand.MAIN_HAND, handBefore, level.getBlockState(aim.clickCell()), menuBefore,
                vehicleBefore, extraEvidence, allowExpiryAsNotApplied);
    }

    // 方块的注册 ID；确认条件按方块 ID 认带方块实体效果的特殊方块。
    private static String blockIdOf(BlockState state) {
        return BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
    }

    /**
     * 决定右键方块时要锁定的点击面：瞄准决定本身给出明确点击面时优先采用（让实际点击面与效果预测格完全一致），
     * 否则仅在点击目标格本身时采用调用方显式传进来的面。
     */
    static Direction resolvedClickFace(ItemUseAim.Aim aim, BlockPos targetCell, Direction requestedFace) {
        if (aim.clickFace() != null) return aim.clickFace();
        return aim.clickCell().equals(targetCell) ? requestedFace : null;
    }

    // 瞄不出来的原因按手势说：已点着的营火/蜡烛直接告知无需再点；工具与空桶是这一格用不了；
    // 倒和点火是旁边没有能点的面（落到自己身上不算瞄不出，照做）。
    // 锄、锹分开说是目标本身不是实心，还是上面压着什么（说出是什么），LLM 才知道该换目标还是先清上面；斧只看目标实不实心。
    static Problem whyNoAim(ItemUseAim.Gesture gesture, ResolvedTarget target, ItemUseAim.CellNature nature,
            ItemUseAim.Around around) {
        return switch (gesture) {
            case SCOOP -> Problem.of(Problem.Kind.NOT_POSSIBLE_HERE,
                    target.describe() + " 不是流体源格，空桶舀不起来", null);
            case TRANSFORM_TOOL -> Problem.of(Problem.Kind.NOT_POSSIBLE_HERE,
                    target.describe() + " " + ItemUseAim.whyTransformBlocked(nature, around.above()), null);
            case STRIP_TOOL -> Problem.of(Problem.Kind.NOT_POSSIBLE_HERE,
                    target.describe() + " 不是实心方块，斧头用不上", null);
            case IGNITE -> around.alreadyLit()
                    ? Problem.of(Problem.Kind.NOT_POSSIBLE_HERE, target.describe() + " 已经点着了，无需再点", null)
                    : Problem.of(Problem.Kind.NOT_POSSIBLE_HERE,
                            target.describe() + " 是空气或流体，旁边又没有实心方块当支撑面，倒、点火落不到那一格",
                            "点名它旁边的实心方块，或先在旁边放一块方块再对着那一面倒、点");
            case POUR -> Problem.of(Problem.Kind.NOT_POSSIBLE_HERE,
                    target.describe() + " 是空气或流体，旁边又没有实心方块当支撑面，倒、点火落不到那一格",
                    "点名它旁边的实心方块，或先在旁边放一块方块再对着那一面倒、点");
            default -> Problem.of(Problem.Kind.UNSUPPORTED, "手上的东西 use 不接", null);
        };
    }

    // 目标格此刻的样子归成手势判断要问的四类。
    private static ItemUseAim.CellNature natureOf(BlockState state) {
        if (!state.getFluidState().isEmpty()) {
            return state.getFluidState().isSource() ? ItemUseAim.CellNature.FLUID_SOURCE
                    : ItemUseAim.CellNature.FLUID_FLOWING;
        }
        return state.isAir() || state.canBeReplaced() ? ItemUseAim.CellNature.AIR_OR_REPLACEABLE
                : ItemUseAim.CellNature.SOLID;
    }

    // 出手前的目标周围事实：能当支撑面的邻居、自己有右键行为的邻居、上方是否敞开、能不能点着它本身、能否直倒流体。
    private static ItemUseAim.Around aroundOf(Level level, Player player, BlockPos cell, BlockState state,
            boolean acceptsFluidDirectly) {
        Set<Direction> solid = new HashSet<>();
        Set<Direction> clickable = new HashSet<>();
        for (Direction direction : Direction.values()) {
            BlockPos at = cell.relative(direction);
            BlockState neighbor = level.getBlockState(at);
            if (!neighbor.isAir() && neighbor.getFluidState().isEmpty()) solid.add(direction);
            // 挑支撑面比"改不改动世界"的判断多认一类：带方块实体的（告示牌、讲台这类）也会截走手里的东西。
            if (neighbor.hasBlockEntity() || BlockRightClickBehavior.handlesOwnRightClick(level, at, neighbor)) {
                clickable.add(direction);
            }
        }
        return new ItemUseAim.Around(player.blockPosition(), solid, clickable,
                aboveOf(level, cell.above()), SelfIgnitingBlocks.ignitesItself(state),
                SelfIgnitingBlocks.alreadyLit(state), acceptsFluidDirectly);
    }

    // 目标正上方那一格：空着；压着什么，是不是一下就能打掉的野生草木（草木按种类认，种的、树苗不算；
    // 挖掘耗时为零才算一下打得掉）。
    private static ItemUseAim.AboveCell aboveOf(Level level, BlockPos above) {
        BlockState state = level.getBlockState(above);
        if (state.isAir()) return ItemUseAim.AboveCell.OPEN;
        boolean oneHit = NaturalBlocks.wildPlant(state) && state.getDestroySpeed(level, above) == 0;
        return new ItemUseAim.AboveCell(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString(), oneHit);
    }
}
