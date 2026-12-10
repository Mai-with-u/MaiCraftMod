// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.mekanism;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

import org.maiwithu.maicraft.ability.machine.spi.ExchangePoint;
import org.maiwithu.maicraft.ability.machine.spi.MachineSetting;

/**
 * Mekanism 侧面配置与自动弹出的设置项，纯函数：
 * <ul>
 *   <li>侧面方向模式键写成 {@code side.方向.介质}（例如 {@code side.north.item}），值是那一面现在的模式
 *   （none、input、output、input_output、energy……）。物品、流体、能量三种能改；化学品与热只读。
 *   改一下就是手持配置器、调到那种介质的模式、潜行右键那一面，模式循环往后挪一格。</li>
 *   <li>自动弹出开关写成 {@code eject.介质}（{@code eject.item}、{@code eject.fluid}、{@code eject.chemical}），
 *   值为 on / off（未打开界面同步过时为 unknown）。修改时走过去空手打开机器界面、同步并切换。</li>
 * </ul>
 */
final class SideSettings {

    /** 能配侧面方向的介质：物品、流体、能量（化学品只读不接配置器）。 */
    static final List<String> CHANGEABLE = List.of("item", "fluid", "energy");
    /** 支持自动弹出开关的介质：物品、流体、化学品。 */
    static final List<String> EJECTABLE = List.of("item", "fluid", "chemical");
    /** 客户端尚未打开界面同步过自动弹出开关时的读数。 */
    static final String UNKNOWN = "unknown";

    /** 键拆出来的方向与介质。 */
    record Key(Direction side, String medium) {
    }

    private SideSettings() {
    }

    /** 这台机器能改的每一面每一种介质，加上支持自动弹出开关的各介质开关项。 */
    static List<MachineSetting> of(MekanismReads.SideConfig config) {
        return of(config, config.ejecting());
    }

    /** 结合已知自动弹出开关读数生成整组设置项（侧面方向模式 + eject.介质开关）。 */
    static List<MachineSetting> of(MekanismReads.SideConfig config, Map<String, Boolean> knownEject) {
        List<MachineSetting> settings = new ArrayList<>();
        for (String medium : CHANGEABLE) {
            Map<Direction, String> sides = config.sides().get(medium);
            if (sides == null) continue;
            List<String> choices = config.choices().getOrDefault(medium, List.of());
            for (Direction side : Direction.values()) {
                settings.add(new MachineSetting(key(side, medium), sides.getOrDefault(side, "none"), choices,
                        side.getName() + " 面的" + mediumName(medium) + "：手持配置器调到这种介质，潜行右键这一面往后换一种"));
            }
        }
        Map<String, Boolean> ejects = knownEject == null ? Map.of() : knownEject;
        for (String medium : EJECTABLE) {
            if (!config.ejectable().contains(medium) && !ejects.containsKey(medium)) continue;
            String value = ejects.containsKey(medium) ? (ejects.get(medium) ? "on" : "off") : UNKNOWN;
            settings.add(new MachineSetting(ejectKey(medium), value, List.of("on", "off"),
                    mediumName(medium) + "自动弹出开关：on 把出口里的" + mediumName(medium)
                            + "自动推到相邻箱子、管道或 ME 接口（修改时自动开机器界面同步切换）"));
        }
        return settings;
    }

    static String key(Direction side, String medium) {
        return "side." + side.getName() + "." + medium;
    }

    static String ejectKey(String medium) {
        return "eject." + medium;
    }

    /** 拆自动弹出键：{@code eject.介质}，仅接受 item / fluid / chemical；其余给空。 */
    static Optional<String> parseEject(String key) {
        if (key == null) return Optional.empty();
        String[] parts = key.split("\\.");
        if (parts.length != 2 || !parts[0].equals("eject") || !EJECTABLE.contains(parts[1])) {
            return Optional.empty();
        }
        return Optional.of(parts[1]);
    }

    /** 拆键：side.方向.介质；写法不对、介质不能改给空。 */
    static Optional<Key> parse(String key) {
        String[] parts = key.split("\\.");
        if (parts.length != 3 || !parts[0].equals("side") || !CHANGEABLE.contains(parts[2])) return Optional.empty();
        Direction side = Direction.byName(parts[1]);
        return side == null ? Optional.empty() : Optional.of(new Key(side, parts[2]));
    }

    /** 改这种介质时配置器要调到的模式。 */
    static String configuratorMode(String medium) {
        return switch (medium) {
            case "item" -> "configurate_items";
            case "fluid" -> "configurate_fluids";
            case "energy" -> "configurate_energy";
            case "chemical" -> "configurate_chemicals";
            default -> "configurate_heat";
        };
    }

    /**
     * 侧面配置换成进出口：每一面每种介质不是 none 的都算一个，模式名写进说明。
     * 热不算：热是导热管传的，线缆接到热的那一面送不进电，不能当能量面去接线；热的侧面配置照样写在运行读数里。
     */
    static List<ExchangePoint> points(MekanismReads.SideConfig config, BlockPos at) {
        List<ExchangePoint> points = new ArrayList<>();
        config.sides().forEach((medium, sides) -> sides.forEach((side, mode) -> {
            if (mode.equals("none") || medium.equals("heat")) return;
            points.add(new ExchangePoint(at, side, mediumOf(medium), flowOf(mode),
                    "侧面配置：" + mediumName(medium) + " " + mode));
        }));
        return points;
    }

    /**
     * 发电机这类不能配侧面的机器的进出口：出电的那几面往外送，别的介质（燃料格、岩浆、生物乙醇、氢气）往里收。
     * 进出面是模组按朝向写死的，换不了，说明里写清。
     */
    static List<ExchangePoint> generatorPoints(MekanismReads.FixedSides fixed, BlockPos at) {
        List<ExchangePoint> points = new ArrayList<>();
        fixed.sides().forEach((medium, sides) -> {
            boolean energy = medium.equals("energy");
            for (Direction side : sides) {
                points.add(new ExchangePoint(at, side, mediumOf(medium),
                        energy ? ExchangePoint.Flow.OUTPUT : ExchangePoint.Flow.INPUT,
                        energy ? "发电机从这一面出电（不能配侧面）" : "发电机从这一面收" + mediumName(medium) + "（不能配侧面）"));
            }
        });
        return points;
    }

    static ExchangePoint.Medium mediumOf(String medium) {
        return switch (medium) {
            case "item" -> ExchangePoint.Medium.ITEM;
            case "fluid" -> ExchangePoint.Medium.FLUID;
            case "energy", "heat" -> ExchangePoint.Medium.ENERGY;
            default -> ExchangePoint.Medium.CHEMICAL;
        };
    }

    // 输出类的模式往外送，输入类往里收，进出都行的两样都有。
    static ExchangePoint.Flow flowOf(String mode) {
        if (Set.of("output", "output_1", "output_2").contains(mode)) return ExchangePoint.Flow.OUTPUT;
        if (Set.of("input", "input_1", "input_2", "energy", "extra").contains(mode)) return ExchangePoint.Flow.INPUT;
        return ExchangePoint.Flow.BOTH;
    }

    static String mediumName(String medium) {
        return switch (medium) {
            case "item" -> "物品";
            case "fluid" -> "流体";
            case "energy" -> "能量";
            case "chemical" -> "化学品";
            default -> "热";
        };
    }
}
