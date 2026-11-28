// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.inventory.hands;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Function;
import java.util.function.Supplier;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.Equipable;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.InteractionHand;

import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.game.interaction.PendingInteraction;
import org.maiwithu.maicraft.game.menu.MenuActions;
import org.maiwithu.maicraft.game.menu.MenuConfirmation;
import org.maiwithu.maicraft.game.menu.PendingMenuAction;
import org.maiwithu.maicraft.game.player.GearSlotName;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.ItemMatch;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 穿卸装备执行接缝的读端：穿上与卸下都是原生交互的编排——护甲先换到主手再对自己使用一次，
 * 副手是原生的副手交换，主手是选中；取下护甲经背包界面整堆搬出（搬完关上界面），取下副手是用一个空格交换，
 * 取下主手是切到空着的快捷栏格，快捷栏没有空格才把手上这堆搬进背包。
 * 每步等游戏确认了才走下一步；现场做不了（身上没有、背包腾不出空格）时如实给空或以问题失败，
 * 不装作穿过或卸过。
 */
public final class ClientGearChanges implements GearChanges {

    /** 等一步确认的期限；到点按没能确认收场，不盲目重做。 */
    private static final int STEP_TIMEOUT_TICKS = 60;

    /** 护甲四格在角色物品格里的编号：靴 36、护腿 37、胸甲 38、头盔 39。 */
    private static int armorInventorySlot(GearSlotName slot) {
        return switch (slot) {
            case FEET -> 36;
            case LEGS -> 37;
            case CHEST -> 38;
            case HEAD -> 39;
            default -> -1;
        };
    }

    /** 快捷栏在背包界面里从第 36 格开始：选中的那一格就是主手。 */
    private static final int HOTBAR_MENU_START = 36;

    private final Supplier<PlayerContext> contexts;
    private final ClientMovesToMainhand movesToMainhand;
    private final Function<PlayerContext, Inventory> inventories;

    public ClientGearChanges(Supplier<PlayerContext> contexts, ClientMovesToMainhand movesToMainhand) {
        this(contexts, movesToMainhand,
                player -> player == null || player.localPlayer() == null ? null : player.localPlayer().getInventory());
    }

    // 背包来源可由同包单测注入真实 Inventory，避免离线测试依赖客户端玩家实例。
    ClientGearChanges(Supplier<PlayerContext> contexts, ClientMovesToMainhand movesToMainhand,
            Function<PlayerContext, Inventory> inventories) {
        this.contexts = Objects.requireNonNull(contexts);
        this.movesToMainhand = Objects.requireNonNull(movesToMainhand);
        this.inventories = Objects.requireNonNull(inventories);
    }

    /** 副手在玩家物品栏里的编号：除穿到副手自身外，可作为主手与护甲的候选来源。 */
    static final int OFFHAND_INVENTORY_SLOT = 40;

    @Override
    public Optional<Action> wear(String itemId, GearSlotName slot) {
        PlayerContext context = contexts.get();
        if (context == null) return Optional.empty();
        if (slot == GearSlotName.MAINHAND || slot == GearSlotName.OFFHAND
                || armorInventorySlot(slot) > 0) {
            // 按目标栏位语义挑出允许来源中剩余耐久最高的那一格，避免抓到靠前的残血旧件或主手自身。
            OptionalInt bestSlot = bestInventorySlotOf(itemId, slot);
            return Optional.of(bestSlot.isPresent()
                    ? new WearAction(itemId, slot, bestSlot.getAsInt())
                    : new WearAction(itemId, slot));
        }
        return Optional.empty();
    }

    @Override
    public OptionalInt bestInventorySlotOf(String itemId, GearSlotName targetSlot) {
        PlayerContext context = contexts.get();
        Inventory inventory = context == null ? null : inventories.apply(context);
        return bestDurabilitySlot(inventory, itemId, targetSlot);
    }

