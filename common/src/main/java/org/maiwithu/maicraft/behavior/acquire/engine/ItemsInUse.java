// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

import org.maiwithu.maicraft.behavior.acquire.ReadsItemTags;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.game.player.EverydayFood;
import org.maiwithu.maicraft.kernel.result.Change;

/**
 * 正要用的东西：上一个目标刚拿到的，加上手上这件事正在拿的（拿石镐时要的圆石、备料要的木板）。
 * 路上垫脚不先动它们——挖了三块圆石，爬上来时又把三块垫下去，这一趟就白跑了。
 * 填坑与往下挖楼梯的垫脚不在这道保护之内：那两处的消耗是目标本身或进度必需，只过主人写下的预留，
 * 不然刚取来垫坑、垫脚用的废料会被这里整批留成"身上没有能垫的"。
 *
 * <p>只留拿到的那么多件，多出来的照样能垫；下一个动过背包的目标结束就换成那个目标拿到的——
 * 中间发一句话、设一个计时、写一次预留这类不碰背包的目标不算，不然"拿圆石、说一句拿到了、回露天"
 * 那几块圆石照样被垫掉。
 * 要的是标签（"任一石质工具材料"）时，挂着这个标签的料都按这个数留。
 *
 * <p>上一个目标要的本来就是吃的（能吃的口粮一大类、{@code c:foods} 下的面包熟肉这类），拿到的就是拿来吃的，
 * 不算正要用的：饿着弄来一块生羊肉，饿了却因为"上一个目标刚拿到"不让吃，这一趟就白弄了。
 * 点名要的具体食物（要交任务的熟海带）照旧留着。只在客户端线程读写。
 */
public final class ItemsInUse implements ItemsToKeep {

    private final ReadsItemTags tags;
    /** 吃的这一棵标签的根：c:foods 和它下面的分类（c:foods/bread、c:foods/cooked_meat……）都是吃的。 */
    private static final String FOOD_TAG_ROOT = "c:foods";

    /** 上一个目标拿到的：物品或 #标签 → 件数。 */
    private Map<String, Integer> lastGoal = Map.of();
    /** 进行中的目标刚收获的物品（如钓鱼本趟已钓上来的鱼和宝藏）：防中途被顺手吃掉或扔掉，目标结束时交棒给 lastGoal。 */
    private final Map<String, Integer> inProgressGained = new LinkedHashMap<>();
    /** 手上这件事正在拿的：拿东西的引擎此刻在推进的那一串请求；引擎建好前是空的。 */
    private Supplier<List<ItemRequest>> acquiring = List::of;

    public ItemsInUse(ReadsItemTags tags) {
        this.tags = Objects.requireNonNull(tags, "tags");
    }

    /** 进行中任务刚收获一批物品（如钓鱼刚钓起的鱼与战利品）：立即纳入短期保护，直到动过背包的目标结束交棒。 */
    public void noteGained(Map<String, Integer> gained) {
        if (gained == null || gained.isEmpty()) return;
        for (var entry : gained.entrySet()) {
            String what = entry.getKey();
            int count = entry.getValue() == null ? 0 : entry.getValue();
            if (count > 0 && what != null && !what.isBlank() && !wantsFood(what)) {
                inProgressGained.merge(what, count, Integer::sum);
            }
        }
    }

    /** 离开世界时清空全部进行中与上一目标记录，不跨世界残留保护。 */
    public void clear() {
        lastGoal = Map.of();
        inProgressGained.clear();
    }

    /** 一个目标结束：动过背包的才记下它拿到的东西、换掉更早那个目标的；没有物品变化的不算"上一个目标"。 */
    public void goalFinished(List<Change> changes) {
        if (changes.stream().noneMatch(ItemsInUse::touchesBackpack)) return;
        Map<String, Integer> gained = new LinkedHashMap<>();
        for (Change change : changes) {
            // 要的本来就是吃的：拿来就是吃的，不留着。
            if (change.kind() == Change.Kind.ITEM_GAINED && change.count() > 0 && !change.what().isBlank()
                    && !wantsFood(change.what())) {
                gained.merge(change.what(), change.count(), Integer::sum);
            }
        }
        // 目标结束时把本趟进行中收获无缝交棒给 lastGoal，避免同一批收获被重复累加两遍。
        inProgressGained.clear();
        lastGoal = Map.copyOf(gained);
    }

    // 这条变化动没动背包：拿到、用掉、存走、丢掉、放下方块都算；拆方块、走路、点开门不算。
    private static boolean touchesBackpack(Change change) {
        return switch (change.kind()) {
            case ITEM_GAINED, ITEM_CONSUMED, ITEM_STORED, ITEM_DROPPED, BLOCK_PLACED -> true;
            default -> false;
        };
    }

    /** 目标要的是不是吃的那几类标签：能吃的口粮一大类，或 c:foods 与它下面的分类。点名的具体物品不算。 */
    static boolean wantsFood(String what) {
        if (!what.startsWith("#")) return false;
        String tag = what.substring(1);
        return tag.equals(EverydayFood.TAG) || tag.equals(FOOD_TAG_ROOT) || tag.startsWith(FOOD_TAG_ROOT + "/");
    }

    /** 接上拿东西的引擎：它此刻在推进的那一串请求就是手上正在拿的。 */
    public void watch(Supplier<List<ItemRequest>> acquiring) {
        this.acquiring = Objects.requireNonNull(acquiring, "acquiring");
    }

    @Override
    public int keep(String itemId) {
        Set<String> itemTags = tags.tagsOf(itemId);
        long keep = 0;
        for (var gained : lastGoal.entrySet()) {
            if (new WantedItem(gained.getKey()).matches(itemId, itemTags)) keep += gained.getValue();
        }
        for (var gained : inProgressGained.entrySet()) {
            if (new WantedItem(gained.getKey()).matches(itemId, itemTags)) keep += gained.getValue();
        }
        for (ItemRequest request : acquiring.get()) {
            if (request.wanted().matches(itemId, itemTags)) keep += request.count();
        }
        return keep >= ItemsToKeep.ALL ? ItemsToKeep.ALL : (int) keep;
    }
}
