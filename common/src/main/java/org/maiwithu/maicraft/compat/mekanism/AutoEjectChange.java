// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.mekanism;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Predicate;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;

import org.maiwithu.maicraft.behavior.menu.client.ClientMenuOpening;
import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.menu.OpenedMenu;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.game.menu.MenuConfirmation;
import org.maiwithu.maicraft.game.menu.PendingMenuAction;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 修改通用机械机器指定介质自动弹出开关（{@code eject.item} / {@code eject.fluid} / {@code eject.chemical}）的动作：
 * 校验参数 on/off → 腾出空手（拿着配置器右键会改侧面配置而非开界面）→ 走过去点开机器界面 →
 * 开启侧面配置同步追踪并等待服务器同步回真实的自动弹出状态 → 已等于目标值直接关界面，否则发送自动弹出切换包并等同步确认 →
 * 停止追踪并关界面。
 *
 * <p>同步到的状态记入机器读数表，供 {@code machine_configure} 读回核对与后续 {@code machine_inspect} 展示；
 * 发送切换包后若没等到服务器同步回来，如实报告卡住并不发第二下。
 */
final class AutoEjectChange implements Action {

    private enum Stage { HAND, OPEN, READ, SEND, WAIT, CLOSE, FINISHED }

    /** 界面打开后等待服务器同步侧面配置布尔状态的上限（刻）。 */
    private static final int SYNC_WAIT_TICKS = 40;
    /** 发包切换后等待服务器同步回新状态的上限（刻）。 */
    private static final int CONFIRM_TIMEOUT_TICKS = 60;

    private final MekanismCompat compat;
    private final PlayerServices services;
    private final BlockPos at;
    private final String medium;
    private final String value;
    private final Permissions permissions;
    /** 按机器位置记录最近同步到的各介质自动弹出状态，供读回核对使用。 */
    private final Map<BlockPos, Map<String, Boolean>> seen;
    private final BiFunction<BlockPos, Permissions, MenuOpening> menuOpenings;

    private Stage stage = Stage.HAND;
    private Action current;
    private MenuOpening opening;
    private OpenedMenu menu;
    private boolean trackingStarted;
    private int waited;
    private PendingMenuAction pending;
    private Problem problem;

    AutoEjectChange(MekanismCompat compat, PlayerServices services, BlockPos at, String medium, String value,
            Permissions permissions, Map<BlockPos, Map<String, Boolean>> seen) {
        this(compat, services, at, medium, value, permissions, seen,
                (pos, perms) -> new ClientMenuOpening(pos, perms, services.menuLayouts(), services.approach(),
                        services.interactions(), services.context()));
    }

    AutoEjectChange(MekanismCompat compat, PlayerServices services, BlockPos at, String medium, String value,
            Permissions permissions, Map<BlockPos, Map<String, Boolean>> seen,
            BiFunction<BlockPos, Permissions, MenuOpening> menuOpenings) {
        this.compat = Objects.requireNonNull(compat, "compat");
        this.services = Objects.requireNonNull(services, "services");
        this.at = at.immutable();
        this.medium = Objects.requireNonNull(medium, "medium");
        this.value = Objects.requireNonNull(value, "value");
        this.permissions = Objects.requireNonNull(permissions, "permissions");
        this.seen = Objects.requireNonNull(seen, "seen");
        this.menuOpenings = Objects.requireNonNull(menuOpenings, "menuOpenings");
    }

    @Override public ActionStatus tick(TickContext context) {
        return switch (stage) {
            case HAND -> hand(context);
            case OPEN -> open(context);
            case READ -> read();
            case SEND -> send();
            case WAIT -> await(context.player());
            case CLOSE -> closeMenu(context);
            case FINISHED -> problem == null ? ActionStatus.done() : ActionStatus.failed(problem);
        };
    }

    // 校验参数并腾出空手：手持配置器、扳手右键机器不会打开界面，先把主手让出来。
    private ActionStatus hand(TickContext context) {
        if (current == null) {
            if (!value.equals("on") && !value.equals("off")) {
                return finish(Problem.of(Problem.Kind.INVALID_PARAMETER,
                        SideSettings.ejectKey(medium) + " 只认 on 或 off：" + value));
            }
            Optional<Action> empty = services.toMainhand().emptyMainhand();
            if (empty.isEmpty()) {
                stage = Stage.OPEN;
                return ActionStatus.progressed();
            }
            current = empty.get();
        }
        ActionStatus status = current.tick(context);
        if (status instanceof ActionStatus.Running) return status;
        current.close();
        current = null;
        if (status instanceof ActionStatus.Failed failed) return finish(failed.problem());
        stage = Stage.OPEN;
        return ActionStatus.progressed();
    }

    // 走过去右键点开这台机器的容器界面，之后才能向服务器请求侧面配置自动弹出状态同步。
    private ActionStatus open(TickContext context) {
        if (opening == null) {
            opening = menuOpenings.apply(at, permissions);
        }
        ActionStatus status = opening.tick(context);
        if (status instanceof ActionStatus.Failed failed) return finish(failed.problem());
        if (!(status instanceof ActionStatus.Done)) return status;
        menu = opening.opened().orElse(null);
        if (menu == null) return finish(Problem.of(Problem.Kind.TARGET_GONE, "机器的界面没打开"));
        stage = Stage.READ;
        return ActionStatus.progressed();
    }

