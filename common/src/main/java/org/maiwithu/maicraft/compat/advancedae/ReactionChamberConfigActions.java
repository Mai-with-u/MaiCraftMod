// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.advancedae;

import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.maiwithu.maicraft.behavior.menu.action.ConfigCycleAction;
import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.menu.action.MenuWork;
import org.maiwithu.maicraft.behavior.menu.action.SemanticSlotSwapAction;
import org.maiwithu.maicraft.behavior.menu.action.SubMenuRoundTripAction;
import org.maiwithu.maicraft.behavior.menu.spi.MenuConfigSetting;
import org.maiwithu.maicraft.behavior.menu.spi.SubMenu;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 反应仓（advanced_ae:reaction_chamber）的界面动作工厂：
 * <ul>
 * <li>{@link #autoExport}：把自动输出开关包成通用配置切换动作（发 AE2 ConfigButtonPacket 循环切换并核对回读）；</li>
 * <li>{@link #upgradeSlot}：把 UPGRADE 槽位语义包成通用槽位放取动作（放取加速卡，免疫网络工具箱偏移）；</li>
 * <li>{@link #flushFluid}：清空输入或输出流体槽——保留反应仓自有的动作，因为清罐要以服务端权威读数为准，
 *     没有服务端通道时只做短短几刻的观察就稳妥收尾，不走"等确认、超时报卡住"的通用形状；</li>
 * <li>{@link #outputSide}：把输出方向子界面（OutputDirectionMenu）包成通用子界面往返动作切换相对六面输出。</li>
 * </ul>
 * 自动输出、升级槽、子界面往返的公共流程都在 behavior.menu，这里只装反应仓自家的读法与发包。
 */
final class ReactionChamberConfigActions {

    /** 单次界面同步等待上限（刻）。数值定在 {@link MenuWork} 一处。 */
    static final int SYNC_WAIT_TICKS = MenuWork.SYNC_WAIT_TICKS;
    /** 无服务端只读通道时清罐发包后的短暂观察窗口（刻），避免在未刷新的客户端 fluidInv 上死等超时。 */
    static final int CLIENT_ONLY_SETTLE_TICKS = 6;
    /** 服务端只读通道已开放但首次读数未归零时的重问间隔（刻）。 */
    static final int SERVER_RETRY_INTERVAL_TICKS = 10;

    private ReactionChamberConfigActions() {
    }

    /** 构造"切换反应仓自动输出开关（yes / no）"的通用配置切换动作，切换上限三次。 */
    static ConfigCycleAction autoExport(MenuOpening opening, AdvancedAeCompat compat, String wanted,
            Consumer<AdvancedAeReads.ChamberMenuView> cacheRecorder) {
        return new ConfigCycleAction(opening, new AutoExportSetting(compat, cacheRecorder), wanted, 3,
                () -> { }, "反应仓");
    }

    /** 构造"按 UPGRADE 槽位语义放取加速卡（ae2:speed_card / empty）"的通用槽位动作。 */
    static SemanticSlotSwapAction upgradeSlot(MenuOpening opening, AdvancedAeCompat compat, int upgradeIndex,
            String wantedItemId, Consumer<AdvancedAeReads.ChamberMenuView> cacheRecorder) {
        return new SemanticSlotSwapAction(opening, compat::menuSlotsOf, "UPGRADE", upgradeIndex,
                wantedItemId == null ? null : (snap, player) -> wantedItemId.equals(snap.key()),
                wantedItemId == null ? "空位" : wantedItemId,
                () -> compat.openChamberMenu().ifPresent(cacheRecorder), "反应仓");
    }

    /**
     * 构造"进入输出方向子菜单切换指定相对输出面"的通用子界面往返动作。
     * 目标值只是给通用动作的一个占位（判断是否到位要按"这个面在不在允许集合里"），真正的判断在子界面控制里。
     */
    static SubMenuRoundTripAction<Set<String>> outputSide(MenuOpening opening, AdvancedAeCompat compat,
            String relativeSide, boolean wantedEnabled, Consumer<Set<String>> sidesRecorder) {
        return new SubMenuRoundTripAction<>(opening, new OutputDirectionSubMenu(compat, relativeSide, wantedEnabled),
                Set.of(relativeSide), sidesRecorder,
                "设置反应仓输出面 " + relativeSide + " 为 " + wantedEnabled);
    }

    /** 反应仓自动输出这一个配置项：读当前开关走界面读数，发包走兼容层的切换包。 */
    private static final class AutoExportSetting implements MenuConfigSetting {
        private final AdvancedAeCompat compat;
        private final Consumer<AdvancedAeReads.ChamberMenuView> cacheRecorder;

        AutoExportSetting(AdvancedAeCompat compat, Consumer<AdvancedAeReads.ChamberMenuView> cacheRecorder) {
            this.compat = Objects.requireNonNull(compat, "compat");
            this.cacheRecorder = Objects.requireNonNull(cacheRecorder, "cacheRecorder");
        }

        @Override public Optional<String> currentValue() {
            Optional<AdvancedAeReads.ChamberMenuView> view = compat.openChamberMenu();
            view.ifPresent(cacheRecorder);
            return view.map(AdvancedAeReads.ChamberMenuView::autoExport);
        }

        @Override public boolean sendCycleButton() {
            return compat.sendAutoExportToggle();
        }
    }

    /** 反应仓输出方向子界面的往返控制：进出子界面与切换面走兼容层，读允许面集合走界面读数。 */
    private static final class OutputDirectionSubMenu implements SubMenu<Set<String>> {
        private final AdvancedAeCompat compat;
        private final String relativeSide;
        private final boolean wantedEnabled;

        OutputDirectionSubMenu(AdvancedAeCompat compat, String relativeSide, boolean wantedEnabled) {
            this.compat = Objects.requireNonNull(compat, "compat");
            this.relativeSide = Objects.requireNonNull(relativeSide, "relativeSide");
            this.wantedEnabled = wantedEnabled;
        }

        @Override public boolean open() {
            return compat.sendOpenOutputDirection();
        }

        @Override public Optional<Set<String>> showing() {
            return compat.openOutputDirections();
        }

        @Override public boolean reached(Set<String> current, Set<String> wanted) {
            return current.contains(relativeSide) == wantedEnabled;
        }

        @Override public boolean sendChange(Set<String> wanted) {
            return compat.sendToggleOutputSide(relativeSide);
        }

        @Override public void returnToParent() {
            compat.sendReturnToParentMenu();
        }
    }

    /** 开窗清空反应仓输入流体槽（槽 1）或输出流体槽（槽 0），并结合服务端权威读数或观察窗口稳妥收尾。 */
    static final class FlushFluidAction extends MenuWork {

        private enum Step { SEND, WAIT_EMPTY }

        private final AdvancedAeCompat compat;
        private final boolean inputTank;
        private final BooleanSupplier serverAvailable;
        private final Supplier<Optional<AdvancedAeReads.TankSlot>> serverTankReader;
        private final Runnable invalidateServer;
        private final Consumer<AdvancedAeReads.ChamberMenuView> cacheRecorder;
        private final Runnable markFlushed;

        private Step step = Step.SEND;
        private boolean wasClientEmptyBeforeSend;
        /** 无服务端通道时的观察窗口计数：与骨架的同步等待各算各的，这条路径只等短短几刻。 */
        private int settleWaited;

        FlushFluidAction(MenuOpening opening, AdvancedAeCompat compat, boolean inputTank,
                         BooleanSupplier serverAvailable,
                         Supplier<Optional<AdvancedAeReads.TankSlot>> serverTankReader,
                         Runnable invalidateServer,
                         Consumer<AdvancedAeReads.ChamberMenuView> cacheRecorder,
                         Runnable markFlushed) {
            super(opening, "反应仓界面没打开");
            this.compat = Objects.requireNonNull(compat, "compat");
            this.inputTank = inputTank;
            this.serverAvailable = Objects.requireNonNull(serverAvailable, "serverAvailable");
            this.serverTankReader = Objects.requireNonNull(serverTankReader, "serverTankReader");
            this.invalidateServer = Objects.requireNonNull(invalidateServer, "invalidateServer");
            this.cacheRecorder = Objects.requireNonNull(cacheRecorder, "cacheRecorder");
            this.markFlushed = Objects.requireNonNull(markFlushed, "markFlushed");
        }

        @Override protected ActionStatus work(TickContext tick) {
            return switch (step) {
                case SEND -> sendFlush();
                case WAIT_EMPTY -> waitEmpty();
            };
        }

        private ActionStatus sendFlush() {
            Optional<AdvancedAeReads.ChamberMenuView> view = compat.openChamberMenu();
            if (view.isEmpty()) {
                if (!syncWaitElapsed()) return ActionStatus.running();
                return closeWith(Problem.of(Problem.Kind.STUCK, "反应仓界面已开但读不到菜单状态"));
            }
            cacheRecorder.accept(view.get());
            wasClientEmptyBeforeSend = tankEmpty(view.get());
            // 客户端 ReactionChamberEntity.fluidInv 仅在有电运行触发 markForUpdate 时刷新，可能滞后呈空槽；
            // 服务端 clearFluid / clearFluidOut 幂等，因此不再凭滞后的客户端空槽跳过发包。
            boolean sent = inputTank ? compat.sendClearFluidIn() : compat.sendClearFluidOut();
            if (!sent) {
                return closeWith(Problem.of(Problem.Kind.REFUSED_BY_GAME,
                        "无法发送清空反应仓" + (inputTank ? "输入" : "输出") + "流体槽动作"));
            }
            invalidateServer.run();
            resetWait();
            settleWaited = 0;
            step = Step.WAIT_EMPTY;
            return ActionStatus.progressed();
        }

        private ActionStatus waitEmpty() {
            // 有服务端只读通道时，以清罐后重问的服务端权威液量归零为准，不受未刷新的客户端 fluidInv 拖累。
            if (serverAvailable.getAsBoolean()) {
                Optional<AdvancedAeReads.TankSlot> serverTank = serverTankReader.get();
                if (serverTank.isPresent()) {
                    if (serverTank.get().isEmpty()) {
                        markFlushed.run();
                        return closeWith(null);
                    }
                    if (waitedTicks() > 0 && waitedTicks() % SERVER_RETRY_INTERVAL_TICKS == 0) {
                        invalidateServer.run();
                    }
                }
                if (!syncWaitElapsed()) return ActionStatus.running();
                return closeWith(Problem.of(Problem.Kind.STUCK,
                        "发送清空动作后服务端显示反应仓" + (inputTank ? "输入" : "输出") + "流体槽未在期限内归零"));
            }
            // 无服务端通道时：若客户端液槽由非空变为已空则立即确认；否则短暂观察后按已发包稳妥收尾，不死等同步上限。
            Optional<AdvancedAeReads.ChamberMenuView> view = compat.openChamberMenu();
            if (!wasClientEmptyBeforeSend && view.isPresent() && tankEmpty(view.get())) {
                markFlushed.run();
                return closeWith(null);
            }
            if (++settleWaited >= CLIENT_ONLY_SETTLE_TICKS) {
                markFlushed.run();
                return closeWith(null);
            }
            return ActionStatus.running();
        }

        private boolean tankEmpty(AdvancedAeReads.ChamberMenuView view) {
            return inputTank ? view.inputFluid().isEmpty() : view.outputFluid().isEmpty();
        }

        @Override protected String doing() {
            return "清空反应仓" + (inputTank ? "输入" : "输出") + "流体槽";
        }
    }
}
