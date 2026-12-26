// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.ae2;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.StepwiseActions;
import org.maiwithu.maicraft.behavior.menu.MenuContent;
import org.maiwithu.maicraft.behavior.menu.take.MenuTakeRound;
import org.maiwithu.maicraft.behavior.menu.take.MenuTakeRun;
import org.maiwithu.maicraft.behavior.menu.OpenedMenu;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TaskRecords;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 从终端取货的生产实现：走到 ME 终端跟前、点在面板上打开 → 等网络读数同步 → 逐笔取进背包 → 关上；
 * 现货不够、网络里有样板时在终端里下单补缺口，开工后重新打开终端站在跟前等成品进网络。
 *
 * <p>打开与核对走 {@link TerminalSync}（走到、点开、核对是这台、等网络读数同步），核对过了就建一轮
 * 共用的取货一轮，这里只给差异点：这一刻下一笔怎么出怎么发、下单插页与重开的交接、收场前把光标放好
 * （放不进背包放回网络）、关箱前记下网络存货，都在 {@link TakeMoves} 与会话里。
 * 拿走多少最终以引擎在动作结束后按身上的重新清点为准。收场时光标上还有东西，先放回背包
 * （背包放不下就放回网络）再关界面，不留给关界面的流程去还——背包满了它会把东西丢在地上。
 * 下单没成或等不到成品：就算已经取到一些也按失败交回，让引擎划掉这条路，不再回来白跑。
 */
public final class MenuTerminalTakes implements TerminalTakes {

    private final Ae2Compat compat;
    private final PlayerServices services;
    /** 认终端、到终端跟前：和存东西共用一套认法。 */
    private final NearbyTerminals terminals;

    public MenuTerminalTakes(Ae2Compat compat, PlayerServices services, SeenNetworkStock seen,
            Supplier<Instant> clock) {
        this.compat = Objects.requireNonNull(compat, "compat");
        this.services = Objects.requireNonNull(services, "services");
        this.terminals = new NearbyTerminals(compat, services, seen, clock);
    }

    @Override public Optional<Action> take(Ae2Terminals.Terminal terminal, String dimension, ItemRequest request,
            Permissions permissions, TaskRecords records) {
        return Optional.of(new TakeAction(terminals.placed(terminal, dimension, permissions), request, false, records,
                true));
    }

    @Override public Optional<Action> takeWireless(String terminalItemId, ItemRequest request, TaskRecords records) {
        return Optional.of(new TakeAction(terminals.wireless(terminalItemId), request, false, records, true));
    }

    // 先在访问点跟前把终端绑上，再拿出它取货：绑定做成了接着取，做砸了整串按绑定那一步的原因失败。
    @Override public Optional<Action> pairAndTake(Ae2Terminals.AccessPoint point, String terminalItemId,
            ItemRequest request, Permissions permissions, TaskRecords records) {
        WirelessBinding binding = new WirelessBinding(compat, services, point, terminalItemId, permissions);
        TakeAction take = new TakeAction(terminals.wireless(terminalItemId), request, false, records, true);
        return Optional.of(new StepwiseActions(
                "先把身上的" + terminalItemId + "绑到 " + point.describe() + "，再从 ME 网络取"
                        + request.wanted().describe(),
                binding, take));
    }

    @Override public Optional<Action> takeWirelessNow(String terminalItemId, ItemRequest request) {
        return Optional.of(new TakeAction(terminals.wireless(terminalItemId), request, false, null, false));
    }

    @Override public Optional<Action> lookWireless(String terminalItemId, ItemRequest request) {
        return Optional.of(new TakeAction(terminals.wireless(terminalItemId), request, true, null, false));
    }

    /** 离线测试用：直接拿构造好的终端会话驱动整条取货与下单换窗流程。 */
    Action takeForSession(TakeSession session, boolean lookOnly, TaskRecords records, boolean allowCrafting) {
        return new TakeAction(session, lookOnly, records, allowCrafting);
    }

    /** 从终端取货的动作：点开并等同步 → 一轮取货（逐笔取、下单插页、放好光标、关上都在里面），跨刻推进。 */
    private final class TakeAction extends MenuTakeRun {

        /**
         * 一次取货的总期限（刻）：走到点开加上逐笔取，到点如实收场，不在一台终端上耗死。
         * 要比拿东西任务层「多久没新进展算卡住」的闸短：到点这里先交回带定位的超时结论，引擎好划掉这条路换别家；
         * 要是长过任务层的闸，内层永远输给判卡，失败只落得一句没有定位的「推进了 N 刻都没有新进展」。
         */
        private static final long GIVE_UP_TICKS = 20L * 40;

