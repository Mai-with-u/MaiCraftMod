// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.menu.client;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.IntFunction;
import java.util.function.Supplier;

import net.minecraft.world.item.ItemStack;

import org.maiwithu.maicraft.behavior.menu.MenuChannel;
import org.maiwithu.maicraft.behavior.menu.MenuContent;
import org.maiwithu.maicraft.behavior.menu.MenuSlots;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayout;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayouts;
import org.maiwithu.maicraft.game.menu.MenuSynchronization;
import org.maiwithu.maicraft.game.menu.ScreenOpening;
import org.maiwithu.maicraft.game.player.PlayerContext;

/**
 * 界面内容读取的读取接口：把当前打开的容器界面按布局分侧，读成搬运判断要的分侧读数。
 *
 * <p>两侧怎么分交给布局判断：证明不了的模组界面给空，不照着普通箱子的样子报两侧。
 * 界面刚打开、格子还没同步完时也给空——服务端的槽位同步还没到，读到的是本地预测的旧样子，
 * 不能把没同步的界面当成"空的容器"报出去；等过一次往返窗口或看到版本变过才给读数。
 */
public final class ClientMenuContent implements MenuContent {

    private final Supplier<PlayerContext> contexts;
    /** 绑定过的标记：绑定推迟到第一次读的时候，读取接口可以先建、等界面打开后再绑。 */
    private boolean bound;
    /** 界面内容读取绑定的通道；绑定时的界面就是它核对的那一份。 */
    private ClientMenuChannel channel;
    private MenuSlots slots;
    private IntFunction<SlotSnapshot> snapshotAt;
    /** 绑定时的菜单版本与绑定时刻：判断同步是否已经到了。 */
    private int boundStateId;
    private long boundTick;

    /** 认得出哪些界面：原版加上联动模组证明过的。 */
    private final MenuLayouts layouts;
    /**
     * 按界面出现那一刻起算同步：只看一眼的读法（observe 看界面）不在点开时建读取接口，
     * 用界面打开记录里的版本号与刻号代替绑定时的那一份；为 null 时按第一次读的时候起算。
     */
    private final ScreenOpening openedAt;

    /** 只认原版界面的读取接口：合成、烧炼这类只会开原版工作站的地方用。 */
    public ClientMenuContent(Supplier<PlayerContext> contexts) {
        this(contexts, MenuLayouts.VANILLA);
    }

    /** 按给定的一份布局判断读两侧：要开模组界面的地方带上联动模组的证明。 */
    public ClientMenuContent(Supplier<PlayerContext> contexts, MenuLayouts layouts) {
        this(contexts, layouts, null);
    }

    private ClientMenuContent(Supplier<PlayerContext> contexts, MenuLayouts layouts, ScreenOpening openedAt) {
        this.contexts = Objects.requireNonNull(contexts);
        this.layouts = Objects.requireNonNull(layouts, "layouts");
        this.openedAt = openedAt;
    }

    /**
     * 看一眼眼前这份界面的读取接口：同步按界面出现那一刻起算，界面开了一会儿就直接给读数；
     * 刚出现、服务端的格子还没到时照样给空。说不清是哪一刻开的（版本号记成 -1）按早就同步完了算。
     */
    public static ClientMenuContent openedAt(Supplier<PlayerContext> contexts, MenuLayouts layouts,
                                             ScreenOpening opening) {
        return new ClientMenuContent(contexts, layouts, Objects.requireNonNull(opening, "opening"));
    }

    /**
     * 服务端换上来下一页时用的读取接口：认得出的界面照旧，第一次读时绑上那一刻开着的新一页，
     * 和刚点开时一样等它的内容同步过来才给读数。
     */
    ClientMenuContent forNextPage() {
        return new ClientMenuContent(contexts, layouts);
    }

    // 绑定推迟到第一次读：动手动作可以先建读取接口再点开界面，绑上的就是点开的那份。
    private void bindOnce() {
        if (bound) {
            return;
        }
        bound = true;
        PlayerContext context = contexts.get();
        // 上下文不在或没有打开的容器界面时，读取接口空转：current 一直给空，等界面打开后重新建读取接口。
        this.channel = ClientMenuChannel.claimCurrent(contexts);
        this.slots = new ClientMenuSlots(contexts);
        this.snapshotAt = slot -> {
            var menu = context == null ? null : context.player().containerMenu;
            if (menu == null || slot < 0 || slot >= menu.slots.size()) return SlotSnapshot.empty();
            ItemStack stack = menu.getSlot(slot).getItem();
            return stack.isEmpty() ? SlotSnapshot.empty() : SlotSnapshot.of(stack);
        };
        this.boundStateId = context == null ? -1 : context.player().containerMenu.getStateId();
        this.boundTick = context == null ? Long.MIN_VALUE : context.gameTick();
        // 只看一眼时从界面出现那一刻起算：开了好一阵的界面不必再等一次往返才给读数。
        if (openedAt != null) {
            this.boundStateId = openedAt.stateIdAtOpen();
            this.boundTick = openedAt.openedTick();
        }
    }

