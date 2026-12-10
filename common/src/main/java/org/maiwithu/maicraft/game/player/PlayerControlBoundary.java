// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.player;

import java.util.Optional;
import java.util.function.Consumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.item.Item;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.maiwithu.maicraft.game.interaction.InteractionSender;
import org.maiwithu.maicraft.game.menu.MenuActions;
import org.maiwithu.maicraft.game.serverlink.ServerLinkSession;

/**
 * 玩家控制权的每刻边界：每个客户端刻先确认“现在操作哪个玩家、自动化是否拥有控制权”，
 * 再发给外界一份只在这一刻有效的 {@link PlayerContext}。
 *
 * <p>玩家对象换了（重生、换世界）、按 F8 交还了控制权、或这一刻已经结束，旧上下文就不能
 * 再用来操作角色，避免旧任务拿着过期的入口乱动新的身体。本刻只允许提交一次游戏操作：
 * 读写分开，读世界不受限制，动手的机会每刻只有一次。
 *
 * <p>交互提交与容器界面两个入口在启动时接上来（彼此与交互机会共享构造顺序，接上来之前
 * 上下文交出 {@code null}）；边界本身只保留占用与失效的判断，不认识任何具体交互。
 */
public final class PlayerControlBoundary {
    private static final Logger LOG = LoggerFactory.getLogger(PlayerControlBoundary.class);

    private final Minecraft minecraft;
    private final LocalPlayerInput input = new LocalPlayerInput();
    private InteractionSender interactionSender;
    private MenuActions menuActions;
    private LocalPlayer observedPlayer;
    private long playerEpoch;
    /** 同一连接、同一身份死亡重生了几次：服务器开着立即重生时，死亡落在两刻之间，控制循环靠它知道死过一次。 */
    private long respawns;
    private long controlRevision;
    private long tickRevision;
    private long mutationClaimedTick = Long.MIN_VALUE;
    /** 自动化最近一次真的向游戏出手（占用交互机会）是哪一刻；界面打开记录靠它分辨界面是不是任务点开的。 */
    private long lastClaimedTick = Long.MIN_VALUE;
    /** 这一刻开头主手拿着的是哪种东西、从哪一刻起拿着：原版换了种类就清攻击冷却，近战出手据此隔一刻。 */
    private Item mainHandAtStart;
    private long mainHandSince = Long.MIN_VALUE;
    /** 服务器最近一次整包发来背包的是哪具身体：换了身体要等新身体自己的那一包，才知道身上真有什么。 */
    private LocalPlayer backpackReceivedFor;
    /** 只为看东西转头时角色朝哪边：跨刻保管，换了身体清掉。 */
    private final StandingFacing standingFacing = new StandingFacing();
    private DefaultPlayerContext activeContext;
    private boolean windowControlActive;
    private boolean restoreMouseOnRelease;

    public PlayerControlBoundary() {
        this(Minecraft.getInstance());
    }

    public PlayerControlBoundary(Minecraft minecraft) {
        this.minecraft = minecraft;
    }

    /** 请求接管后若创建任务失败，用这个编号只撤回本次新增的接管请求。 */
    public record AutomationRequest(long revision, boolean created) {}

    /**
     * 启动时接上交互提交与容器界面两个入口；它们与角色上下文互相引用，只能等双方都建好后再接。
     * 只允许接一次，避免运行中途换成另一套入口让已发出的等待失联。
     */
    public void attachInteractionEntries(InteractionSender interactionSender, MenuActions menuActions) {
        if (interactionSender == null || menuActions == null) {
            throw new IllegalArgumentException("interaction entries must not be null");
        }
        if (this.interactionSender != null || this.menuActions != null) {
            throw new IllegalStateException("interaction entries are already attached");
        }
        this.interactionSender = interactionSender;
        this.menuActions = menuActions;
    }

    /**
     * 对称的边界时刻（每刻开头、换身体、停机）对两个入口做同一件事：只依赖边界生命周期协议，
     * 新增一种这样的时刻只写一处分发，不再在交互与菜单两个接口里成对加方法。
     * 控制权换手时刻两个入口的做法不同（人接手时只有界面要按原版关掉），保持各自的调用。
     */
    private void forBoundaryEntry(Consumer<BoundaryLifecycle> action) {
        if (interactionSender != null) action.accept(interactionSender);
        if (menuActions != null) action.accept(menuActions);
    }