        /**
         * 走路段的位置停滞判断（刻）：界面还没开成、脚下格子连着这么多刻没挪过，就当这一段走到不了终端，
         * 提前按「到不了」收场，不把总期限整段耗在路上。取值与长途出行的半截路止损同档（30 秒容忍），
         * 跨区块、涉水、绕宽障碍都留足推进时间（实机泅渡过河，走路段耗满 78 秒才被任务层按没有新进展收掉）。
         * 类别：玩家常识（卡在原地半分钟一步没挪，人自己也会当这条路走不通，换路或回头）。
         */
        private static final long WALK_STALL_TICKS = 20L * 30;

        /** 三段共用的会话上下文：此刻开着的界面、搬运执行、搬运结算与「要什么」。 */
        private final TakeSession session;
        /** 「打开与核对」：走到、点开、等网络读数同步；重开后再来一遍。 */
        private final TerminalSync sync;
        /** 「下单等成品」：现货不够在终端里下单，站在跟前等成品进网络。 */
        private final WaitsForCraft craft;
        /** 终端取货的差异点：下一笔怎么出怎么发、收场前放光标。 */
        private final TakeMoves moves;
        /** 重开前的没能确认记账，跟着会话走，别跟着被丢掉的一轮丢掉。 */
        private final List<String> carriedNotes = new ArrayList<>();
        /** 站在终端前等成品时被生存需求打断过：回来先重新打开终端接着等，不当成取完了。 */
        private boolean reopenAfterPause;
        /** 交接重开做完了：外层丢掉旧的一轮，重新走打开与核对。 */
        private boolean restarted;
        /** 重开前正在逐刻关闭的旧界面动作：没关完前绝不提前启动新一轮打开，防止新旧界面的关闭回落与点击互相撞车。 */
        private Action closingForReopen;
        /** 走路段停滞观察：上一次报到的脚下格子与同一格上已连着的刻数。 */
        private BlockPos lastFeetCell;
        private long stationaryTicks;

        /**
         * @param lookOnly 只看一眼，什么都不拿
         * @param records  发起任务的记账口，下单的结论记成 attempts；没有为 null
         */
        TakeAction(TerminalAccess access, ItemRequest request, boolean lookOnly, TaskRecords records,
                boolean allowCrafting) {
            this(new TakeSession(access, compat, services, request), lookOnly, records, allowCrafting);
        }

        TakeAction(TakeSession session, boolean lookOnly, TaskRecords records, boolean allowCrafting) {
            this.session = session;
            this.sync = TerminalSync.waitingForStock(session);
            this.craft = new WaitsForCraft(compat, session, records);
            this.moves = new TakeMoves(session, craft, lookOnly, allowCrafting);
        }

        // 打开与核对：若有重开前挂着的旧窗关闭动作，先逐刻把它关完再走到、点开、等同步，绝不抢在新开前面撞车。
        // 核对里发现开错了、没连上、存货一直没同步：照常收场（记存货、放光标、关界面）。
        // 界面还没开成而脚下格子连着多刻没挪（多半是走去终端的路停滞了）：当走到不了，提前带原因收场。
        @Override protected Opening openSegment(TickContext tick) {
            if (closingForReopen != null) {
                ActionStatus closeStatus = closingForReopen.tick(tick);
                if (closeStatus instanceof ActionStatus.Running) {
                    return new Opening.Proceed(closeStatus);
                }
                closingForReopen.close();
                closingForReopen = null;
                if (closeStatus instanceof ActionStatus.Failed failed) {
                    moves.stashReason(failed.problem());
                    return new Opening.Finish(result());
                }
                return new Opening.Proceed(ActionStatus.progressed());
            }
            if (stalledOnTheWay(tick)) {
                moves.stashReason(Problem.of(Problem.Kind.UNREACHABLE,
                        "到不了 " + session.access().describe() + "（位置停滞：在 " + lastFeetCell.toShortString()
                                + " 连着 " + WALK_STALL_TICKS + " 刻没挪步）", null));
                return new Opening.Finish(result());
            }
            TerminalTurn turn = sync.proceed(tick);
            if (turn instanceof TerminalTurn.Stay(ActionStatus status)) return new Opening.Proceed(status);
            if (turn instanceof TerminalTurn.Synced) return new Opening.MenuReady(session.menu());
            if (turn instanceof TerminalTurn.WrapUp(Problem reason, boolean evenIfTaken)) {
                // 就算已经取到一些也按失败交回的口径留给下单那边；打开与核对阶段的失败照常收场。
                moves.failedAtOpen(reason);
                return new Opening.MenuReady(session.menu());
            }
            if (turn instanceof TerminalTurn.FinishNow(Problem reason)) {
                // 界面刚打开就被关上了：不用放光标、不用关，直接收场。
                moves.stashReason(reason);
                return new Opening.Finish(result());
            }
            // 打开与核对不会走到下单与重开；照常推进。
            return new Opening.Proceed(ActionStatus.progressed());
        }

