// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.interaction;

import java.util.Arrays;
import java.util.function.Function;

import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.boss.EnderDragonPart;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.block.state.BlockState;

import org.maiwithu.maicraft.game.player.PlayerContext;

/** 操作后如何检查结果：这些回调只读当前客户端事实，本身不会再发点击，也不自动证明服务器已确认。 */
@FunctionalInterface
public interface InteractionConfirmation {
    enum Outcome { PENDING, APPLIED, NOT_APPLIED, DIVERGED }

    Outcome observe(PlayerContext context);
    default int stableTicksRequired() { return 2; }
    /** 放置方块后，确认可能还需等待服务端完成本次交互的预测校正。 */
    default boolean requiresBlockAcknowledgement() { return false; }
    default Outcome observeAcknowledged(PlayerContext context) { return observe(context); }

    /**
     * 确认窗等到过期、生效的证据一样都没出现时，能不能凭「手上、目标格、附近都没有净变化」
     * 断定这一下没生效。放置类的证据全靠客户端预测与服务端同步（手上少一个、方块变样、实体出现），
     * 一个窗口过去一样都没变，就能如实按没生效收场，不留「没能确认」；拿不准的手势不声明，
     * 过期照旧按没能确认交上去。
     */
    default boolean expiryMeansNotApplied() { return false; }

    /** 这次交互实际作用与核对的落点格：点击支撑格放方块时与被点格不同，普通方块交互返回 null 表示就是被点格。 */
    default BlockPos effectCell() { return null; }

    /** 确认结论的补充现场事实（如目标落点格坐标、是否已落地、实际方块状态与预期差异）；无补充返回 null。 */
    default String describeScene(Function<BlockPos, BlockState> states) { return null; }

    /** 调用方已拥有服务器发来的新实体证据时，不再多等一次稳定刻。 */
    static InteractionConfirmation serverObservedEntity(InteractionConfirmation evidence) {
        return new InteractionConfirmation() {
            public Outcome observe(PlayerContext context) { return evidence.observe(context); }
            public int stableTicksRequired() { return 1; }
            @Override public BlockPos effectCell() { return evidence.effectCell(); }
            @Override public String describeScene(Function<BlockPos, BlockState> states) {
                return evidence.describeScene(states);
            }
        };
    }

    public static InteractionConfirmation blockBecomesAir(BlockPos target, BlockState before) {
        // 挖掉目标后通常变空气；含水方块被挖掉留下原液体也算符合预期。
        BlockPos frozen = target.immutable();
        return context -> {
            Level level = context.gameLevel();
            if (level == null || !level.isLoaded(frozen)) return Outcome.PENDING;
            return breakReplacementOutcome(before, level.getBlockState(frozen));
        };
    }

    /** 原版挖掉含水方块后会留下原有流体，不能把留下的水误判为破坏失败。 */
    static Outcome breakReplacementOutcome(BlockState before, BlockState live) {
        if (live.isAir()) return Outcome.APPLIED;
        if (live.equals(before)) return Outcome.PENDING;
        if (!before.getFluidState().isEmpty()
                && live.equals(before.getFluidState().createLegacyBlock())) return Outcome.APPLIED;
        return Outcome.DIVERGED;
    }

    public static InteractionConfirmation blockState(BlockPos target, BlockState before, BlockState expected) {
        // 变成期望状态算匹配，还是原样继续等，变成第三种状态则报告不一致；读到的世界也可能包含本地预测。
        BlockPos frozen = target.immutable();
        return context -> {
            Level level = context.gameLevel();
            if (level == null || !level.isLoaded(frozen)) return Outcome.PENDING;
            BlockState live = level.getBlockState(frozen);
            if (live.equals(expected)) return Outcome.APPLIED;
            if (live.equals(before)) return Outcome.PENDING;
            return Outcome.DIVERGED;
        };
    }

    public static InteractionConfirmation blockChanged(BlockPos target, BlockState before) {
        // 这里只检查“变过了”，并不证明变成了哪种指定效果，需要精确结果的调用方不能只用这一项。
        BlockPos frozen = target.immutable();
        return context -> {
            Level level = context.gameLevel();
            return level == null || !level.isLoaded(frozen)
                    ? Outcome.PENDING
                    : level.getBlockState(frozen).equals(before) ? Outcome.PENDING : Outcome.APPLIED;
        };
    }

