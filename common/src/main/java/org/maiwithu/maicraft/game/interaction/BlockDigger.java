// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.interaction;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import org.maiwithu.maicraft.game.menu.MenuActions;
import org.maiwithu.maicraft.game.menu.MenuVisibility;
import org.maiwithu.maicraft.game.menu.PendingMenuAction;
import org.maiwithu.maicraft.game.menu.VanillaHotbar;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.game.world.BlockGone;
import org.maiwithu.maicraft.game.world.InteractionRange;

/**
 * 把挖一个方块拆成选工具、关背包、瞄准、持续挖、等结果几步。
 * 每一刻调用一次，不会在一个循环里瞬间挖完；目标和未完成动作保存在本对象中。
 * 它有“可先拆遮挡物”和“只挖目标”两种入口；哪些遮挡格能顺手挖掉由调用方按许可给出，
 * 这里不替它判断（默认一格都不挖，只挖目标）。
 * 交互与界面入口从构造函数传入，每刻推进时传入当刻的角色上下文。
 */
public final class BlockDigger {

    private static final int BREAK_TIMEOUT_TICKS = 20 * 60 * 5;
    private static final int TOOL_TIMEOUT_TICKS = 20 * 5;
    /** 生存模式破坏一个方块后，到下一次开挖前等待的游戏刻数；与原版破坏间隔一致。 */
    private static final int POST_BREAK_DELAY_TICKS = 5;

    private final Player player;
    private final InteractionSender sender;
    private final MenuActions menuActions;
    private final PlayerInput playerInput;
    private BlockPos pos;
    private PendingInteraction pending;
    private PendingInteraction toolSelectPending;
    private PendingMenuAction toolClosePending;
    private PendingMenuAction toolStagePending;
    /** 挖之前要做的工具安排：不动、换到哪一格、腾空主手；null 表示这一趟不用动手。 */
    private DigToolPlan pendingToolPlan;
    /** 要腾空主手却腾不出放东西的地方：不丢东西，这一步交回调用方。 */
    private boolean toolNoRoom;
    /** 挖之前拿哪件工具：玩家行为层的挑工具，从构造函数传入。 */
    private final DigToolRule tools;
    /** 这一趟预计还要挖几格：徒手也掉的方块按它算换不换工具；没说就当只挖这一格。 */
    private int expectedBlocks = 1;
    public void expectedBlocks(int blocks) { expectedBlocks = Math.max(1, blocks); }
    /** 这一趟挖下来的东西要不要：只要路通时给 false，挖不到掉落的候选也能参与挑工具。 */
    private boolean wantsDrop = true;
    public void wantsDrop(boolean on) { wantsDrop = on; }
    /** 挖的是概率掉落（砾石出燧石、树叶出树苗）：挑工具时不拿剪刀和精准采集，时运高的优先。 */
    private boolean forChanceDrops;
    public void forChanceDrops(boolean on) { forChanceDrops = on; }
    /** 目标里点名的工具：只用那一件，不写时给 null 按每格代价自动挑。 */
    private DigTool wanted;
    /** 点名这一趟用哪件工具；在第一次开挖前设好，之后挖同一趟不换主意。 */
    public void digTool(DigTool tool) { wanted = tool; }
    /** 点名的那件拿不到时的原因（身上没有、在副手上）：交给调用方原样说给下令人听。 */
    private String missingToolWhy;
    /** 挖掘被游戏拒绝或服务端回弹恢复原位时的原因：交给调用方如实上报，不伪装成打不着。 */
    private String refusalWhy;
    /** 本次持续挖掘中是否曾看到目标格在客户端消失：若随后又恢复非空，说明被服务端回弹。 */
    private boolean sawBlockGone;
    /** 这一趟挖下来的格子各用了什么工具：换工具就另起一段，供结果里的工具现场用。 */
    private final List<DigToolUse> toolUses = new ArrayList<>();
    /** 手上这一格已经挖了几刻、徒手要几刻、挖的是什么方块：破块确认时记进工具现场。 */
    private int breakingTicks;
    private int breakingBareTicks;
    private BlockState breakingState;
    public String missingToolWhy() { return missingToolWhy; }
    /** 挖掘被游戏拒绝或被服务端回弹时的原因；未发生拒绝时为 null。 */
    public String refusalWhy() { return refusalWhy; }
    /** 这一趟挖下来的格子用了哪些工具，按先后；还没挖过时为空。取只读快照，交出去之后不再变。 */
    public List<DigToolUse> toolUses() { return List.copyOf(toolUses); }
    private Predicate<BlockHitResult> preparation = hit -> true;
    /** 哪些遮挡格可以顺手挖掉；判断归玩家行为层的许可检查点，没给时一格都不挖。 */
    private Predicate<BlockPos> mayBreakOccluder = occluder -> false;
    /** 允许拆遮挡物的入口用它问"这一格能不能挖"：受保护的、玩家的方块由许可检查点拒绝。 */
    public void occluderRule(Predicate<BlockPos> mayBreak) {
        mayBreakOccluder = Objects.requireNonNull(mayBreak);
    }
    /** 工具真正拿好、界面关闭且准星对准后，才检查调用方的附加准备；未通过前不提交第一下破坏。 */
    public void beforeBreak(Predicate<BlockHitResult> gate) {
        preparation = Objects.requireNonNull(gate);
    }
    public boolean hasPendingBreak() { return pending != null && !pending.terminal(); }
    private boolean preferTopFace;
    private Direction requiredFace;
    /** 通道形状由命中面决定；只接受射线真实命中的指定面，不能把顶面点击伪装成水平开路。 */
    public void requiredFace(Direction face) { requiredFace = face; }
    public void preferTopFace(boolean value) { preferTopFace = value; }
    private int blockHitDelay;    // 方块破坏后的冷却时间（reset() 后保留）。
    private int aimTicks;         // 当前目标开挖前已转头等待的刻数。
    private int turnBudget = PlayerInput.TURN_MIN_TICKS; // 按起手偏角动态计算的平滑转向刻数预算。
    /** 开挖时的主手物品快照;中途换持(物品/组件级)即重开进度。 */
    private ItemStack destroyingItem;

