// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.mekanism;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;

import org.maiwithu.maicraft.behavior.menu.ClientMenuOpening;
import org.maiwithu.maicraft.behavior.menu.MenuContent;
import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.menu.MenuTakeRound;
import org.maiwithu.maicraft.behavior.menu.OpenedMenu;
import org.maiwithu.maicraft.behavior.menu.OutputLook;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.behavior.menu.TransferRun;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 点开机器的界面，把点名的那样东西从机器槽里拿回背包：燃料格里的空桶、输出格里压着的旧货都取得出来。
 * 取法按左键拿起、放进背包那一格出点击序列，不做整堆快速移动——Mekanism 收东西的格上快速移动会把东西塞回
 * 机器内部，取物变成投料（计划见 {@link MachineTakePlan}）。
 *
 * <p>拿进背包几件按背包前后清点，机器中途把这样东西烧掉、挪走的不冒充拿到；一件都没拿成按失败收场，
 * 机器槽里没有（NOT_FOUND）与格子摆着但点出去纹丝不动（NOT_POSSIBLE_HERE）、背包放不下（INVENTORY_FULL）分开说。
 * 关上前点出去了却没能确认的那几下，一句一条写进 notes。
 */
final class MekanismMachineTake implements OutputLook {

    /** 点开以后取完、关上的总期限（刻）；到点如实收场，不在一个界面上耗死。 */
    private static final long GIVE_UP_TICKS = 20L * 30;

    private final String machine;
    private final String itemId;
    private final int asked;
    private final MenuOpening opening;
    private final Supplier<PlayerContext> contexts;
    private final List<String> notes = new ArrayList<>();
    /** 这一趟没拿成不再点的缘由：背包放不下与没有要的东西在收场时分开说。 */
    private boolean backpackFull;
    private OpenedMenu menu;
    private MenuTakeRound round;
    /** 点格子的笔共用的搬运执行；一轮里每一笔都从它出。 */
    private TransferRun run;
    /** 收场那一刻的界面读数：拿了几件按背包那一侧的差算；界面中途没了时按真实背包的差额兜底。 */
    private MenuContent.Reading lastReading;
    /** 动手那一刻背包那一侧（界面读数）与真实背包里各有几件要的；兜底差额在界面读数拿不到时用。 */
    private int menuCarriedBefore;
    private int realCarriedBefore = -1;
    /** 点开界面那一刻机器槽里有几件要的；还没读到读数为 0。 */
    private int seen;
    private int taken;
    private long waited;
    /** 收场结论只算一次：算完就记下，后面每刻都回同一条。 */
    private ActionStatus conclusion;

    /** 生产接入：打开动作在这里拼（走到够得着的地方、右键点开、认领并等同步），界面认不认得看联动登记的布局。 */
    MekanismMachineTake(PlayerServices services, String machine, BlockPos at, String itemId, int count,
            Permissions permissions) {
        this(machine, itemId, count,
                new ClientMenuOpening(at, permissions, services.menuLayouts(), services.approach(),
                        services.interactions(), services.context()),
                services.context());
    }

    /** 替身接入（离线测试）：打开动作由调用方给。 */
    MekanismMachineTake(String machine, String itemId, int count, MenuOpening opening,
            Supplier<PlayerContext> contexts) {
        this.machine = Objects.requireNonNull(machine, "machine");
        this.itemId = Objects.requireNonNull(itemId, "itemId");
        this.asked = count;
        this.opening = Objects.requireNonNull(opening, "opening");
        this.contexts = Objects.requireNonNull(contexts, "contexts");
    }