    /**
     * 按目标栏位语义从允许的来源格中挑出匹配指定物品 ID 且剩余耐久最高的那一格（纯判断，离线可测）：
     * - 目标为主手（MAINHAND）时排除当前主手格（inventory.selected），防止选中自身空转；
     * - 目标不是副手（OFFHAND）时把副手（40）纳入比较，副手耐久最高时直接返回 40 走副手换上，避免错抓主背包更残的旧件；
     * - 不可损耗物品剩余耐久按 0 记，同耐久取靠前格。
     */
    static OptionalInt bestDurabilitySlot(Inventory inventory, String itemId, GearSlotName targetSlot) {
        if (inventory == null || itemId == null || itemId.isBlank()) return OptionalInt.empty();
        int size = inventory.getContainerSize();
        int mainLimit = Math.min(35, size - 1);
        int bestSlot = -1;
        int bestRemaining = -1;
        for (int slot = 0; slot <= mainLimit; slot++) {
            if (targetSlot == GearSlotName.MAINHAND && slot == inventory.selected) continue;
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty() || !ItemMatch.matches(stack, itemId)) continue;
            int remaining = remainingDurability(stack);
            if (bestSlot < 0 || remaining > bestRemaining) {
                bestSlot = slot;
                bestRemaining = remaining;
            }
        }
        if (targetSlot != GearSlotName.OFFHAND && size > OFFHAND_INVENTORY_SLOT) {
            ItemStack offhand = inventory.getItem(OFFHAND_INVENTORY_SLOT);
            if (!offhand.isEmpty() && ItemMatch.matches(offhand, itemId)) {
                int remaining = remainingDurability(offhand);
                if (bestSlot < 0 || remaining > bestRemaining) {
                    bestSlot = OFFHAND_INVENTORY_SLOT;
                    bestRemaining = remaining;
                }
            }
        }
        return bestSlot >= 0 ? OptionalInt.of(bestSlot) : OptionalInt.empty();
    }

    private static int remainingDurability(ItemStack stack) {
        return stack.isDamageableItem() ? Math.max(0, stack.getMaxDamage() - stack.getDamageValue()) : 0;
    }

    @Override
    public Optional<Action> wearFrom(int inventorySlot, GearSlotName slot) {
        PlayerContext context = contexts.get();
        Inventory inventory = inventories.apply(context);
        boolean validSlot = (inventorySlot >= 0 && inventorySlot <= 35)
                || (inventorySlot == OFFHAND_INVENTORY_SLOT && slot != GearSlotName.OFFHAND);
        if (inventory == null || !validSlot || inventorySlot >= inventory.getContainerSize()) {
            return Optional.empty();
        }
        var stack = inventory.getItem(inventorySlot);
        if (stack.isEmpty()) return Optional.empty();
        // 穿的是这一格上的那一件：同种的有好几件（附魔、耐久不同）时不按种类随手拿。
        String itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        if (slot == GearSlotName.MAINHAND || slot == GearSlotName.OFFHAND || armorInventorySlot(slot) > 0) {
            return Optional.of(new WearAction(itemId, slot, inventorySlot));
        }
        return Optional.empty();
    }

    @Override
    public Optional<Action> takeOff(GearSlotName slot) {
        PlayerContext context = contexts.get();
        if (context == null) return Optional.empty();
        // 主手取下就是空出手来：快捷栏有空格就切过去（像真人滚一下滚轮），没有就把手上这堆搬进背包。
        if (slot == GearSlotName.MAINHAND) {
            Inventory inventory = inventories.apply(context);
            int empty = inventory == null ? -1 : firstEmptyHotbarSlot(inventory);
            if (empty >= 0) return Optional.of(new HotbarSelection(empty));
        }
        return Optional.of(new TakeOffAction(slot));
    }

    /** 穿上：护甲 = 换到主手 + 对自己使用；副手 = 原生交换；主手 = 换到主手。 */
    private final class WearAction implements Action {
        private final String itemId;
        private final GearSlotName slot;
        /** 指定从背包哪一格拿那一件；不指定（按种类找第一件）为 -1。 */
        private final int sourceSlot;
        private Action stage;
        private PendingMenuAction menuPending;
        private PendingMenuAction closePending;
        private PendingInteraction usePending;
        private boolean wearingByMenu;
        private long busySince = Long.MIN_VALUE;
        private Problem failure;

        WearAction(String itemId, GearSlotName slot) {
            this(itemId, slot, -1);
        }

        WearAction(String itemId, GearSlotName slot, int sourceSlot) {
            this.itemId = itemId;
            this.slot = slot;
            this.sourceSlot = sourceSlot;
            // 主手与护甲都从"换到主手"起手；副手一步交换就到，直接进副手阶段。
            this.stage = slot == GearSlotName.OFFHAND ? null : handStage();
        }

        // 换到主手起手：东西已在主手时给空（不用换），身上没有时这单就做不成。
        private Action handStage() {
            if (!carriedByInventory()) {
                failure = Problem.of(Problem.Kind.NEED_ITEM, "身上没有 " + itemId + "，穿不上", null);
                return null;
            }
            // 指定了哪一格：把那一格的那件换到主手；那一格已经选中时给空，直接穿。
            if (sourceSlot >= 0) {
                return movesToMainhand.actionToMainhandFrom(sourceSlot, "把 " + itemId + " 换到主手").orElse(null);
            }
            return movesToMainhand.actionToMainhand(itemId).orElse(null);
        }

        /**
         * 这件东西在不在可取用的背包与副手里：只查快捷栏与主背包（0..35）及副手（40），不把穿在护甲格（36..39）上的算进来。
         *
         * <p>若某件装备仅穿在身上护甲格而背包与副手都没有，往主手或别的栏位拿它时换手动作给不出，
         * 这里如实答不在背包里并报缺少物品，不误当成已在手上直接报完成。
         */
        private boolean carriedByInventory() {
            PlayerContext player = contexts.get();
            Inventory inventory = player == null ? null : inventories.apply(player);
            if (inventory == null) return false;
            int size = inventory.getContainerSize();
            if (inventory.selected >= 0 && inventory.selected <= 8 && inventory.selected < size
                    && ItemMatch.matches(inventory.getItem(inventory.selected), itemId)) {
                return true;
            }
            int mainLimit = Math.min(35, size - 1);
            for (int slot = 0; slot <= mainLimit; slot++) {
                if (ItemMatch.matches(inventory.getItem(slot), itemId)) return true;
            }
            return size > 40 && ItemMatch.matches(inventory.getItem(40), itemId);
        }

        @Override
        public ActionStatus tick(TickContext context) {
            if (failure != null) return ActionStatus.failed(failure);
            PlayerContext player = context.player();
            if (stage != null) {
                ActionStatus status = stage.tick(context);
                // 换手告一段落（无论成没成）都进下一步：成了继续穿，没成由 use 阶段的确认如实报。
                if (status instanceof ActionStatus.Running) return ActionStatus.running();
                if (status instanceof ActionStatus.Failed failed) {
                    failure = failed.problem();
                    return ActionStatus.failed(failure);
                }
                stage = null;
            }
            return switch (slot) {
                // 副手：一次原生交换把东西放进副手；主手：换到手就算穿好。
                case OFFHAND -> offhandSwap(player);
                case MAINHAND -> ActionStatus.done();
                // 护甲：原版 Equipable 走手持对自己右键（快捷栏直接穿）；精妙背包等右键会开界面的改走背包 SWAP 进护甲格。
                default -> wearArmor(player);
            };
        }

        // 护甲槽穿戴分流：首次进本阶段时锁定走右键还是走界面，避免中途背包状态变化来回切路线。
        private ActionStatus wearArmor(PlayerContext player) {
            if (!wearingByMenu && usePending == null && menuPending == null && closePending == null) {
                Inventory inventory = inventories.apply(player);
                ItemStack handStack = inventory != null
                        ? inventory.getSelected()
                        : player.localPlayer() != null ? player.localPlayer().getMainHandItem() : ItemStack.EMPTY;
                if (Equipable.get(handStack) == null) {
                    wearingByMenu = true;
                }
            }
            return wearingByMenu ? menuWear(player) : useOnSelf(player);
        }

        // 非原版 Equipable 护甲位物品（如精妙背包）：打开背包界面把当前选中的快捷栏物品 SWAP 进对应护甲格，再关界面。
        private ActionStatus menuWear(PlayerContext player) {
            MenuActions actions = player.menuActions();
            if (closePending != null) {
                if (!closePending.terminal()) {
                    closePending = actions.poll(player, closePending);
                    return ActionStatus.running();
                }
                return menuPending.status() == PendingMenuAction.Status.CONFIRMED_APPLIED
                        ? ActionStatus.done()
                        : fail("穿上 " + slot.displayName() + " 没能确认：" + menuPending.detail());
            }
            if (menuPending == null) {
                if (!actions.ensureVisible(player)) return ActionStatus.running();
                Inventory inventory = inventories.apply(player);
                if (inventory == null) return ActionStatus.running();
                int hotbar = inventory.selected;
                ItemStack targetBefore = inventory.getItem(hotbar).copy();
                if (targetBefore.isEmpty()) {
                    return fail("主手上没有 " + itemId + "，放不进 " + slot.displayName());
                }
                int menuSlot = slot.armorScreenSlot();
                menuPending = actions.click(player, menuSlot, hotbar, ClickType.SWAP,
                        slotFilledWith(menuSlot, targetBefore), STEP_TIMEOUT_TICKS);
                if (!menuPending.terminal()) return ActionStatus.running();
            } else if (!menuPending.terminal()) {
                menuPending = actions.poll(player, menuPending);
                if (!menuPending.terminal()) return ActionStatus.running();
            }
            closePending = actions.close(player, STEP_TIMEOUT_TICKS);
            return ActionStatus.running();
        }

        // 确认条件：目标护甲格放进了要穿的那件物品才算生效（同种同组件即对上，不纠结堆叠）。
        private static MenuConfirmation slotFilledWith(int menuSlot, ItemStack expected) {
            ItemStack frozen = expected.copy();
            return (context, pending) -> {
                if (context.localPlayer() == null) return MenuConfirmation.Verdict.PENDING;
                var menu = context.localPlayer().containerMenu;
                if (menu.containerId != pending.containerId() || menuSlot >= menu.slots.size()) {
                    return MenuConfirmation.Verdict.PENDING;
                }
                return ItemStack.isSameItemSameComponents(menu.getSlot(menuSlot).getItem(), frozen)
                        ? MenuConfirmation.Verdict.APPLIED
                        : MenuConfirmation.Verdict.PENDING;
            };
        }

        // 副手交换：首次提交时从指定格或背包里找到目标物品发一次原生副手交换，后续刻只轮询这笔确认，
        // 避免客户端预测先把原格腾空后下一刻误报缺物或撞上前一笔未结清的操作。
        private ActionStatus offhandSwap(PlayerContext player) {
            MenuActions actions = player.menuActions();
            if (menuPending == null) {
                Inventory inventory = inventories.apply(player);
                if (inventory == null) return ActionStatus.running();
                // 指定了哪一格就换那一格的那件；没指定按种类找第一件。
                int source = sourceSlot >= 0 ? sourceSlot : findFirstInventorySlot(inventory, itemId);
                if (source < 0) {
                    failure = Problem.of(Problem.Kind.NEED_ITEM, "身上没有 " + itemId + "，穿不上副手", null);
                    return ActionStatus.failed(failure);
                }
                try {
                    menuPending = actions.swapInventoryToOffhand(player, source, STEP_TIMEOUT_TICKS);
                    busySince = Long.MIN_VALUE;
                } catch (IllegalStateException busy) {
                    // 画面被占或角色正在用东西：下一刻再试，卡满一步期限仍发不出去就如实报错。
                    return waitWhileBusy(player);
                }
                if (!menuPending.terminal()) return ActionStatus.running();
            } else if (!menuPending.terminal()) {
                menuPending = actions.poll(player, menuPending);
                if (!menuPending.terminal()) return ActionStatus.running();
            }
            return menuPending.status() == PendingMenuAction.Status.CONFIRMED_APPLIED
                    ? ActionStatus.done()
                    : fail("副手交换没能确认：" + menuPending.detail());
        }

        private ActionStatus waitWhileBusy(PlayerContext player) {
            if (busySince == Long.MIN_VALUE) busySince = player.clientTick();
            return player.clientTick() - busySince > STEP_TIMEOUT_TICKS
                    ? fail("画面一直被占，副手交换提交不出去")
                    : ActionStatus.running();
        }

        // 对自己使用主手的护甲：生效的标志是护甲格换上了这件（或主手换持了别的）。
        private ActionStatus useOnSelf(PlayerContext player) {
            var sender = player.interactionSender();
            if (sender == null || !player.canInteractThisTick()) return ActionStatus.running();
            if (usePending == null) {
                // 生效的两个标志任取其一：主手换持了别的，或护甲格里出现了手里这件。
                var handBefore = player.localPlayer().getMainHandItem().copy();
                int armorSlot = armorInventorySlot(slot);
                PendingInteraction submitted = sender.useItem(player, InteractionHand.MAIN_HAND,
                        InteractionConfirmation.anyOf(
                                InteractionConfirmation.heldItemChanged(InteractionHand.MAIN_HAND, handBefore),
                                InteractionConfirmation.inventorySlot(armorSlot, handBefore)),
                        STEP_TIMEOUT_TICKS);
                // 提交入口这一刻不收：下一刻原样再穿，护甲还在手上。
                if (submitted == null) return ActionStatus.running();
                usePending = submitted;
            } else if (!usePending.terminal()) {
                usePending = sender.poll(player, usePending);
                if (!usePending.terminal()) return ActionStatus.running();
            }
            if (!usePending.terminal()) return ActionStatus.running();
            return usePending.status() == PendingInteraction.Status.CONFIRMED_APPLIED
                    ? ActionStatus.done()
                    : fail("对自己使用护甲没能生效");
        }

        private ActionStatus fail(String message) {
            failure = Problem.of(Problem.Kind.STUCK, message, null);
            return ActionStatus.failed(failure);
        }

        @Override
        public String describe() {
            return "把 " + itemId + " 穿上 " + slot.displayName();
        }
    }

    /** 取下：护甲与主手经背包界面整堆搬进背包，搬完把界面关上；副手与一个空背包格交换。 */
    private final class TakeOffAction implements Action {
        private final GearSlotName slot;
        private PendingMenuAction menuPending;
        private PendingMenuAction closePending;
        private long busySince = Long.MIN_VALUE;
        private Problem failure;

        TakeOffAction(GearSlotName slot) {
            this.slot = slot;
        }

        @Override
        public ActionStatus tick(TickContext context) {
            if (failure != null) return ActionStatus.failed(failure);
            PlayerContext player = context.player();
            return slot == GearSlotName.OFFHAND ? offhandTakeOff(player) : menuTakeOff(player);
        }

        // 副手取下：首次提交时找一个空的背包格与副手交换，后续刻只轮询这笔交换确认，不再重复发交换；
        // 确认落袋返回完成，超时或被回滚则如实报错。
        private ActionStatus offhandTakeOff(PlayerContext player) {
            MenuActions actions = player.menuActions();
            if (menuPending == null) {
                Inventory inventory = inventories.apply(player);
                if (inventory == null) return ActionStatus.running();
                int empty = firstEmptyInventorySlot(inventory);
                if (empty < 0) {
                    failure = Problem.of(Problem.Kind.INVENTORY_FULL, "背包没有空格，副手的东西取不下来", null);
                    return ActionStatus.failed(failure);
                }
                try {
                    menuPending = actions.swapInventoryToOffhand(player, empty, STEP_TIMEOUT_TICKS);
                    busySince = Long.MIN_VALUE;
                } catch (IllegalStateException busy) {
                    return waitWhileBusy(player);
                }
                if (!menuPending.terminal()) return ActionStatus.running();
            } else if (!menuPending.terminal()) {
                menuPending = actions.poll(player, menuPending);
                if (!menuPending.terminal()) return ActionStatus.running();
            }
            return menuPending.status() == PendingMenuAction.Status.CONFIRMED_APPLIED
                    ? ActionStatus.done()
                    : fail("副手交换没能确认：" + menuPending.detail());
        }

        private ActionStatus waitWhileBusy(PlayerContext player) {
            if (busySince == Long.MIN_VALUE) busySince = player.clientTick();
            return player.clientTick() - busySince > STEP_TIMEOUT_TICKS
                    ? fail("画面一直被占，副手交换提交不出去")
                    : ActionStatus.running();
        }

        // 护甲与主手取下：打开背包界面，对那一格做一次整堆搬出，栏位空了才算取下；
        // 搬完（或没能确认）都把背包界面关上再收场，打开者负责关闭。
        private ActionStatus menuTakeOff(PlayerContext player) {
            MenuActions actions = player.menuActions();
            if (closePending != null) {
                return closing(player);
            }
            int menuSlot = slot == GearSlotName.MAINHAND
                    ? HOTBAR_MENU_START + player.localPlayer().getInventory().selected : slot.armorScreenSlot();
            if (menuPending == null) {
                if (!actions.ensureVisible(player)) return ActionStatus.running();
                menuPending = actions.click(player, menuSlot, 0,
                        ClickType.QUICK_MOVE,
                        slotEmptied(menuSlot), STEP_TIMEOUT_TICKS);
                return ActionStatus.running();
            }
            if (!menuPending.terminal()) {
                menuPending = actions.poll(player, menuPending);
                return ActionStatus.running();
            }
            closePending = actions.close(player, STEP_TIMEOUT_TICKS);
            return ActionStatus.running();
        }

        // 等背包界面关上：取下确认过才算成，没确认的按没能确认收场，背包满了搬不出去也是这样。
        private ActionStatus closing(PlayerContext player) {
            if (!closePending.terminal()) {
                closePending = player.menuActions().poll(player, closePending);
                return ActionStatus.running();
            }
            return menuPending.status() == PendingMenuAction.Status.CONFIRMED_APPLIED
                    ? ActionStatus.done()
                    : fail("取下 " + slot.displayName() + " 没能确认（背包可能放不下）：" + menuPending.detail());
        }

        // 确认条件：护甲格空了才算这一下搬出去了。
        private MenuConfirmation slotEmptied(int menuSlot) {
            return (context, pending) -> {
                var menu = context.localPlayer().containerMenu;
                if (menu.containerId != pending.containerId() || menuSlot >= menu.slots.size()) {
                    return MenuConfirmation.Verdict.PENDING;
                }
                return menu.getSlot(menuSlot).getItem().isEmpty()
                        ? MenuConfirmation.Verdict.APPLIED
                        : MenuConfirmation.Verdict.PENDING;
            };
        }

        private ActionStatus fail(String message) {
            failure = Problem.of(Problem.Kind.STUCK, message, null);
            return ActionStatus.failed(failure);
        }

        @Override
        public String describe() {
            return "取下 " + slot.displayName() + " 的装备";
        }
    }

    /** 在主背包与快捷栏里找指定物品的格；找不到给 -1。 */
    private static int findFirstInventorySlot(Inventory inventory, String itemId) {
        var wanted = ResourceLocation.tryParse(itemId);
        for (int slot = 0; slot <= 35; slot++) {
            var stack = inventory.getItem(slot);
            if (!stack.isEmpty() && BuiltInRegistries.ITEM
                    .getKey(stack.getItem()).equals(wanted)) return slot;
        }
        return -1;
    }

    /** 找第一个空的快捷栏格（0..8）；没有给 -1。 */
    private static int firstEmptyHotbarSlot(Inventory inventory) {
        for (int slot = 0; slot <= 8; slot++) {
            if (inventory.getItem(slot).isEmpty()) return slot;
        }
        return -1;
    }

    /** 优先找空的主背包格（9..35），主背包全满再看空的快捷栏格（0..8）；都没有给 -1。 */
    private static int firstEmptyInventorySlot(Inventory inventory) {
        for (int slot = 9; slot <= 35; slot++) {
            if (inventory.getItem(slot).isEmpty()) return slot;
        }
        return firstEmptyHotbarSlot(inventory);
    }
}
