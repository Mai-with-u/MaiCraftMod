// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.sources;

import org.maiwithu.maicraft.behavior.acquire.cook.WorkstationRecipe;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 点名要做的配方（obtain 的 recipe 参数）的一整串：照着做，做不成时结论句点名是这条配方没做成——
 * 硬选择下没有备选，失败要让人一眼看出是点名的那条缺料或走不通，不是引擎自己挑错了路。
 * 结论句只加前缀不吞原因：缺哪几样、为什么弄不来，都在原来的那句里。
 */
final class HonorsNamedRecipe implements Action {

    private final WorkstationRecipe recipe;
    private final Action inner;

    HonorsNamedRecipe(WorkstationRecipe recipe, Action inner) {
        this.recipe = recipe;
        this.inner = inner;
    }

    @Override public ActionStatus tick(TickContext context) {
        ActionStatus status = inner.tick(context);
        if (status instanceof ActionStatus.Failed failed) {
            return ActionStatus.failed(Problem.of(failed.problem().kind(),
                    "点名要做的配方 " + recipe.id() + " 没做成：" + failed.problem().headline(),
                    failed.problem().suggestion()));
        }
        return status;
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
        return inner.describe() + "（点名配方 " + recipe.id() + "）";
    }
}