    // 点开 → 取一轮 → 关上；点开之后的总期限到了，点出去的那几下照实交回再收场。
    @Override public ActionStatus tick(TickContext tick) {
        if (conclusion != null) return conclusion;
        if (menu == null) return open(tick);
        if (++waited > GIVE_UP_TICKS) {
            round.abandonAndNote("总期限到了");
            notes.addAll(round.unconfirmedFacts());
            menu.abandon();
            return conclude(ActionStatus.failed(Problem.of(Problem.Kind.STUCK, "点开" + machine + "的界面取东西超时")));
        }
        ActionStatus status = round.tick(tick, menu.reading());
        if (status instanceof ActionStatus.Running) return status;
        notes.addAll(round.unconfirmedFacts());
        return conclude(status);
    }

    // 界面认下来：记背包起点，建一轮取货接着推；一轮只用一个搬运执行，每一笔从它出。
    private ActionStatus open(TickContext tick) {
        ActionStatus status = opening.tick(tick);
        if (!(status instanceof ActionStatus.Done)) return status;
        menu = opening.opened().orElseThrow();
        realCarriedBefore = carried();
        run = new TransferRun(menu);
        round = new MenuTakeRound(menu, List.of(new Take()), new Endings());
        return ActionStatus.progressed();
    }

    // 收场：拿成了按背包清点算完，要的没拿够写一句；一件没拿成的按失败，机器槽里没有、点不中、背包放不下分开说。
    private ActionStatus conclude(ActionStatus status) {
        if (conclusion != null) return conclusion;
        settleTaken();
        if (status instanceof ActionStatus.Failed failed) {
            conclusion = failed;
            return conclusion;
        }
        if (taken == 0) {
            conclusion = ActionStatus.failed(nothingTaken());
            return conclusion;
        }
        if (taken < asked) {
            notes.add("要拿 " + asked + " 件 " + itemId + "，机器里现成的只有 " + taken + " 件，都拿出来了");
        }
        conclusion = status;
        return conclusion;
    }

    // 一件都没拿成时的失败：格子摆着但点不中、背包放不下与界面上根本没有这样东西分开说。
    private Problem nothingTaken() {
        if (backpackFull) {
            return Problem.of(Problem.Kind.INVENTORY_FULL,
                    machine + "里有 " + itemId + "，但背包这一刻放不下，一件都没拿：先腾背包（drop、deposit）再取");
        }
        if (!notes.isEmpty()) {
            return Problem.of(Problem.Kind.NOT_POSSIBLE_HERE,
                    machine + "里有 " + itemId + " 但没能拿进背包：" + String.join("；", notes));
        }
        return Problem.of(Problem.Kind.NOT_FOUND, machine + "的界面里没有 " + itemId + "，一件都没拿");
    }

    // 拿了几件按背包前后清点：界面读数在手按背包那一侧的差算，界面中途没了的按真实背包的差额兜底。
    // 点了几下、机器槽里少了几件都不作数，进了背包才算；机器中途烧掉、挪走的不冒充拿到。
    private void settleTaken() {
        if (lastReading != null) {
            taken = Math.max(0, matchedOnPlayerSide(lastReading) - menuCarriedBefore);
        } else if (realCarriedBefore >= 0) {
            taken = Math.max(0, carried() - realCarriedBefore);
        }
    }