    /** @param tools 挖之前拿哪件工具的规矩；照准星点一下的原始点击给 {@link DigToolRule#HELD} */
    public BlockDigger(Player player, InteractionSender sender, MenuActions menuActions,
                       PlayerInput playerInput, DigToolRule tools) {
        this.tools = Objects.requireNonNull(tools, "tools");
        this.player = player;
        this.sender = sender;
        this.menuActions = menuActions;
        this.playerInput = playerInput;
    }

    /** 当前正在挖掘的方块；空闲时为 {@code null}。 */
    public BlockPos current() {
        return pos;
    }

    /** 一次 {@link #digStep} 的结果，让调用方区分“仍在挖掘”和“当前无法实际命中”。 */
    public enum DigResult {
        /** 破坏仍在进行、处于冷却，或本刻刚开始；调用方应继续推进。 */
        PROGRESSING,
        /** 本刻已确认目标方块破坏完成。 */
        BROKE_TARGET,
        /** 本刻只破坏了挡路方块而非目标，这是继续接近目标的一步。 */
        BROKE_OCCLUDER,
        /** 目标所有面都不可命中，且没有可安全清除的遮挡；当前无法继续。 */
        NO_SHOT,
        /** 该腾空主手才划算，可背包里腾不出放手里东西的地方；不丢东西，交回调用方。 */
        NO_ROOM,
        /** 目标点名要用的工具身上没有：直接失败，不换成别的工具。 */
        MISSING_TOOL,
        /** 挖掘被游戏拒绝，或目标方块在客户端破坏后被服务端回弹恢复原位。 */
        REFUSED;

        /** 本 tick 有方块真的没了(目标或遮挡物)。 */
        public boolean broke() {
            return this == BROKE_TARGET || this == BROKE_OCCLUDER;
        }
    }

    /** 使用调用方已解析的准星命中结果推进一刻：只挖视线射线实际命中的方块和面，不在内部另找瞄准点。 */
    // 调用方已经选好准星命中面时，直接挖这一格，不再找别的方块，也不自动选工具。
    public DigResult digStep(PlayerContext context, BlockHitResult crosshairHit) {
        if (blockHitDelay > 0) {                    // 先等待上一次破坏效果生效。
            blockHitDelay--;
            playerInput.halt(player);
            return DigResult.PROGRESSING;
        }
        playerInput.halt(player);
        BlockPos effective = crosshairHit.getBlockPos();
        if (pos == null || !pos.equals(effective)) {
            // 工具由外层按意图格选择，这里不按命中格改选。
            if (!start(context, effective, false)) {
                return DigResult.PROGRESSING;
            }
        }
        return advance(context, crosshairHit, true);
    }

    /** 破块后冷却按游戏刻递减;本 tick 没走 digStep 的驱动方调用此保持计时。 */
    public void tickCooldown() {
        if (blockHitDelay > 0) {
            blockHitDelay--;
        }
    }

    /**
     * 客户端世界已将有效方块同步为空气后，完成一次原生破坏结算。此时射线无法再命中已消失的方块，
     * 因此调用方必须轮询现有确认，而不是再次提交挖掘。
     */
    // 方块从画面上消失后，仍要核对之前发出的挖掘记录。没有本次记录，不能把别人挖掉算作自己挖成。
    public DigResult settleGone(PlayerContext context, boolean targetBreak) {
        if (pending == null) {
            // 选择或准备工具期间，目标也可能先消失；cancel() 会先结束本挖掘器拥有的所有交易再清本地状态。
            cancel(context);
            return DigResult.NO_SHOT;
        }
        sawBlockGone = true;
        if (!pending.terminal()) {
            pending = sender.poll(context, pending);
        }
        if (!pending.terminal()) {
            return DigResult.PROGRESSING;
        }
        return finishPendingBreak(targetBreak);
    }

