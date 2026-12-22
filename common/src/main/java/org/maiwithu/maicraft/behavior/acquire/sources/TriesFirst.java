// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.sources;

import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;

/** 备工具这一步只是建议：弄不来就算了，接着徒手干。 */
final class TriesFirst implements Action {
    private final Action inner;

    TriesFirst(Action inner) {
        this.inner = inner;
    }

    @Override public ActionStatus tick(TickContext context) {
        ActionStatus status = inner.tick(context);
        return status instanceof ActionStatus.Failed ? ActionStatus.done() : status;
    }

    @Override public void pause() {
        inner.pause();
    }

    @Override public void close() {
        inner.close();
    }

    @Override public Interruptibility interruptibility() {
        return inner.interruptibility();
    }

    @Override public String describe() {
        return inner.describe() + "（备不来就徒手干）";
    }
}
