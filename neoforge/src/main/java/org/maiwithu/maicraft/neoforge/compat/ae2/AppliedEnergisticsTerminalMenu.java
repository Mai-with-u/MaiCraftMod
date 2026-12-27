// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.ae2;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;

import appeng.api.config.Actionable;
import appeng.api.networking.IGrid;
import appeng.api.networking.IGridNode;
import appeng.api.networking.crafting.ICraftingSubmitResult;
import appeng.api.networking.crafting.UnsuitableCpus;
import appeng.api.networking.energy.IEnergySource;
import appeng.api.networking.security.IActionHost;
import appeng.api.networking.security.IActionSource;
import appeng.api.parts.IPartHost;
import appeng.api.stacks.AEFluidKey;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import appeng.api.storage.ITerminalHost;
import appeng.api.storage.MEStorage;
import appeng.api.storage.StorageHelper;
import appeng.helpers.InventoryAction;
import appeng.helpers.WirelessTerminalMenuHost;
import appeng.me.helpers.ActionHostEnergySource;
import appeng.menu.AEBaseMenu;
import appeng.menu.SlotSemantic;
import appeng.menu.SlotSemantics;
import appeng.menu.implementations.WirelessAccessPointMenu;
import appeng.menu.me.common.GridInventoryEntry;
import appeng.menu.me.common.IClientRepo;
import appeng.menu.me.common.MEStorageMenu;
import appeng.menu.me.crafting.CraftAmountMenu;
import appeng.menu.me.crafting.CraftConfirmMenu;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.neoforged.fml.loading.FMLEnvironment;

import org.maiwithu.maicraft.compat.ae2.Ae2TerminalMenu;

/**
 * ME 终端界面的双端读写实现：
 * <ul>
 *   <li>客户端路径：读取 AE2 终端界面上的网络连接状态与客户端存货表 {@code IClientRepo}，发 AE2 原生交互；</li>
 *   <li>服务端路径：不依赖 {@code IClientRepo}，直接从 {@code ITerminalHost} 的权威库存与电网合成服务读取存货，
 *   并在取货、装桶与下单时严格核对连接状态并通过 {@code StorageHelper.poweredExtraction/poweredInsert}
 *   真实消耗有线网格或无线终端电量，绝不绕过能量与距离校验。</li>
 * </ul>
 */
public final class AppliedEnergisticsTerminalMenu implements Ae2TerminalMenu {

    /** 服务端终端菜单实例级别的序号表：随菜单对象自动回收，避免反射访问菜单私有增量同步表。 */
    private final Map<MEStorageMenu, ServerSerialBook> serverBooks = new WeakHashMap<>();

    private static final class ServerSerialBook {
        private final Map<AEKey, Long> keyToSerial = new LinkedHashMap<>();
        private final Map<Long, AEKey> serialToKey = new LinkedHashMap<>();
        private long nextSerial = 1L;

        long serialFor(AEKey key) {
            Long existing = keyToSerial.get(key);
            if (existing != null) return existing;
            long assigned = nextSerial++;
            keyToSerial.put(key, assigned);
            serialToKey.put(assigned, key);
            return assigned;
        }

        AEKey keyFor(long serial) {
            return serialToKey.get(serial);
        }
    }

    // 界面背后的终端就是这一格这一面的那个部件对象，才算这台终端打开的。
    @Override public boolean belongsTo(AbstractContainerMenu menu, Level level, BlockPos block, Direction side) {
        return level != null
                && menu instanceof MEStorageMenu storage
                && level.getBlockEntity(block) instanceof IPartHost host
                && host.getPart(side) != null
                && storage.getHost() == host.getPart(side);
    }

    // 背后是拿在手里的无线终端（含无线合成终端）才算：主机就是那件物品的界面主机。
    @Override public boolean wirelessMenu(AbstractContainerMenu menu) {
        return menu instanceof MEStorageMenu storage && storage.getHost() instanceof WirelessTerminalMenuHost<?>;
    }

    // 访问点的界面：绑定就是在这份界面里点格子。
    @Override public boolean accessPointMenu(AbstractContainerMenu menu) {
        return menu instanceof WirelessAccessPointMenu;
    }