    // 坐标入口先找能看到的目标面；被挡时若调用方允许顺手拆遮挡物则先拆遮挡，否则在服务端放行距离内直接构造命中开挖。
    public DigResult digStep(PlayerContext context, BlockPos target) {
        if (blockHitDelay > 0) {                    // 先等待上一次破坏效果生效。
            blockHitDelay--;
            playerInput.halt(player);
            return DigResult.PROGRESSING;
        }
        // 先试无遮挡的目标可见表面；若被可顺手清除的树叶等挡住则先拆遮挡；都不满足时按直发包规则构造精确命中直接挖目标。
        BlockHitResult hit = reachableHit(target);
        BlockPos effective = target;
        if (hit == null) {
            BlockHitResult center = centerRaycast(target);
            if (center != null && !center.getBlockPos().equals(target)
                    && mayBreakOccluder.test(center.getBlockPos().immutable())) {
                hit = center;
                effective = center.getBlockPos();
            } else {
                hit = directBreakHit(target);
            }
        }
        playerInput.halt(player);
        if (hit == null) {
            return DigResult.NO_SHOT;                // 超出服务端放行距离或目标已消失——当前无法挖掘。
        }
        if (pos == null || !pos.equals(effective)) {
            if (!start(context, effective, true)) {
                return DigResult.PROGRESSING;
            }
        }
        // 本刻可能只清除了遮挡物而未破坏目标；只有目标本身消失才报告完成，避免把开视线砍掉的树叶计作已采集目标。
        return advance(context, hit, effective.equals(target));
    }

    // 只挖目标自身，绝不改挖前面的遮挡块：先取可见面，被草叶或凸角遮挡、或停在容差带内时直接构造精确命中开挖。
    public DigResult digTargetStep(PlayerContext context, BlockPos target) {
        if (blockHitDelay > 0) {
            blockHitDelay--;
            playerInput.halt(player);
            return DigResult.PROGRESSING;
        }
        BlockHitResult hit = reachableHit(target);
        if (hit == null) {
            hit = directBreakHit(target);
        }
        playerInput.halt(player);
        if (hit == null) {
            return DigResult.NO_SHOT;
        }
        if (pos == null || !pos.equals(target)) {
            if (!start(context, target, true)) {
                return DigResult.PROGRESSING;
            }
        }
        return advance(context, hit, true);
    }

    /** 使用已解析的命中面和瞄准点，统一推进本刻挖掘。 */
    // 真正开挖前，接着按顺序等工具搬运、关闭背包、快捷栏选择完成。
    // 这些步骤都是跨刻等待；中途失败就不继续挖。
    private DigResult advance(PlayerContext context, BlockHitResult hit, boolean targetBreak) {
        // 腾空主手却放不下手里的东西：这一步做不下去，交回调用方报清原因，不丢东西。
        if (toolNoRoom) return DigResult.NO_ROOM;
        // 点名要用的工具身上没有：不换别的、不临时现做，直接交回失败。
        if (pendingToolPlan instanceof DigToolPlan.Missing missing) {
            missingToolWhy = missing.problem();
            reset();
            return DigResult.MISSING_TOOL;
        }
        // 关背包与搬工具两步都可能在等待；先结清它们，再轮到快捷栏选择和破坏本体。
        DigResult toolStep = advanceToolPreparation(context);
        if (toolStep != null) return toolStep;
        if (pendingToolPlan != null) {
            submitToolSelection(context);
            return toolNoRoom ? DigResult.NO_ROOM : DigResult.PROGRESSING;
        }
        if (toolSelectPending != null) {
            if (!toolSelectPending.terminal()) {
                toolSelectPending = sender.poll(context, toolSelectPending);
            }
            if (!toolSelectPending.terminal()) {
                return DigResult.PROGRESSING;
            }
            PendingInteraction.Status status = toolSelectPending.status();
            toolSelectPending = null;
            if (status != PendingInteraction.Status.CONFIRMED_APPLIED) {
                reset();
                return DigResult.NO_SHOT;
            }
        }
        // 挖到一半换了手中工具（换了物品或附魔这类附带数据），就取消旧挖掘，以免继续使用旧工具的进度。
        // 耐久不算换工具：修补附魔吸经验、服务端同步把耐久改了，原版不重置挖掘，这里也接着挖，进度不清零。
        if (pending != null && !pending.terminal() && destroyingItem != null
                && !sameToolIgnoringWear(destroyingItem, player.getMainHandItem())) {
            cancel(context);
            return DigResult.PROGRESSING;
        }
        playerInput.lookAt(player, hit.getLocation());
        // 本刻的交互机会已经被别的动作用掉（或角色不归自动化控制）：照样瞄准，下一刻再挥。
        if (!context.canInteractThisTick()) {
            return DigResult.PROGRESSING;
        }
        // 第一次出手按初始偏角动态放宽平滑转向预算：大转角走完平滑加减速，满预算再保持渲染插值连续地对齐开挖。
        if (pending == null) {
            if (!aimReady(hit.getLocation())) {
                if (aimTicks == 0) {
                    turnBudget = PlayerInput.turnBudgetTicks(
                            player.getViewVector(1.0f), player.getEyePosition(), hit.getLocation());
                }
                if (++aimTicks < turnBudget) {
                    return DigResult.PROGRESSING;
                }
                playerInput.alignLookToward(player.getEyePosition(), hit.getLocation(), context.gameTick());
            }
            if (!preparation.test(hit)) return DigResult.PROGRESSING;
            PendingInteraction started = sender.startBreaking(context, hit, BREAK_TIMEOUT_TICKS);
            // 提交入口这一刻不收（上一次动作还没结清）：不开挖，下一刻原样重试；
            // 手中工具的记账等真的开了挖再记，不把没挖的一刻当成换过工具。
            if (started == null) return DigResult.PROGRESSING;
            pending = started;
            destroyingItem = player.getMainHandItem().copy();
            // 开挖这一刻记下挖的是什么、徒手要几刻；之后每推进一刻累加，破块时一并记进工具现场。
            breakingState = player.level().getBlockState(hit.getBlockPos());
            breakingTicks = 0;
            breakingBareTicks = tools.bareHandTicks(player, breakingState);
        } else {
            if (detectServerRollback(context)) return DigResult.REFUSED;
            pending = sender.continueBreaking(context, pending);
            breakingTicks++;
        }
        return settleBreak(context, targetBreak);
    }

