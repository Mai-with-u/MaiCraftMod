// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.menu.layout;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import org.maiwithu.maicraft.behavior.menu.MenuSlots;
import org.maiwithu.maicraft.behavior.menu.MoveConfirmation;
import org.maiwithu.maicraft.behavior.menu.OpenScreen;
import org.maiwithu.maicraft.behavior.menu.spi.MenuLayoutProof;

/**
 * 界面布局：判断一个容器界面两侧各是哪些槽、能否安全点击的纯函数。
 *
 * <p>只认界面类型注册 ID 证明得了的布局：角色侧主背包 36 格齐全（27 主背包 + 9 快捷栏，按背包格号 0–35 认）即认，
 * 同属角色背包的附加格（盔甲、副手，背包格号 36–40）不参与分侧也不点；容器侧是剩下的槽。
 * 六族原版界面（只存箱族、熔炉族、合成台、石切台、附魔台、交易）内建为证明条目，是哪一种界面与两侧怎么分
 * 都从同一张条目表回答；认不出的模组界面给"证明不了"的结论，调用方以不支持结束，不照着普通箱子的样子乱点。
 * 模组界面的证明由联动模组登记（MenuLayoutProof），只证明模组自己的界面，不能改写原版条目。
 *
 * <p>机器槽（熔炉的燃料与产出格）放进去的物品可能在放置回显到达前就被吃掉，
 * 搬运确认对这些槽换用"源格确切减少 + 光标空"的核对（见 {@link MoveConfirmation}）。
 */
public final class MenuLayout {

    /**
     * 只存东西的普通容器界面：容器侧每个槽的放取都按普通槽核对。
     * 这里是菜单类型的注册 ID，不是方块 ID：箱子、木桶、末影箱用 generic_9x1 到 generic_9x6（大箱子是 9x6），
     * 发射器与投掷器用 generic_3x3，潜影盒与漏斗有自己的菜单类型。类别：游戏事实（原版菜单类型注册表）。
     */
    private static final Set<String> PLAIN_STORAGE = Set.of(
            "minecraft:generic_9x1", "minecraft:generic_9x2", "minecraft:generic_9x3",
            "minecraft:generic_9x4", "minecraft:generic_9x5", "minecraft:generic_9x6",
            "minecraft:generic_3x3", "minecraft:shulker_box", "minecraft:hopper");

    /** 熔炉一族：第 0 格是投入口，第 1 格是燃料槽，第 2 格是产出格。 */
    private static final Set<String> FURNACE_LIKE = Set.of(
            "minecraft:furnace", "minecraft:blast_furnace", "minecraft:smoker");

    /** 合成台：容器侧第 0 格是产出格，其余九格是合成格。 */
    private static final Set<String> CRAFTING = Set.of("minecraft:crafting");

    /** 石切台：第 0 格是投入口，第 1 格是产出格。 */
    private static final Set<String> STONECUTTER = Set.of("minecraft:stonecutter");

    /** 附魔台：容器侧只有第 0、1 两格工作槽（第 0 格放待附魔物品、第 1 格放青金石），三个按钮不在槽位里。 */
    private static final Set<String> ENCHANTING = Set.of("minecraft:enchantment");

    /** 和村民、流浪商人交易的界面。类别：游戏事实（原版菜单类型注册表）；报价另经交易的读取接口（ReadsTradeMenu）读。 */
    private static final String MERCHANT = "minecraft:merchant";

    /** 角色侧主背包固定 36 格：27 格主背包 + 9 格快捷栏，按背包格号 0–35 认。 */
    private static final int PLAYER_SLOTS = 36;

