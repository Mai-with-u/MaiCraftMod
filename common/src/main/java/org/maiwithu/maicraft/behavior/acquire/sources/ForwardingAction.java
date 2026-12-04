// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.sources;

import java.util.List;

import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.ReportsUnconfirmed;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 来源的动作包装公共底：来源给取货动作再包一层、补记自己的账（单点落空、走不到的地方、认不出的界面）时用它。
 * 暂停、收尾、安全停、打断程度、说明与没能确认的交互一律照包着的那只说：包着的怎么答，这一层就怎么答。
 * 来源只改写自己要补的那几处——推进一刻的顺序，和这次失败算不算只坏在几处（FailedOnlyAtSpots 各自带）。
 */
public abstract class ForwardingAction implements Action, ReportsUnconfirmed {

    /** 包着的取货动作；转发一律问它。 */
    protected abstract Action wrapped();

    @Override public void pause() {
        wrapped().pause();
    }

    @Override public void close() {
        wrapped().close();
    }

    @Override public boolean stopSafely() {
        return wrapped().stopSafely();
    }

    @Override public boolean stoppedSafely() {
        return wrapped().stoppedSafely();
    }

    @Override public Interruptibility interruptibility() {
        return wrapped().interruptibility();
    }

    @Override public Interruptibility interruptibility(TickContext context) {
        return wrapped().interruptibility(context);
    }

    @Override public String describe() {
        return wrapped().describe();
    }

    @Override public List<String> unconfirmedFacts() {
        return wrapped() instanceof ReportsUnconfirmed reporting ? reporting.unconfirmedFacts() : List.of();
    }
}