        // 界面还没开成时的位置停滞观察：脚下的格子挪了就重数；同一格连着满停滞线了报真。
        // 角色不在世界里读不到脚下的格子时从头看。界面开进一轮后这里不再被走到，站在终端前干活不会误判。
        private boolean stalledOnTheWay(TickContext tick) {
            PlayerContext player = tick.player();
            BlockPos feet = player == null ? null : player.feetCell();
            if (feet == null || !feet.equals(lastFeetCell)) {
                lastFeetCell = feet;
                stationaryTicks = 0;
                return false;
            }
            return ++stationaryTicks >= WALK_STALL_TICKS;
        }

        @Override protected MenuTakeRound newRound(OpenedMenu opened) {
            return new MenuTakeRound(opened, List.of(new TakeWant()), new RoundEndings());
        }

        @Override protected Optional<MenuContent.Reading> currentReading() {
            return session.reading();
        }

        // 下了单（或在等之前下的单）时，下单那几页与等成品另有期限，总期限跟着放宽。
        @Override protected long limitTicks() {
            return craft.involved()
                    ? GIVE_UP_TICKS + CraftOrdering.MOST_TICKS + CraftWait.TOTAL_TICKS : GIVE_UP_TICKS;
        }

        // 总期限到了：还没在收场路上的就地收场（不再盘下一笔，照常放光标、关界面、出结论）；
        // 界面还没点开的直接按超时收场；已经在收场路上的照原样走完。
        @Override protected ActionStatus onTimeout(TickContext tick) {
            Problem timeout = Problem.of(Problem.Kind.STUCK,
                    "从 " + session.access().describe() + " 取货超时", null);
            if (round != null && !round.atClosing()) {
                moves.stashReason(timeout);
                return round.wrapUp("总期限到了");
            }
            if (round == null && session.menu() != null) {
                moves.failedAtOpen(timeout);
                round = newRound(session.menu());
                return ActionStatus.progressed();
            }
            if (round == null) {
                // 界面还没点开就到期限（多半整段路都没走到）：超时原因记下再收场，
                // 引擎才能带着「这台为什么没取成」换路，而不是把这一趟当白跑一笔带过。
                moves.stashReason(timeout);
                return result();
            }
            return roundReturned(round.tick(tick, session.reading()));
        }

        // 一轮取货返回后先问一句是不是交接重开了——是就丢掉旧的一轮，重新走打开与核对，不算取完。
        @Override protected ActionStatus roundReturned(ActionStatus status) {
            if (status instanceof ActionStatus.Running) return status;
            if (restarted) {
                carriedNotes.addAll(round.unconfirmedFacts());
                discardRound();
                restarted = false;
                return ActionStatus.progressed();
            }
            return status;
        }

        // 关掉此刻的终端重新打开：下单开工了（或等成品被打断回来），先取出完整关窗动作待逐刻关完再打开，账跟着会话走。
        private void reopen() {
            if (closingForReopen != null) {
                closingForReopen.close();
            }
            closingForReopen = session.startReopenClosing().orElse(null);
            sync.resetCounters();
            moves.resetCounters();
            // 重开是新一轮走到与点开：停滞观察从头看。
            lastFeetCell = null;
            stationaryTicks = 0;
        }

        // 等成品时被打断过（饿了去吃、天黑去睡）：界面已经关了，作业留在网络里接着做。回来重新走到终端前打开，
        // 接着等同一单——等过的时间照算、不重复下单；打断前还没确认的那一下如实记下，不再等它。
        @Override protected ActionStatus resumeFromPause() {
            if (!reopenAfterPause) return null;
            reopenAfterPause = false;
            if (round != null) carriedNotes.addAll(round.unconfirmedFacts());
            discardRound();
            reopen();
            return ActionStatus.progressed();
        }

        @Override protected void pauseOpening() {
            if (closingForReopen != null) {
                closingForReopen.pause();
            }
            session.opening().pause();
        }