    /** 开始一个客户端刻：核对玩家与控制权，返回只在本刻有效的角色上下文。 */
    public Optional<PlayerContext> beginTick() {
        requireClientThread();
        tickRevision = nextRevision(tickRevision, "tick revision");
        mutationClaimedTick = Long.MIN_VALUE;
        activeContext = null;

        LocalPlayer player = controllablePlayer();
        LocalPlayer previousPlayer = observedPlayer;
        boolean playerChanged = player != previousPlayer;
        boolean ownedAtStart = input.automationOwnsControls();
        if (playerChanged) {
            // 同一连接、同一身份的死亡重生延续自动控制许可，使恢复思考期间也能自卫；活体替换和换服不继承。
            boolean respawned = samePlayerRespawn(previousPlayer, player);
            if (respawned) respawns++;
            // 过传送门换维度，原版也会换一个新的本地玩家对象：同一连接、同一身份，自动控制照样延续。
            // 原先只认死亡重生，实机 10-14 一进下界控制权就回到玩家手上，控制循环停下，人站在下界门口不动。
            boolean preserveControl = input.automationControlRequested()
                    && (respawned || samePlayerNewDimension(previousPlayer, player));
            input.playerReplaced(player, preserveControl);
            // 换了身体（重生、过门、换世界、退出）：旧身体上还在等确认的点击与菜单操作按不确定结清，
            // 不让旧结果落到新身体上，也不让一条没人推进的等待挡住新身体的第一次出手；站定朝向也从头算。
            forBoundaryEntry(entry -> entry.revokeForBoundary("角色换了（重生、过传送门或换了世界）"));
            standingFacing.forget();
            observedPlayer = player;
            playerEpoch = nextRevision(playerEpoch, "body epoch");
        }
        input.beginTick(tickRevision);
        updateWindowControl(input.effectiveAutomationRequested());
        if (player == null || minecraft.level == null || minecraft.gameMode == null
                || minecraft.getConnection() == null) {
            // 没有身体上下文就不会经过 endTick，因此在这里停止输入，避免角色继续沿用上一刻的动作。
            input.releaseAll();
            // 离开了世界：人按 F8 收回角色的记号只管那一趟，下次进世界重新算。
            if (minecraft.level == null) input.forgetHumanTakeover();
            if (playerChanged) {
                controlRevision = nextRevision(controlRevision, "control revision");
                mutationClaimedTick = tickRevision;
            }
            return Optional.empty();
        }

        // F8 按下时切换一次控制权；没按则继续满足仍在等待的接管请求。
        boolean toggled = input.pollHumanOverride(player, minecraft.getWindow().getWindow());
        if (!toggled) input.fulfillAutomationRequest(player);
        boolean ownedAfter = input.automationOwnsControls();
        boolean controlChanged = toggled || ownedAtStart != ownedAfter;
        if (playerChanged || controlChanged) {
            controlRevision = nextRevision(controlRevision, "control revision");
            if (controlChanged) {
                // 控制权变化先让上一刻的旧上下文失效，再让外界看到这一刻的状态。
                mutationClaimedTick = tickRevision;
                // 控制权换手时结清旧等待：旧点击不能算到新操作者头上。人收回角色（F8）时还要把自动化开着的
                // 箱子界面按原版关掉、光标上的东西还回去，人接手时不用自己收拾；交给自动化时不动人开着的界面。
                if (interactionSender != null) interactionSender.revokeForBoundary("等游戏确认时控制权换了手");
                if (menuActions != null) {
                    if (ownedAfter) menuActions.revokeForBoundary("等界面确认时控制权换了手");
                    else menuActions.revokeForHumanHandoff(player, "等界面确认时控制权换了手");
                }
            }
        }
        updateWindowControl(input.effectiveAutomationRequested());
        noteMainHand(player, playerChanged);

        DefaultPlayerContext context = new DefaultPlayerContext(
                this,
                player,
                minecraft.level,
                minecraft.getConnection(),
                interactionSender,
                menuActions,
                playerEpoch,
                controlRevision,
                tickRevision,
                ownedAfter && mutationClaimedTick != tickRevision);
        activeContext = context;
        // 新任务之前先推进上一个任务留下的收尾：挂着的停挖、请游戏关的界面。原任务对象已经没了，
        // 没有这一步，关界面推迟到下一刻后就再没人推进，界面一直开着、光标上的东西一直挂着，后面的界面操作也被挡住。
        forBoundaryEntry(entry -> entry.advance(context));
        return Optional.of(context);
    }

    /** 结束本刻：写完这一刻的角色输入后移走上下文，调用者不能拿它跨刻继续操作。 */
    public void endTick(PlayerContext context) {
        requireClientThread();
        if (!(context instanceof DefaultPlayerContext current) || current != activeContext) {
            throw new IllegalArgumentException("context was not created by this boundary for the active tick");
        }
        input.endTick(current.localPlayer(), current.clientTick(), minecraft.screen);
        activeContext = null;
    }

