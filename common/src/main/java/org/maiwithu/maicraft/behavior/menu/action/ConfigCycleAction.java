// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.menu.action;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.menu.spi.MenuConfigSetting;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 打开机器界面后把一个循环切换的配置项切到目标值的通用动作：
 * 先等界面字段同步就绪，已是目标值就直接完成，否则发一次切换按钮并等新值回传，
 * 没切到就再切，转满圈数仍不达标、字段读不到或按钮发不出去都如实收场。
 * 各家模组的读法与发包经 {@link MenuConfigSetting} 传入，这里只写公共流程。
 */
public final class ConfigCycleAction extends MenuWork {

    private enum Step { CHECK, WAIT_CHANGE }

    private final MenuConfigSetting setting;
    private final String wantedValue;
    private final int maxCycles;
    private final Runnable cacheRecorder;
    private final String label;

    private Step step = Step.CHECK;
    private String valueBeforeSend;
    private int cycles;

    /**
     * @param setting       要切的配置项（含读法与发包）
     * @param wantedValue   目标值，与读回值不区分大小写地比较
     * @param maxCycles     最多切几次，小于 1 按一次算
     * @param cacheRecorder 每次读到新值时刷新本地缓存，让配置任务紧接着的同步读回立刻命中
     * @param label         这台机器在说明与失败原因里的叫法，例如"冷凝器阻挡模式"
     */
    public ConfigCycleAction(MenuOpening opening, MenuConfigSetting setting, String wantedValue,
            int maxCycles, Runnable cacheRecorder, String label) {
        super(opening, label + " 界面没打开");
        this.setting = Objects.requireNonNull(setting, "setting");
        this.wantedValue = Objects.requireNonNull(wantedValue, "wantedValue");
        this.maxCycles = Math.max(1, maxCycles);
        this.cacheRecorder = Objects.requireNonNull(cacheRecorder, "cacheRecorder");
        this.label = Objects.requireNonNull(label, "label");
    }

    @Override protected ActionStatus work(TickContext tick) {
        return switch (step) {
            case CHECK -> checkAndSend();
            case WAIT_CHANGE -> waitChange();
        };
    }

    // 先等配置字段同步就绪；已是目标值则记缓存关窗，否则发一次切换按钮并等新值回传。
    private ActionStatus checkAndSend() {
        Optional<String> current = setting.currentValue();
        if (current.isEmpty()) {
            if (!syncWaitElapsed()) return ActionStatus.running();
            return closeWith(Problem.of(Problem.Kind.STUCK, label + " 界面已开但读不到配置项"));
        }
        cacheRecorder.run();
        if (current.get().equalsIgnoreCase(wantedValue)) {
            return closeWith(null);
        }
        if (cycles >= maxCycles) {
            return closeWith(Problem.of(Problem.Kind.REFUSED_BY_GAME,
                    label + " 循环切换 " + maxCycles + " 次仍未切到 " + wantedValue + "（当前为 " + current.get() + "）"));
        }
        if (!setting.sendCycleButton()) {
            return closeWith(Problem.of(Problem.Kind.REFUSED_BY_GAME, label + " 无法发送配置切换按钮"));
        }
        valueBeforeSend = current.get();
        cycles++;
        resetWait();
        step = Step.WAIT_CHANGE;
        return ActionStatus.progressed();
    }

    private ActionStatus waitChange() {
        Optional<String> current = setting.currentValue();
        if (current.isPresent() && !current.get().equalsIgnoreCase(valueBeforeSend)) {
            cacheRecorder.run();
            if (current.get().equalsIgnoreCase(wantedValue)) return closeWith(null);
            // 切过了但还没到目标值：回到核对步骤再切一次。
            step = Step.CHECK;
            resetWait();
            return ActionStatus.progressed();
        }
        if (!syncWaitElapsed()) return ActionStatus.running();
        return closeWith(Problem.of(Problem.Kind.STUCK,
                label + " 发送配置切换后界面数值一直没变化（仍为 " + valueBeforeSend + "）"));
    }

    @Override protected String doing() {
        return "调整 " + label + " 配置为 " + wantedValue;
    }
}
