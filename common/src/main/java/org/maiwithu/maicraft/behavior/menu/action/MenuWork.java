// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.menu.action;

import java.util.Objects;
import java.util.Optional;

import org.maiwithu.maicraft.behavior.menu.MenuContent;
import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.menu.OpenedMenu;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 开着一只容器界面按步骤做一件事的动作骨架：开窗前可选的准备档（如腾出空手）→ 点开界面 →
 * 界面里按子类说的步骤做 → 做成或做不下去都关上界面再收场。
 * 窗已经由别人点开时走 {@link #MenuWork(OpenedMenu)} 入口，从界面里的步骤直接开始，其余不变。
 * 发包之后必须等界面同步（@GuiSync）回传、不能连发，这条经验只在这一份里体现：
 * 同步等待上限、界面没打开、被拒与没等到怎么收场都由基类定，子类只写做哪几步、怎样算做成。
 * 收场顺序固定：子类喊停后先等游戏把界面关上，再按做成与否收场；中途撒手时界面还开着就请游戏关一次，
 * 界面没开成只收打开者。
 */
public abstract class MenuWork implements Action {

    /** 每次界面操作或同步的等待上限（刻）。F 游戏事实。 */
    public static final int SYNC_WAIT_TICKS = 40;

    private enum Stage { PREPARE, OPEN, WORK, CLOSE, DONE }

    /** 界面由这份骨架点开时才是打开者；界面已经开着（另一个构造）时为空。 */
    private final MenuOpening opening;
    /** 界面点开了却拿不到时的收场说明，例如"物质聚合器界面没打开"；界面已经开着时为空。 */
    private final String notOpenProblem;
    private Stage stage = Stage.PREPARE;
    private Action preparing;
    private OpenedMenu menu;
    private Action closing;
    /** 离上次归零又过了几刻，给同步等待计时；换步骤或刚发过一次操作就归零。 */
    private int waited;
    private Problem problem;

    protected MenuWork(MenuOpening opening, String notOpenProblem) {
        this.opening = Objects.requireNonNull(opening, "opening");
        this.notOpenProblem = Objects.requireNonNull(notOpenProblem, "notOpenProblem");
    }

    /**
     * 界面已经开着时的入口：打开者（例如任务先跑的点开阶段）已经把窗点开并拿到这份界面，
     * 这份骨架从界面里的步骤直接开始，准备档与点开阶段不经过；关窗收场与中途撒手照常由这份负责。
     */
    protected MenuWork(OpenedMenu alreadyOpen) {
        this.opening = null;
        this.notOpenProblem = null;
        this.menu = Objects.requireNonNull(alreadyOpen, "alreadyOpen");
        menuOpened(alreadyOpen);
        stage = Stage.WORK;
    }

    /** 界面开着时的一刻：做完了或做不下去了调 {@link #closeWith}；要等读数就给 running。 */
    protected abstract ActionStatus work(TickContext tick);

    /** 界面里正在做什么，给描述用。 */
    protected abstract String doing();

    /** 界面到手、还没开始做事时的一次性准备（如声明跟随服务端换页），点开与已开窗两个入口都会经过这里。 */
    protected void menuOpened(OpenedMenu menu) {
    }

    /** 开窗前的准备档：给这趟开窗前先做完的一个动作（如腾出空手再点机器），给空表示这趟不用准备。 */
    protected Optional<Action> openingPreparation() {
        return Optional.empty();
    }

    /** 准备档在面板上的说法；有准备档的子类按自己的话给，默认与界面里的活同一句。 */
    protected String preparationDoing() {
        return doing();
    }

    /** 走去点开阶段的说法；默认与界面里的活同一句。 */
    protected String openingDoing() {
        return doing();
    }

    /** 关窗阶段的说法；默认与界面里的活同一句。 */
    protected String closingDoing() {
        return doing();
    }

    /** 收场之后的说法；默认与界面里的活同一句。 */
    protected String finishedDoing() {
        return doing();
    }

    @Override public final ActionStatus tick(TickContext tick) {
        return switch (stage) {
            case PREPARE -> prepare(tick);
            case OPEN -> open(tick);
            case WORK -> work(tick);
            case CLOSE -> close(tick);
            case DONE -> problem == null ? ActionStatus.done() : ActionStatus.failed(problem);
        };
    }

    // 准备档：给得出准备动作就先把它做完（做不成照实收场），给不出就径直去点开界面。
    private ActionStatus prepare(TickContext tick) {
        if (preparing == null) {
            Optional<Action> prep = openingPreparation();
            if (prep.isEmpty()) {
                stage = Stage.OPEN;
                return ActionStatus.progressed();
            }
            preparing = prep.get();
        }
        ActionStatus status = preparing.tick(tick);
        if (status instanceof ActionStatus.Running) return status;
        preparing.close();
        preparing = null;
        if (status instanceof ActionStatus.Failed failed) return finish(failed.problem());
        stage = Stage.OPEN;
        return ActionStatus.progressed();
    }

    // 点开界面：打开没成照实收场；开好了先做子类的开窗准备，再进界面里的步骤。
    private ActionStatus open(TickContext tick) {
        ActionStatus status = opening.tick(tick);
        if (status instanceof ActionStatus.Failed failed) return finish(failed.problem());
        if (!(status instanceof ActionStatus.Done)) return status;
        OpenedMenu opened = opening.opened().orElse(null);
        if (opened == null) return finish(Problem.of(Problem.Kind.TARGET_GONE, notOpenProblem));
        menu = opened;
        menuOpened(opened);
        waited = 0;
        stage = Stage.WORK;
        return ActionStatus.progressed();
    }

    private ActionStatus close(TickContext tick) {
        if (closing == null) closing = menu.closing();
        ActionStatus status = closing.tick(tick);
        if (status instanceof ActionStatus.Running) return status;
        closing = null;
        return finish(problem);
    }

    /** 界面里的事做完（reason 为空）或做不下去了：关上界面，关完按 reason 收场。 */
    protected final ActionStatus closeWith(Problem reason) {
        problem = reason;
        stage = Stage.CLOSE;
        return ActionStatus.progressed();
    }

    private ActionStatus finish(Problem reason) {
        problem = reason;
        stage = Stage.DONE;
        return reason == null ? ActionStatus.done() : ActionStatus.failed(reason);
    }

    /** 开着的界面，给子类读槽位、发点击用。 */
    protected final OpenedMenu menu() {
        return menu;
    }

    /** 交给骨架点开界面的打开者，给子类拼描述用；窗已开、直接进工作的入口没有打开者，为空。 */
    protected final MenuOpening opening() {
        return opening;
    }

    /** 距上次归零又过了一刻；超过同步等待上限返回真，该收场了。 */
    protected final boolean syncWaitElapsed() {
        return ++waited > SYNC_WAIT_TICKS;
    }

    /** 同步等待重新计时：换步骤或刚发过一次操作时调用。 */
    protected final void resetWait() {
        waited = 0;
    }

    /** 当前累计等了几刻，给节奏不一样的等待（如先等一刻再核对、按间隔重问）用。 */
    protected final int waitedTicks() {
        return waited;
    }

    /** 容器那一侧第 index 格（按界面布局证明的顺序）的界面格号。 */
    protected static int containerSlot(MenuContent.Reading reading, int index) {
        return reading.containerSlotIds().get(index);
    }

    /** 容器那一侧第 index 格（按界面布局证明的顺序）的快照。 */
    protected static SlotSnapshot inside(MenuContent.Reading reading, int index) {
        return reading.containerSnapshots().get(index);
    }

    @Override public void pause() {
        if (stage == Stage.PREPARE) {
            // 准备档还没跑或正在跑：只停准备动作，打开者还没开始不用停。
            if (preparing != null) preparing.pause();
            return;
        }
        if (closing != null) closing.pause();
        else if (menu == null) opening.pause();
    }

    // 中途收场：准备没做完先撒手；界面还开着就请游戏关一次，不把界面留在画面上。
    @Override public void close() {
        if (preparing != null) preparing.close();
        if (closing != null) closing.close();
        if (menu != null && stage != Stage.DONE) menu.abandon();
        else if (menu == null) opening.close();
    }

    @Override public Interruptibility interruptibility() {
        // 准备档在手上时看它此刻能不能停（腾空手这类中途停会掉东西）；其余按正常干活。
        return preparing != null ? preparing.interruptibility() : Interruptibility.WORKING;
    }

    @Override public final String describe() {
        return switch (stage) {
            case PREPARE -> preparing != null ? preparing.describe() : preparationDoing();
            case OPEN -> openingDoing();
            case WORK -> doing();
            case CLOSE -> closingDoing();
            case DONE -> finishedDoing();
        };
    }
}