    // 首刻发起容器追踪并等服务端发回当前真实的自动弹出状态；已一致直接收尾，否则准备切换。
    private ActionStatus read() {
        Player player = currentPlayer();
        if (!trackingStarted) {
            compat.startTrackSideConfig(player, at);
            trackingStarted = true;
        }
        Optional<Map<String, Boolean>> synced = compat.openSideConfigEject(player, at);
        if (synced.isEmpty()) {
            if (++waited <= SYNC_WAIT_TICKS) return ActionStatus.running();
            return closeWith(Problem.of(Problem.Kind.STUCK, "机器界面开了，但自动弹出状态一直没同步过来"));
        }
        recordSeen(synced.get());
        Boolean currentState = synced.get().get(medium);
        if (currentState == null) {
            return closeWith(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE,
                    "这台机器的" + SideSettings.mediumName(medium) + "通道不支持自动弹出开关"));
        }
        boolean wanted = value.equals("on");
        if (currentState == wanted) return closeWith(null);
        stage = Stage.SEND;
        return ActionStatus.progressed();
    }

    // 通过界面协议队列提交一次自动弹出切换包，等待容器布尔同步确认结果变为目标值。
    private ActionStatus send() {
        boolean wanted = value.equals("on");
        String what = "把机器" + SideSettings.mediumName(medium) + "的自动弹出切换为 " + value;
        Optional<PendingMenuAction> sent = menu.submitModAction(
                what,
                () -> compat.toggleAutoEject(currentPlayer(), at, medium),
                syncedMatch(ejects -> Objects.equals(ejects.get(medium), wanted)),
                CONFIRM_TIMEOUT_TICKS);
        if (sent.isEmpty()) return ActionStatus.running();
        pending = sent.get();
        stage = Stage.WAIT;
        return ActionStatus.progressed();
    }

    // 等待服务器同步确认：状态变成目标值后记入本地读数缓存并关窗；超时则不重复切换。
    private ActionStatus await(PlayerContext player) {
        if (!pending.terminal()) pending = player.menuActions().poll(player, pending);
        if (!pending.terminal()) return ActionStatus.running();
        Player currentEntity = player == null ? currentPlayer() : player.player();
        compat.openSideConfigEject(currentEntity, at).ifPresent(this::recordSeen);
        if (pending.status() == PendingMenuAction.Status.CONFIRMED_APPLIED) return closeWith(null);
        return closeWith(Problem.of(Problem.Kind.STUCK,
                "切换机器" + SideSettings.mediumName(medium) + "自动弹出后没等到服务器同步：" + pending.detail()));
    }

    private ActionStatus closeMenu(TickContext context) {
        stopTracking();
        if (current == null) current = menu.closing();
        ActionStatus status = current.tick(context);
        if (status instanceof ActionStatus.Running) return status;
        current = null;
        return finish(problem);
    }

    private void stopTracking() {
        if (!trackingStarted) return;
        trackingStarted = false;
        compat.stopTrackSideConfig(currentPlayer(), at);
    }

    private void recordSeen(Map<String, Boolean> latest) {
        if (latest == null || latest.isEmpty()) return;
        Map<String, Boolean> merged = new LinkedHashMap<>(seen.getOrDefault(at, Map.of()));
        merged.putAll(latest);
        seen.put(at, Map.copyOf(merged));
    }

    private ActionStatus closeWith(Problem reason) {
        problem = reason;
        stage = Stage.CLOSE;
        return ActionStatus.progressed();
    }

    private ActionStatus finish(Problem reason) {
        problem = reason;
        stage = Stage.FINISHED;
        return reason == null ? ActionStatus.done() : ActionStatus.failed(reason);
    }

    private MenuConfirmation syncedMatch(Predicate<Map<String, Boolean>> done) {
        return (context, ignored) -> compat.openSideConfigEject(
                context == null ? currentPlayer() : context.player(), at)
                .filter(done).isPresent()
                ? MenuConfirmation.Outcome.APPLIED : MenuConfirmation.Outcome.PENDING;
    }

    private Player currentPlayer() {
        PlayerContext context = services.context().get();
        return context == null ? null : context.player();
    }

    @Override public void pause() {
        if (current != null) current.pause();
        if (opening != null && menu == null) opening.pause();
    }

    // 中途取消或打断时同样先停止追踪并关闭界面，避免残余窗口留在画面上。
    @Override public void close() {
        stopTracking();
        if (current != null) current.close();
        if (menu != null && stage != Stage.FINISHED) menu.abandon();
        else if (opening != null && menu == null) opening.close();
    }

    @Override public Interruptibility interruptibility() {
        if (pending != null && !pending.terminal()) return Interruptibility.UNSAFE_TO_STOP;
        return current != null ? current.interruptibility() : Interruptibility.WORKING;
    }

    @Override public String describe() {
        return switch (stage) {
            case HAND -> "腾出空手去开机器界面";
            case OPEN -> opening == null ? "走去点开机器界面" : opening.describe();
            case READ -> "等机器自动弹出状态同步过来";
            case SEND, WAIT -> "切换" + SideSettings.mediumName(medium) + "自动弹出";
            case CLOSE -> "关上机器界面";
            case FINISHED -> "改完机器「" + SideSettings.ejectKey(medium) + "」";
        };
    }
}
