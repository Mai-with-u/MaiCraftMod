// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.inventory.hands;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import net.minecraft.world.entity.player.Player;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import org.maiwithu.maicraft.game.menu.MenuActions;
import org.maiwithu.maicraft.game.interaction.PendingInteraction;
import org.maiwithu.maicraft.game.menu.PendingMenuAction;
import org.maiwithu.maicraft.game.menu.VanillaHotbar;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.ItemMatch;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 换到主手执行接口的读取实现：把身上指定的一种物品换到主手，像真人一样分步做——
 * 主背包里的经背包界面换到快捷栏再关上界面，副手的经原生的副手交换换到当前选中的快捷栏，
 * 最后选中那一格。每一步都等游戏确认了才走下一步，不冒进。
 */
public final class ClientMovesToMainhand implements MovesToMainhand {

    /** 等一步确认的期限；到点按没能确认收场，不盲目重做。 */
    private static final int STEP_TIMEOUT_TICKS = 60;

    private final Supplier<PlayerContext> contexts;

    public ClientMovesToMainhand(Supplier<PlayerContext> contexts) {
        this.contexts = Objects.requireNonNull(contexts);
    }

    @Override
    public Optional<Action> moveToMainhand(String itemId) {
        return actionToMainhand(itemId);
    }

    @Override
    public Optional<Action> moveSlotToMainhand(int sourceSlot, String what) {
        return actionToMainhandFrom(sourceSlot, what);
    }

    /** 这件东西在不在身上（任意格，含副手与盔甲）。 */
    public boolean carried(String itemId) {
        PlayerContext context = contexts.get();
        return context != null && findItem(context.player(), itemId) != NOT_CARRIED;
    }

    /**
     * 把这件东西弄到主手的动作，不挤掉手里拿着的：在快捷栏就按数字键选中它；在副手经原生副手交换；在主背包就开背包把它
     * 换进快捷栏的空格（没有空格换进放零碎东西的那格，按 {@link HotbarSwapTarget#forHand} 挑），关上背包再按数字键选中
     * 那一格——手里的剑、镐留在原来那格。打架换武器、拿无线终端存东西、拿床去放都是这一套：存完一趟东西剑还在快捷栏，
     * 接着打猎按数字键就切回来，不会贴着鱼拿着终端一下一下敲。
     * 已经在手上、身上没有、穿在盔甲格里（那是穿卸装备的事）时如实给空。
     */
    public Optional<Action> actionToMainhand(String itemId) {
        PlayerContext context = contexts.get();
        if (context == null || context.player() == null) return Optional.empty();
        int source = findItem(context.player(), itemId);
        // 身上没有这件东西：接口如实给空，缺的自己去拿是拿到物品模型的事。
        if (source == ALREADY_SELECTED || source == NOT_CARRIED) return Optional.empty();
        // 穿在身上的（盔甲格）不是这里换的：那是穿卸装备的事，如实给空不冒充换得了。
        if (source >= 36 && source <= 39) return Optional.empty();
        return Optional.of(keepingHeld(context.player().getInventory(), source, "把 " + itemId + " 换到主手"));
    }