    // 绑定格与产出格按 AE2 给槽位标的用途认（MACHINE_INPUT / MACHINE_OUTPUT）。
    @Override public Optional<Integer> bindingInputSlot(AbstractContainerMenu menu) {
        return slotWithSemantic(menu, SlotSemantics.MACHINE_INPUT);
    }

    @Override public Optional<Integer> bindingOutputSlot(AbstractContainerMenu menu) {
        return slotWithSemantic(menu, SlotSemantics.MACHINE_OUTPUT);
    }

    private static Optional<Integer> slotWithSemantic(AbstractContainerMenu menu, SlotSemantic semantic) {
        if (!(menu instanceof AEBaseMenu base)) return Optional.empty();
        var slots = base.getSlots(semantic);
        return slots.isEmpty() ? Optional.empty() : Optional.of(slots.getFirst().index);
    }

    // 没连上的原因是服务端同步过来的那句（超出范围、没电、没频道）；服务端先刷新连接状态再读。
    @Override public Optional<String> unlinkedWhy(AbstractContainerMenu menu) {
        if (!(menu instanceof MEStorageMenu storage)) return Optional.empty();
        if (onServer(storage)) storage.broadcastChanges();
        if (storage.getLinkStatus().connected()) return Optional.empty();
        var why = storage.getLinkStatus().statusDescription();
        return why == null ? Optional.empty() : Optional.of(why.getString());
    }

    @Override public Optional<Boolean> linked(AbstractContainerMenu menu) {
        if (!(menu instanceof MEStorageMenu storage)) return Optional.empty();
        if (onServer(storage)) storage.broadcastChanges();
        return Optional.of(storage.getLinkStatus().connected());
    }

    // 只读表大小，包含还不能取用的流体等条目，防止观察大网络时每刻重建整份样品。
    @Override public int clientStockSize(AbstractContainerMenu menu) {
        if (!(menu instanceof MEStorageMenu storage) || !storage.getLinkStatus().connected()) return -1;
        IClientRepo repo = storage.getClientRepo();
        return repo == null ? -1 : repo.getAllEntries().size();
    }

    // 纯服务端直接读 ITerminalHost 权威库存与电网可合成表。
    @Override public Optional<List<StockEntry>> stock(AbstractContainerMenu menu) {
        if (!(menu instanceof MEStorageMenu storage)) return Optional.empty();
        IClientRepo repo = storage.getClientRepo();
        if (repo != null) {
            return Optional.of(readClientRepo(repo));
        }
        if (onServer(storage)) {
            return readServerStock(storage);
        }
        return Optional.empty();
    }

    private static List<StockEntry> readClientRepo(IClientRepo repo) {
        List<StockEntry> entries = new ArrayList<>();
        for (GridInventoryEntry entry : repo.getAllEntries()) {
            // 创造存储元件这类无限来源把件数报成整型上限：标成无限供应让展示单列清单，件数不再当真实库存数。
            boolean unlimited = entry.getStoredAmount() >= Integer.MAX_VALUE;
            if (entry.getWhat() instanceof AEItemKey item) {
                entries.add(new StockEntry(entry.getSerial(), item.toStack(1),
                        Math.max(0, entry.getStoredAmount()), entry.isCraftable(), false, unlimited));
            } else if (entry.getWhat() instanceof AEFluidKey fluid && fluid.getFluid().getBucket() != Items.AIR) {
                entries.add(new StockEntry(entry.getSerial(), new ItemStack(fluid.getFluid().getBucket()),
                        Math.max(0, entry.getStoredAmount()) / AEFluidKey.AMOUNT_BUCKET, false, true, unlimited));
            }
        }
        return List.copyOf(entries);
    }