    // 客户端曾看到方块破坏消失、未等来稳定确认时方块又回到原位：属于服务端回弹拒绝破坏，立即停挖并如实上报。
    private boolean detectServerRollback(PlayerContext context) {
        boolean goneNow = isTargetGoneNow();
        if (goneNow) {
            sawBlockGone = true;
            return false;
        }
        if (!rolledBackAfterGone(sawBlockGone, false)) return false;
        cancel(context);
        refusalWhy = "方块在客户端破坏后被服务端回弹恢复原位，未能挖掉";
        return true;
    }

    /** 关闭背包与搬工具两步的逐刻推进；还在等待或本刻只推进了准备时返回非空结果。 */
    private DigResult advanceToolPreparation(PlayerContext context) {
        if (toolClosePending != null) {
            if (!toolClosePending.terminal()) {
                toolClosePending = menuActions.poll(context, toolClosePending);
            }
            if (!toolClosePending.terminal()) {
                return DigResult.PROGRESSING;
            }
            PendingMenuAction.Status status = toolClosePending.status();
            toolClosePending = null;
            if (status != PendingMenuAction.Status.CONFIRMED_APPLIED) {
                reset();
                return DigResult.NO_SHOT;
            }
            submitToolSelection(context);
            return DigResult.PROGRESSING;
        }
        // 从背包搬到快捷栏后要先确认物品到位，再关掉背包回到世界操作。
        if (toolStagePending != null) {
            if (!toolStagePending.terminal()) {
                toolStagePending = menuActions.poll(context, toolStagePending);
            }
            if (!toolStagePending.terminal()) {
                return DigResult.PROGRESSING;
            }
            PendingMenuAction.Status status = toolStagePending.status();
            toolStagePending = null;
            if (status != PendingMenuAction.Status.CONFIRMED_APPLIED) {
                cancel(context);
                return DigResult.NO_SHOT;
            }
            toolClosePending = menuActions.close(context, TOOL_TIMEOUT_TICKS);
            return DigResult.PROGRESSING;
        }
        return null;
    }

    /** 挖掘确认结束后统一收口：成功按目标或遮挡物结算，被拒绝或状态分歧如实报 REFUSED，其余按无法命中。 */
    private DigResult settleBreak(PlayerContext context, boolean targetBreak) {
        if (!pending.terminal()) {
            // 低延迟与瞬挖场景中，本刻刚发出破块时客户端就已将方块变为空气而确认仍在等待稳定刻；
            // 同步记下本刻已见消失，确保下一刻若被服务端回弹恢复原位时立即捕获。
            sawBlockGone = updateSawBlockGone(sawBlockGone, isTargetGoneNow());
            return DigResult.PROGRESSING;
        }
        return finishPendingBreak(targetBreak);
    }

    /** 纯状态推进：只要本轮挖掘任意一刻观测到目标格已消失，就保持已见消失标记供次刻核对是否回弹。 */
    static boolean updateSawBlockGone(boolean sawGoneBefore, boolean goneNow) {
        return sawGoneBefore || goneNow;
    }

    // 读取当前目标格在客户端已加载区块里是否已变为空气或仅剩流体。
    private boolean isTargetGoneNow() {
        return pos != null && player.level() != null && player.level().isLoaded(pos)
                && BlockGone.gone(player.level(), pos);
    }

    private DigResult finishPendingBreak(boolean targetBreak) {
        PendingInteraction.Status status = pending.status();
        String detail = pending.detail();
        DigResult result = settleStatus(status, targetBreak);
        if (status == PendingInteraction.Status.CONFIRMED_APPLIED) recordBroken();
        reset();
        if (result == DigResult.BROKE_TARGET || result == DigResult.BROKE_OCCLUDER) {
            blockHitDelay = POST_BREAK_DELAY_TICKS;
        } else if (result == DigResult.REFUSED) {
            refusalWhy = detail == null || detail.isBlank() ? "游戏拒绝了此次挖掘，方块仍在原位" : detail;
        }
        return result;
    }