    /**
     * 把背包或副手指定那一格（主背包与快捷栏 0~35，或副手 40）上的东西弄到主手：同种的东西有好几件时拿的就是这一格的那件；
     * 主背包里的同样换进快捷栏的空格再选中，副手上的走原生副手交换，不挤掉手里拿着的。
     * 那一格已经是选中的快捷栏格时给空（不用换）；格号不在允许范围或那一格空着时也给空。
     */
    public Optional<Action> actionToMainhandFrom(int sourceSlot, String what) {
        PlayerContext context = contexts.get();
        if (context == null || context.player() == null) {
            return Optional.empty();
        }
        boolean valid = (sourceSlot >= 0 && sourceSlot <= LAST_MAIN_SLOT) || sourceSlot == 40;
        if (!valid) {
            return Optional.empty();
        }
        var inventory = context.player().getInventory();
        if (sourceSlot >= inventory.getContainerSize() || sourceSlot == inventory.selected
                || inventory.getItem(sourceSlot).isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(keepingHeld(inventory, sourceSlot, what));
    }

    // 快捷栏的按数字键、副手的原生交换，都不开背包；主背包的换进快捷栏空格（或零碎格）后再选中那一格。
    private MoveAction keepingHeld(Inventory inventory, int source, String what) {
        if (source < FIRST_MAIN_SLOT || source > LAST_MAIN_SLOT) return new MoveAction(what, source);
        int target = planSwapTarget(inventory);
        return new MoveAction(what + "（换进快捷栏第 " + target + " 格）", source, target, true);
    }

    // 主背包里的一件换到快捷栏哪一格：按 HotbarSwapTarget 挑空格或零碎格，不挤掉手里拿着的。
    // 纯判断，离线可测：船这类不可堆叠、无工具属性的大件也走同一条挑格，没有按物品种类另设的门槛。
    static int planSwapTarget(Inventory inventory) {
        return HotbarSwapTarget.forHand(HotbarSwapTarget.hotbar(inventory.items),
                VanillaHotbar.swapTarget(inventory.selected));
    }

    /**
     * 卡住从头再打算时，要搬的东西此刻在身上哪一格（快捷栏、主背包或副手）；身上没有、或只在盔甲格里为 null。
     * 收主手进背包要搬的是"空气"（和主背包一个空格交换）：重找的是主背包里还空着的一格，不去快捷栏找空格。
     */
    static Integer relocate(Inventory inventory, Item item) {
        if (item == null) return null;
        if (item == Items.AIR) {
            for (int scan = FIRST_MAIN_SLOT; scan <= LAST_MAIN_SLOT; scan++) {
                if (inventory.getItem(scan).isEmpty()) return scan;
            }
            return null;
        }
        for (int scan = 0; scan <= LAST_MAIN_SLOT; scan++) {
            if (inventory.getItem(scan).is(item)) return scan;
        }
        return inventory.getItem(40).is(item) ? 40 : null;
    }

    /**
     * 卡住从头再打算、东西还在主背包时换到快捷栏哪一格：原本就是挑格换到手上的（不挤掉手里拿着的）按此刻背包重挑；
     * 调用方指定的格（垫料挪到第几格）照旧，"换到选中那一格"（-1）也照旧——改成别的格又不选中，东西就到不了手上。
     */
    static int restartTarget(int current, boolean selectAfter, Inventory inventory) {
        return selectAfter ? planSwapTarget(inventory) : current;
    }

    /**
     * 腾出空手：主手已空就给一个立刻做完的选中（选中的还是这一格）；不然像真人滚一下滚轮切到空着的快捷栏格，
     * 经原生选中、等服务端确认；快捷栏没有空格就把主手的东西收进背包；背包也满了给空。
     */
    @Override
    public Optional<Action> emptyMainhand() {
        PlayerContext context = contexts.get();
        if (context == null || context.player() == null) return Optional.empty();
        var inventory = context.player().getInventory();
        if (inventory.getItem(inventory.selected).isEmpty()) {
            return Optional.of(new HotbarSelection(inventory.selected));
        }
        for (int slot = 0; slot < Inventory.getSelectionSize(); slot++) {
            if (inventory.getItem(slot).isEmpty()) return Optional.of(new HotbarSelection(slot));
        }
        return stowMainhand();
    }

    /**
     * 主手拿着物品右键方块容器遭遇游戏拒绝时，按玩家常识切到空手或非工具格重试一次：
     * 主手本来就空着时返回空不再徒劳重试；先找快捷栏空位或主背包空位腾出空手，
     * 全满且当前主手拿着工具或可损耗物品时，退而切到快捷栏第一格普通非工具物品。
     */
    @Override
    public Optional<Action> clearHeldForOpen() {
        PlayerContext context = contexts.get();
        if (context == null || context.player() == null) return Optional.empty();
        var inventory = context.player().getInventory();
        int selected = inventory.selected;
        if (selected < 0 || selected >= Inventory.getSelectionSize()) return Optional.empty();
        if (inventory.getItem(selected).isEmpty()) return Optional.empty();
        for (int slot = 0; slot < Inventory.getSelectionSize(); slot++) {
            if (inventory.getItem(slot).isEmpty()) return Optional.of(new HotbarSelection(slot));
        }
        Optional<Action> stowed = stowMainhand();
        if (stowed.isPresent()) return stowed;
        int nonTool = fallbackNonToolHotbarSlot(inventory.items, selected);
        return nonTool >= 0 ? Optional.of(new HotbarSelection(nonTool)) : Optional.empty();
    }

    /**
     * 快捷栏与背包全满时的纯判断：当前主手拿着工具或可损耗物品时，挑快捷栏里第一格非工具普通物品；
     * 主手本就不是工具或找不到非工具格时返回 -1。
     */
    static int fallbackNonToolHotbarSlot(List<ItemStack> items, int selected) {
        int limit = Math.min(Inventory.getSelectionSize(), items.size());
        if (selected < 0 || selected >= limit) return -1;
        ItemStack held = items.get(selected);
        if (held.isEmpty() || !isToolLike(held)) return -1;
        for (int slot = 0; slot < limit; slot++) {
            if (slot == selected) continue;
            ItemStack candidate = items.get(slot);
            if (!candidate.isEmpty() && !isToolLike(candidate)) return slot;
        }
        return -1;
    }

    // 工具或可损耗物品判断：只认原版 TOOL 组件与可损耗属性，不写死任何具体物品 ID。
    private static boolean isToolLike(ItemStack stack) {
        return stack.has(DataComponents.TOOL) || stack.isDamageableItem();
    }

    /**
     * 把主手（选中的快捷栏格）上的东西收进主背包的一个空格，腾出空手：开背包界面，用原生交换把它换进那个空格，
     * 再关上界面。主背包也没有空格时给空，腾地方是另一件事。
     */
    public Optional<Action> stowMainhand() {
        PlayerContext context = contexts.get();
        if (context == null || context.player() == null) return Optional.empty();
        var inventory = context.player().getInventory();
        for (int slot = FIRST_MAIN_SLOT; slot <= LAST_MAIN_SLOT; slot++) {
            if (inventory.getItem(slot).isEmpty()) {
                // 和空格交换：主手那件进背包，选中的那一格变空，选中不用改。
                return Optional.of(new MoveAction("把主手的东西收进背包", slot));
            }
        }
        return Optional.empty();
    }

    /**
     * 把主背包这一格换到快捷栏指定的那一格：开背包界面、原生交换、关上界面，不改选中——
     * 走路要垫方块时由寻路引擎自己选那一格。格号不在主背包或快捷栏范围时给空。
     */
    public Optional<Action> actionToHotbar(int sourceSlot, int hotbarSlot, String what) {
        if (sourceSlot < FIRST_MAIN_SLOT || sourceSlot > LAST_MAIN_SLOT || hotbarSlot < 0 || hotbarSlot > 8) {
            return Optional.empty();
        }
        return Optional.of(new MoveAction(what, sourceSlot, hotbarSlot));
    }

    /** 副手换到主手时传给原生副手交换的快捷栏目标格（0..8，绝不能把副手格号 40 原样传进去）。 */
    static int offhandSwapTarget(int selectedHotbar) {
        return VanillaHotbar.swapTarget(selectedHotbar);
    }

    /** 主背包的格号范围（快捷栏之外、盔甲格之前）。 */
    private static final int FIRST_MAIN_SLOT = 9;
    private static final int LAST_MAIN_SLOT = 35;

    /** 找东西在身上的哪个格：主背包 9..35、副手、或已经在选中的快捷栏格。 */
    static final int NOT_CARRIED = -1;
    static final int ALREADY_SELECTED = -2;

    static int findItem(Player player, String itemId) {
        return player == null ? NOT_CARRIED : findInInventory(player.getInventory(), itemId);
    }

    /**
     * 在角色背包里按具体物品 ID 或 #标签 找所在格：先看当前选中的快捷栏格，再扫快捷栏与主背包（0..35），
     * 接着看副手（40），最后才看护甲格（36..39）——既保留 {@link #carried} 覆盖全身（含副手与护甲）的语义，
     * 又防止穿在身上的护甲遮蔽副手或背包里真正能换到主手的那件。
     */
    static int findInInventory(Inventory inventory, String itemOrTag) {
        if (inventory == null || itemOrTag == null || itemOrTag.isEmpty()) return NOT_CARRIED;
        int size = inventory.getContainerSize();
        int selected = inventory.selected;
        if (selected >= 0 && selected <= 8 && selected < size
                && matchesItemOrTag(inventory.getItem(selected), itemOrTag)) {
            return ALREADY_SELECTED;
        }
        int mainLimit = Math.min(LAST_MAIN_SLOT, size - 1);
        for (int slot = 0; slot <= mainLimit; slot++) {
            if (slot == selected) continue;
            if (matchesItemOrTag(inventory.getItem(slot), itemOrTag)) return slot;
        }
        if (size > 40 && matchesItemOrTag(inventory.getItem(40), itemOrTag)) {
            return 40;
        }
        int armorLimit = Math.min(39, size - 1);
        for (int slot = 36; slot <= armorLimit; slot++) {
            if (matchesItemOrTag(inventory.getItem(slot), itemOrTag)) return slot;
        }
        return NOT_CARRIED;
    }

    // 同时支持精确物品 ID（如 ae2:certus_quartz_crystal）与配方 #标签（如 #c:gems/certus_quartz）。
    static boolean matchesItemOrTag(ItemStack stack, String itemOrTag) {
        return ItemMatch.matches(stack, itemOrTag);
    }

    /** 换手动作：界面搬运 → 关界面 → 副手交换 → 选中，逐刻推进；收进背包也走前两步加一次选中核对。 */
    // 主背包（第 9 到 35 格）里这种东西在哪一格；没有为 -1。
    private static int mainSlotOf(Inventory inventory, Item item) {
        for (int slot = 9; slot <= 35; slot++) {
            if (inventory.getItem(slot).is(item)) return slot;
        }
        return -1;
    }

    private final class MoveAction implements Action {
        /** 这次搬的是什么，给日志与描述的一句话。 */
        private final String what;
        /** 身上那件东西现在的格号；副手是 40，随搬运推进更新。 */
        private int slot;
        /** 换到快捷栏的哪一格；-1 表示选中的那一格，换完还要选中它（换到主手）。 */
        private int hotbarTarget;
        /** 换到指定那一格后还要按数字键选中它（打架换武器：换进空格再选中，不挤掉手里的）。 */
        private final boolean selectAfter;
        private Stage stage;
        private PendingMenuAction menuPending;
        private PendingInteraction selectPending;
        private Problem failure;
        /** 要搬的是哪种东西：换的时候对不上，按它现在在哪一格再换一次。 */
        private final Item item;
        private boolean retried;
        /** 这一刻卡在提交前多久：开不出界面、轮不到出手这类没有确认可等的等待，从卡住那刻起算。 */
        private long stalledSince = Long.MIN_VALUE;
        /** 已经从头再打算过几次；次次都卡死就以卡在哪的原因收场。 */
        private int restarts;

        MoveAction(String what, int sourceSlot) {
            this(what, sourceSlot, -1);
        }

        MoveAction(String what, int sourceSlot, int hotbarTarget) {
            this(what, sourceSlot, hotbarTarget, false);
        }

        MoveAction(String what, int sourceSlot, int hotbarTarget, boolean selectAfter) {
            this.what = what;
            this.slot = sourceSlot;
            this.hotbarTarget = hotbarTarget;
            this.selectAfter = selectAfter;
            PlayerContext context = contexts.get();
            this.item = context == null || context.player() == null || sourceSlot < 0 || sourceSlot > 40 ? null
                    : context.player().getInventory().getItem(sourceSlot).getItem();
            // 已经在快捷栏的选中那一格就行；副手的先做原生交换（要关着界面），主背包的先开界面搬运。
            this.stage = sourceSlot == 40 ? Stage.OFFHAND_SWAP
                    : sourceSlot >= 0 && sourceSlot <= 8 ? Stage.SELECTING
                    : Stage.MENU_STAGE;
        }

        @Override
        public ActionStatus tick(TickContext context) {
            if (failure != null) return ActionStatus.failed(failure);
            PlayerContext player = context.player();
            return switch (stage) {
                case MENU_STAGE -> menuStage(player);
                case CLOSING -> closing(player);
                case OFFHAND_SWAP -> offhandSwap(player);
                case SELECTING -> selecting(player);
            };
        }

        // 开背包界面，把东西换到当前选中的快捷栏格；每刻先看界面能不能操作。
        private ActionStatus menuStage(PlayerContext player) {
            MenuActions actions = player.menuActions();
            if (menuPending == null) {
                // 上一件事留下的工作台、过滤器这类界面还开着：像人一样先按 Esc 关上，再开自己的背包换东西。
                // 原先直接在别的界面上换快捷栏，程序报错，吃饭、拿东西接连失败。
                if (player.player().containerMenu != player.player().inventoryMenu) {
                    try {
                        if (!actions.ensureWorldVisible(player)) return stalled(player, "开着的旧界面一直关不掉");
                    } catch (RuntimeException stuck) {
                        return fail("开着的界面关不掉：" + stuck.getMessage());
                    }
                }
                if (!actions.ensureVisible(player)) return stalled(player, "背包界面一直开不出来");
                stalledSince = Long.MIN_VALUE;
                // 换之前先把旧快捷栏物品的格冻结进确认条件：交换必须两端都对上调换才算数。
                int hotbar = hotbarTarget >= 0 ? hotbarTarget
                        : VanillaHotbar.swapTarget(player.player().getInventory().selected);
                menuPending = actions.swapInventoryToHotbar(player, slot, hotbar, STEP_TIMEOUT_TICKS);
                return ActionStatus.running();
            }
            if (!menuPending.terminal()) {
                menuPending = actions.poll(player, menuPending);
                return ActionStatus.running();
            }
            if (menuPending.status() != PendingMenuAction.Status.CONFIRMED_APPLIED) {
                // 换的时候别的格子正好在变（刚合成完关背包，合成格的余料正退回背包、落进了要换的那一格）：
                // 对不上不急着认输，按东西现在在哪一格再换一次，只再试一回。实机 10-14 现做的工作台换到快捷栏报对不上，做鱼竿整趟放弃。
                Inventory inventory = player.player().getInventory();
                int target = hotbarTarget >= 0 ? hotbarTarget : VanillaHotbar.swapTarget(inventory.selected);
                boolean landed = item != null && inventory.getItem(target).is(item);
                int now = item == null || landed ? -1 : mainSlotOf(inventory, item);
                if (menuPending.status() == PendingMenuAction.Status.DIVERGED && !retried && (landed || now >= 0)) {
                    retried = true;
                    if (landed) {
                        // 东西其实已经到了快捷栏那一格，只是别的格子跟着变了：照换成了往下走。
                        slot = target;
                        menuPending = player.menuActions().close(player, STEP_TIMEOUT_TICKS);
                        stage = Stage.CLOSING;
                        return ActionStatus.running();
                    }
                    slot = now;
                    menuPending = null;
                    return ActionStatus.running();
                }
                return fail("换到快捷栏没能确认：" + menuPending.detail());
            }
            // 换完东西就在选中的快捷栏格了；把界面关上再回到世界操作。
            slot = hotbarTarget >= 0 ? hotbarTarget
                    : VanillaHotbar.swapTarget(player.player().getInventory().selected);
            menuPending = actions.close(player, STEP_TIMEOUT_TICKS);
            stage = Stage.CLOSING;
            return ActionStatus.running();
        }

        // 等界面关上；关不上不进世界操作，菜单同步没结清时选中也不可靠。
        private ActionStatus closing(PlayerContext player) {
            if (!menuPending.terminal()) {
                menuPending = player.menuActions().poll(player, menuPending);
                return ActionStatus.running();
            }
            if (menuPending.status() != PendingMenuAction.Status.CONFIRMED_APPLIED) {
                return fail("背包界面没能关上：" + menuPending.detail());
            }
            menuPending = null;
            // 只是挪到快捷栏指定格的：界面关上就完了，选不选那一格交给要用它的人；
            // 打架换武器的换进空格后接着按数字键选中那一格。
            if (hotbarTarget >= 0 && !selectAfter) return ActionStatus.done();
            stage = Stage.SELECTING;
            return ActionStatus.running();
        }

        // 副手交换：把当前选中的快捷栏格与副手对调，副手里的东西就到了主手格；要世界画面空闲才能做。
        private ActionStatus offhandSwap(PlayerContext player) {
            MenuActions actions = player.menuActions();
            if (menuPending == null) {
                try {
                    int targetHotbar = offhandSwapTarget(player.player().getInventory().selected);
                    menuPending = actions.swapInventoryToOffhand(player, targetHotbar, STEP_TIMEOUT_TICKS);
                    stalledSince = Long.MIN_VALUE;
                } catch (IllegalStateException busy) {
                    // 画面被占或角色正在用东西：下一刻再试，不硬抢；卡满期限从头再打算，再不行认输。
                    return stalled(player, "画面一直被占，副手交换提交不出去");
                }
                return ActionStatus.running();
            }
            if (!menuPending.terminal()) {
                menuPending = actions.poll(player, menuPending);
                return ActionStatus.running();
            }
            if (menuPending.status() != PendingMenuAction.Status.CONFIRMED_APPLIED) {
                return fail("副手交换没能确认：" + menuPending.detail());
            }
            slot = offhandSwapTarget(player.player().getInventory().selected);
            menuPending = null;
            stage = Stage.SELECTING;
            return ActionStatus.running();
        }

        // 选中那一格：东西已经在快捷栏，选中就是主手。
        private ActionStatus selecting(PlayerContext player) {
            var sender = player.interactionSender();
            if (sender == null || !player.canInteractThisTick()) {
                return stalled(player, "一直轮不到出手，选中快捷栏提交不出去");
            }
            // 选中在等确认时只推进，不重复提交新的选中。
            if (selectPending == null) {
                PendingInteraction submitted = sender.selectHotbar(player, slot, STEP_TIMEOUT_TICKS);
                // 提交入口这一刻不收（别的动作没结清）：选格下一刻再发，卡顿计时不清。
                if (submitted == null) return stalled(player, "一直轮不到出手，选中快捷栏提交不出去");
                selectPending = submitted;
                stalledSince = Long.MIN_VALUE;
            } else if (!selectPending.terminal()) {
                selectPending = sender.poll(player, selectPending);
                return ActionStatus.running();
            }
            if (!selectPending.terminal()) return ActionStatus.running();
            if (selectPending.status() != PendingInteraction.Status.CONFIRMED_APPLIED) {
                return fail("选中快捷栏没能确认");
            }
            return ActionStatus.done();
        }

        // 提交前的等待（开不出界面、轮不到出手、画面被占）也认期限：卡满一步的期限就把动作从头再打算一回
        // （东西可能已经换进快捷栏了，按它此刻在哪一格重新走），再卡死就以写明卡在哪的原因收场。
        // 原先这里无限等，落地备手的十秒总预算被整段烧光，最后只报得出一句笼统的超时。
        private ActionStatus stalled(PlayerContext player, String giveUp) {
            if (stalledSince == Long.MIN_VALUE) stalledSince = player.gameTick();
            StalledStep.Decision decision = StalledStep.decide(player.gameTick() - stalledSince, restarts);
            if (decision == StalledStep.Decision.KEEP_WAITING) return ActionStatus.running();
            stalledSince = Long.MIN_VALUE;
            if (decision == StalledStep.Decision.START_OVER) {
                Integer now = relocate(player.player().getInventory(), item);
                if (now == null) return fail(giveUp + "，重新打算时身上已经没有这件东西");
                restarts++;
                // 旧阶段开着的背包界面交给原版关上（收在 close 的路径里），再按东西此刻在哪一格重定阶段。
                releaseScreen();
                menuPending = null;
                selectPending = null;
                slot = now;
                if (now >= FIRST_MAIN_SLOT && now <= LAST_MAIN_SLOT) {
                    hotbarTarget = restartTarget(hotbarTarget, selectAfter, player.player().getInventory());
                }
                stage = now == 40 ? Stage.OFFHAND_SWAP
                        : now >= 0 && now <= 8 ? Stage.SELECTING
                        : Stage.MENU_STAGE;
                return ActionStatus.running();
            }
            return fail(giveUp);
        }


        private ActionStatus fail(String message) {
            failure = Problem.of(Problem.Kind.STUCK, message, null);
            releaseScreen();
            return ActionStatus.failed(failure);
        }

        // 被收掉（施工换下一格、任务被打断）：自己开着的背包界面同样交给原版关上。
        @Override
        public void close() {
            if (failure == null) releaseScreen();
        }

        // 换到一半收场：自己为搬运打开的背包界面还开着就请原版关上，不留着挡后面的走路与点方块。
        // 原先换快捷栏没确认就直接失败、界面一直开着，施工接着走路原地卡了八分钟。
        private void releaseScreen() {
            if (stage != Stage.MENU_STAGE && stage != Stage.CLOSING) return;
            PlayerContext player = contexts.get();
            if (player == null || player.player() == null || player.menuActions() == null
                    || !player.menuActions().blocksWorld(player)) {
                return;
            }
            try {
                player.menuActions().closeForTaskBoundary(player, STEP_TIMEOUT_TICKS, "换手收尾");
            } catch (RuntimeException notNow) {
                // 这一刻交不出关界面：走路、点方块前会自己先关。
            }
        }

        @Override
        public String describe() {
            return what;
        }
    }

    /** 换手的先后顺序。 */
    private enum Stage { MENU_STAGE, CLOSING, OFFHAND_SWAP, SELECTING }
}
