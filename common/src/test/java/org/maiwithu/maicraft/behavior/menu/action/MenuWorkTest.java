// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.menu.action;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.menu.MenuContent;
import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.menu.OpenedMenu;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/** 开窗动作骨架的收场、准备档与等待计时：开不成如实失败、做成或做不下去都先关窗、同步等待上限为 40 刻。 */
class MenuWorkTest {

    /** 可编程的打开替身：要多少刻开好、开好后交出的界面可指定。 */
    private static final class ScriptedOpening implements MenuOpening {
        private final int ticksToOpen;
        private final OpenedMenu menu;
        private final List<String> events = new ArrayList<>();
        private int ticksLeft;
        boolean paused;

        ScriptedOpening(int ticksToOpen, OpenedMenu menu) {
            this.ticksToOpen = ticksToOpen;
            this.menu = menu;
            this.ticksLeft = ticksToOpen;
        }

        @Override public Optional<OpenedMenu> opened() { return Optional.ofNullable(menu); }

        @Override public ActionStatus tick(TickContext tick) {
            events.add("open");
            return --ticksLeft > 0 ? ActionStatus.running() : ActionStatus.done();
        }

        @Override public void pause() { paused = true; }
        @Override public void close() { events.add("opening-closed"); }
        @Override public String describe() { return "打开测试界面"; }
    }

    /** 记录关窗与撒手的界面替身。 */
    private static final class ScriptedMenu implements OpenedMenu {
        final List<String> events = new ArrayList<>();
        boolean abandoned;