    /** 自动控制要求鼠标保持释放时，原版抓回鼠标的动作会被取消；这里只读，不改状态。 */
    public boolean preventsMouseGrab() {
        return windowControlActive || input.effectiveAutomationRequested();
    }

    // 鼠标归属跟随控制请求：自动控制时释放鼠标捕获，让人能看其他窗口；
    // 归还控制时只在游戏仍活跃、没有菜单时恢复原捕获状态；断开连接后不再抢占窗口焦点。
    private void updateWindowControl(boolean controlled) {
        if (controlled == windowControlActive) return;
        windowControlActive = controlled;
        if (controlled) {
            restoreMouseOnRelease = minecraft.mouseHandler.isMouseGrabbed();
            minecraft.mouseHandler.releaseMouse();
        } else {
            boolean restore = restoreMouseOnRelease;
            restoreMouseOnRelease = false;
            if (restore && minecraft.isWindowActive() && minecraft.screen == null
                    && minecraft.player != null && minecraft.level != null) {
                minecraft.mouseHandler.grabMouse();
            }
        }
    }

    /** 按渲染帧推进镜头转动，让转头跟随帧率平滑变化；任务执行与游戏操作仍按游戏刻调度。 */
    public void renderFrame() {
        requireClientThread();
        input.renderFrame(minecraft.player);
    }

    /** 角色的移动与视角输入；只有自动化确实拥有控制权时指令才会被接受。 */
    public LocalPlayerInput input() {
        return input;
    }

    /**
     * 自动化请求控制角色（目标下达、恢复、进世界自动接管）；不在处理外部请求的中途立即替换玩家输入，下一刻生效。
     * 人按 F8 收回了角色、还没交回时不请求：F8 是人的急停，只有人再按 F8 才交回。
     */
    public AutomationRequest requestAutomationControl(LocalPlayer player) {
        // 必须仍是当前世界里的同一个玩家；正在重生或换世界时先等下一次身体绑定完成。
        requireClientThread();
        if (input.humanTookOver()) {
            return new AutomationRequest(0, false);
        }
        if (player == null || minecraft.player != player || minecraft.level == null
                || minecraft.gameMode == null || minecraft.getConnection() == null) {
            throw new IllegalStateException("automatic control has no stable local-player world");
        }
        if (observedPlayer != null && observedPlayer != player) {
            throw new IllegalStateException(
                    "the local-player body is changing; retry after the next client tick");
        }
        LocalPlayerInput.AutomationRequest request = input.requestAutomation(player);
        return new AutomationRequest(request.revision(), request.created());
    }

    /** 创建任务失败时只撤回本次新建的接管请求，不能误撤后来提交的请求。 */
    public void rollbackAutomationControl(AutomationRequest request) {
        requireClientThread();
        if (request == null) return;
        input.rollbackAutomationRequest(
                new LocalPlayerInput.AutomationRequest(request.revision(), request.created()));
    }

    public boolean automationControlRequested() {
        requireClientThread();
        return input.automationControlRequested();
    }

    public boolean effectiveAutomationControlRequested() {
        requireClientThread();
        return input.effectiveAutomationRequested();
    }

    /** 只作诊断说明：为什么此刻拿不到控制权。 */
    public String controlUnavailableReason() {
        requireClientThread();
        return input.automationControlRequested()
                ? "automatic control was requested but no current LocalPlayer Input is attached"
                : "the human currently owns LocalPlayer controls";
    }

    /**
     * 只在 {@link #beginTick()} 到 {@link #endTick(PlayerContext)} 之间返回当刻的上下文。
     * 每次操作都必须重新获取，避免下一刻继续操作失效的玩家或控制权。
     */
    public Optional<PlayerContext> activeContext() {
        requireClientThread();
        DefaultPlayerContext current = activeContext;
        return current != null && isCurrent(current)
                ? Optional.of(current)
                : Optional.empty();
    }

    boolean isCurrent(DefaultPlayerContext context) {
        // 不只比较时间，也比较玩家、世界和网络连接，任何一项换了都不能使用旧上下文。
        return minecraft.isSameThread() && activeContext == context
                && context.clientTick() == tickRevision
                && context.playerEpoch() == playerEpoch
                && context.controlRevision() == controlRevision
                && context.localPlayer() == observedPlayer && minecraft.player == observedPlayer
                && minecraft.level == context.level();
    }

    /** 本刻是否还没提交过实际游戏操作；读状态和提交操作分开判断。 */
    boolean mutationAvailable(DefaultPlayerContext context) {
        return isCurrent(context) && mutationClaimedTick != tickRevision;
    }

