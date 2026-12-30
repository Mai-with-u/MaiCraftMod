// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.menu.client;

import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.HashSet;
import java.util.function.Function;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;

import org.maiwithu.maicraft.behavior.approach.ApproachTarget;
import org.maiwithu.maicraft.behavior.approach.BringsPlayerClose;
import org.maiwithu.maicraft.behavior.interaction.HoldsSneak;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientMovesToMainhand;
import org.maiwithu.maicraft.behavior.inventory.hands.MovesToMainhand;
import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.menu.OpenedMenu;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayout;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayouts;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 打开一只容器的生产实现：走到够得着的地方 → 右键点开（界面编号变了才算点开）→
 * 认领点开的那一份界面，新建读取接口绑上它 → 等内容同步完。
 *
 * <p>读取接口每次点开都新建：读取接口只在第一次读时绑一次界面，复用上一次的会一直读旧的那份。
 * 点不开（锁着、盖子被压住、坐着猫、被服务器拒绝）如实按游戏拒绝失败；界面认不出两侧怎么分
 * 就一格都不点，按不支持失败；内容一直没同步完按卡住失败。失败收尾先关上点开的界面并复核真的关了
 * （到期限没关上补试一次，补试也没关上就在失败里写明残窗还留着），不把残窗留给后面的活。
 *
 * <p>界面挂在方块的一个部件上时（例如线缆上的 ME 终端面板），靠近与右键都对准部件框，不点线缆芯。
 *
 * <p>也能点开一只生物身上的界面（运输矿车、带箱子的驴、女仆）：靠近它此刻的包围盒，先腾出空手（拿着鞍、剪刀、
 * 命名牌右键生物会做别的事），再右键它；要潜行右键才开的（带箱子的驴）按住潜行点。生物走开了就跟过去，
 * 点开前它不在了按目标没了。
 */
public final class ClientMenuOpening implements MenuOpening {

    /** 等内容同步完的期限（刻）；等不到不把没同步的界面当成空的。 */
    static final int SYNC_WAIT_TICKS = 40;
    /** 站的位置看不到或够不着容器时，最多再换几个站位：换遍了才算点不开。 */
    static final int MORE_SPOTS = 2;

    private enum Stage { APPROACH, HAND, CLICK, SYNC, OPENED }

    private final BlockPos at;
    /** 只点方块上的这个部件；为 null 时整格方块。 */
    private final AABB part;
    /** 点开的是这只生物身上的界面；点方块时为 null。 */
    private final Integer entityId;
    /** 点生物时按住潜行右键。 */
    private final boolean sneak;
    /** 点生物前腾出空手，以及方块容器首点遇拒后切空手/非工具重试用。 */
    private final MovesToMainhand toMainhand;
    /** 潜行右键时按住潜行；不潜行时不用。 */
    private final HoldsSneak sneaks;
    private final MenuLayouts layouts;
    private final Permissions permissions;
    private final BringsPlayerClose close;
    private final Interactions interactions;
    /** 离线测试替换方块点击动作的接口；生产为 null，走 interactions。 */
    private final Function<InteractionConfirmation, Action> blockClickFactory;
    private final Supplier<PlayerContext> contexts;
    private Stage stage = Stage.APPROACH;
    private Action step;
    private ClientMenuChannel channel;
    private ClientMenuContent content;
    private int waited;
    private OpenedMenu opened;
    /** 失败收尾的关闭纪律：失败原因先记下，复核界面真的关掉了才把失败交出去。 */
    private MenuCloseOut closeOut;
    private Problem pendingFailure;
    /** 点的时候看不到、够不着的站位：再靠近时不站这些格。 */
    private final Set<BlockPos> poorSpots = new HashSet<>();
    /** 主手拿着物品右键方块容器遭遇游戏拒绝后，是否已经切过空手或非工具重试了一次（最多一次）。 */
    private boolean retriedWithClearedHand;
    private boolean emptyBeforeClick;

    /** 手里的物品可能先于容器响应右键时，第一次点开和换站位重试都先腾手。 */
    public ClientMenuOpening withEmptyHand() {
        emptyBeforeClick = true;
        return this;
    }
    /** 首次右键被拒收的原因：若切手本身失败，仍按原始拒收如实交代。 */
    private Problem firstRefusal;

    /**
     * 打开一只容器：整格方块。
     *
     * @param at          容器方块的位置
     * @param permissions 这次任务的许可：走过去能动多少地形按它来
     * @param layouts     认得出哪些界面：原版加上联动模组证明过的
     */
    public ClientMenuOpening(BlockPos at, Permissions permissions, MenuLayouts layouts, BringsPlayerClose close,
            Interactions interactions, Supplier<PlayerContext> contexts) {
        this(at, null, permissions, layouts, close, interactions, contexts);
    }

