// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.extendedae;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;

import org.maiwithu.maicraft.ability.machine.spi.ItemSettings;
import org.maiwithu.maicraft.ability.machine.spi.MachineSetting;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.task.Action;

/**
 * ExtendedAE 无限水元件与无限圆石元件（{@code extendedae:infinity_water_cell} /
 * {@code extendedae:infinity_cobblestone_cell}）的物品设置适配：
 * 客户端从物品直读固定认的键（record）与待机耗电；两件都没有界面、没有配置，不提供任何改动项。
 */
public final class UnlimitedCellItemSettings implements ItemSettings {

    public static final String UNLIMITED_WATER_CELL = "extendedae:infinity_water_cell";
    public static final String UNLIMITED_COBBLESTONE_CELL = "extendedae:infinity_cobblestone_cell";

    private final ExtendedAeCompat compat;
    private final Function<ItemStack, String> itemIdReader;

    public UnlimitedCellItemSettings(ExtendedAeCompat compat) {
        this(compat, UnlimitedCellItemSettings::itemIdOf);
    }

    /** 离线测试用：替身读物品 ID，不依赖游戏注册表里装没装模组物品。 */
    UnlimitedCellItemSettings(ExtendedAeCompat compat, Function<ItemStack, String> itemIdReader) {
        this.compat = Objects.requireNonNull(compat, "compat");
        this.itemIdReader = Objects.requireNonNull(itemIdReader, "itemIdReader");
    }

    @Override public boolean covers(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        String id = itemIdReader.apply(stack);
        return UNLIMITED_WATER_CELL.equals(id) || UNLIMITED_COBBLESTONE_CELL.equals(id);
    }

    @Override public List<MachineSetting> settings(ItemStack stack) {
        if (!covers(stack)) return List.of();
        Optional<ExtendedAeReads.UnlimitedCellView> found =
                compat.call("读取无限元件状态", () -> compat.reads().unlimitedCellItem(stack));
        if (found.isEmpty()) return List.of();
        ExtendedAeReads.UnlimitedCellView cell = found.get();
        List<MachineSetting> out = new ArrayList<>();
        out.add(new MachineSetting("record", cell.recordId(), List.of(),
                "这块元件固定认的东西；网络读数里它把这种东西报成无限供应"));
        out.add(new MachineSetting("idle_drain", formatAmount(cell.idleDrain()), List.of(),
                "待机耗电（AE/刻，默认 8，按服务端配置可能不同）；不带电、不能进充能器补电"));
        return List.copyOf(out);
    }

    // 无限元件没有任何可配置项：没有界面也没有模式，change 恒给空。
    @Override public Optional<Action> change(int inventorySlot, Map<String, String> wanted, Permissions permissions) {
        return Optional.empty();
    }

    private static String itemIdOf(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }

    /** 数值读数保留最多一位小数、整数不带小数点。 */
    private static String formatAmount(double value) {
        if (value == Math.rint(value)) return Long.toString((long) value);
        return String.format(Locale.ROOT, "%.1f", value);
    }
}