    private Optional<List<StockEntry>> readServerStock(MEStorageMenu storage) {
        storage.broadcastChanges();
        if (!storage.getLinkStatus().connected()) return Optional.empty();
        ITerminalHost host = storage.getHost();
        if (host == null || host.getInventory() == null) return Optional.empty();
        ServerSerialBook book = serverBooks.computeIfAbsent(storage, ignored -> new ServerSerialBook());
        KeyCounter available = host.getInventory().getAvailableStacks();
        Set<AEKey> craftables = serverCraftables(storage);
        Map<AEKey, Long> combined = new LinkedHashMap<>();
        for (var entry : available) {
            if (entry.getKey() != null && entry.getLongValue() > 0L) {
                combined.put(entry.getKey(), entry.getLongValue());
            }
        }
        for (AEKey craftable : craftables) {
            combined.putIfAbsent(craftable, 0L);
        }
        List<StockEntry> entries = new ArrayList<>(combined.size());
        for (var entry : combined.entrySet()) {
            AEKey key = entry.getKey();
            long stored = Math.max(0L, entry.getValue());
            // 同客户端存货表的读法：达到整型上限的件数是"无限供应"的哨兵值，标出来单列清单。
            boolean unlimited = stored >= Integer.MAX_VALUE;
            boolean craftable = craftables.contains(key);
            long serial = book.serialFor(key);
            if (key instanceof AEItemKey item) {
                entries.add(new StockEntry(serial, item.toStack(1), stored, craftable, false, unlimited));
            } else if (key instanceof AEFluidKey fluid && fluid.getFluid().getBucket() != Items.AIR) {
                entries.add(new StockEntry(serial, new ItemStack(fluid.getFluid().getBucket()),
                        stored / AEFluidKey.AMOUNT_BUCKET, false, true, unlimited));
            }
        }
        return Optional.of(List.copyOf(entries));
    }

    // 整组取货：客户端发 SHIFT_CLICK；服务端经 StorageHelper.poweredExtraction 真实扣电取出并放入背包。
    @Override public void takeStack(AbstractContainerMenu menu, long serial) {
        if (!(menu instanceof MEStorageMenu storage)) return;
        if (!onServer(storage)) {
            storage.handleInteraction(serial, InventoryAction.SHIFT_CLICK);
            return;
        }
        serverTake(storage, serial, true);
    }

    // 取一件到光标：客户端发 PICKUP_SINGLE；服务端经 StorageHelper.poweredExtraction 真实扣电取出 1 件到光标。
    @Override public void takeOne(AbstractContainerMenu menu, long serial) {
        if (!(menu instanceof MEStorageMenu storage)) return;
        if (!onServer(storage)) {
            storage.handleInteraction(serial, InventoryAction.PICKUP_SINGLE);
            return;
        }
        serverTake(storage, serial, false);
    }

    // 光标空着 Shift 点流体：网络里有空桶就拿一只装满放进背包；服务端按真实电量扣空桶与 1000 mB 流体。
    @Override public void fillBucket(AbstractContainerMenu menu, long serial) {
        if (!(menu instanceof MEStorageMenu storage)) return;
        if (!onServer(storage)) {
            storage.handleInteraction(serial, InventoryAction.FILL_ITEM_MOVE_TO_PLAYER);
            return;
        }
        serverFillBucket(storage, serial);
    }

    // 下单合成：客户端发 AUTO_CRAFT；服务端直接按定位器打开 CraftAmountMenu。
    @Override public void requestCraft(AbstractContainerMenu menu, long serial) {
        if (!(menu instanceof MEStorageMenu storage)) return;
        if (!onServer(storage)) {
            storage.handleInteraction(serial, InventoryAction.AUTO_CRAFT);
            return;
        }
        storage.broadcastChanges();
        if (!storage.getLinkStatus().connected() || storage.getLocator() == null) return;
        if (!(storage.getPlayer() instanceof ServerPlayer serverPlayer) || !storage.stillValid(serverPlayer)) return;
        AEKey key = lookupServerKey(storage, serial);
        if (key != null) {
            CraftAmountMenu.open(serverPlayer, storage.getLocator(), key, key.getAmountPerUnit());
        }
    }

    @Override public boolean craftAmountMenu(AbstractContainerMenu menu) {
        return menu instanceof CraftAmountMenu;
    }

    // 定数量、不只补差额、算完就开工：CraftAmountMenu.confirm 本身双端原生支持。
    @Override public void confirmCraft(AbstractContainerMenu menu, int amount) {
        if (menu instanceof CraftAmountMenu craftAmount) craftAmount.confirm(amount, false, true);
    }