    /**
     * 打开方块上一个部件的界面（例如挂在线缆上的 ME 终端）：靠近按部件框判够不够得着、看不看得见，右键也只点框里。
     *
     * @param part 部件框，世界坐标；读写实现按模组的模型给出。为 null 时就是整格方块
     */
    public ClientMenuOpening(BlockPos at, AABB part, Permissions permissions, MenuLayouts layouts,
            BringsPlayerClose close, Interactions interactions, Supplier<PlayerContext> contexts) {
        this(at, part, null, false, new ClientMovesToMainhand(contexts), null, permissions, layouts, close,
                interactions, contexts);
    }

    /** 显式传入换手入口打开方块容器：离线测试可注入替身验证切空手重试。 */
    public ClientMenuOpening(BlockPos at, AABB part, Permissions permissions, MenuLayouts layouts,
            BringsPlayerClose close, Interactions interactions, MovesToMainhand toMainhand,
            Supplier<PlayerContext> contexts) {
        this(at, part, null, false, toMainhand, null, permissions, layouts, close, interactions, contexts);
    }

    /**
     * 点开一只生物身上的界面。
     *
     * @param entityId   生物的实体编号
     * @param sneak      要不要按住潜行右键（带箱子的驴、骡、羊驼潜行右键才开物品栏）
     * @param toMainhand 腾出空手
     * @param sneaks     按住潜行；不潜行时可为 null
     */
    public static ClientMenuOpening ofEntity(int entityId, boolean sneak, Permissions permissions, MenuLayouts layouts,
            BringsPlayerClose close, Interactions interactions, MovesToMainhand toMainhand, HoldsSneak sneaks,
            Supplier<PlayerContext> contexts) {
        Objects.requireNonNull(toMainhand, "toMainhand");
        if (sneak) Objects.requireNonNull(sneaks, "sneaks");
        return new ClientMenuOpening(BlockPos.ZERO, null, entityId, sneak, toMainhand, sneaks, permissions, layouts,
                close, interactions, contexts);
    }

    /** 离线测试用：注入方块点击动作与换手替身，验证主手遇拒切空手重试一次的状态机。 */
    ClientMenuOpening(BlockPos at, Permissions permissions, MenuLayouts layouts, BringsPlayerClose close,
            Function<InteractionConfirmation, Action> blockClickFactory, MovesToMainhand toMainhand,
            Supplier<PlayerContext> contexts) {
        this(at, null, null, false, toMainhand, null, permissions, layouts, close, null, blockClickFactory, contexts);
    }

    private ClientMenuOpening(BlockPos at, AABB part, Integer entityId, boolean sneak, MovesToMainhand toMainhand,
            HoldsSneak sneaks, Permissions permissions, MenuLayouts layouts, BringsPlayerClose close,
            Interactions interactions, Supplier<PlayerContext> contexts) {
        this(at, part, entityId, sneak, toMainhand, sneaks, permissions, layouts, close,
                Objects.requireNonNull(interactions, "interactions"), null, contexts);
    }

    private ClientMenuOpening(BlockPos at, AABB part, Integer entityId, boolean sneak, MovesToMainhand toMainhand,
            HoldsSneak sneaks, Permissions permissions, MenuLayouts layouts, BringsPlayerClose close,
            Interactions interactions, Function<InteractionConfirmation, Action> blockClickFactory,
            Supplier<PlayerContext> contexts) {
        this.at = at.immutable();
        this.part = part;
        this.entityId = entityId;
        this.sneak = sneak;
        this.toMainhand = toMainhand;
        this.sneaks = sneaks;
        this.layouts = Objects.requireNonNull(layouts, "layouts");
        this.permissions = Objects.requireNonNull(permissions, "permissions");
        this.close = Objects.requireNonNull(close, "close");
        this.interactions = interactions;
        this.blockClickFactory = blockClickFactory;
        this.contexts = Objects.requireNonNull(contexts, "contexts");
    }

    @Override public Optional<OpenedMenu> opened() {
        return Optional.ofNullable(opened);
    }

    @Override public ActionStatus tick(TickContext tick) {
        return switch (stage) {
            case APPROACH -> approach(tick);
            case HAND -> emptyHand(tick);
            case CLICK -> click(tick);
            case SYNC -> waitSync();
            case OPENED -> ActionStatus.done();
        };
    }