    /**
     * 原版各族的内建证明条目：是哪一种界面与两侧怎么分同出一表，联动模组的证明挡在这张表后面。
     * 每族管哪些菜单类型注册 ID、是哪一种界面、两侧怎么分；各族注册 ID 互不相交，条目顺序不影响结论。
     */
    private static final List<VanillaFamily> VANILLA_FAMILIES = List.of(
            new VanillaFamily(OpenScreen.Kind.STORAGE, PLAIN_STORAGE, MenuLayout::storageSides),
            new VanillaFamily(OpenScreen.Kind.CRAFTING_TABLE, CRAFTING, MenuLayout::craftingSides),
            new VanillaFamily(OpenScreen.Kind.FURNACE, FURNACE_LIKE, MenuLayout::furnaceSides),
            new VanillaFamily(OpenScreen.Kind.STONECUTTER, STONECUTTER, MenuLayout::craftingSides),
            new VanillaFamily(OpenScreen.Kind.ENCHANTING_TABLE, ENCHANTING, MenuLayout::enchantingSides),
            new VanillaFamily(OpenScreen.Kind.ANVIL, Set.of("minecraft:anvil"), MenuLayout::twoInputsAndResult),
            new VanillaFamily(OpenScreen.Kind.TRADE, Set.of(MERCHANT), MenuLayout::twoInputsAndResult));

    private MenuLayout() {}

    /** 一族原版界面的内建证明条目：管哪些菜单类型注册 ID、是哪一种界面、两侧怎么分。 */
    private record VanillaFamily(OpenScreen.Kind kind, Set<String> menuTypes, Sides sides) {

        /** 这一族两侧怎么分：核对容器侧形状后给出两侧槽位号，形状对不上时给写明原因的不支持。 */
        interface Sides {
            Layout classify(String typeId, List<Integer> playerSlots, List<Integer> containerSlots);
        }

        /** 按菜单类型找内建条目：六族都不认的给空。 */
        static Optional<VanillaFamily> of(String menuTypeId) {
            for (VanillaFamily family : VANILLA_FAMILIES) {
                if (family.menuTypes().contains(menuTypeId)) return Optional.of(family);
            }
            return Optional.empty();
        }
    }

    /** 只存箱族：容器侧每个槽的放取都按普通槽核对，没有机器槽。 */
    private static Layout storageSides(String typeId, List<Integer> playerSlots, List<Integer> containerSlots) {
        return new Supported(playerSlots, containerSlots, Set.of());
    }

    /** 合成台与石切台：产出格只会被拿走不会被塞进，点击都按普通槽核对。 */
    private static Layout craftingSides(String typeId, List<Integer> playerSlots, List<Integer> containerSlots) {
        return new Supported(playerSlots, containerSlots, Set.of());
    }

    /** 熔炉一族：投入口在 0、燃料槽在 1、产出格在 2；燃料和产出按机器槽核对，投入口当普通槽。 */
    private static Layout furnaceSides(String typeId, List<Integer> playerSlots, List<Integer> containerSlots) {
        if (containerSlots.size() < 3) {
            return new Unsupported("界面类型 " + typeId + " 的容器侧不足 3 格，证明不了熔炉布局");
        }
        return new Supported(playerSlots, containerSlots, Set.of(1, 2));
    }

    /** 附魔台：容器侧的两格工作槽都按普通槽核对：放进去的东西不会被立刻吃掉，附魔按按钮结算。 */
    private static Layout enchantingSides(String typeId, List<Integer> playerSlots, List<Integer> containerSlots) {
        if (containerSlots.size() != 2) {
            return new Unsupported("界面类型 " + typeId + " 的容器侧不是两格工作槽，证明不了附魔台布局");
        }
        return new Supported(playerSlots, containerSlots, Set.of());
    }

    /**
     * 交易和铁砧的容器侧固定三格：0/1 输入、2 结果，都按普通槽核对；
     * 槽位分布全仓只写这一份，交易认领界面的分侧读数也从 Supported 结论里拿槽号，不自己记一份。
     * 报价列表与成交另经交易的读取接口读，选报价是菜单按钮不是格子。
     */
    private static Layout twoInputsAndResult(String typeId, List<Integer> playerSlots, List<Integer> containerSlots) {
        if (!List.of(0, 1, 2).equals(containerSlots)) {
            String shape = MERCHANT.equals(typeId) ? "三格交易格" : "铁砧的两个输入格和一个结果格";
            return new Unsupported("界面类型 " + typeId + " 的容器侧应为" + shape);
        }
        return new Supported(playerSlots, containerSlots, Set.of());
    }