    /**
     * 可疑的沙子、沙砾刷完的判据：那一格的方块变了样，且不是变成空气。
     * 原版刷完时把可疑方块整格替换成普通的沙子、沙砾，刷出的东西掉在旁边；
     * 被人挖掉是变成空气，不算刷完，一直等不到的结局由按住动作按目标消失收场。
     */
    public static InteractionConfirmation blockChangedNotAir(BlockPos target, BlockState before) {
        BlockPos frozen = target.immutable();
        return context -> {
            Level level = context.gameLevel();
            return level == null || !level.isLoaded(frozen) ? Outcome.PENDING
                    : brushedRevealOutcome(before, level.getBlockState(frozen));
        };
    }

    /** 刷完判断的判断表（离线可测）：变了且不是变成空气才算刷完。 */
    static Outcome brushedRevealOutcome(BlockState before, BlockState live) {
        return live.equals(before) || live.isAir() ? Outcome.PENDING : Outcome.APPLIED;
    }

    /**
     * 右键效果只落在方块实体里的方块（机械动力手摇曲柄的旋转、置物台上的存货）：
     * 服务器把变化整包同步下来，客户端方块实体落下来的存档与出手前不同，就是这一下已生效的客户端权威事实。
     */
    public static InteractionConfirmation blockEntitySyncChanged(BlockPos cell, CompoundTag before) {
        BlockPos frozen = cell.immutable();
        CompoundTag beforeSync = before.copy();
        return context -> {
            Level level = context.gameLevel();
            if (level == null || !level.isLoaded(frozen)) return Outcome.PENDING;
            return level.getBlockEntity(frozen) == null ? Outcome.PENDING
                    : blockEntitySyncChangedOutcome(beforeSync,
                            level.getBlockEntity(frozen).saveWithFullMetadata(level.registryAccess()));
        };
    }

    /** 方块实体同步变化判断表（离线可测）：读不到方块实体或存档与出手前一致就继续等，变了才算生效。 */
    static Outcome blockEntitySyncChangedOutcome(CompoundTag before, CompoundTag now) {
        if (now == null) return Outcome.PENDING;
        return now.equals(before) ? Outcome.PENDING : Outcome.APPLIED;
    }

    public static InteractionConfirmation menuChanged(int beforeContainerId) {
        // 旧界面异步关回玩家默认背包（containerMenu == inventoryMenu 或 containerId == 0）只是在收尾退场，绝不算新容器已点开；
        // 必须等到非玩家默认背包且编号不同于出手前的真实新界面，才确认点击打开生效。
        return context -> {
            Player player = context.player();
            if (player == null || player.containerMenu == null) return Outcome.PENDING;
            boolean isPlayerInventory = player.containerMenu == player.inventoryMenu
                    || player.containerMenu.containerId == 0;
            return menuChangedOutcome(beforeContainerId, player.containerMenu.containerId, isPlayerInventory);
        };
    }

    /** 点开容器的纯判断表：退回玩家自身默认背包或仍停在旧界面编号都继续等，只有打开非玩家背包的新编号才算生效。 */
    static Outcome menuChangedOutcome(int beforeContainerId, int currentContainerId, boolean isPlayerInventory) {
        if (isPlayerInventory || currentContainerId == beforeContainerId) return Outcome.PENDING;
        return Outcome.APPLIED;
    }

    /**
     * 右键告示牌的原生效果是打开编辑界面：不产生容器菜单、不改方块状态也不换手中物品，
     * 双端统一经 {@link SignScreenAccess#current(PlayerContext)} 确认编辑会话是否已经打开。
     */
    public static InteractionConfirmation signEditorScreenOpened() {
        return context -> SignScreenAccess.current(context).isPresent() ? Outcome.APPLIED : Outcome.PENDING;
    }