    // 走到够得着、看得见容器的地方；走不到如实失败，不隔空点开。生物按它此刻的包围盒靠近，走开了下一轮再跟。
    private ActionStatus approach(TickContext tick) {
        if (step == null) {
            ApproachTarget target;
            if (entityId != null) {
                Optional<Entity> creature = creature();
                if (creature.isEmpty()) {
                    return ActionStatus.failed(Problem.of(Problem.Kind.TARGET_GONE, what() + "已经不在了，还没点开", null));
                }
                target = ApproachTarget.ofEntity(creature.get().getBoundingBox());
            } else {
                target = part == null ? ApproachTarget.ofBlock(at) : ApproachTarget.ofBlockPart(at, part);
            }
            step = poorSpots.isEmpty() ? close.toward(target, permissions)
                    : close.toward(target, permissions, cell -> poorSpots.contains(cell));
        }
        ActionStatus status = step.tick(tick);
        if (status instanceof ActionStatus.Failed failed) {
            return ActionStatus.failed(Problem.of(Problem.Kind.UNREACHABLE,
                    "走不到" + what() + "跟前：" + failed.problem().message(), null));
        }
        if (status instanceof ActionStatus.Done) {
            finishStep();
            stage = entityId != null || emptyBeforeClick ? Stage.HAND : Stage.CLICK;
        }
        return status instanceof ActionStatus.Done ? ActionStatus.progressed() : status;
    }