    @Override public Optional<CraftPlanPage> craftPlanPage(AbstractContainerMenu menu) {
        if (!(menu instanceof CraftConfirmMenu confirm)) return Optional.empty();
        if (onServer(confirm)) confirm.broadcastChanges();
        var plan = confirm.getPlan();
        List<String> missing = new ArrayList<>();
        if (plan != null && plan.isSimulation()) {
            for (var entry : plan.getEntries()) {
                if (entry.getMissingAmount() > 0) missing.add(entry.getWhat().getId() + " ×" + entry.getMissingAmount());
            }
        }
        Optional<CraftRefusal> refusal = Optional.empty();
        ICraftingSubmitResult submitted = confirm.submitError == null ? null : confirm.submitError.result();
        if (submitted != null && submitted.errorCode() != null) {
            int busy = 0;
            int tooSmall = 0;
            int offline = 0;
            String missingOne = "";
            if (submitted.errorDetail() instanceof UnsuitableCpus cpus) {
                busy = cpus.busy();
                tooSmall = cpus.tooSmall();
                offline = cpus.offline();
            } else if (submitted.errorDetail() instanceof GenericStack stack) {
                missingOne = stack.what().getId() + " ×" + stack.amount();
            }
            refusal = Optional.of(new CraftRefusal(submitted.errorCode().name(), busy, tooSmall, offline, missingOne));
        }
        return Optional.of(new CraftPlanPage(plan != null, missing, refusal));
    }

    // 客户端读 PendingCraftingJobs（经客户端隔离类）；专用服务端安全返回 false，由库存回读确认成品。
    @Override public boolean craftPending(ItemStack sample) {
        if (!FMLEnvironment.dist.isClient()) return false;
        AEItemKey key = AEItemKey.of(sample);
        return AppliedEnergisticsClientOnly.hasPendingCraftingJob(key);
    }

    // 编号 -1 指网络格子的空白处：MEStorageMenu.handleInteraction(-1, ...) 双端原生支持把光标放回网络。
    @Override public void putBack(AbstractContainerMenu menu) {
        if (menu instanceof MEStorageMenu storage) storage.handleInteraction(-1, InventoryAction.PICKUP_OR_SET_DOWN);
    }

    // 服务端从 MEStorage 真实扣电提取物品：先校验菜单有效性与光标可接纳性，整组放入背包、单件放上光标；
    // 放不下的优先退回 ME 网络，若退回时电网缺电或存满则掉落到角色脚下，绝不静默吞物。
    private void serverTake(MEStorageMenu storage, long serial, boolean wholeStack) {
        storage.broadcastChanges();
        if (!storage.getLinkStatus().connected()) return;
        if (!(storage.getPlayer() instanceof ServerPlayer serverPlayer) || !storage.stillValid(serverPlayer)) return;
        AEKey rawKey = lookupServerKey(storage, serial);
        if (!(rawKey instanceof AEItemKey itemKey)) return;
        ITerminalHost host = storage.getHost();
        if (host == null || host.getInventory() == null) return;
        ItemStack carried = storage.getCarried();
        if (!wholeStack && !canReceiveOnCursor(carried, itemKey)) return;
        IEnergySource energy = energySourceOf(host);
        MEStorage inv = host.getInventory();
        IActionSource source = IActionSource.ofPlayer(serverPlayer);
        int requestCount = wholeStack ? itemKey.getMaxStackSize() : 1;
        long extracted = StorageHelper.poweredExtraction(energy, inv, itemKey, requestCount, source);
        if (extracted <= 0L) return;
        ItemStack taken = itemKey.toStack((int) extracted);
        if (wholeStack) {
            serverPlayer.getInventory().add(taken);
            if (!taken.isEmpty()) {
                returnOrDropItem(serverPlayer, energy, inv, itemKey, taken.getCount(), source);
            }
        } else if (carried.isEmpty()) {
            storage.setCarried(taken);
        } else if (ItemStack.isSameItemSameComponents(carried, taken)
                && carried.getCount() + taken.getCount() <= carried.getMaxStackSize()) {
            carried.grow(taken.getCount());
            storage.setCarried(carried);
        } else {
            returnOrDropItem(serverPlayer, energy, inv, itemKey, taken.getCount(), source);
        }
        storage.broadcastChanges();
    }