    /**
     * 打火石类点火的世界效果：落格出现火，或在有效门框中直接成为下界传送门方块。
     * 手持物耐久变化只证明原版接受了使用，不能证明世界效果；黑曜石等不可燃支撑旁的火
     * 会自然熄灭，事后扫描看不到火也不构成「点火没发生」的证据。
     */
    public static InteractionConfirmation ignitionWorldEffect(BlockPos cell) {
        BlockPos frozen = cell.immutable();
        return context -> {
            Level level = context.gameLevel();
            return level == null || !level.isLoaded(frozen) ? Outcome.PENDING
                    : ignitionEffect(level.getBlockState(frozen)) ? Outcome.APPLIED : Outcome.PENDING;
        };
    }

    /** 火与传送门方块共用同一判断口径；点击确认与点火检查都引用它，避免两处各认一半。 */
    public static boolean ignitionEffect(BlockState state) {
        return state.getBlock() instanceof BaseFireBlock
                || state.getBlock() instanceof NetherPortalBlock;
    }

    /**
     * 右键马、船、矿车的原生效果是骑上去：不换手、不开界面也不改方块，角色的坐骑变成这只实体
     * 本身就是这次点击已生效的客户端权威事实（服务端同意骑乘后才把乘客关系同步下来）。
     */
    public static InteractionConfirmation ridingOn(Entity vehicle) {
        int id = vehicle.getId();
        return context -> {
            Entity riding = context.player().getVehicle();
            return riding != null && riding.getId() == id ? Outcome.APPLIED : Outcome.PENDING;
        };
    }

    public static InteractionConfirmation heldItemChanged(InteractionHand hand, ItemStack before) {
        ItemStack frozen = before.copy();
        return context -> sameStack(context.player().getItemInHand(hand), frozen)
                ? Outcome.PENDING : Outcome.APPLIED;
    }

    public static InteractionConfirmation inventorySlot(int slot, ItemStack expected) {
        // 比较指定物品栏格的种类、附加属性和数量；槽位不存在说明原上下文已经不适用。
        ItemStack frozen = expected.copy();
        return context -> {
            Player player = context.player();
            if (slot < 0 || slot >= player.getInventory().getContainerSize()) {
                return Outcome.DIVERGED;
            }
            return sameStack(player.getInventory().getItem(slot), frozen)
                    ? Outcome.APPLIED : Outcome.PENDING;
        };
    }

    /**
     * 近战出手的结算证据：目标死了、血量比出手前低、或正处在受击红闪里，都是打中的客户端权威事实；
     * 这些一窗口内都没出现时，攻击充能被清零也算数——原版攻击入口挥出这一刀时会清零充能，
     * 出手前充能已回到位（出手门槛更高），窗口内再低于出手线只能是这次挥击留下的。
     * 打中了和目标最终被打死分开判断：确认这一刀后目标还活着，由上层任务接着决定要不要再打。
     */
    public static InteractionConfirmation entityStruck(Player attacker, Entity target) {
        // 打的是末影龙的碰撞部件（龙头、翅膀）：部件不是活物、按编号也找不到，伤害记在龙本体上，按本体的掉血、红闪确认。
        Entity body = target instanceof EnderDragonPart part ? part.parentMob : target;
        int id = body.getId();
        float health = body instanceof LivingEntity living ? living.getHealth() : Float.NaN;
        // 出手前目标已经在红闪（刚被别人或上一刀打过）：那段红闪不是这一刀的证据，只认之后重新闪起来的。
        int hurtBefore = body instanceof LivingEntity living ? living.hurtTime : 0;
        return context -> {
            // 目标实体不在了分不清是这次打死的还是别的原因，维持等待由超期如实收场。
            Level level = context.gameLevel();
            if (level == null || !(level.getEntity(id) instanceof LivingEntity living)) return Outcome.PENDING;
            return strikeOutcome(living.isAlive(), living.getHealth(), health,
                    living.hurtTime, hurtBefore, attacker.getAttackStrengthScale(0.0f));
        };
    }

    /**
     * 近战出手的判断表（离线可测）：命中三证据（死亡、掉血、受击红闪）任一成立即确认；
     * 都没成立而攻击充能低于出手线，说明挥击已发生（充能清零的恢复要十几刻，窗口内回不到出手线以上）。
     */
    static Outcome strikeOutcome(boolean targetAlive, float liveHealth, float healthBefore,
                                 int hurtTime, int hurtTimeBefore, float attackScale) {
        // 红闪按刻倒数：比出手前更长说明重新闪起来了，是这一刀打中的；还在倒数旧的那段不算。
        if (!targetAlive || liveHealth < healthBefore || hurtTime > hurtTimeBefore) return Outcome.APPLIED;
        return attackScale < 0.9f ? Outcome.APPLIED : Outcome.PENDING;
    }