    // 点生物前腾出空手，或方块容器首点遇拒后切空手/非工具重试：空手右键才是"打开看看"（玩家常识）。
    private ActionStatus emptyHand(TickContext tick) {
        if (step == null) {
            Optional<Action> empty = toMainhand.emptyMainhand();
            if (empty.isEmpty()) {
                return ActionStatus.failed(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE,
                        "快捷栏和背包都满了，腾不出空手去点开" + what(), "先腾出一格再来"));
            }
            step = empty.get();
        }
        ActionStatus status = step.tick(tick);
        if (status instanceof ActionStatus.Failed failed) {
            if (entityId == null && firstRefusal != null) {
                return blockRefused(firstRefusal);
            }
            return ActionStatus.failed(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE,
                    "腾不出空手去点开" + what() + "：" + failed.problem().message(), null));
        }
        if (status instanceof ActionStatus.Done) {
            finishStep();
            stage = Stage.CLICK;
            return ActionStatus.progressed();
        }
        return status;
    }

    // 右键点开：界面编号变了才算点开；游戏没让开就如实带原因失败。
    private ActionStatus click(TickContext tick) {
        if (step == null) {
            PlayerContext player = tick.player();
            int before = player != null && player.player() != null && player.player().containerMenu != null
                    ? player.player().containerMenu.containerId : 0;
            // 点开容器界面在确认窗内界面编号没变即按没生效收场，避免过期落成 UNCERTAIN 而遮盖拒收。
            InteractionConfirmation opened = InteractionConfirmation.expiresAsNotApplied(
                    InteractionConfirmation.menuChanged(before));
            if (entityId != null) {
                Optional<Entity> creature = creature();
                if (creature.isEmpty()) {
                    return ActionStatus.failed(Problem.of(Problem.Kind.TARGET_GONE, what() + "已经不在了，还没点开", null));
                }
                Action use = interactions.useEntity(creature.get(), opened);
                // 带箱子的驴这类潜行右键才开物品栏：整一下右键都按着潜行。
                step = sneak ? sneaks.sneaking(use) : use;
            } else if (blockClickFactory != null) {
                step = blockClickFactory.apply(opened);
            } else {
                step = part == null ? interactions.useBlock(at, opened) : interactions.useBlockPart(at, part, opened);
            }
        }
        ActionStatus status = step.tick(tick);
        // 站的位置看不到容器的任何一面、或够不着：像玩家一样挪个地方再点，换遍了才算点不开。
        if (status instanceof ActionStatus.Failed failed && failed.problem().kind() == Problem.Kind.UNREACHABLE
                && poorSpots.size() < MORE_SPOTS && tick.player() != null && tick.player().player() != null) {
            poorSpots.add(tick.player().player().blockPosition());
            finishStep();
            stage = Stage.APPROACH;
            return ActionStatus.progressed();
        }
        if (status instanceof ActionStatus.Failed failed && entityId != null) {
            // 生物身上的界面没打开：它在睡觉时写明（睡着的女仆不给开），其余如实交回游戏的拒绝。
            boolean asleep = creature().map(found -> found instanceof LivingEntity living && living.isSleeping())
                    .orElse(false);
            return ActionStatus.failed(Problem.of(Problem.Kind.REFUSED_BY_GAME,
                    "点开" + what() + "没打开界面" + (asleep ? "（它在睡觉）" : "（不是你的、不让开或被服务器拒绝）")
                            + "：" + failed.problem().message(), null));
        }
        if (status instanceof ActionStatus.Failed failed) {
            // 主手拿着物品/工具右键方块容器遭遇游戏拒绝或确认超时卡住（排除站位到不了与目标已消失）时，
            // 按玩家常识切空手或非工具再试一次（最多一次）。
            Problem.Kind kind = failed.problem().kind();
            boolean retryable = kind == Problem.Kind.REFUSED_BY_GAME || kind == Problem.Kind.STUCK;
            if (retryable && !retriedWithClearedHand && toMainhand != null && !mainHandEmpty(tick.player())) {
                Optional<Action> clearHand = toMainhand.clearHeldForOpen();
                if (clearHand.isPresent()) {
                    retriedWithClearedHand = true;
                    firstRefusal = failed.problem();
                    finishStep();
                    step = clearHand.get();
                    stage = Stage.HAND;
                    return ActionStatus.progressed();
                }
            }
            return blockRefused(failed.problem());
        }
        if (status instanceof ActionStatus.Done) {
            finishStep();
            channel = ClientMenuChannel.claimCurrent(contexts);
            if (channel == null) {
                return ActionStatus.failed(Problem.of(Problem.Kind.TARGET_GONE, "界面点开了又马上没了", null));
            }
            content = new ClientMenuContent(contexts, layouts);
            stage = Stage.SYNC;
            return ActionStatus.progressed();
        }
        return status;
    }

    private static boolean mainHandEmpty(PlayerContext player) {
        return player != null && player.player() != null && player.player().getMainHandItem().isEmpty();
    }

    private ActionStatus blockRefused(Problem cause) {
        return ActionStatus.failed(Problem.of(Problem.Kind.REFUSED_BY_GAME,
                "点开 " + at.toShortString() + " 的容器没打开界面（锁着、盖子被压住、上面坐着猫或被服务器拒绝）："
                        + cause.message(), null));
    }

    // 等内容同步完：认不出两侧的界面一格都不点；被关掉、等到期限都如实失败，
    // 失败交出去之前按收尾纪律先关上并复核真的关了，残窗不留给后面的活。
    private ActionStatus waitSync() {
        if (content.current().isPresent()) {
            opened = new ClientOpenedMenu(channel, content, contexts);
            stage = Stage.OPENED;
            return ActionStatus.done();
        }
        if (!channel.stillOpen()) {
            return ActionStatus.failed(Problem.of(Problem.Kind.TARGET_GONE, "界面刚点开就被关上了", null));
        }
        // 收尾关闭进行中：关上了才交出原来记下的失败；两次都没关上就在失败里写明残窗还留着。
        if (closeOut != null) {
            return switch (closeOut.tick()) {
                case KEEP_WAITING -> ActionStatus.running();
                case CLOSED -> ActionStatus.failed(pendingFailure);
                case LEFT_OPEN -> ActionStatus.failed(Problem.of(pendingFailure.kind(),
                        pendingFailure.message() + "；界面没能关上，还留在屏幕上", null));
            };
        }
        if (++waited <= SYNC_WAIT_TICKS) {
            return ActionStatus.running();
        }
        // 到期限还没同步完：认不出两侧的按不支持，其余按卡住；两种都先进收尾关闭，失败原因记下等复核。
        if (layouts.classify(new ClientMenuSlots(contexts)) instanceof MenuLayout.Unsupported unsupported) {
            pendingFailure = Problem.of(Problem.Kind.UNSUPPORTED,
                    "这种界面认不出两侧怎么分，一格都不点：" + unsupported.reason(), null);
        } else {
            pendingFailure = Problem.of(Problem.Kind.STUCK, "界面点开了，内容一直没同步完", null);
        }
        closeOut = new MenuCloseOut(channel);
        return ActionStatus.running();
    }

    private void finishStep() {
        if (step != null) {
            step.close();
            step = null;
        }
    }

    @Override public void pause() {
        if (step != null) step.pause();
    }

    // 没做完就被收尾：走到与点开一并收尾；已经点开、还没交出去的界面请游戏关上（收尾关闭已在进行时交给它继续）。
    @Override public void close() {
        finishStep();
        if (stage == Stage.SYNC && closeOut == null && channel != null && channel.stillOpen()) {
            channel.requestClose();
        }
    }

    // 此刻的那只生物；不在了、被移除了为空。
    private Optional<Entity> creature() {
        PlayerContext current = contexts.get();
        if (current == null || current.gameLevel() == null) return Optional.empty();
        Entity found = current.gameLevel().getEntity(entityId);
        return found == null || found.isRemoved() ? Optional.empty() : Optional.of(found);
    }

    // 说的是哪个容器：方块写位置，生物写编号。
    private String what() {
        return entityId != null ? "那只生物（实体 " + entityId + "）" : " " + at.toShortString() + " 的容器";
    }

    @Override public String describe() {
        return switch (stage) {
            case APPROACH -> "走到" + what() + "跟前";
            case HAND -> "腾出空手去点开" + what();
            case CLICK -> "点开" + what();
            case SYNC -> closeOut != null ? "关上没同步完的界面" : "等容器界面的内容同步完";
            case OPENED -> "容器界面开着";
        };
    }
}