    @Override
    public Optional<Reading> current() {
        bindOnce();
        PlayerContext context = contexts.get();
        if (context == null || channel == null) return Optional.empty();
        if (!synced(context)) return Optional.empty();
        return reading(layouts.classify(slots), slots, channel, snapshotAt);
    }

    @Override
    public boolean unrecognizedLayout() {
        bindOnce();
        PlayerContext context = contexts.get();
        if (context == null || channel == null || slots == null) return false;
        return !(layouts.classify(slots) instanceof MenuLayout.Supported);
    }

    @Override
    public Optional<UnrecognizedMenuSnapshot> unrecognizedSnapshot() {
        bindOnce();
        PlayerContext context = contexts.get();
        if (context == null || channel == null || slots == null) return Optional.empty();
        // 服务端的槽位同步还没到时不抄：本地预测里的旧样子不冒充现场。
        if (!synced(context)) return Optional.empty();
        return unrecognizedSnapshot(slots, snapshotAt);
    }

    // 同步判断：服务端权威端打开当刻即为最新内容，无需跨刻等待；
    // 客户端需看到菜单版本变过，或稳定地过了不止一次往返窗口，才算同步到了。
    private boolean synced(PlayerContext context) {
        return isSynced(
                MenuSynchronization.immediatelySynced(context),
                boundStateId,
                context.player().containerMenu.getStateId(),
                boundTick,
                context.gameTick(),
                MenuSynchronization.immediatelySynced(context) ? 0 : MenuSynchronization.windowTicks(context));
    }

    /** 容器界面内容同步判断纯函数：服务端权威端直接返回真，客户端要求版本变化或超过往返等待窗口。 */
    static boolean isSynced(boolean immediatelySynced, int boundStateId, int currentStateId,
                            long boundTick, long currentTick, int windowTicks) {
        if (immediatelySynced) return true;
        if (currentStateId != boundStateId) return true;
        return currentTick - boundTick > windowTicks;
    }

    /**
     * 从布局判断与逐槽快照拼一次分侧读数；纯函数，离线测试用替身摆布局与内容。
     * 布局证明不了时给空：读数只报证明得了两侧的界面。
     */
    static Optional<Reading> reading(MenuSlots slots, MenuChannel channel, IntFunction<SlotSnapshot> snapshotAt) {
        return reading(MenuLayout.classify(slots), slots, channel, snapshotAt);
    }

    /**
     * 未识别界面的只读现场：菜单类型加上"不是角色背包的槽"里的东西（按物品合并，槽位在前的先列）。
     * 分侧按近似判：槽位背后不是角色背包就当容器那一侧，内嵌第二个容器或非储物格的模组界面可能抄进不是
     * 储物的格，所以叫"可能有"。布局证明得了两侧时给空：近似清单只服务认不出的界面。纯函数，离线测试用。
     */
    static Optional<UnrecognizedMenuSnapshot> unrecognizedSnapshot(MenuSlots slots,
            IntFunction<SlotSnapshot> snapshotAt) {
        if (MenuLayout.classify(slots) instanceof MenuLayout.Supported) return Optional.empty();
        Map<String, Integer> items = new LinkedHashMap<>();
        for (int slot = 0; slot < slots.slotCount(); slot++) {
            if (slots.playerBacked(slot)) continue;
            SlotSnapshot snapshot = snapshotAt.apply(slot);
            if (!snapshot.isEmpty()) items.merge(snapshot.key(), snapshot.count(), Integer::sum);
        }
        return Optional.of(new UnrecognizedMenuSnapshot(slots.menuTypeId(), items));
    }

    // 布局已经判过：按判出的两侧逐格抄快照。
    private static Optional<Reading> reading(MenuLayout.Layout layout, MenuSlots slots, MenuChannel channel,
            IntFunction<SlotSnapshot> snapshotAt) {
        if (!(layout instanceof MenuLayout.Supported supported)) return Optional.empty();
        List<Integer> containerSlotIds = new ArrayList<>();
        List<SlotSnapshot> containerSnapshots = new ArrayList<>();
        for (int slot : supported.containerSlots()) {
            containerSlotIds.add(slot);
            containerSnapshots.add(snapshotAt.apply(slot));
        }
        List<Integer> playerSlotIds = new ArrayList<>();
        List<Integer> playerInventoryIndices = new ArrayList<>();
        List<SlotSnapshot> playerSnapshots = new ArrayList<>();
        for (int slot : supported.playerSlots()) {
            playerSlotIds.add(slot);
            // 背包格号跟着槽位走：快捷栏 0-8、主背包 9-35 是物品栏数据结构的事实，模组菜单加槽顺序打乱也不影响。
            playerInventoryIndices.add(slots.playerInventoryIndex(slot));
            playerSnapshots.add(snapshotAt.apply(slot));
        }
        return Optional.of(new Reading(channel, slots, containerSlotIds, playerSlotIds,
                playerInventoryIndices, containerSnapshots, playerSnapshots));
    }
}