    /** 破块确认终态到挖掘结果的纯映射：明确拒绝或状态分歧不再混同为打不着。 */
    static DigResult settleStatus(PendingInteraction.Status status, boolean targetBreak) {
        return switch (status) {
            case CONFIRMED_APPLIED -> targetBreak ? DigResult.BROKE_TARGET : DigResult.BROKE_OCCLUDER;
            case CONFIRMED_NOT_APPLIED, DIVERGED -> DigResult.REFUSED;
            default -> DigResult.NO_SHOT;
        };
    }

    /** 纯判断：本次挖掘曾看到目标格在客户端消失，而当前又恢复非空，即判定为服务端回弹。 */
    public static boolean rolledBackAfterGone(boolean sawGoneBefore, boolean goneNow) {
        return sawGoneBefore && !goneNow;
    }

    // 换目标之前先结束旧挖掘和未完成的工具操作，下一次 tick 才开始新目标。
    // 随后查适合的工具槽位；此时只是选出编号，还没保证它已经拿在手里。
    private boolean start(PlayerContext context, BlockPos target, boolean selectTool) {
        if (pending != null && !pending.terminal()
                || toolStagePending != null && !toolStagePending.terminal()
                || toolSelectPending != null && !toolSelectPending.terminal()
                || toolClosePending != null && !toolClosePending.terminal()) {
            cancel(context);
            return false;
        }
        reset();
        // 换了要挖的格子就是另一趟：上一趟的工具现场留着给已经收走的动作读，这里重新攒。
        toolUses.clear();
        refusalWhy = null;
        breakingTicks = 0;
        breakingBareTicks = 0;
        breakingState = null;
        pos = target.immutable();
        // 先问这一趟挖之前要不要动手：换到哪一格、还是腾空主手，结论里的原生动作为此跨刻推进。
        pendingToolPlan = !selectTool || !player.level().isLoaded(pos) ? null : planFor(player.level().getBlockState(pos));
        // 服务端无客户端界面对象，只在客户端世界检查 screen；服务端只需核对容器菜单是否打开。
        if (hasBlockingScreen(player) || player.containerMenu != player.inventoryMenu) {
            toolClosePending = menuActions.close(context, TOOL_TIMEOUT_TICKS);
        } else {
            submitToolSelection(context);
        }
        // 记下开挖时的主手；第一下出手时再按当时的主手存一份。比较时不看耐久，修补吸经验改耐久不触发重开。
        destroyingItem = player.getMainHandItem();
        return true;
    }

    // 两件手持物是不是同一件工具：物品与附带数据都一样，只差耐久也算同一件。
    static boolean sameToolIgnoringWear(ItemStack before, ItemStack now) {
        if (ItemStack.isSameItemSameComponents(before, now)) return true;
        if (!ItemStack.isSameItem(before, now)) return false;
        ItemStack beforeUnworn = before.copy();
        ItemStack nowUnworn = now.copy();
        beforeUnworn.remove(DataComponents.DAMAGE);
        nowUnworn.remove(DataComponents.DAMAGE);
        return ItemStack.isSameItemSameComponents(beforeUnworn, nowUnworn);
    }

    // 按挑工具的结论动手：换到选中的那一格，或者把手里的东西收起来腾空主手。两步都是跨刻的原生动作。
    private void submitToolSelection(PlayerContext context) {
        DigToolPlan plan = pendingToolPlan;
        if (plan instanceof DigToolPlan.Hold(int slot)) {
            holdToolSlot(context, slot);
        } else if (plan instanceof DigToolPlan.BareHand()) {
            clearMainHand(context);
        } else if (plan instanceof DigToolPlan.Missing) {
            // 点名的那件身上没有：留着这条结论，本刻的推进马上把它变成整趟失败，不换成别的工具。
        } else {
            pendingToolPlan = null;
        }
    }

    // 挑工具给的结论：点名只认那一件，否则挖概率掉落时照概率掉落的挑法，其余照玩家行为层的账。
    private DigToolPlan planFor(BlockState state) {
        // 点名了就用那一件：挖概率掉落也不另挑剪刀或精准采集，不够格也照挖。
        if (wanted != null) return tools.plan(player, state, expectedBlocks, wantsDrop, wanted);
        // 挖概率掉落时换一套挑法：拿剪刀、精准采集挖树叶和砾石，只会掉它自己，树苗、燧石一件都出不来。
        if (forChanceDrops) {
            int slot = ToolSelect.bestSlotForChanceDrops(player, state);
            return slot >= 0 ? DigToolPlan.hold(slot) : DigToolPlan.keep();
        }
        return tools.plan(player, state, expectedBlocks, wantsDrop, null);
    }