    // 真实背包里这样东西有几件；角色此刻不在世界里（离线）读不到按 0。
    private int carried() {
        PlayerContext current = contexts.get();
        if (current == null || current.player() == null) return 0;
        var inventory = current.player().getInventory();
        int total = 0;
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (!stack.isEmpty() && idOf(stack).equals(itemId)) total += stack.getCount();
        }
        return total;
    }

    private static String idOf(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }

    // 一轮里的那一样：怎么认、这一刻还缺几件、下一笔怎么出；机器槽的盘法在 MachineTakePlan。
    private final class Take implements MenuTakeRound.Want {

        /** 刚打开时机器那一侧装着几件要的：缺几件按它与当刻的差算。 */
        private int startTotal;

        @Override public String label() {
            return "从" + machine + "拿 " + itemId;
        }

        @Override public Predicate<SlotSnapshot> matcher() {
            return MekanismMachineTake.this.matcher();
        }

        @Override public void firstReading(MenuContent.Reading reading) {
            startTotal = matchedOnMachineSide(reading);
            menuCarriedBefore = matchedOnPlayerSide(reading);
            seen = startTotal;
            lastReading = reading;
        }

        @Override public int stillNeeded(MenuContent.Reading reading) {
            lastReading = reading;
            return asked - (startTotal - matchedOnMachineSide(reading));
        }

        // 机器槽上整堆快速移动会把东西塞回机器：这一笔不用默认的按槽盘法（会出快速移动），
        // 按左键拿起、放进背包那一格出自己的笔；背包放不下时交代缘由，这一趟放下。
        @Override public MenuTakeRound.Step next(MenuContent.Reading reading, int needed, TickContext tick) {
            lastReading = reading;
            Optional<MachineTakePlan.Stroke> stroke = MachineTakePlan.next(reading, matcher(), needed, label());
            if (stroke.isEmpty()) {
                if (matchedOnMachineSide(reading) > 0) backpackFull = true;
                return MenuTakeRound.Step.giveUp();
            }
            return new MenuTakeRound.Step.Do(MenuTakeRound.clicks(run, stroke.get().move(), stroke.get().amount()));
        }

        // 对不上账的一笔之后不再盘这一样：搬走多少按背包清点，别对着说不清的格子接着点。
        @Override public boolean settleAfterDiverge() {
            return true;
        }
    }

    private int matchedOnMachineSide(MenuContent.Reading reading) {
        int total = 0;
        for (SlotSnapshot snapshot : reading.containerSnapshots()) {
            if (!snapshot.isEmpty() && matcher().test(snapshot)) total += snapshot.count();
        }
        return total;
    }

    private int matchedOnPlayerSide(MenuContent.Reading reading) {
        int total = 0;
        for (SlotSnapshot snapshot : reading.playerSnapshots()) {
            if (!snapshot.isEmpty() && matcher().test(snapshot)) total += snapshot.count();
        }
        return total;
    }

    private Predicate<SlotSnapshot> matcher() {
        return snapshot -> !snapshot.isEmpty() && idOf(snapshot.stack()).equals(itemId);
    }

    /** 收场：机器界面不记进世界记忆（不是箱子）；关上或中途没了都照常算完，拿了几件按清点。 */
    private final class Endings implements MenuTakeRound.Endings {

        @Override public void rememberBeforeClose(Optional<MenuContent.Reading> closing) {
            // 界面中途没了：留着的读数已经过时，记账改走真实背包的差额兜底。
            MekanismMachineTake.this.lastReading = closing.orElse(null);
        }

        @Override public ActionStatus finishAfterClosed(boolean tookAnything) {
            return ActionStatus.done();
        }

        @Override public ActionStatus finishAfterMenuGone(boolean tookAnything) {
            return ActionStatus.done();
        }
    }

    @Override public int seen() {
        return seen;
    }

    @Override public int taken() {
        return taken;
    }

    @Override public List<String> notes() {
        return List.copyOf(notes);
    }

    // 搬的那一笔光标上拿着东西时停不得；别的时候照常干活。
    @Override public Interruptibility interruptibility() {
        if (menu == null) return opening.interruptibility();
        return round != null && round.unsafeToStop() ? Interruptibility.UNSAFE_TO_STOP : Interruptibility.WORKING;
    }

    // 被打断：走着、点着的先停；界面开着就请游戏关上，回来重新点开再取。
    @Override public void pause() {
        opening.pause();
        if (menu != null) menu.abandon();
    }

    @Override public void close() {
        opening.close();
        if (round != null) {
            round.close(true);
            notes.addAll(round.unconfirmedFacts());
        } else if (menu != null) {
            menu.abandon();
        }
        settleTaken();
    }

    @Override public String describe() {
        return menu == null ? opening.describe() : "从" + machine + "的界面拿 " + itemId + " ×" + asked;
    }
}
