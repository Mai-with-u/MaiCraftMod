// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.sources;

import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.behavior.acquire.mining.FailedRoutes;

/** 记路线失败的壳：楼梯收场只剩"营地里走不到家外能站的天然地面"这类路线级 NOT_FOUND 时记下这一片。 */
final class NotesRouteFailure implements Action {
    private final Action inner;
    private final WorldPosition here;
    private final FailedRoutes failedRoutes;

    NotesRouteFailure(Action inner, WorldPosition here, FailedRoutes failedRoutes) {
        this.inner = inner;
        this.here = here;
        this.failedRoutes = failedRoutes;
    }

    @Override public ActionStatus tick(TickContext context) {
        ActionStatus status = inner.tick(context);
        if (status instanceof ActionStatus.Failed failed
                && failed.problem().kind() == Problem.Kind.NOT_FOUND
                && failed.problem().message().contains("家外能站的天然地面")) {
            failedRoutes.note(here.dimension(), here.x(), here.z());
        }
        return status;
    }

    @Override public void pause() { inner.pause(); }
    @Override public void close() { inner.close(); }
    @Override public Interruptibility interruptibility() { return inner.interruptibility(); }
    @Override public String describe() { return inner.describe(); }
}
