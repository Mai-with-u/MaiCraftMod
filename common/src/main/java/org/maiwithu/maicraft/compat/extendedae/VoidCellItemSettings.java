// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.extendedae;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;

import org.maiwithu.maicraft.ability.machine.spi.ItemSettings;
import org.maiwithu.maicraft.ability.machine.spi.MachineSetting;
import org.maiwithu.maicraft.behavior.menu.client.HeldItemMenuOpening;
import org.maiwithu.maicraft.behavior.menu.action.MenuModAction;
import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.task.Action;

/**
 * ExtendedAE 虚空元件（{@code extendedae:void_cell}）的物品设置适配：
 * 客户端从物品组件直读销毁模式（trash / matter_balls / singularity）、已攒销毁量、
 * 存着的产物与过滤清单概要（具体清单引导去元件工作台读数，不在这里抄一遍）；
 * 配置 mode 时把元件换到主手普通右键打开它自己的配置界面，经 glodium 动作包
 * {@code set}（模式序号）切换，确认菜单 mode 与物品组件一致后关窗；读回不一致按未生效收场。
 * 过滤清单与升级卡不在这里配置：它是 {@code ICellWorkbenchItem}，走元件工作台既有通路。
 */
public final class VoidCellItemSettings implements ItemSettings {

    public static final String VOID_CELL = "extendedae:void_cell";
    public static final String KEY_MODE = "mode";
    /** 三档销毁模式名，顺序与游戏 {@code VoidMode} 枚举序号一致。F 游戏事实。 */
    public static final List<String> MODES = List.of("trash", "matter_balls", "singularity");

    private final ExtendedAeCompat compat;
    private final PlayerServices services;
    private final Function<ItemStack, String> itemIdReader;
    /** 离线测试用的开窗者覆盖；生产为空，走"换主手右键打开"的真实开窗。 */
    private final Supplier<MenuOpening> openingOverride;

    public VoidCellItemSettings(ExtendedAeCompat compat, PlayerServices services) {
        this(compat, services, VoidCellItemSettings::itemIdOf, null);
    }

    /** 离线测试用：替身读物品 ID、替身开窗，不依赖游戏注册表与客户端。 */
    VoidCellItemSettings(ExtendedAeCompat compat, PlayerServices services,
            Function<ItemStack, String> itemIdReader, Supplier<MenuOpening> openingOverride) {
        this.compat = Objects.requireNonNull(compat, "compat");
        this.services = Objects.requireNonNull(services, "services");
        this.itemIdReader = Objects.requireNonNull(itemIdReader, "itemIdReader");
        this.openingOverride = openingOverride;
    }

    @Override public boolean covers(ItemStack stack) {
        return stack != null && !stack.isEmpty() && VOID_CELL.equals(itemIdReader.apply(stack));
    }

    @Override public List<MachineSetting> settings(ItemStack stack) {
        if (!covers(stack)) return List.of();
        Optional<ExtendedAeReads.VoidCellItemView> found =
                compat.call("读取虚空元件状态", () -> compat.reads().voidCellItem(stack));
        if (found.isEmpty()) return List.of();
        ExtendedAeReads.VoidCellItemView cell = found.get();
        List<MachineSetting> out = new ArrayList<>();
        out.add(new MachineSetting(KEY_MODE, cell.mode(), MODES,
                "销毁模式：trash（只销毁）/ matter_balls（每 256 点销毁量攒 1 个物质球）/ singularity（每 256000 点攒 1 个奇点）"));
        out.add(readOnly("void_energy", formatAmount(cell.voidEnergy()),
                "已攒的销毁量；攒满当前模式门槛就折算成产物存进元件"));
        out.add(readOnly("stored", cell.stored().isEmpty() ? "empty" : String.join("、", cell.stored()),
                "元件里存着的产物（ae2:matter_ball / ae2:singularity），进了 ME 网络可用存货，从终端照常取"));
        out.add(readOnly("filter_summary", cell.filterSummary(),
                "过滤清单概要；具体 63 格清单在元件工作台（ae2:cell_workbench）的读数里看"));
        out.add(readOnly("idle_drain", formatAmount(cell.idleDrain()),
                "待机耗电（AE/刻）"));
        return List.copyOf(out);
    }

    @Override public Optional<Action> change(int inventorySlot, Map<String, String> wanted, Permissions permissions) {
        if (wanted == null || wanted.size() != 1 || !wanted.containsKey(KEY_MODE)) return Optional.empty();
        Optional<String> normalized = normalizeMode(wanted.get(KEY_MODE));
        if (normalized.isEmpty()) return Optional.empty();
        String modeName = normalized.get();
        int ordinal = MODES.indexOf(modeName);
        return Optional.of(new MenuModAction(
                // 虚空元件手持普通右键打开它自己的配置界面（无物品槽的纯配置小窗）；离线测试换替身开窗。
                openingOverride != null ? openingOverride.get()
                        : new HeldItemMenuOpening(VOID_CELL, services.menuLayouts(), services.toMainhand(),
                                services.interactions(), services.context()),
                () -> compat.voidCellMenuOpen(),
                () -> compat.voidCellMenuMode() == ordinal,
                () -> compat.sendGenericAction("set", ordinal),
                () -> compat.voidCellMenuMode() == ordinal,
                () -> { },
                "把虚空元件销毁模式切到 " + modeName));
    }

    /** 规范化销毁模式名；认不出给空。 */
    public static Optional<String> normalizeMode(String raw) {
        if (raw == null || raw.isBlank()) return Optional.empty();
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        return MODES.contains(lower) ? Optional.of(lower) : Optional.empty();
    }

    private static String itemIdOf(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }

    private static MachineSetting readOnly(String key, String value, String description) {
        return new MachineSetting(key, value, List.of(), description);
    }

    /** 数值读数保留最多一位小数、整数不带小数点。 */
    private static String formatAmount(double value) {
        if (value == Math.rint(value)) return Long.toString((long) value);
        return String.format(Locale.ROOT, "%.1f", value);
    }
}