    void claimMutation(DefaultPlayerContext context) {
        // 把这一刻的操作机会标为已使用；同刻第二次提交会报错，而不是悄悄再发一个点击。
        if (!isCurrent(context)) throw new IllegalStateException("cannot mutate from a stale context");
        if (mutationClaimedTick == tickRevision) {
            throw new IllegalStateException("this client tick already submitted a native mutation");
        }
        mutationClaimedTick = tickRevision;
        // 记下这一刻出过手：右键方块、点开背包之后出现的界面，是这一下开出来的。
        lastClaimedTick = tickRevision;
    }

    /** 自动化最近一次真的向游戏出手是哪一刻（与上下文的刻号同一个钟）；还没出过手为 Long.MIN_VALUE。 */
    long lastClaimedTick() {
        return lastClaimedTick;
    }

    // 每刻开头记一次主手：换了身体、或主手换成了另一种东西（服务端换进来的、人自己换的），都从这一刻算起。
    private void noteMainHand(LocalPlayer player, boolean playerChanged) {
        Item held = player.getMainHandItem().getItem();
        if (playerChanged || held != mainHandAtStart) {
            mainHandAtStart = held;
            mainHandSince = tickRevision;
        }
    }

    /**
     * 主手此刻这种东西是哪一刻拿上的：和这一刻开头记的那件不一样（自动化这一刻里刚按数字键换了手），
     * 就按这一刻算；一样就是开头记下的那一刻。
     */
    long mainHandHeldSince(LocalPlayer player) {
        return player.getMainHandItem().getItem() != mainHandAtStart ? tickRevision : mainHandSince;
    }

    /** 这具身体的站定朝向。 */
    StandingFacing standingFacing() {
        return standingFacing;
    }

    /**
     * 服务器把这具身体的背包整包发来了（原版的背包内容同步包，由 Mixin 在处理完后转来）。
     * 只记是哪具身体的：进世界、重生、过传送门换出来的新身体要等它自己的那一包，旧身体收到过不算。
     */
    public void noteBackpackReceived(LocalPlayer player) {
        requireClientThread();
        if (player != null) backpackReceivedFor = player;
    }

    /** 这具身体的背包服务器发来过没有：没发来之前身上看着什么都没有，那不是事实。 */
    boolean backpackReceived(LocalPlayer player) {
        return player != null && backpackReceivedFor == player;
    }

    /** 客户端停止时归还输入，并让以前发出的所有上下文失效。 */
    public void shutdown() {
        requireClientThread();
        // 客户端停机：还在等确认的点击与菜单操作一并按不确定结清，停机后没人再推进它们。
        forBoundaryEntry(entry -> entry.revokeForBoundary("客户端正在关闭"));
        input.shutdown();
        restoreMouseOnRelease = false;
        updateWindowControl(false);
        activeContext = null;
        observedPlayer = null;
        backpackReceivedFor = null;
        mutationClaimedTick = Long.MIN_VALUE;
        playerEpoch = nextRevision(playerEpoch, "body epoch");
        controlRevision = nextRevision(controlRevision, "control revision");
    }

    /** 同一身份死亡重生过几次。 */
    long respawns() {
        return respawns;
    }

    // 离线回放里的相机实体不是真实可控制角色：回放期间屏蔽为 null，避免按 F8 替换相机输入。
    private LocalPlayer controllablePlayer() {
        return ServerLinkSession.isOfflineReplay(minecraft) ? null : minecraft.player;
    }

    private void requireClientThread() {
        if (!minecraft.isSameThread()) {
            throw new IllegalStateException("the player control boundary may only run on the Minecraft client thread");
        }
    }

    // 同一连接、同一身份、已进入死亡流程的替换是重生，不是换了人；自动化控制因此可以延续。
    static boolean samePlayerRespawn(LocalPlayer previous, LocalPlayer replacement) {
        return previous != null && replacement != null && previous != replacement
                && previous.connection != null && previous.connection == replacement.connection
                && previous.getUUID() != null && previous.getUUID().equals(replacement.getUUID())
                && previous.getEntityData() != null && previous.isDeadOrDying();
    }

    // 同一连接、同一身份、换了维度的替换是过传送门，不是换了人。
    static boolean samePlayerNewDimension(LocalPlayer previous, LocalPlayer replacement) {
        return previous != null && replacement != null && previous != replacement
                && previous.connection != null && previous.connection == replacement.connection
                && previous.getUUID() != null && previous.getUUID().equals(replacement.getUUID())
                && previous.level() != null && replacement.level() != null
                && !previous.level().dimension().equals(replacement.level().dimension());
    }

    private static long nextRevision(long value, String label) {
        if (value == Long.MAX_VALUE) throw new IllegalStateException(label + " exhausted");
        return value + 1L;
    }
}