        @Override public Optional<MenuContent.Reading> reading() { return Optional.empty(); }
        @Override public boolean busy() { return false; }
        @Override public boolean cursorEmpty() { return true; }
        @Override public SlotSnapshot cursor() { return SlotSnapshot.empty(); }
        @Override public boolean quickMove(int slotId) { return true; }
        @Override public boolean click(int slotId, int button) { return true; }
        @Override public void noteCursorTakenFrom(int slotId) {}
        @Override public Action closing() {
            return new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    events.add("closing");
                    return ActionStatus.done();
                }
                @Override public String describe() { return "关闭测试界面"; }
            };
        }
        @Override public void abandon() { abandoned = true; }
    }

    /** 可编程的准备动作替身：刻数走完报完成，或按脚本直接失败；收尾与暂停都有记录。 */
    private static final class ScriptedPreparation implements Action {
        private final Problem failsWith;
        private final List<String> events;
        private int ticksLeft;
        boolean paused;

        ScriptedPreparation(int ticksToFinish, Problem failsWith, List<String> events) {
            this.ticksLeft = ticksToFinish;
            this.failsWith = failsWith;
            this.events = events;
        }

        @Override public ActionStatus tick(TickContext tick) {
            events.add("prepare");
            if (failsWith != null) return ActionStatus.failed(failsWith);
            return --ticksLeft > 0 ? ActionStatus.running() : ActionStatus.done();
        }

        @Override public void pause() { paused = true; }
        @Override public void close() { events.add("prepare-closed"); }
        @Override public String describe() { return "腾出空手（测试）"; }
    }

    /** 按脚本回答的骨架子类：界面里的每刻弹出脚本里的一个状态，弹完一直等着。 */
    private static class ScriptedWork extends MenuWork {
        private final List<ActionStatus> script;
        final List<Boolean> elapsedAnswers = new ArrayList<>();
        OpenedMenu seenMenu;
        boolean menuOpenedCalled;
        ScriptedPreparation preparation;
        private int steps;

        ScriptedWork(MenuOpening opening, List<ActionStatus> script) {
            super(opening, "测试界面没打开");
            this.script = script;
        }

        /** 窗已开的入口：界面由别人点好交进来，直接进界面里的步骤。 */
        ScriptedWork(OpenedMenu menu, List<ActionStatus> script) {
            super(menu);
            this.script = script;
        }

        @Override protected Optional<Action> openingPreparation() {
            return preparation == null ? Optional.empty() : Optional.of(preparation);
        }

        @Override protected void menuOpened(OpenedMenu menu) {
            menuOpenedCalled = true;
            seenMenu = menu;
        }

        @Override protected ActionStatus work(TickContext tick) {
            elapsedAnswers.add(syncWaitElapsed());
            return steps < script.size() ? script.get(steps++) : ActionStatus.running();
        }

        @Override protected String doing() { return "测试界面里的活"; }
    }

    private static ActionStatus progressed() { return ActionStatus.progressed(); }

    private static boolean isProgressed(ActionStatus status) {
        return status instanceof ActionStatus.Running running && running.progressed();
    }

    private static final TickContext TICK = TickContext.of(1L, null);

    /** 走完默认（不用准备）的进窗一步：准备档放行占一刻，下一点才真正去点开。 */
    private static void passPreparation(ScriptedWork work) {
        assertTrue(isProgressed(work.tick(TICK)));
    }

    @Test
    void 打不开时如实失败并收回打开者() {
        ScriptedOpening opening = new ScriptedOpening(1, null);
        ScriptedWork work = new ScriptedWork(opening, List.of());
        passPreparation(work);
        ActionStatus status = work.tick(TICK);
        assertTrue(status instanceof ActionStatus.Failed failed
                && failed.problem().kind() == Problem.Kind.TARGET_GONE
                && failed.problem().message().equals("测试界面没打开"));
        work.close();
        assertTrue(opening.events.contains("opening-closed"));
    }

    @Test
    void 打开者没走完时跟着它的节奏走() {
        ScriptedOpening opening = new ScriptedOpening(3, new ScriptedMenu());
        ScriptedWork work = new ScriptedWork(opening, List.of());
        passPreparation(work);
        assertTrue(work.tick(TICK) instanceof ActionStatus.Running);
        assertTrue(work.tick(TICK) instanceof ActionStatus.Running);
        assertFalse(work.menuOpenedCalled);
    }

    @Test
    void 界面开好后先做开窗准备再进界面里的步骤() {
        ScriptedMenu menu = new ScriptedMenu();
        ScriptedWork work = new ScriptedWork(new ScriptedOpening(1, menu), List.of(progressed()));
        passPreparation(work);
        work.tick(TICK);
        assertTrue(work.menuOpenedCalled);
        assertEquals(menu, work.seenMenu);
    }

    @Test
    void 窗已开时第一刻就是界面里的活并经过开窗准备() {
        ScriptedMenu menu = new ScriptedMenu();
        ScriptedWork work = new ScriptedWork(menu, List.of(progressed()));
        // 不经过准备档与点开：第一点就是界面里的一刻；开窗准备照常被通知到。
        assertTrue(isProgressed(work.tick(TICK)));
        assertTrue(work.menuOpenedCalled);
        assertEquals(menu, work.seenMenu);
    }

    @Test
    void 窗已开时做成了也先关窗再报完成() {
        ScriptedMenu menu = new ScriptedMenu();
        ScriptedWork work = new ScriptedWork(menu, List.of()) {
            private boolean finished;

            @Override protected ActionStatus work(TickContext tick) {
                if (finished) return ActionStatus.running();
                finished = true;
                return closeWith(null);
            }
        };
        assertTrue(isProgressed(work.tick(TICK)));
        ActionStatus closed = work.tick(TICK);
        assertTrue(menu.events.contains("closing"));
        assertTrue(closed instanceof ActionStatus.Done);
    }

    @Test
    void 窗已开时中途撒手请游戏关一次界面() {
        ScriptedMenu menu = new ScriptedMenu();
        ScriptedWork work = new ScriptedWork(menu, List.of(progressed()));
        work.tick(TICK);
        work.close();
        assertTrue(menu.abandoned);
    }

    @Test
    void 有准备档时先做完准备再点开界面() {
        ScriptedOpening opening = new ScriptedOpening(1, new ScriptedMenu());
        ScriptedWork work = new ScriptedWork(opening, List.of());
        List<String> events = new ArrayList<>();
        work.preparation = new ScriptedPreparation(2, null, events);
        assertTrue(work.tick(TICK) instanceof ActionStatus.Running);
        // 准备做完那一刻放行，动作当场收尾；下一刻才轮到点开界面。
        assertTrue(isProgressed(work.tick(TICK)));
        assertEquals(List.of("prepare", "prepare", "prepare-closed"), events);
        assertTrue(isProgressed(work.tick(TICK)));
        assertEquals(List.of("open"), opening.events);
    }

    @Test
    void 准备做不成照实失败且不点开界面() {
        ScriptedOpening opening = new ScriptedOpening(1, new ScriptedMenu());
        ScriptedWork work = new ScriptedWork(opening, List.of());
        Problem refused = Problem.of(Problem.Kind.REFUSED_BY_GAME, "腾不出手");
        work.preparation = new ScriptedPreparation(1, refused, new ArrayList<>());
        assertTrue(work.tick(TICK) instanceof ActionStatus.Failed failed && failed.problem() == refused);
        assertTrue(opening.events.isEmpty());
    }

    @Test
    void 同步等待数满四十刻才算等超() {
        ScriptedWork work = new ScriptedWork(new ScriptedOpening(1, new ScriptedMenu()),
                List.of(progressed()));
        passPreparation(work);
        work.tick(TICK);
        // 脚本弹完后 work 一直等着，每刻计一次；第 40 次计数为假，第 41 次为真。
        for (int i = 0; i < MenuWork.SYNC_WAIT_TICKS + 1; i++) work.tick(TICK);
        assertEquals(41, work.elapsedAnswers.size());
        assertFalse(work.elapsedAnswers.get(39));
        assertTrue(work.elapsedAnswers.get(40));
    }

    @Test
    void 做成了先关窗再报完成() {
        ScriptedMenu menu = new ScriptedMenu();
        ScriptedWork work = new ScriptedWork(new ScriptedOpening(1, menu), List.of()) {
            private boolean finished;

            @Override protected ActionStatus work(TickContext tick) {
                super.work(tick);
                if (finished) return ActionStatus.running();
                finished = true;
                return closeWith(null);
            }
        };
        passPreparation(work);
        work.tick(TICK);
        assertTrue(isProgressed(work.tick(TICK)));
        ActionStatus closed = work.tick(TICK);
        assertTrue(menu.events.contains("closing"));
        assertTrue(closed instanceof ActionStatus.Done);
    }

    @Test
    void 做不下去也先关窗再按原因失败() {
        ScriptedMenu menu = new ScriptedMenu();
        Problem stuck = Problem.of(Problem.Kind.STUCK, "没等到");
        ScriptedWork work = new ScriptedWork(new ScriptedOpening(1, menu), List.of()) {
            @Override protected ActionStatus work(TickContext tick) {
                return closeWith(stuck);
            }
        };
        passPreparation(work);
        work.tick(TICK);
        assertTrue(isProgressed(work.tick(TICK)));
        ActionStatus status = work.tick(TICK);
        assertTrue(menu.events.contains("closing"));
        assertTrue(status instanceof ActionStatus.Failed failed && failed.problem() == stuck);
    }

    @Test
    void 中途撒手请游戏关一次界面() {
        ScriptedMenu menu = new ScriptedMenu();
        ScriptedWork work = new ScriptedWork(new ScriptedOpening(1, menu), List.of(progressed()));
        passPreparation(work);
        work.tick(TICK);
        work.close();
        assertTrue(menu.abandoned);
    }

    @Test
    void 界面还没开时撒手只收打开者() {
        ScriptedOpening opening = new ScriptedOpening(2, null);
        ScriptedWork work = new ScriptedWork(opening, List.of());
        passPreparation(work);
        work.tick(TICK);
        work.close();
        assertTrue(opening.events.contains("opening-closed"));
    }

    @Test
    void 准备档在跑时撒手先收准备动作再收打开者() {
        ScriptedOpening opening = new ScriptedOpening(2, null);
        ScriptedWork work = new ScriptedWork(opening, List.of());
        List<String> events = new ArrayList<>();
        work.preparation = new ScriptedPreparation(5, null, events);
        work.tick(TICK);
        work.close();
        // 撒手那一刻：跑过的准备动作先收尾，跑的过程那刻已在事件里；界面还没点开，打开者也一并收回。
        assertEquals(List.of("prepare", "prepare-closed"), events);
        assertTrue(opening.events.contains("opening-closed"));
    }

    @Test
    void 界面还没开时暂停传导给打开者() {
        ScriptedOpening opening = new ScriptedOpening(2, null);
        ScriptedWork work = new ScriptedWork(opening, List.of());
        passPreparation(work);
        work.tick(TICK);
        work.pause();
        assertTrue(opening.paused);
    }

    @Test
    void 准备档在跑时暂停传导给准备动作() {
        ScriptedWork work = new ScriptedWork(new ScriptedOpening(2, null), List.of());
        work.preparation = new ScriptedPreparation(5, null, new ArrayList<>());
        work.tick(TICK);
        work.pause();
        assertTrue(work.preparation.paused);
    }

    @Test
    void 描述说界面里正在做的事() {
        ScriptedWork work = new ScriptedWork(new ScriptedOpening(1, new ScriptedMenu()), List.of());
        passPreparation(work);
        work.tick(TICK);
        assertEquals("测试界面里的活", work.describe());
    }

    @Test
    void 各阶段的描述按子类给的说法走() {
        ScriptedOpening opening = new ScriptedOpening(1, new ScriptedMenu());
        ScriptedWork work = new ScriptedWork(opening, List.of()) {
            private int calls;

            @Override protected ActionStatus work(TickContext tick) {
                return ++calls == 1 ? closeWith(null) : ActionStatus.running();
            }

            @Override protected String preparationDoing() { return "腾出空手去开测试机"; }
            @Override protected String openingDoing() { return "走去点开测试机"; }
            @Override protected String closingDoing() { return "关上测试机的界面"; }
            @Override protected String finishedDoing() { return "测试机那边做完了"; }
        };
        work.preparation = new ScriptedPreparation(2, null, new ArrayList<>());
        // 准备没跑时说准备档的话，跑起来后说准备动作自己的话。
        assertEquals("腾出空手去开测试机", work.describe());
        assertTrue(work.tick(TICK) instanceof ActionStatus.Running);
        assertEquals("腾出空手（测试）", work.describe());
        assertTrue(isProgressed(work.tick(TICK)));
        assertEquals("走去点开测试机", work.describe());
        // 界面开好进界面里的步骤；做成喊停后先说关窗，关完再说收场。
        work.tick(TICK);
        assertEquals("测试界面里的活", work.describe());
        assertTrue(isProgressed(work.tick(TICK)));
        assertEquals("关上测试机的界面", work.describe());
        ActionStatus closed = work.tick(TICK);
        assertTrue(closed instanceof ActionStatus.Done);
        assertEquals("测试机那边做完了", work.describe());
    }
}