        // 被生存需求打断：站在终端前等成品时打断的，回来接着等（记下交接，回来重开）；取现货时打断的就此收场，
        // 界面关上，取到多少由引擎清点。
        @Override protected void pausing() {
            if (round != null && !round.done() && moves.betweenActions()) {
                reopenAfterPause = true;
                round.abandonQuietly();
            }
            pauseOpening();
            session.abandonMenu();
        }

        @Override protected void closeOpening() {
            if (closingForReopen != null) {
                closingForReopen.close();
                closingForReopen = null;
            }
            session.opening().close();
        }

        // 此刻能不能被生存需求打断：光标收放还在等游戏确认时停不得（外壳另看手上的取货一笔）；
        // 站在终端前等网络做成品是两件事之间的空当，饿了吃一口、天黑去睡都能插进来，作业留在网络里接着做；其余是正常干活。
        @Override protected boolean extraUnsafeToStop() {
            return moves.unsafeToStop();
        }

        @Override protected Interruptibility whenIdle() {
            return round != null && moves.betweenActions() ? Interruptibility.BETWEEN_ACTIONS : Interruptibility.WORKING;
        }

        // 收场：取到了就算做完（数量由引擎清点）；一件都没取到就按收场原因失败，让引擎换别的路。
        // 下单没成、等不到成品的，取到了也按失败交回（引擎照样按身上清点记下取到的）。
        private ActionStatus result() {
            Problem reason = moves.wrapReason();
            if (reason == null || (session.confirmedTotal() > 0 && !moves.failEvenIfTaken())) {
                return ActionStatus.done();
            }
            List<String> facts = new ArrayList<>(carriedNotes);
            if (round != null) facts.addAll(round.unconfirmedFacts());
            facts.addAll(moves.notes());
            String unconfirmed = facts.isEmpty() ? "" : "；没能确认的：" + String.join("；", facts);
            return ActionStatus.failed(Problem.of(reason.kind(), reason.message() + unconfirmed,
                    reason.suggestion()));
        }

        @Override public String describe() {
            String doing = "从 " + session.access().describe() + " 取" + session.request().wanted().describe();
            return craft.waiting() ? doing + "，" + craft.waitingText() : doing;
        }

        /** 要货单里的一样：整个会话就要这一样，缺几件按身上确认过的算，下一笔的盘法与发法在逐笔搬里。 */
        private final class TakeWant implements MenuTakeRound.Want {

            @Override public String label() {
                return "从 " + session.access().describe() + " 取" + session.request().wanted().describe();
            }

            @Override public Predicate<SlotSnapshot> matcher() {
                return snapshot -> !snapshot.isEmpty() && session.wanted(snapshot.stack());
            }

            // 缺几件按身上确认过的算：每笔都等游戏确认过才记账，与读数当刻对不对得上无关。
            @Override public int stillNeeded(MenuContent.Reading reading) {
                return session.request().count() - session.confirmedTotal();
            }

            @Override public MenuTakeRound.Step next(MenuContent.Reading reading, int needed, TickContext tick) {
                return moves.next(reading, tick);
            }

            // 对不上账的一笔之后不再接着盘：搬走多少说不清，交给引擎按身上的清点。
            @Override public boolean settleAfterDiverge() {
                return true;
            }
        }

        /** 一轮取货的收场：关界面前记下网络存货、放好光标；下单开工了就不关界面，交接给外层重开。 */
        private final class RoundEndings implements MenuTakeRound.Endings {

            // 关箱前把这台终端此刻的网络存货记下：下次报价用。界面已经没了时这里拿不到读数，记不下就算了。
            @Override public void rememberBeforeClose(Optional<MenuContent.Reading> lastReading) {
                session.rememberStockNow();
            }

            // 关界面前放好光标：放进背包，装不下放回网络。
            @Override public ActionStatus beforeClose(TickContext tick, MenuContent.Reading reading) {
                return moves.beforeClose(tick);
            }

            // 下单开工了要关掉重开再等成品：交接（关掉此刻的界面、计数清零）在这里做好，这一轮不记不关直接交回。
            @Override public boolean finishWithoutClosing() {
                if (!moves.reopenRequested()) return false;
                reopen();
                restarted = true;
                return true;
            }

            @Override public ActionStatus finishAfterClosed(boolean tookAnything) {
                return result();
            }

            // 界面中途没了：还没拿够或正在下单途中绝不静默返回完成，补记失败原因并兜底请游戏关掉残窗。
            @Override public ActionStatus finishAfterMenuGone(boolean tookAnything) {
                boolean stillNeedsMore = session.confirmedTotal() < session.request().count();
                moves.menuGoneUnexpectedly(stillNeedsMore);
                session.abandonMenu();
                return result();
            }
        }
    }
}