    // 工具在快捷栏就切换选中格；在背包第 9～35 格则先显示背包，再与当前快捷栏格交换。
    private void holdToolSlot(PlayerContext context, int bestSlot) {
        // 切快捷栏也是一次交互：本刻没有机会就留到下一刻，选好的格子不丢。
        if (bestSlot >= 0 && bestSlot < 9 && !context.canInteractThisTick()) return;
        if (bestSlot >= 9 && bestSlot < 36 && !menuActions.ensureVisible(context)) return;
        int selected = player.getInventory().selected;
        if (bestSlot >= 0 && bestSlot < 9 && bestSlot != selected) {
            PendingInteraction submitted = sender.selectHotbar(
                    context, bestSlot, TOOL_TIMEOUT_TICKS);
            // 提交入口这一刻不收（上一次动作还没结清）：选格留到下一刻再发，不丢选好的格子。
            if (submitted == null) return;
            pendingToolPlan = null;
            toolSelectPending = submitted;
        } else if (bestSlot >= 9 && bestSlot < 36) {
            // 工具在背包里时换到“当前手上那格”；扩展快捷栏模组可能让 selected 越出 0~8，
            // 原版 SWAP 交换只认 0~8，先折回原版范围再交换。
            toolStagePending = menuActions.swapInventoryToHotbar(
                    context, bestSlot, VanillaHotbar.swapTarget(selected), TOOL_TIMEOUT_TICKS);
            pendingToolPlan = null;
        } else {
            pendingToolPlan = null;
        }
    }

    // 空手最划算：把手里的东西放下。快捷栏有空位就换选那一格；没有就与主背包的空位交换，把东西收进背包。
    // 两处都没有空位时腾不出手，如实交回，不把东西丢在地上。
    private void clearMainHand(PlayerContext context) {
        if (player.getMainHandItem().isEmpty()) {
            pendingToolPlan = null;
            return;
        }
        // 换选格也是一次交互：本刻没有机会就留到下一刻。
        if (!context.canInteractThisTick()) return;
        int freeHotbar = freeHotbarSlot();
        if (freeHotbar >= 0) {
            PendingInteraction submitted = sender.selectHotbar(context, freeHotbar, TOOL_TIMEOUT_TICKS);
            if (submitted == null) return;
            pendingToolPlan = null;
            toolSelectPending = submitted;
            return;
        }
        int freeBackpack = freeBackpackSlot();
        if (freeBackpack < 0) {
            toolNoRoom = true;
            pendingToolPlan = null;
            return;
        }
        if (!menuActions.ensureVisible(context)) return;
        // 与当前手上那一格交换：手里的东西进背包空位，空位里的空手到手上。
        toolStagePending = menuActions.swapInventoryToHotbar(
                context, freeBackpack, VanillaHotbar.swapTarget(player.getInventory().selected), TOOL_TIMEOUT_TICKS);
        pendingToolPlan = null;
    }

    // 快捷栏里第一个空着的格子（不含手上那格）；没有为 -1。
    private int freeHotbarSlot() {
        int selected = player.getInventory().selected;
        for (int slot = 0; slot < 9 && slot < player.getInventory().getContainerSize(); slot++) {
            if (slot != selected && player.getInventory().getItem(slot).isEmpty()) return slot;
        }
        return -1;
    }

    // 主背包里第一个空着的格子（9~35）；没有为 -1。
    private int freeBackpackSlot() {
        for (int slot = 9; slot < 36 && slot < player.getInventory().getContainerSize(); slot++) {
            if (player.getInventory().getItem(slot).isEmpty()) return slot;
        }
        return -1;
    }

    /**
     * 结束此挖掘器所有还没结清的操作：挖掘、切工具、为换工具打开的背包。
     *
     * <p>挖掘器可能在第一次挥动之前、仍处于选择或准备工具阶段时被取消。这些确认占用与破坏动作相同的
     * 交互串行槽位；只清空本地字段会遗留占用，使下一任务因“仍在等待确认”而失败。因此要实际停止破坏，
     * 将已提交的一次性快捷栏选择标记为结果不确定，并在任务边界关闭待处理的菜单准备操作。
     */
    // 取消不只是清变量：要通知游戏停止挖掘，结束未确认的切工具操作，并处理还开着的背包。
    public void cancel(PlayerContext context) {
        boolean pendingBreak = pending != null && !pending.terminal();
        boolean pendingSelection = toolSelectPending != null && !toolSelectPending.terminal();
        if (context == null || !context.isCurrent()) {
            // 收尾时已经拿不到本刻的上下文（例如任务在两刻之间被换掉）：停挖留到下一刻在新任务之前做，
            // 还在等确认的切工具按不确定交还；不能因为拿不到上下文就让挖掘一直按着。
            if (pendingBreak) {
                sender.deferBreakCancellationForTaskBoundary(pending, "挖方块的任务在这一格挖开前就结束了");
            }
            if (pendingSelection) {
                sender.abandonOneShotForTaskBoundary(toolSelectPending, "挖方块的任务结束时切工具还在等确认");
            }
            reset();
            return;
        }
        boolean pendingMenu = (toolClosePending != null && !toolClosePending.terminal())
                || (toolStagePending != null && !toolStagePending.terminal())
                || isInventoryScreenVisible(player);
        if (pendingBreak) {
            sender.cancelBreakingForTaskBoundary(context, pending, "挖方块的任务在这一格挖开前就结束了");
        }
        if (pendingSelection) {
            sender.retireOneShotForTaskBoundary(context, toolSelectPending, "挖方块的任务结束时切工具还在等确认");
        }
        if (pendingMenu) {
            menuActions.closeForTaskBoundary(context, TOOL_TIMEOUT_TICKS, "挖方块的任务结束时为换工具开的背包还在等确认");
        }
        reset();
    }

