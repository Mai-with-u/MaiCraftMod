// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.ae2;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;

import net.minecraft.world.inventory.AbstractContainerMenu;

import org.maiwithu.maicraft.behavior.inventory.spi.NetworkStorage;
import org.maiwithu.maicraft.behavior.menu.MenuChannel;
import org.maiwithu.maicraft.behavior.menu.MenuSession;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * {@code use} 点开一台 ME 终端（线缆面板终端或随身无线终端）后的查看动作：
 * 等待网络连接状态与网络存货表同步完（连续多刻看存货条数是否稳定），
 * 将看到的网络状态与存货写入 {@link SeenNetworkStock}、整理成可直接展示的文字摘要，再经 {@link MenuSession} 关上界面。
 */
final class TerminalMenuLook implements NetworkStorage.TerminalLook {

    /** 点开后等网络连接状态与存货表同步过来的期限（刻），与取货打开核对一致。 */
    static final int STOCK_WAIT_TICKS = 40;
    /** 任务摘要与结果详情都带存货，给同一回包里的其他动作和说明留位置。 */
    private static final int SUMMARY_CHARS = 8_000;
    /** 摘要末尾最多点名几种可下单合成样板与几种无限供应物品；超出部分给总数。 */
    private static final int MAX_LISTED_CRAFTABLE = 10;
    private static final int MAX_LISTED_UNLIMITED = 10;

    /** 同步完成后把网络状态与存货写进记忆的回调。 */
    @FunctionalInterface
    interface RemembersStock {
        void record(boolean linked, List<Ae2TerminalMenu.StockEntry> stock, boolean complete);
    }

    private enum Stage { WAIT_SYNC, CLOSE, DONE }

    private final MenuChannel channel;
    private final Supplier<AbstractContainerMenu> rawMenu;
    private final Ae2Compat compat;
    private final RemembersStock remember;
    private Stage stage = Stage.WAIT_SYNC;
    private int waited;
    private final StockSync sync = new StockSync();
    private int disconnectedTicks;
    private String summary;
    private MenuSession session;

    TerminalMenuLook(MenuChannel channel, Supplier<AbstractContainerMenu> rawMenu, Ae2Compat compat,
            RemembersStock remember) {
        this.channel = Objects.requireNonNull(channel, "channel");
        this.rawMenu = Objects.requireNonNull(rawMenu, "rawMenu");
        this.compat = Objects.requireNonNull(compat, "compat");
        this.remember = Objects.requireNonNull(remember, "remember");
    }

    @Override public Optional<String> summary() {
        return Optional.ofNullable(summary);
    }

    @Override public ActionStatus tick(TickContext tick) {
        return switch (stage) {
            case WAIT_SYNC -> waitSync(tick);
            case CLOSE -> closeMenu(tick);
            case DONE -> ActionStatus.done();
        };
    }

    // 连接状态与存货分开发来。断开时即使没有存货表也能说明原因，不能沿用断开前的存货。
    private ActionStatus waitSync(TickContext tick) {
        if (!channel.stillOpen()) {
            stage = Stage.DONE;
            return ActionStatus.done();
        }
        AbstractContainerMenu raw = rawMenu.get();
        Optional<Boolean> linked = raw == null ? Optional.empty() : compat.networkLinked(raw);
        boolean disconnected = linked.isPresent() && !linked.get();
        disconnectedTicks = disconnected ? disconnectedTicks + 1 : 0;
        if (disconnectedTicks > StockSync.STABLE_TICKS) {
            remember.record(false, List.of(), false);
            summary = formatSummary(false, compat.unlinkedWhy(raw).orElse(null), List.of());
            stage = Stage.CLOSE;
            return ActionStatus.progressed();
        }
        // 客户端等待期间只看条目数，确认稳定时再复制样品。纯服务端能当场读整张表。
        boolean server = tick.player() != null && tick.player().gameLevel() != null
                && !tick.player().gameLevel().isClientSide();
        int size = linked.orElse(false) && !server ? compat.clientStockSize(raw) : -1;
        sync.sample(size);
        boolean complete = server || sync.complete(size);
        if (size >= 0 && !complete && !sync.timedOut()) return ActionStatus.running();
        Optional<List<Ae2TerminalMenu.StockEntry>> stock = linked.orElse(false) && (server || size >= 0)
                ? compat.networkStock(raw) : Optional.empty();
        if (stock.isEmpty()) {
            if (++waited > STOCK_WAIT_TICKS || sync.timedOut()) {
                // 未读到表时由用东西的任务说明未同步，不生成看清库存的结果。
                stage = Stage.CLOSE;
            }
            return ActionStatus.running();
        }
        remember.record(true, stock.get(), complete);
        summary = complete ? formatSummary(true, null, stock.get())
                : "网络存货未同步完成，已看到的部分可查 world_memory 的 network_stock";
        stage = Stage.CLOSE;
        return ActionStatus.progressed();
    }