    // 服务端用网络内空桶装满一桶流体放进背包：先模拟确认空桶与 1000 mB 流体齐全再实扣，
    // 若中途扣液不足则尽量回滚并将未能退回的空桶掉落给角色，背包满时将满桶安全掉落，绝不吞物。
    private void serverFillBucket(MEStorageMenu storage, long serial) {
        storage.broadcastChanges();
        if (!storage.getLinkStatus().connected()) return;
        if (!(storage.getPlayer() instanceof ServerPlayer serverPlayer) || !storage.stillValid(serverPlayer)) return;
        AEKey rawKey = lookupServerKey(storage, serial);
        if (!(rawKey instanceof AEFluidKey fluidKey) || fluidKey.getFluid().getBucket() == Items.AIR) return;
        ITerminalHost host = storage.getHost();
        if (host == null || host.getInventory() == null) return;
        IEnergySource energy = energySourceOf(host);
        MEStorage inv = host.getInventory();
        IActionSource source = IActionSource.ofPlayer(serverPlayer);
        AEItemKey bucketKey = AEItemKey.of(Items.BUCKET);
        if (inv.extract(bucketKey, 1L, Actionable.SIMULATE, source) < 1L
                || inv.extract(fluidKey, AEFluidKey.AMOUNT_BUCKET, Actionable.SIMULATE, source) < AEFluidKey.AMOUNT_BUCKET) {
            return;
        }
        long bucketTaken = StorageHelper.poweredExtraction(energy, inv, bucketKey, 1L, source);
        if (bucketTaken < 1L) return;
        long fluidTaken = StorageHelper.poweredExtraction(energy, inv, fluidKey, AEFluidKey.AMOUNT_BUCKET, source);
        if (fluidTaken < AEFluidKey.AMOUNT_BUCKET) {
            if (fluidTaken > 0L) StorageHelper.poweredInsert(energy, inv, fluidKey, fluidTaken, source);
            returnOrDropItem(serverPlayer, energy, inv, bucketKey, (int) bucketTaken, source);
            storage.broadcastChanges();
            return;
        }
        ItemStack filled = new ItemStack(fluidKey.getFluid().getBucket());
        if (!serverPlayer.getInventory().add(filled) && !filled.isEmpty()) {
            serverPlayer.drop(filled, false);
        }
        storage.broadcastChanges();
    }

    // 光标为空，或者与目标物品相同且堆叠未满时，才允许单件提取到光标。
    private static boolean canReceiveOnCursor(ItemStack carried, AEItemKey itemKey) {
        if (carried.isEmpty()) return true;
        return ItemStack.isSameItemSameComponents(carried, itemKey.toStack(1))
                && carried.getCount() < carried.getMaxStackSize();
    }

    // 退回 ME 网络；若电网缺电或存储已满导致未全部退回，将余量安全掉落到角色脚下防止吞物。
    private static void returnOrDropItem(ServerPlayer player, IEnergySource energy, MEStorage inv,
            AEItemKey itemKey, int count, IActionSource source) {
        if (count <= 0) return;
        long returned = StorageHelper.poweredInsert(energy, inv, itemKey, count, source);
        int leftover = count - (int) returned;
        if (leftover > 0) {
            player.drop(itemKey.toStack(leftover), false);
        }
    }

    private AEKey lookupServerKey(MEStorageMenu storage, long serial) {
        ServerSerialBook book = serverBooks.get(storage);
        return book == null ? null : book.keyFor(serial);
    }

    private static IEnergySource energySourceOf(ITerminalHost host) {
        if (host instanceof IEnergySource energy) return energy;
        if (host instanceof IActionHost actionHost) return new ActionHostEnergySource(actionHost);
        return IEnergySource.empty();
    }

    private static boolean onServer(AEBaseMenu menu) {
        return menu.getPlayer() instanceof ServerPlayer;
    }

    private static Set<AEKey> serverCraftables(MEStorageMenu storage) {
        IGridNode node = storage.getGridNode();
        if (node == null && storage.getHost() instanceof WirelessTerminalMenuHost<?> wireless) {
            node = wireless.getActionableNode();
        }
        IGrid grid = node == null ? null : node.getGrid();
        if (grid == null) return Collections.emptySet();
        return grid.getCraftingService().getCraftables(storage::isKeyVisible);
    }
}