    // 一格确认挖开了：记下用的是手里哪一件、磨掉多少、这一格花了几刻、徒手要几刻。
    // 同一件工具连着挖的几格合成一段，换了工具就另起一段——结果里按先后说清楚，不逐格刷屏。
    private void recordBroken() {
        if (breakingState == null) return;
        ItemStack used = destroyingItem == null ? ItemStack.EMPTY : destroyingItem;
        String name = used.isEmpty() ? "空手" : used.getHoverName().getString();
        String id = used.isEmpty() ? "" : BuiltInRegistries.ITEM.getKey(used.getItem()).toString();
        // 耐久差以手里这一件为准：破块前后同一件的耐久值差就是这一格磨掉的（空手、不掉耐久的方块都是 0）。
        ItemStack now = player.getMainHandItem();
        int wear = used.isEmpty() || !now.is(used.getItem())
                ? 0 : Math.max(0, now.getDamageValue() - used.getDamageValue());
        boolean named = wanted instanceof DigTool.Item item ? item.itemId().equals(id)
                : wanted instanceof DigTool.Hand && used.isEmpty();
        DigToolUse fresh = new DigToolUse(name, id, 1, wear, Math.max(1, breakingTicks),
                Math.max(0, breakingBareTicks), named);
        if (!toolUses.isEmpty() && toolUses.get(toolUses.size() - 1).sameToolAs(fresh)) {
            DigToolUse last = toolUses.remove(toolUses.size() - 1);
            toolUses.add(last.plus(fresh.blocks(), fresh.wear(), fresh.ticks(), fresh.bareTicks()));
        } else {
            toolUses.add(fresh);
        }
        breakingTicks = 0;
        breakingBareTicks = 0;
        breakingState = null;
    }

    /** 清除逻辑状态，但有意保留破坏后的冷却计时。 */
    // 只清本次挖掘的局部记录；挖完后的冷却仍保留，避免连续挖掘绕过速度设置。
    private void reset() {
        // 工具现场不在这里清：一格一格的破块结算在 reset 之前已经记进去了，换正式换目标时才重新攒。
        pos = null;
        pending = null;
        toolSelectPending = null;
        toolClosePending = null;
        toolStagePending = null;
        pendingToolPlan = null;
        toolNoRoom = false;
        sawBlockGone = false;
        destroyingItem = null;
        aimTicks = 0;
        turnBudget = PlayerInput.TURN_MIN_TICKS;
    }

    // 真实可见面被草叶或矿脉凸角挡住、或角色停在容差带内时，在服务端放行距离内按目标格与面直接构造合法挖掘命中。
    private BlockHitResult directBreakHit(BlockPos target) {
        double visibleReach = InteractionRange.blockReach(player);
        double maxReach = InteractionRange.directBlockPacketReach(player, sender.serverReachPadding());
        return FirstPersonInteractionTargeting.directBlockHit(
                player.level(), player, player.getEyePosition(), target,
                visibleReach, maxReach, requiredFace, null, preferTopFace);
    }

    private boolean aimReady(Vec3 target) {
        Vec3 direction = target.subtract(player.getEyePosition());
        if (direction.lengthSqr() < 1.0e-8) {
            return true;
        }
        return player.getViewVector(1.0f).normalize().dot(direction.normalize())
                >= Math.cos(Math.toRadians(7.0));
    }