    // 经界面会话关上刚点开的终端界面；界面先一步被关掉也算完成。
    private ActionStatus closeMenu(TickContext tick) {
        if (session == null) {
            MenuSession.Claim claim = MenuSession.claim(channel);
            if (claim instanceof MenuSession.Claim.Refused) {
                if (channel.stillOpen()) channel.requestClose();
                stage = Stage.DONE;
                return ActionStatus.done();
            }
            session = ((MenuSession.Claim.Owned) claim).session();
        }
        long clientTick = tick.player() == null ? tick.gameTick() : tick.player().clientTick();
        return switch (session.closeNow(channel, clientTick)) {
            case MenuSession.Closing.Closed closed -> {
                stage = Stage.DONE;
                yield ActionStatus.done();
            }
            case MenuSession.Closing.Failed failed -> ActionStatus.failed(failed.problem());
            default -> ActionStatus.running();
        };
    }

    // 任务中途被取消而终端界面还开着时，主动请求游戏关一次，不把终端界面留在屏幕上。
    @Override public void close() {
        if (stage != Stage.DONE && channel.stillOpen()) {
            channel.requestClose();
        }
    }

    @Override public String describe() {
        return stage == Stage.WAIT_SYNC ? "等 ME 终端的网络存货同步完" : "关上点开的 ME 终端界面";
    }

    /** 把终端界面的连接状态、现货、无限供应与样板整理成 {@code use} 结果里可读的一段摘要文字。 */
    static String formatSummary(boolean linked, String unlinkedWhy, List<Ae2TerminalMenu.StockEntry> stock) {
        if (!linked) {
            String why = unlinkedWhy == null || unlinkedWhy.isBlank() ? "终端未显示原因" : unlinkedWhy;
            return "没连上 ME 网络（" + why + "）";
        }
        // 用东西点开时和稍后查记忆时按同一口径合并变体、区分无限来源和样板。
        var current = SeenNetworkStock.current(stock);
        Map<String, Long> storedByItem = current.storedByItem();
        Set<String> craftable = new TreeSet<>(current.craftableItems());
        Set<String> unlimited = new TreeSet<>(current.unlimitedItems());
        String craftSuffix = formatCraftableSuffix(craftable);
        if (storedByItem.isEmpty() && unlimited.isEmpty()) {
            return craftable.isEmpty() ? "空的（已连上 ME 网络，0 种物品）"
                    : "没有现货（已连上 ME 网络" + craftSuffix + "）";
        }
        List<String> lines = new ArrayList<>(storedByItem.size());
        if (!storedByItem.isEmpty()) {
            List<Map.Entry<String, Long>> sorted = new ArrayList<>(storedByItem.entrySet());
            sorted.sort(Comparator.<Map.Entry<String, Long>>comparingLong(Map.Entry::getValue).reversed()
                    .thenComparing(Map.Entry::getKey));
            // 任务结果只列出大仓库的部分现货时，报清总数并给出能继续筛选的入口。
            int chars = 0;
            for (Map.Entry<String, Long> entry : sorted) {
                String line = entry.getKey() + " ×" + entry.getValue();
                chars += line.length() + 1;
                if (chars > SUMMARY_CHARS) {
                    lines.add("还有 " + (sorted.size() - lines.size())
                            + " 种，查 observe(what=world_memory, sections=[network_stock], query=物品名或标签)");
                    break;
                }
                lines.add(line);
            }
            return String.join("、", lines) + "（共 " + storedByItem.size() + " 种物品"
                    + formatUnlimitedSuffix(unlimited) + craftSuffix + "）";
        }
        // 网络里只有报不出件数的无限供应：也如实列出来，不当成空网络。
        return "没有报得出件数的现货（已连上 ME 网络；无限供应：" + formatNames(unlimited, MAX_LISTED_UNLIMITED)
                + craftSuffix + "）";
    }

    private static String formatCraftableSuffix(Set<String> craftable) {
        if (craftable.isEmpty()) return "";
        return "；可下单合成：" + formatNames(craftable, MAX_LISTED_CRAFTABLE);
    }

    // 点名清单：不超过上限就全列，超出点前几名再报总数。
    private static String formatNames(Set<String> names, int maxListed) {
        List<String> list = List.copyOf(names);
        if (list.size() <= maxListed) {
            return String.join("、", list);
        }
        return String.join("、", list.subList(0, maxListed)) + " 等 " + list.size() + " 种";
    }

    // 无限供应物品跟在件数清单后面点名：这是"能无限供"的事实，不是大数字。
    private static String formatUnlimitedSuffix(Set<String> unlimited) {
        if (unlimited.isEmpty()) return "";
        return "；无限供应：" + formatNames(unlimited, MAX_LISTED_UNLIMITED);
    }
}