    /**
     * 按菜单类型认是哪一种界面，和分侧判断用的是同一张内建条目表：
     * 原版里不在条目上的（酿造台……）算别的原版界面，命名空间不是 minecraft 的算模组界面。
     */
    public static OpenScreen.Kind kindOf(String menuTypeId) {
        String typeId = menuTypeId == null ? "" : menuTypeId.toLowerCase(Locale.ROOT);
        Optional<VanillaFamily> family = VanillaFamily.of(typeId);
        if (family.isPresent()) return family.get().kind();
        return typeId.startsWith("minecraft:") ? OpenScreen.Kind.OTHER_VANILLA : OpenScreen.Kind.MOD;
    }

    /** 判断结论：证明了两侧怎么分，或者承认证明不了。 */
    public sealed interface Layout {
    }

    /** 证明得了的布局：两侧的槽位号，以及容器侧里要按机器槽核对的槽位。 */
    public record Supported(List<Integer> playerSlots, List<Integer> containerSlots,
                            Set<Integer> machineSlots) implements Layout {
    }

    /** 证明不了的布局：界面类型认不出，或两侧的形状对不上已知的样子。 */
    public record Unsupported(String reason) implements Layout {
    }

    /**
     * 分侧判断：读界面的类型与每个槽位背后装的是谁，给出两侧槽位号。
     * 角色侧主背包不足 36 格、或界面类型不在已证明的清单里，都按证明不了处理。
     */
    public static Layout classify(MenuSlots slots) {
        return classify(slots, type -> null);
    }

    /**
     * 分侧判断，带上联动模组证明过的界面：角色侧先核对主背包 36 格齐全，再按界面类型找原版的样子或模组的证明。
     *
     * @param modProofs 按界面类型（小写注册 ID）查模组的证明；没有时给 null
     */
    static Layout classify(MenuSlots slots, Function<String, MenuLayoutProof> modProofs) {
        String typeId = slots.menuTypeId() == null ? "" : slots.menuTypeId().toLowerCase(Locale.ROOT);
        List<Integer> playerSlots = new ArrayList<>();
        List<Integer> containerSlots = new ArrayList<>();
        for (int slot = 0; slot < slots.slotCount(); slot++) {
            if (!slots.playerBacked(slot)) {
                containerSlots.add(slot);
                continue;
            }
            // 角色背包的附加格（盔甲、副手，背包格号 36–40）不参与分侧也不点：
            // 机器界面常把它们挂在界面上，不挡主背包 36 格齐全的界面认侧，也不混进容器那一侧。
            int inventoryIndex = slots.playerInventoryIndex(slot);
            if (inventoryIndex >= 0 && inventoryIndex < PLAYER_SLOTS) playerSlots.add(slot);
        }
        // 角色侧主背包必须恰好 36 格：多出来或少了都说明这个界面的分侧方式和已知的对不上，不冒充认得出；
        // 只有经联动模组显式证明的无玩家槽子页（例如 AE2 自动合成的填数量页与确认页）在 0 格玩家槽时才放行给对应证明。
        if (playerSlots.size() != PLAYER_SLOTS) {
            MenuLayoutProof proof = modProofs.apply(typeId);
            if (proof != null && playerSlots.isEmpty() && proof.allowsSlotlessPlayerSide(typeId)) {
                return proof.classify(slots, List.of(), List.copyOf(containerSlots));
            }
            return new Unsupported("角色侧是 " + playerSlots.size() + " 格而不是 36 格，证明不了两侧怎么分");
        }
        // 原版界面从内建条目表回答两侧怎么分：识别与分侧同出一表，模组的证明改写不了。
        Optional<VanillaFamily> family = VanillaFamily.of(typeId);
        if (family.isPresent()) {
            return family.get().sides().classify(typeId, List.copyOf(playerSlots), List.copyOf(containerSlots));
        }
        // 联动模组证明过的界面：按它的证明分侧；证明的是模组自己的界面，原版类型走不到这里。
        MenuLayoutProof proof = modProofs.apply(typeId);
        if (proof != null) {
            return proof.classify(slots, List.copyOf(playerSlots), List.copyOf(containerSlots));
        }
        // 没证明过的模组界面：不是"当作普通箱子试试"，而是承认两侧的行为证明不了。
        return new Unsupported("认不出界面类型 " + typeId + " 的布局，证明不了两侧怎么分，不点击");
    }
}