    /**
     * 返回眼部视线在 {@code pos} 上能命中的第一个点：先试方块形状中心，再试六个面中心。
     * 返回的 {@link BlockHitResult} 保存精确瞄准点（{@code getLocation}）和命中面（{@code getDirection}），
     * 使挖掘器能像玩家一样对准实际交互面；若整个方块都不在视线内则返回 {@code null}。
     */
    // 从方块实际形状的中心和六个方向找可见点，射线必须真的落到目标格。
    // 门、楼梯等不是完整立方体，不能只拿整格中心判断能不能挖。
    public BlockHitResult reachableHit(BlockPos pos) {
        Level level = player.level();
        if (!level.isLoaded(pos)) {
            return null;
        }
        Vec3 eye = player.getEyePosition();
        double reach = InteractionRange.blockReach(player);
        BlockState state = level.getBlockState(pos);
        VoxelShape shape = state.getShape(level, pos);
        if (shape.isEmpty()) {
            shape = Shapes.block();
        }
        // 先检查碰撞形状中心（没有碰撞形状时用整格中心，火取底面），再检查选择形状的六个面中心。
        Vec3[] aims = {
                collisionCenter(level, pos, state),
                offsetOn(pos, shape, 0.5, 0.0, 0.5),
                offsetOn(pos, shape, 0.5, 1.0, 0.5),
                offsetOn(pos, shape, 0.5, 0.5, 0.0),
                offsetOn(pos, shape, 0.5, 0.5, 1.0),
                offsetOn(pos, shape, 0.0, 0.5, 0.5),
                offsetOn(pos, shape, 1.0, 0.5, 0.5),
        };
        if (preferTopFace) {
            // 自上而下刨坑时先试着瞄准上表面；返回的仍是实际射线命中面，不把侧面伪装成上面。
            Vec3 center = aims[0]; aims[0] = aims[1]; aims[1] = center;
        }
        for (Vec3 aim : aims) {
            Vec3 dir = aim.subtract(eye);
            if (dir.lengthSqr() < 1.0e-8) continue;
            Vec3 end = eye.add(dir.normalize().scale(reach));
            BlockHitResult res = level.clip(new ClipContext(
                    eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
            if (res.getType() == HitResult.Type.BLOCK && res.getBlockPos().equals(pos)
                    && (requiredFace == null || res.getDirection() == requiredFace)) {
                return res;
            }
        }
        // 中心和六个面心都被挡：再按靠近时判断"看得见"的那一套在各个面上细找一遍。靠近说这里看得见、
        // 挖掘只试七个点却说看不见，人就站在那里一直不挥（实机 10-13 坑道里看见的铁矿两格各干站十五秒）。
        return FirstPersonInteractionTargeting.visibleBlockHit(level, player, eye, pos, reach, requiredFace);
    }

    /** 碰撞形状的中心；没有碰撞形状时退回整格中心。火没有碰撞，取它的底面高度：灭火要看火的根部。 */
    private static Vec3 collisionCenter(Level level, BlockPos pos, BlockState state) {
        VoxelShape shape = state.getCollisionShape(level, pos);
        if (shape.isEmpty()) {
            double y = state.getBlock() instanceof BaseFireBlock ? 0.0 : 0.5;
            return new Vec3(pos.getX() + 0.5, pos.getY() + y, pos.getZ() + 0.5);
        }
        double y = state.getBlock() instanceof BaseFireBlock ? 0.0
                : (shape.min(Direction.Axis.Y) + shape.max(Direction.Axis.Y)) / 2.0;
        return new Vec3(
                pos.getX() + (shape.min(Direction.Axis.X) + shape.max(Direction.Axis.X)) / 2.0,
                pos.getY() + y,
                pos.getZ() + (shape.min(Direction.Axis.Z) + shape.max(Direction.Axis.Z)) / 2.0);
    }

    /**
     * 从眼部向 {@code target} 形状中心发出单条射线；当 {@link #reachableHit} 找不到可见面时，作为清除遮挡物的后备方案。
     * 若射线命中树叶或狭窄顶棚，就破坏该遮挡以打开通路；未命中或超出距离时返回空。
     * {@link #reachableHit} 已先检查中心，因此到达此处代表中心射线命中了其他方块。
     */
    // 朝目标整格中心看过去，返回最先挡住视线的方块，供允许拆遮挡物的入口选择。
    private BlockHitResult centerRaycast(BlockPos target) {
        Level level = player.level();
        if (!level.isLoaded(target)) {
            return null;
        }
        Vec3 eye = player.getEyePosition();
        double reach = InteractionRange.blockReach(player);
        Vec3 center = Vec3.atCenterOf(target);
        Vec3 dir = center.subtract(eye);
        if (dir.lengthSqr() < 1.0e-8) {
            return null;
        }
        Vec3 end = eye.add(dir.normalize().scale(reach));
        BlockHitResult res = level.clip(new ClipContext(
                eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
        return res.getType() == HitResult.Type.BLOCK ? res : null;
    }

    /** 方块形状上的一点：每个轴都按 {@code min*m + max*(1-m)} 计算。 */
    // 把 0、0.5、1 映射到方块形状的两端和中间；这里 0 取最大边，1 取最小边。
    private static Vec3 offsetOn(BlockPos pos, VoxelShape shape, double mx, double my, double mz) {
        double x = shape.min(Direction.Axis.X) * mx + shape.max(Direction.Axis.X) * (1 - mx);
        double y = shape.min(Direction.Axis.Y) * my + shape.max(Direction.Axis.Y) * (1 - my);
        double z = shape.min(Direction.Axis.Z) * mz + shape.max(Direction.Axis.Z) * (1 - mz);
        return new Vec3(pos.getX() + x, pos.getY() + y, pos.getZ() + z);
    }

    // 仅在逻辑客户端世界检查屏幕状态，防止专用服务端触发客户端单例类加载。
    private static boolean hasBlockingScreen(Player player) {
        Level level = player.level();
        return level != null && level.isClientSide && ClientOnly.hasOpenScreen();
    }

    private static boolean isInventoryScreenVisible(Player player) {
        Level level = player.level();
        return level != null && level.isClientSide && ClientOnly.inventoryVisible(player);
    }

    /** 仅客户端侧的界面可见性读取：专用服务端不会加载本类，避免触发客户端类解析。 */
    private static final class ClientOnly {
        private ClientOnly() {}

        private static boolean hasOpenScreen() {
            return Minecraft.getInstance().screen != null;
        }

        private static boolean inventoryVisible(Player player) {
            return MenuVisibility.inventoryVisible(Minecraft.getInstance(), player);
        }
    }
}