    /**
     * 几项证据有一项成立就算生效的组合：任一条件确认就通过，还有条件在等就继续等；
     * 全部都给出终态时，有条件明确说没生效就按没生效收场（明确的否定证据不再拖到超期），否则按不一致。
     */
    public static InteractionConfirmation anyOf(InteractionConfirmation... confirmations) {
        InteractionConfirmation[] frozen = Arrays.copyOf(confirmations, confirmations.length);
        if (frozen.length == 0) throw new IllegalArgumentException("至少要给一条确认条件");
        return context -> {
            boolean pending = false;
            boolean notApplied = false;
            for (InteractionConfirmation confirmation : frozen) {
                Outcome outcome = confirmation.observe(context);
                if (outcome == Outcome.APPLIED) return Outcome.APPLIED;
                pending |= outcome == Outcome.PENDING;
                notApplied |= outcome == Outcome.NOT_APPLIED;
            }
            if (pending) return Outcome.PENDING;
            return notApplied ? Outcome.NOT_APPLIED : Outcome.DIVERGED;
        };
    }

    /**
     * 给组合好的确认条件挂上「过期即没生效」的断定：确认窗到期而生效证据一样都没出现时，
     * 按没生效收场而不是「没能确认」。其余核对（稳定刻数、放置的预测校正等待、回话转达）原样转达；
     * 放置类手势的证据全靠客户端预测与服务端同步，一个窗口过去一样都没变就能如实断定没生效。
     */
    public static InteractionConfirmation expiresAsNotApplied(InteractionConfirmation check) {
        return new InteractionConfirmation() {
            @Override public Outcome observe(PlayerContext context) { return check.observe(context); }
            @Override public int stableTicksRequired() { return check.stableTicksRequired(); }
            @Override public boolean requiresBlockAcknowledgement() { return check.requiresBlockAcknowledgement(); }
            @Override public Outcome observeAcknowledged(PlayerContext context) { return check.observeAcknowledged(context); }
            @Override public boolean expiryMeansNotApplied() { return true; }
            @Override public BlockPos effectCell() { return check.effectCell(); }
            @Override public String describeScene(Function<BlockPos, BlockState> states) {
                return check.describeScene(states);
            }
        };
    }

    /**
     * 给组合好的确认条件挂上「等待服务端方块操作确认号」的门禁：客户端本地预测提前修改的方块或主手物品，
     * 必须等到服务端对本次右键预测序号回发校正确认后才可采信，防止高延迟下本地预测抢跑在服务端拒收回滚之前。
     */
    public static InteractionConfirmation requiringBlockAcknowledgement(InteractionConfirmation check) {
        return new InteractionConfirmation() {
            @Override public Outcome observe(PlayerContext context) { return check.observe(context); }
            @Override public int stableTicksRequired() { return check.stableTicksRequired(); }
            @Override public boolean requiresBlockAcknowledgement() { return true; }
            @Override public Outcome observeAcknowledged(PlayerContext context) { return check.observeAcknowledged(context); }
            @Override public boolean expiryMeansNotApplied() { return check.expiryMeansNotApplied(); }
            @Override public BlockPos effectCell() { return check.effectCell(); }
            @Override public String describeScene(Function<BlockPos, BlockState> states) {
                return check.describeScene(states);
            }
        };
    }

    public static InteractionConfirmation itemUseStopped() {
        return context -> context.player().isUsingItem() ? Outcome.PENDING : Outcome.APPLIED;
    }

    public static InteractionConfirmation hotbarSelected(int slot) {
        // 检查角色当前选中的快捷栏编号；两端实现共用这一份确认条件。
        return context -> context.player().getInventory().selected == slot
                ? Outcome.APPLIED : Outcome.NOT_APPLIED;
    }

    public static InteractionConfirmation pending() {
        return context -> Outcome.PENDING;
    }

    private static boolean sameStack(ItemStack left, ItemStack right) {
        return left.getCount() == right.getCount() && ItemStack.isSameItemSameComponents(left, right);
    }
}
